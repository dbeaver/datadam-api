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
import java.util.ArrayDeque;
import java.util.ArrayList;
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
import java.util.function.Predicate;

public final class DDRemoteDamRequestReplyTransport implements MessagingRequestReplyTransport<Map<String, Object>>, AutoCloseable {
    private static final String MESSAGE_TYPE = "datadam.requestreply.v1";
    private static final String FIELD_REQUEST_ID = "requestId";
    private static final String FIELD_REPLY_TO = "replyTo";
    private static final String FIELD_TYPE = "type";
    private static final String FIELD_ERROR = "error";
    private static final String FIELD_DATA = "data";
    private static final int MAX_PENDING_SENDS = 128;
    private static final int MAX_PENDING_DELIVERIES = 128;
    private final Object lock = new Object();
    private final Semaphore sendBudget = new Semaphore(MAX_PENDING_SENDS);
    private final String topic;
    private final String replyPrefix;
    private final Sender sender;
    private final TopicSubscriber subscriber;
    private final boolean exchangeReplies;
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

    public DDRemoteDamRequestReplyTransport(@NotNull String topic, @NotNull Sender sender, @NotNull TopicSubscriber subscriber) {
        this(topic, sender, subscriber, null, false);
    }

    private DDRemoteDamRequestReplyTransport(
        @NotNull String topic,
        @NotNull Sender sender,
        @NotNull TopicSubscriber subscriber,
        @Nullable DDRemoteDamChannel channel,
        boolean exchangeReplies
    ) {
        if (topic.isBlank() || topic.length() > 256) {
            throw new IllegalArgumentException("Expected a nonblank request/reply topic of at most 256 characters");
        }
        this.topic = topic;
        this.replyPrefix = replyPrefix(topic);
        this.sender = Objects.requireNonNull(sender);
        this.subscriber = Objects.requireNonNull(subscriber);
        this.channel = channel;
        this.exchangeReplies = exchangeReplies;
    }

    @NotNull
    public static DDRemoteDamRequestReplyTransport forChannel(@NotNull DDRemoteDamChannel channel, @NotNull String topic) {
        Objects.requireNonNull(channel);
        return new DDRemoteDamRequestReplyTransport(topic, channel::send, channel::subscribe, channel, false);
    }

    @NotNull
    public static DDRemoteDamRequestReplyTransport forExchange(
        @NotNull String topic, @NotNull Sender sender, @NotNull TopicSubscriber subscriber
    ) {
        return new DDRemoteDamRequestReplyTransport(topic, sender, subscriber, null, true);
    }

    @Override
    @NotNull
    public MessagingSubscription subscribe(@NotNull UUID endpointId, @NotNull Listener<Map<String, Object>> listener)
            throws MessagingRequestReplyException {
        Registration opened;
        synchronized (lock) {
            if (claimed) {
                throw new IllegalStateException("A request/reply adapter supports only one endpoint and cannot be reopened");
            }
            claimed = true;
            opened = new Registration(Objects.requireNonNull(endpointId), Objects.requireNonNull(listener));
            registration = opened;
        }
        try {
            if (channel != null) {
                opened.state(channel.getStatus());
                opened.requireReady();
                opened.add(channel.observeState(opened::state));
            }
            if (!exchangeReplies) {
                opened.add(subscriber.subscribe(opened.replyTopic, (session, message) -> opened.receive(session, message, false, sender)));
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

    @NotNull
    public CompletionStage<Void> exchange(
        @NotNull MessagingRequestReplyMessage<Map<String, Object>> request,
        @NotNull Function<DDRemoteDamMessage, CompletionStage<Map<String, Object>>> exchange
    ) {
        if (request.type() != MessagingRequestReplyMessage.Type.REQUEST) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Expected a request"));
        }
        UUID requestId = request.requestId();
        UUID endpointId = request.replyTo();
        return send(request, message -> exchange.apply(message).thenAccept(body -> deliverResult(requestId, endpointId, body)));
    }

    private void deliverResult(@NotNull UUID requestId, @NotNull UUID endpointId, @NotNull Map<String, Object> body) {
        if (body.size() != 1) {
            throw new IllegalArgumentException("Expected a request result or error");
        }
        Object data = body.get(FIELD_DATA);
        MessagingRequestReplyMessage<Map<String, Object>> reply;
        if (body.containsKey(FIELD_DATA) && (data == null || data instanceof Map<?, ?>)) {
            reply = new MessagingRequestReplyMessage<>(requestId, endpointId, MessagingRequestReplyMessage.Type.RESPONSE,
                data == null ? null : DDRemoteDamPayload.copyOf((Map<?, ?>) data), null);
        } else {
            reply = new MessagingRequestReplyMessage<>(requestId, endpointId, MessagingRequestReplyMessage.Type.ERROR, null,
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
            if (message.type() == MessagingRequestReplyMessage.Type.REQUEST && !registration.endpointId.equals(message.replyTo())) {
                return CompletableFuture.failedFuture(new IllegalArgumentException("Request origin does not match its endpoint"));
            }
        }
        if (!sendBudget.tryAcquire()) {
            return CompletableFuture.failedFuture(new MessagingRequestReplyException(MessagingRequestReplyException.Reason.OVERLOADED));
        }
        try {
            Map<String, Object> envelope = new LinkedHashMap<>();
            envelope.put(FIELD_REQUEST_ID, message.requestId().toString());
            envelope.put(FIELD_REPLY_TO, message.replyTo().toString());
            envelope.put(FIELD_TYPE, message.type().name());
            if (message.type() == MessagingRequestReplyMessage.Type.ERROR) {
                envelope.put(FIELD_ERROR, Objects.requireNonNull(message.error()).name());
            } else {
                envelope.put(FIELD_DATA, message.payload());
            }
            String target = message.type() == MessagingRequestReplyMessage.Type.REQUEST ? topic : replyPrefix + message.replyTo();
            CompletableFuture<Void> result = new CompletableFuture<>();
            Objects.requireNonNull(destination.send(new DDRemoteDamMessage(target, MESSAGE_TYPE, envelope))).whenComplete((ignored, error) -> {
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

    @NotNull
    private static String replyPrefix(@NotNull String topic) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(topic.getBytes(StandardCharsets.UTF_8));
            return "datadam.reply.v1." + HexFormat.of().formatHex(digest) + ".";
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static boolean isRequest(@NotNull DDRemoteDamMessage message) {
        var request = decode(message);
        return request != null && request.type() == MessagingRequestReplyMessage.Type.REQUEST;
    }

    public static boolean matchesReply(@NotNull DDRemoteDamMessage request, @NotNull DDRemoteDamMessage reply) {
        var matches = replyMatcher(request);
        return matches != null && matches.test(reply);
    }

    @Nullable
    public static Predicate<DDRemoteDamMessage> replyMatcher(@NotNull DDRemoteDamMessage request) {
        var original = decode(request);
        if (original == null || original.type() != MessagingRequestReplyMessage.Type.REQUEST) {
            return null;
        }
        UUID requestId = original.requestId();
        UUID replyTo = original.replyTo();
        String replyTopic = replyPrefix(request.topic()) + replyTo;
        return reply -> {
            var response = decode(reply);
            return response != null && response.type() != MessagingRequestReplyMessage.Type.REQUEST
                && requestId.equals(response.requestId()) && replyTo.equals(response.replyTo()) && replyTopic.equals(reply.topic());
        };
    }

    @Nullable
    private static MessagingRequestReplyMessage<Map<String, Object>> decode(@NotNull DDRemoteDamMessage message) {
        if (!MESSAGE_TYPE.equals(message.type())) {
            return null;
        }
        try {
            Map<String, Object> envelope = message.payload();
            UUID requestId = uuid(envelope, FIELD_REQUEST_ID);
            UUID replyTo = uuid(envelope, FIELD_REPLY_TO);
            MessagingRequestReplyMessage.Type type = MessagingRequestReplyMessage.Type.valueOf(string(envelope, FIELD_TYPE));
            Object data = envelope.get(FIELD_DATA);
            MessagingRequestReplyMessage.Error error = null;
            Map<String, Object> payload = null;
            if (type == MessagingRequestReplyMessage.Type.ERROR) {
                if (data != null) {
                    return null;
                }
                error = MessagingRequestReplyMessage.Error.valueOf(string(envelope, FIELD_ERROR));
            } else {
                if (envelope.containsKey(FIELD_ERROR) || !envelope.containsKey(FIELD_DATA) || data != null && !(data instanceof Map<?, ?>)
                    || type == MessagingRequestReplyMessage.Type.REQUEST && data == null) {
                    return null;
                }
                payload = data == null ? null : DDRemoteDamPayload.copyOf((Map<?, ?>) data);
            }
            return new MessagingRequestReplyMessage<>(requestId, replyTo, type, payload, error);
        } catch (IllegalArgumentException e) {
            return null;
        }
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

    private final class Registration implements MessagingSubscription {
        private final UUID endpointId;
        private final String replyTopic;
        private final Listener<Map<String, Object>> listener;
        private final List<DDRemoteDamSubscription> subscriptions = new ArrayList<>();
        private final ArrayDeque<Delivery> deliveries = new ArrayDeque<>();
        @Nullable
        private DDRemoteDamChannelStatus status;
        private boolean opening = true;
        private boolean openingDisconnected;
        private boolean delivering;
        private boolean closed;

        private Registration(@NotNull UUID endpointId, @NotNull Listener<Map<String, Object>> listener) {
            this.endpointId = endpointId;
            this.replyTopic = replyPrefix + endpointId;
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
                    receive(session, message, true, sender);
                }

                @Override
                public void onMessage(
                    @NotNull DDRemoteDamSessionInfo session,
                    @NotNull DDRemoteDamMessage message,
                    @NotNull DDRemoteDamMessageListener.ReplySender replySender
                ) {
                    receive(session, message, true, replySender::send);
                }
            };
        }

        private void receive(
            @NotNull DDRemoteDamSessionInfo session,
            @NotNull DDRemoteDamMessage message,
            boolean requestTopic,
            @NotNull Sender destination
        ) {
            MessagingRequestReplyMessage<Map<String, Object>> frame = decode(message);
            if (frame == null || (requestTopic ? frame.type() != MessagingRequestReplyMessage.Type.REQUEST
                : frame.type() == MessagingRequestReplyMessage.Type.REQUEST || !endpointId.equals(frame.replyTo()))) {
                return;
            }
            boolean drain = false;
            synchronized (lock) {
                if (closed || !(requestTopic ? topic : replyTopic).equals(message.topic())) {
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
                    try {
                        close();
                    } catch (RuntimeException closeFailure) {
                        e.addSuppressed(closeFailure);
                    }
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
                try {
                    close();
                } catch (RuntimeException closeFailure) {
                    e.addSuppressed(closeFailure);
                }
                throw e;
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
