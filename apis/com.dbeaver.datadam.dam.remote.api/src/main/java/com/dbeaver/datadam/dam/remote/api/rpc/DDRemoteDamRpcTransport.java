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
package com.dbeaver.datadam.dam.remote.api.rpc;

import com.dbeaver.datadam.dam.remote.api.model.DDRemoteDamPayload;
import com.dbeaver.datadam.dam.remote.api.requestreply.DDRemoteDamRequestReplyTransport;
import com.dbeaver.datadam.dam.remote.api.requestreply.DDRemoteDamRequestReplyTransport.StreamReplySender;
import com.dbeaver.datadam.dam.remote.api.requestreply.DDRemoteDamRequestReplyTransport.UploadSender;
import com.dbeaver.datadam.dam.remote.api.transport.DDRemoteDamChannel;
import com.dbeaver.messaging.requestreply.MessagingRequestReplyException;
import com.dbeaver.messaging.requestreply.MessagingRequestReplyMessage;
import com.dbeaver.messaging.requestreply.MessagingRequestReplyTransport;
import com.dbeaver.messaging.requestreply.MessagingSubscription;
import com.dbeaver.messaging.rpc.MessagingRpcExceptionDetails;
import com.dbeaver.messaging.rpc.MessagingRpcMessage;
import com.dbeaver.messaging.rpc.MessagingRpcTransport;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class DDRemoteDamRpcTransport implements MessagingRequestReplyTransport<MessagingRpcMessage<Object>> {
    private static final Logger log = Logger.getLogger(DDRemoteDamRpcTransport.class.getName());
    private static final String PROTOCOL = "dbeaver.rpc.v2";
    private static final String FIELD_PROTOCOL = "protocol";
    private static final String FIELD_TYPE = "type";
    private static final String FIELD_ERROR = "error";
    private static final String FIELD_OPERATION = "operation";
    private static final String FIELD_DATA = "data";
    private static final String FIELD_EXCEPTION = "exception";
    private static final String FIELD_MESSAGE = "message";
    private static final String FIELD_STACK_TRACE = "stackTrace";
    private static final String FIELD_TRUNCATED = "truncated";
    private static final int MAX_PENDING_SENDS = 128;
    private final Semaphore sendBudget = new Semaphore(MAX_PENDING_SENDS);
    private final MessagingRequestReplyTransport<Map<String, Object>> delegate;
    private final String topic;
    @Nullable
    private final Executor requestExecutor;
    @Nullable
    private final UploadSender uploadSender;
    @Nullable
    private final StreamReplySender streamReplySender;

    public DDRemoteDamRpcTransport(@NotNull MessagingRequestReplyTransport<Map<String, Object>> delegate) {
        this(delegate, null);
    }

    public DDRemoteDamRpcTransport(
        @NotNull MessagingRequestReplyTransport<Map<String, Object>> delegate,
        @Nullable Executor requestExecutor
    ) {
        this(delegate, requestExecutor, "unspecified", null, null);
    }

    private DDRemoteDamRpcTransport(
        @NotNull MessagingRequestReplyTransport<Map<String, Object>> delegate,
        @Nullable Executor requestExecutor,
        @NotNull String topic,
        @Nullable UploadSender uploadSender,
        @Nullable StreamReplySender streamReplySender
    ) {
        this.delegate = Objects.requireNonNull(delegate);
        this.requestExecutor = requestExecutor;
        this.topic = topic;
        this.uploadSender = uploadSender;
        this.streamReplySender = streamReplySender;
    }

    @NotNull
    public static MessagingRpcTransport<Object> forChannel(@NotNull DDRemoteDamChannel channel) {
        Objects.requireNonNull(channel);
        return topic -> forChannel(channel, topic);
    }

    @NotNull
    public static DDRemoteDamRpcTransport forChannel(@NotNull DDRemoteDamChannel channel, @NotNull String topic) {
        return new DDRemoteDamRpcTransport(DDRemoteDamRequestReplyTransport.forChannel(channel, topic), null, topic, null, null);
    }

    @NotNull
    public static DDRemoteDamRpcTransport forChannel(
        @NotNull DDRemoteDamChannel channel,
        @NotNull String topic,
        @NotNull Executor requestExecutor
    ) {
        return new DDRemoteDamRpcTransport(DDRemoteDamRequestReplyTransport.forChannel(channel, topic),
            Objects.requireNonNull(requestExecutor), topic, null, null);
    }

    @NotNull
    public static DDRemoteDamRpcTransport forChannel(
        @NotNull DDRemoteDamChannel channel,
        @NotNull String topic,
        @Nullable Executor requestExecutor,
        @NotNull UploadSender uploadSender
    ) {
        return new DDRemoteDamRpcTransport(DDRemoteDamRequestReplyTransport.forChannel(channel, topic),
            requestExecutor, topic, Objects.requireNonNull(uploadSender), null);
    }

    @NotNull
    public static DDRemoteDamRpcTransport forChannelWithStreamReplies(
        @NotNull DDRemoteDamChannel channel,
        @NotNull String topic,
        @NotNull Executor requestExecutor,
        @NotNull StreamReplySender streamReplySender
    ) {
        return new DDRemoteDamRpcTransport(DDRemoteDamRequestReplyTransport.forChannel(channel, topic),
            Objects.requireNonNull(requestExecutor), topic, null, Objects.requireNonNull(streamReplySender));
    }

    @Override
    public void executeRequest(@NotNull Runnable request) {
        if (requestExecutor == null) {
            delegate.executeRequest(request);
        } else {
            requestExecutor.execute(request);
        }
    }

    @Override
    @NotNull
    public MessagingSubscription subscribe(@NotNull Listener<MessagingRpcMessage<Object>> listener)
            throws MessagingRequestReplyException {
        Objects.requireNonNull(listener);
        return delegate.subscribe(new Listener<>() {
            @Override
            public void onMessage(@NotNull MessagingRequestReplyMessage<Map<String, Object>> message) {
                MessagingRequestReplyMessage<MessagingRpcMessage<Object>> decoded = decode(message);
                if (decoded != null) {
                    trace("received", decoded);
                    listener.onMessage(decoded);
                }
            }

            @Override
            public void onRequest(
                @NotNull MessagingRequestReplyMessage<Map<String, Object>> request,
                @NotNull ReplySender<Map<String, Object>> replySender
            ) {
                MessagingRequestReplyMessage<MessagingRpcMessage<Object>> decoded = decode(request);
                if (decoded != null) {
                    trace("received", decoded);
                    listener.onRequest(decoded, reply -> send(reply, replySender));
                }
            }

            @Override
            public void onDisconnect() {
                log.log(Level.FINE, "RPC transport disconnected service={0}", topic);
                listener.onDisconnect();
            }
        });
    }

    @Override
    @NotNull
    public CompletionStage<Void> send(@NotNull MessagingRequestReplyMessage<MessagingRpcMessage<Object>> message) {
        return send(message, delegate::send);
    }

    @Override
    @NotNull
    public CompletionStage<Void> sendRequest(
        @NotNull MessagingRequestReplyMessage<MessagingRpcMessage<Object>> request, @NotNull Duration timeout
    ) {
        var payload = request.payload();
        if (payload == null || payload.input() == null) {
            return send(request, frame -> delegate.sendRequest(frame, timeout));
        }
        var destination = uploadSender;
        if (destination == null || !(delegate instanceof DDRemoteDamRequestReplyTransport channel)) {
            return CompletableFuture.failedFuture(new IOException("This Remote Dam transport does not send streams"));
        }
        var input = payload.input();
        return submit(request, () -> channel.send(transferId -> {
            var arguments = new ArrayList<>(payload.arguments());
            arguments.set(input.index(), transferId.toString());
            var header = MessagingRpcMessage.request(Objects.requireNonNull(payload.operation()), arguments);
            return encodeFrame(new MessagingRequestReplyMessage<>(request.requestId(), request.type(), header, request.error()));
        }, input.source(), input.callDone(), destination));
    }

    @NotNull
    private CompletionStage<Void> send(
        @NotNull MessagingRequestReplyMessage<MessagingRpcMessage<Object>> message,
        @NotNull ReplySender<Map<String, Object>> sender
    ) {
        var payload = message.payload();
        if (payload != null && payload.streamResult() != null) {
            return sendStreamResult(message, sender, payload.streamResult());
        }
        return submit(message, () -> sender.send(encodeFrame(message)));
    }

    @NotNull
    private CompletionStage<Void> sendStreamResult(
        @NotNull MessagingRequestReplyMessage<MessagingRpcMessage<Object>> message,
        @NotNull ReplySender<Map<String, Object>> sender,
        @NotNull InputStream source
    ) {
        try (source) {
            if (streamReplySender == null || !(delegate instanceof DDRemoteDamRequestReplyTransport channel)) {
                return submit(message, () -> sender.send(streamResultFrame(message,
                    MessagingRpcMessage.failure(MessagingRpcMessage.Error.CODEC_FAILED))));
            }
            return submit(message, () -> channel.send(
                id -> streamResultFrame(message, MessagingRpcMessage.response(id.toString())), source, streamReplySender));
        } catch (IOException | RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    @NotNull
    private static MessagingRequestReplyMessage<Map<String, Object>> streamResultFrame(
        @NotNull MessagingRequestReplyMessage<MessagingRpcMessage<Object>> message,
        @NotNull MessagingRpcMessage<Object> result
    ) {
        return encodeFrame(new MessagingRequestReplyMessage<>(message.requestId(), message.type(), result, message.error()));
    }

    @Override
    public void discardResponse(@NotNull MessagingRpcMessage<Object> response) {
        var stream = response.streamResult();
        if (stream != null) {
            try {
                stream.close();
            } catch (IOException e) {
                log.log(Level.FINE, "Undelivered RPC stream could not be closed service={0}", topic);
            }
        }
    }

    @NotNull
    private CompletionStage<Void> submit(
        @NotNull MessagingRequestReplyMessage<MessagingRpcMessage<Object>> message,
        @NotNull Supplier<CompletionStage<Void>> send
    ) {
        if (!sendBudget.tryAcquire()) {
            return CompletableFuture.failedFuture(new MessagingRequestReplyException(MessagingRequestReplyException.Reason.OVERLOADED));
        }
        try {
            trace("sending", message);
            CompletableFuture<Void> result = new CompletableFuture<>();
            Objects.requireNonNull(send.get()).whenComplete((ignored, error) -> {
                sendBudget.release();
                if (error == null) {
                    result.complete(null);
                } else {
                    log.log(Level.FINE, "RPC send failed service={0} requestId={1}",
                        new Object[] {topic, message.requestId()});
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
    private static MessagingRequestReplyMessage<Map<String, Object>> encodeFrame(
        @NotNull MessagingRequestReplyMessage<MessagingRpcMessage<Object>> message
    ) {
        var payload = message.payload();
        if (payload != null) {
            requireType(message.type(), payload.type());
            if (payload.input() != null || payload.streamResult() != null) {
                throw new IllegalArgumentException("An RPC stream requires a stream transfer");
            }
        }
        return new MessagingRequestReplyMessage<>(message.requestId(), message.type(),
            payload == null ? null : encode(payload), message.error());
    }

    private void trace(@NotNull String direction, @NotNull MessagingRequestReplyMessage<MessagingRpcMessage<Object>> message) {
        if (log.isLoggable(Level.FINE)) {
            MessagingRpcMessage<Object> payload = message.payload();
            log.log(Level.FINE, "RPC {0} service={1} requestId={2} type={3} operation={4} error={5}",
                new Object[] {direction, topic, message.requestId(), message.type(),
                    payload == null ? null : safeOperation(payload.operation()),
                    payload == null ? message.error() : payload.error()});
        }
    }

    @Nullable
    private static String safeOperation(@Nullable String operation) {
        if (operation == null) {
            return null;
        }
        if (operation.length() > 256 || !operation.matches("[A-Za-z0-9_.$(),\\[\\]-]+")) {
            return "<invalid>";
        }
        return operation;
    }

    @NotNull
    private static Map<String, Object> encode(@NotNull MessagingRpcMessage<Object> message) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put(FIELD_PROTOCOL, PROTOCOL);
        envelope.put(FIELD_TYPE, message.type().name());
        if (message.type() == MessagingRpcMessage.Type.ERROR) {
            envelope.put(FIELD_ERROR, Objects.requireNonNull(message.error()).name());
            envelope.put(FIELD_EXCEPTION, message.exception() == null ? null : encodeException(message.exception()));
        } else {
            if (message.type() == MessagingRpcMessage.Type.REQUEST) {
                envelope.put(FIELD_OPERATION, message.operation());
                envelope.put(FIELD_DATA, message.arguments());
            } else {
                envelope.put(FIELD_DATA, message.payload());
            }
        }
        return DDRemoteDamPayload.copyOf(envelope);
    }

    @NotNull
    private static Map<String, Object> encodeException(@NotNull MessagingRpcExceptionDetails details) {
        Map<String, Object> exception = new LinkedHashMap<>();
        exception.put(FIELD_TYPE, details.type());
        exception.put(FIELD_MESSAGE, details.message());
        exception.put(FIELD_STACK_TRACE, details.stackTrace());
        exception.put(FIELD_TRUNCATED, details.truncated());
        return exception;
    }

    @Nullable
    private static MessagingRequestReplyMessage<MessagingRpcMessage<Object>> decode(
        @NotNull MessagingRequestReplyMessage<Map<String, Object>> message
    ) {
        if (message.type() == MessagingRequestReplyMessage.Type.ERROR || message.payload() == null) {
            return new MessagingRequestReplyMessage<>(message.requestId(), message.type(), null, message.error());
        }
        try {
            Map<String, Object> envelope = DDRemoteDamPayload.copyOf(message.payload());
            if (!PROTOCOL.equals(string(envelope, FIELD_PROTOCOL))) {
                return null;
            }
            MessagingRpcMessage.Type type = MessagingRpcMessage.Type.valueOf(string(envelope, FIELD_TYPE));
            requireType(message.type(), type);
            MessagingRpcMessage<Object> payload;
            if (type == MessagingRpcMessage.Type.ERROR) {
                Object exception = envelope.get(FIELD_EXCEPTION);
                if (envelope.size() != 4 || !envelope.containsKey(FIELD_EXCEPTION)) {
                    return null;
                }
                payload = MessagingRpcMessage.failure(MessagingRpcMessage.Error.valueOf(string(envelope, FIELD_ERROR)),
                    decodeException(exception));
            } else {
                Object data = envelope.get(FIELD_DATA);
                if (!envelope.containsKey(FIELD_DATA) || envelope.size() != (type == MessagingRpcMessage.Type.REQUEST ? 4 : 3)) {
                    return null;
                }
                if (type == MessagingRpcMessage.Type.REQUEST) {
                    if (!(data instanceof List<?> arguments)) {
                        return null;
                    }
                    payload = MessagingRpcMessage.request(string(envelope, FIELD_OPERATION), new ArrayList<>(arguments));
                } else {
                    payload = MessagingRpcMessage.response(data);
                }
            }
            return new MessagingRequestReplyMessage<>(message.requestId(), message.type(), payload, message.error());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    @Nullable
    private static MessagingRpcExceptionDetails decodeException(@Nullable Object value) {
        if (value == null) {
            return null;
        }
        if (!(value instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("Expected RPC exception details");
        }
        Map<String, Object> exception = DDRemoteDamPayload.copyOf(map);
        Object message = exception.get(FIELD_MESSAGE);
        if (exception.size() != 4 || !exception.containsKey(FIELD_MESSAGE)
            || !(exception.get(FIELD_TRUNCATED) instanceof Boolean truncated)) {
            throw new IllegalArgumentException("Invalid RPC exception details");
        }
        return new MessagingRpcExceptionDetails(string(exception, FIELD_TYPE),
            message == null ? null : string(exception, FIELD_MESSAGE), string(exception, FIELD_STACK_TRACE), truncated);
    }

    private static void requireType(@NotNull MessagingRequestReplyMessage.Type outer, @NotNull MessagingRpcMessage.Type inner) {
        if (outer == MessagingRequestReplyMessage.Type.REQUEST ? inner != MessagingRpcMessage.Type.REQUEST
            : outer != MessagingRequestReplyMessage.Type.RESPONSE || inner == MessagingRpcMessage.Type.REQUEST) {
            throw new IllegalArgumentException("RPC message type does not match its request/reply frame");
        }
    }

    @NotNull
    private static String string(@NotNull Map<String, Object> envelope, @NotNull String field) {
        if (!(envelope.get(field) instanceof String value)) {
            throw new IllegalArgumentException("Invalid RPC field");
        }
        return value;
    }
}
