/*
 * DBeaver - Universal Database Manager
 * Copyright (C) 2010-2026 DBeaver Corp
 *
 * All Rights Reserved.
 *
 * NOTICE:  All information contained herein is, and remains
 * the property of DBeaver Corp and its suppliers, if any.
 * The intellectual and technical concepts contained
 * herein are proprietary to DBeaver Corp and its suppliers
 * and may be covered by U.S. and Foreign Patents,
 * patents in process, and are protected by trade secret or copyright law.
 * Dissemination of this information or reproduction of this material
 * is strictly forbidden unless prior written permission is obtained
 * from DBeaver Corp.
 */
package com.dbeaver.datadam.dam.remote.api.requestreply;

import com.dbeaver.datadam.dam.remote.api.exception.DDRemoteDamException;
import com.dbeaver.datadam.dam.remote.api.model.DDRemoteDamMessage;
import com.dbeaver.datadam.dam.remote.api.model.DDRemoteDamPayload;
import com.dbeaver.datadam.dam.remote.api.model.DDRemoteDamSessionInfo;
import com.dbeaver.datadam.dam.remote.api.transport.DDRemoteDamChannel;
import com.dbeaver.datadam.dam.remote.api.transport.DDRemoteDamChannelStatus;
import com.dbeaver.datadam.dam.remote.api.transport.DDRemoteDamMessageListener;
import com.dbeaver.datadam.dam.remote.api.transport.DDRemoteDamSubscription;
import com.dbeaver.messaging.requestreply.MessagingRequestReplyException;
import com.dbeaver.messaging.requestreply.MessagingRequestReplyMessage;
import com.dbeaver.messaging.requestreply.MessagingRequestReplyTransport;
import com.dbeaver.messaging.requestreply.MessagingSubscription;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Semaphore;
import java.util.function.Function;

public final class DDRemoteDamRequestReplyTransport implements MessagingRequestReplyTransport<Map<String, Object>>, AutoCloseable {
    private static final String MESSAGE_TYPE = "datadam.requestreply.v1";
    private static final String FIELD_REQUEST_ID = "requestId";
    private static final String FIELD_TYPE = "type";
    private static final String FIELD_ERROR = "error";
    private static final String FIELD_DATA = "data";
    private static final int MAX_PENDING_SENDS = 128;
    private static final int MAX_PENDING_DELIVERIES = 128;
    private final Object lock = new Object();
    private final Semaphore sendBudget = new Semaphore(MAX_PENDING_SENDS);
    private final String topic;
    private final Sender sender;
    private final TopicSubscriber subscriber;
    @Nullable
    private final DDRemoteDamChannel channel;
    @Nullable
    private Registration registration;
    private boolean claimed;

    /** Sends messages asynchronously to a selected peer. */
    @FunctionalInterface
    public interface Sender {
        @NotNull
        CompletionStage<Void> send(@NotNull DDRemoteDamMessage message);
    }

    /** Registers topic listeners for a selected peer. */
    @FunctionalInterface
    public interface TopicSubscriber {
        @NotNull
        DDRemoteDamSubscription subscribe(@NotNull String topic, @NotNull DDRemoteDamMessageListener listener) throws DDRemoteDamException;
    }

    public interface RequestChannel extends DDRemoteDamChannel {
        @NotNull
        CompletionStage<Map<String, Object>> request(@NotNull DDRemoteDamMessage message, @NotNull Duration timeout);
    }

    private DDRemoteDamRequestReplyTransport(
        @NotNull String topic,
        @NotNull Sender sender,
        @NotNull TopicSubscriber subscriber,
        @Nullable DDRemoteDamChannel channel
    ) {
        if (topic.isBlank() || topic.length() > 256) {
            throw new IllegalArgumentException("Expected a nonblank request/reply topic of at most 256 characters");
        }
        this.topic = topic;
        this.sender = Objects.requireNonNull(sender);
        this.subscriber = Objects.requireNonNull(subscriber);
        this.channel = channel;
    }

    @NotNull
    public static DDRemoteDamRequestReplyTransport forChannel(@NotNull DDRemoteDamChannel channel, @NotNull String topic) {
        Objects.requireNonNull(channel);
        return new DDRemoteDamRequestReplyTransport(topic, channel::send, channel::subscribe, channel);
    }

    @NotNull
    public static DDRemoteDamRequestReplyTransport forExchange(
        @NotNull String topic, @NotNull Sender sender, @NotNull TopicSubscriber subscriber
    ) {
        return new DDRemoteDamRequestReplyTransport(topic, sender, subscriber, null);
    }

    @Override
    @NotNull
    public MessagingSubscription subscribe(@NotNull Listener<Map<String, Object>> listener)
            throws MessagingRequestReplyException {
        Registration opened;
        synchronized (lock) {
            if (claimed) {
                throw new IllegalStateException("A request/reply adapter supports only one endpoint and cannot be reopened");
            }
            claimed = true;
            opened = new Registration(Objects.requireNonNull(listener));
            registration = opened;
        }
        try {
            if (channel != null) {
                opened.state(channel.getStatus());
                opened.requireReady();
                opened.add(channel.observeState(opened::state));
                opened.add(channel.subscribeReplies(topic, (session, message) -> opened.receive(session, message, null, sender)));
            }
            opened.add(subscriber.subscribe(topic, opened.requestListener()));
            if (channel != null) {
                opened.state(channel.getStatus());
            }
            synchronized (lock) {
                opened.requireReady();
                opened.opening = false;
            }
            return opened;
        } catch (DDRemoteDamException | MessagingRequestReplyException | RuntimeException e) {
            try {
                opened.close();
            } catch (RuntimeException closeFailure) {
                e.addSuppressed(closeFailure);
            }
            if (e instanceof MessagingRequestReplyException failure) {
                throw failure;
            }
            throw new MessagingRequestReplyException(MessagingRequestReplyException.Reason.SEND_FAILED, e);
        }
    }

    @Override
    @NotNull
    public CompletionStage<Void> send(@NotNull MessagingRequestReplyMessage<Map<String, Object>> message) {
        return send(message, sender);
    }

    @Override
    @NotNull
    public CompletionStage<Void> sendRequest(
        @NotNull MessagingRequestReplyMessage<Map<String, Object>> request,
        @NotNull Duration timeout
    ) {
        if (channel instanceof RequestChannel requestChannel) {
            return exchange(request, message -> requestChannel.request(message, timeout));
        }
        return send(request);
    }

    @NotNull
    public CompletionStage<Void> exchange(
        @NotNull MessagingRequestReplyMessage<Map<String, Object>> request,
        @NotNull Function<DDRemoteDamMessage, CompletionStage<Map<String, Object>>> exchange
    ) {
        if (request.type() != MessagingRequestReplyMessage.Type.REQUEST) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Expected a request"));
        }
        UUID requestId = request.requestId();
        return send(request, message -> exchange.apply(message).thenAccept(body -> deliverResult(requestId, body)));
    }

    private void deliverResult(@NotNull UUID requestId, @NotNull Map<String, Object> body) {
        if (body.size() != 1) {
            throw new IllegalArgumentException("Expected a request result or error");
        }
        Object data = body.get(FIELD_DATA);
        MessagingRequestReplyMessage<Map<String, Object>> reply;
        if (body.containsKey(FIELD_DATA) && (data == null || data instanceof Map<?, ?>)) {
            reply = new MessagingRequestReplyMessage<>(requestId, MessagingRequestReplyMessage.Type.RESPONSE,
                data == null ? null : DDRemoteDamPayload.copyOf((Map<?, ?>) data), null);
        } else {
            reply = new MessagingRequestReplyMessage<>(requestId, MessagingRequestReplyMessage.Type.ERROR, null,
                MessagingRequestReplyMessage.Error.valueOf(string(body, FIELD_ERROR)));
        }
        Registration opened;
        synchronized (lock) {
            opened = registration;
            if (opened == null || opened.closed) {
                return;
            }
        }
        opened.listener.onMessage(reply);
    }

    @NotNull
    private CompletionStage<Void> send(@NotNull MessagingRequestReplyMessage<Map<String, Object>> message, @NotNull Sender destination) {
        synchronized (lock) {
            if (registration == null || registration.closed) {
                return CompletableFuture.failedFuture(new MessagingRequestReplyException(MessagingRequestReplyException.Reason.CLOSED));
            }
            if (channel != null && !channel.getStatus().isReady()) {
                return CompletableFuture.failedFuture(
                    new MessagingRequestReplyException(MessagingRequestReplyException.Reason.DISCONNECTED));
            }
        }
        if (!sendBudget.tryAcquire()) {
            return CompletableFuture.failedFuture(new MessagingRequestReplyException(MessagingRequestReplyException.Reason.OVERLOADED));
        }
        try {
            CompletableFuture<Void> result = new CompletableFuture<>();
            Objects.requireNonNull(destination.send(encode(topic, message))).whenComplete((ignored, error) -> {
                sendBudget.release();
                if (error == null) {
                    result.complete(null);
                } else {
                    result.completeExceptionally(error);
                }
            });
            return result;
        } catch (RuntimeException | Error e) {
            sendBudget.release();
            return CompletableFuture.failedFuture(e);
        }
    }

    @NotNull
    public static DDRemoteDamMessage response(@NotNull DDRemoteDamMessage request, @NotNull Map<String, Object> data) {
        var decoded = decode(request);
        if (decoded == null || decoded.type() != MessagingRequestReplyMessage.Type.REQUEST) {
            throw new IllegalArgumentException("Expected a request");
        }
        return encode(null, decoded.response(data));
    }

    @NotNull
    private static DDRemoteDamMessage encode(
        @Nullable String topic,
        @NotNull MessagingRequestReplyMessage<Map<String, Object>> message
    ) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put(FIELD_REQUEST_ID, message.requestId().toString());
        envelope.put(FIELD_TYPE, message.type().name());
        if (message.type() == MessagingRequestReplyMessage.Type.ERROR) {
            envelope.put(FIELD_ERROR, Objects.requireNonNull(message.error()).name());
        } else {
            envelope.put(FIELD_DATA, message.payload());
        }
        String target = message.type() == MessagingRequestReplyMessage.Type.REQUEST ? topic : null;
        return new DDRemoteDamMessage(target, MESSAGE_TYPE, envelope);
    }

    @Override
    public void close() {
        Registration stopped;
        synchronized (lock) {
            claimed = true;
            stopped = registration;
        }
        if (stopped != null) {
            stopped.close();
        }
    }

    public static boolean isRequest(@NotNull DDRemoteDamMessage message) {
        var request = decode(message);
        return request != null && request.type() == MessagingRequestReplyMessage.Type.REQUEST;
    }

    public static boolean matchesReply(@NotNull DDRemoteDamMessage request, @NotNull DDRemoteDamMessage reply) {
        var original = decode(request);
        var response = decode(reply);
        return original != null && original.type() == MessagingRequestReplyMessage.Type.REQUEST
            && response != null && response.type() != MessagingRequestReplyMessage.Type.REQUEST
            && response.requestId().equals(original.requestId());
    }

    @NotNull
    public static Map<String, Object> body(@NotNull MessagingRequestReplyMessage<Map<String, Object>> reply) {
        return reply.type() == MessagingRequestReplyMessage.Type.ERROR
            ? Map.of(FIELD_ERROR, Objects.requireNonNull(reply.error()).name())
            : Collections.singletonMap(FIELD_DATA, reply.payload());
    }

    @Nullable
    public static MessagingRequestReplyMessage<Map<String, Object>> decode(@NotNull DDRemoteDamMessage message) {
        if (!MESSAGE_TYPE.equals(message.type())) {
            return null;
        }
        try {
            Map<String, Object> envelope = message.payload();
            UUID requestId = uuid(envelope, FIELD_REQUEST_ID);
            MessagingRequestReplyMessage.Type type = MessagingRequestReplyMessage.Type.valueOf(string(envelope, FIELD_TYPE));
            if ((type == MessagingRequestReplyMessage.Type.REQUEST) != (message.topic() != null)) {
                return null;
            }
            if (type != MessagingRequestReplyMessage.Type.ERROR) {
                return new MessagingRequestReplyMessage<>(requestId, type, payload(envelope, type), null);
            }
            if (envelope.containsKey(FIELD_DATA)) {
                return null;
            }
            var error = MessagingRequestReplyMessage.Error.valueOf(string(envelope, FIELD_ERROR));
            return new MessagingRequestReplyMessage<>(requestId, type, null, error);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    @Nullable
    private static Map<String, Object> payload(
        @NotNull Map<String, Object> envelope, @NotNull MessagingRequestReplyMessage.Type type
    ) {
        Object data = envelope.get(FIELD_DATA);
        if (envelope.containsKey(FIELD_ERROR) || !envelope.containsKey(FIELD_DATA)) {
            throw new IllegalArgumentException("Invalid request/reply field");
        }
        if (data == null && type != MessagingRequestReplyMessage.Type.REQUEST) {
            return null;
        }
        if (data instanceof Map<?, ?> map) {
            return DDRemoteDamPayload.copyOf(map);
        }
        throw new IllegalArgumentException("Invalid request/reply field");
    }

    @NotNull
    private static String string(@NotNull Map<String, Object> envelope, @NotNull String field) {
        if (!(envelope.get(field) instanceof String value)) {
            throw new IllegalArgumentException("Invalid request/reply field");
        }
        return value;
    }

    @NotNull
    private static UUID uuid(@NotNull Map<String, Object> envelope, @NotNull String field) {
        String value = string(envelope, field);
        UUID id = UUID.fromString(value);
        if (value.length() != 36 || !id.toString().equalsIgnoreCase(value)) {
            throw new IllegalArgumentException("Invalid request/reply UUID");
        }
        return id;
    }

    public static final class V1 {
        private static final String FIELD_REPLY_TO = "replyTo";
        private final UUID replyTo = UUID.randomUUID();

        @NotNull
        public static String replyPrefix(@NotNull String topic) {
            try {
                byte[] digest = MessageDigest.getInstance("SHA-256").digest(topic.getBytes(StandardCharsets.UTF_8));
                return "datadam.reply.v1." + HexFormat.of().formatHex(digest) + ".";
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }

        @NotNull
        public DDRemoteDamMessage request(@NotNull DDRemoteDamMessage message) {
            if (!MESSAGE_TYPE.equals(message.type())) {
                return message;
            }
            if (!isRequest(message)) {
                throw new IllegalArgumentException("Expected a V1 request");
            }
            return address(message, Objects.requireNonNull(message.topic()), replyTo);
        }

        @Nullable
        public Incoming receive(@NotNull DDRemoteDamMessage message) {
            String topic = message.topic();
            if (topic == null) {
                return null;
            }
            if (!MESSAGE_TYPE.equals(message.type())) {
                return new Incoming(message, null, null);
            }
            UUID address;
            try {
                address = uuid(message.payload(), FIELD_REPLY_TO);
            } catch (IllegalArgumentException e) {
                return null;
            }
            var payload = new LinkedHashMap<>(message.payload());
            payload.remove(FIELD_REPLY_TO);
            if (MessagingRequestReplyMessage.Type.REQUEST.name().equals(payload.get(FIELD_TYPE))) {
                var request = new DDRemoteDamMessage(topic, MESSAGE_TYPE, payload);
                return isRequest(request) ? new Incoming(request, address, null) : null;
            }
            if (!replyTo.equals(address) || !topic.endsWith("." + replyTo)) {
                return null;
            }
            var reply = new DDRemoteDamMessage(null, MESSAGE_TYPE, payload);
            String prefix = topic.substring(0, topic.length() - replyTo.toString().length());
            return decode(reply) == null ? null : new Incoming(reply, null, prefix);
        }

        @NotNull
        private static DDRemoteDamMessage address(@NotNull DDRemoteDamMessage message, @NotNull String topic, @NotNull UUID address) {
            var payload = new LinkedHashMap<>(message.payload());
            payload.put(FIELD_REPLY_TO, address.toString());
            return new DDRemoteDamMessage(topic, MESSAGE_TYPE, payload);
        }

        public record Incoming(@NotNull DDRemoteDamMessage message, @Nullable UUID replyTo, @Nullable String replyPrefix) {
            @NotNull
            public DDRemoteDamMessage reply(@NotNull DDRemoteDamMessage response) {
                if (replyTo == null) {
                    return response;
                }
                if (!matchesReply(message, response)) {
                    throw new IllegalArgumentException("Remote Dam reply does not match the V1 request");
                }
                return address(response, V1.replyPrefix(Objects.requireNonNull(message.topic())) + replyTo, replyTo);
            }
        }
    }

    private final class Registration implements MessagingSubscription {
        private final Listener<Map<String, Object>> listener;
        private final List<DDRemoteDamSubscription> subscriptions = new ArrayList<>();
        private final ArrayDeque<Delivery> deliveries = new ArrayDeque<>();
        @Nullable
        private DDRemoteDamChannelStatus status;
        private boolean opening = true;
        private boolean openingDisconnected;
        private boolean delivering;
        private boolean closed;

        private Registration(@NotNull Listener<Map<String, Object>> listener) {
            this.listener = listener;
        }

        private void add(@NotNull DDRemoteDamSubscription subscription) {
            synchronized (lock) {
                if (!closed) {
                    subscriptions.add(Objects.requireNonNull(subscription));
                    return;
                }
            }
            subscription.close();
        }

        private void requireReady() throws MessagingRequestReplyException {
            synchronized (lock) {
                if (closed) {
                    throw new MessagingRequestReplyException(MessagingRequestReplyException.Reason.CLOSED);
                }
                if (openingDisconnected || channel != null && (status == null || !status.isReady())) {
                    throw new MessagingRequestReplyException(MessagingRequestReplyException.Reason.DISCONNECTED);
                }
            }
        }

        private void state(@NotNull DDRemoteDamChannelStatus next) {
            boolean drain;
            synchronized (lock) {
                if (closed) {
                    return;
                }
                openingDisconnected |= opening && !next.isReady();
                drain = updateState(channel == null ? next : channel.getStatus());
            }
            if (drain) {
                drain();
            }
        }

        private boolean updateState(@NotNull DDRemoteDamChannelStatus next) {
            if (next.equals(status)) {
                return false;
            }
            boolean disconnected = !next.isReady() || status != null && status.isReady()
                && !status.session().isSameSession(next.session());
            status = next;
            openingDisconnected |= opening && disconnected;
            return disconnected && enqueue(null, sender);
        }

        @NotNull
        private DDRemoteDamMessageListener requestListener() {
            return new DDRemoteDamMessageListener() {
                @Override
                public void onMessage(@NotNull DDRemoteDamSessionInfo session, @NotNull DDRemoteDamMessage message) {
                    receive(session, message, topic, sender);
                }

                @Override
                public void onMessage(
                    @NotNull DDRemoteDamSessionInfo session,
                    @NotNull DDRemoteDamMessage message,
                    @NotNull DDRemoteDamMessageListener.ReplySender replySender
                ) {
                    receive(session, message, topic, replySender::send);
                }
            };
        }

        private void receive(
            @NotNull DDRemoteDamSessionInfo session,
            @NotNull DDRemoteDamMessage message,
            @Nullable String expectedTopic,
            @NotNull Sender destination
        ) {
            if (!Objects.equals(expectedTopic, message.topic())) {
                return;
            }
            var frame = decode(message);
            if (frame == null) {
                return;
            }
            boolean drain = false;
            synchronized (lock) {
                if (closed) {
                    return;
                }
                if (channel != null) {
                    DDRemoteDamChannelStatus current = channel.getStatus();
                    if (!current.isReady() || !session.isSameSession(current.session())) {
                        return;
                    }
                    drain = updateState(current);
                    drain |= enqueue(frame, destination);
                }
            }
            if (channel == null) {
                try {
                    deliver(frame, destination);
                } catch (RuntimeException | Error e) {
                    closeAfterDeliveryFailure(e);
                    throw e;
                }
            } else if (drain) {
                drain();
            }
        }

        private void deliver(@NotNull MessagingRequestReplyMessage<Map<String, Object>> message, @NotNull Sender destination) {
            if (message.type() == MessagingRequestReplyMessage.Type.REQUEST) {
                listener.onRequest(message, reply -> DDRemoteDamRequestReplyTransport.this.send(reply, destination));
            } else {
                listener.onMessage(message);
            }
        }

        private boolean enqueue(@Nullable MessagingRequestReplyMessage<Map<String, Object>> message, @NotNull Sender destination) {
            if (message == null) {
                if (!deliveries.isEmpty() && deliveries.getLast().message() == null) {
                    return false;
                }
                if (deliveries.size() >= MAX_PENDING_DELIVERIES) {
                    deliveries.clear();
                }
            } else if (deliveries.size() >= MAX_PENDING_DELIVERIES) {
                return false;
            }
            deliveries.add(new Delivery(message, destination));
            if (delivering) {
                return false;
            }
            delivering = true;
            return true;
        }

        private void drain() {
            try {
                while (true) {
                    Delivery delivery;
                    synchronized (lock) {
                        delivery = deliveries.poll();
                        if (closed || delivery == null) {
                            delivering = false;
                            return;
                        }
                    }
                    if (delivery.message() == null) {
                        listener.onDisconnect();
                    } else {
                        deliver(delivery.message(), delivery.destination());
                    }
                }
            } catch (RuntimeException | Error e) {
                closeAfterDeliveryFailure(e);
                throw e;
            }
        }

        private void closeAfterDeliveryFailure(@NotNull Throwable failure) {
            try {
                close();
            } catch (RuntimeException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
        }

        @Override
        public void close() {
            List<DDRemoteDamSubscription> stopped;
            synchronized (lock) {
                if (closed) {
                    return;
                }
                closed = true;
                deliveries.clear();
                stopped = List.copyOf(subscriptions);
                subscriptions.clear();
            }
            RuntimeException failure = null;
            for (DDRemoteDamSubscription subscription : stopped.reversed()) {
                try {
                    subscription.close();
                } catch (RuntimeException e) {
                    if (failure == null) {
                        failure = e;
                    } else {
                        failure.addSuppressed(e);
                    }
                }
            }
            if (failure != null) {
                throw failure;
            }
        }
    }

    private record Delivery(@Nullable MessagingRequestReplyMessage<Map<String, Object>> message, @NotNull Sender destination) {
    }
}
