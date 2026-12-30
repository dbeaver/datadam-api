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
package com.dbeaver.messaging.requestreply;

import com.dbeaver.messaging.requestreply.MessagingRequestHandler.Reply;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class MessagingRequestReplyEndpoint<P> implements AutoCloseable {
    private static final Logger log = Logger.getLogger(MessagingRequestReplyEndpoint.class.getName());
    private final Object lock = new Object();
    private final MessagingRequestReplyTransport<P> transport;
    private final MessagingRequestReplyOptions options;
    private final LongSupplier nanoTime;
    private final Map<UUID, Pending> pending = new HashMap<>();
    private final Map<UUID, Incoming> incoming = new HashMap<>();
    private final MessagingSubscription subscription;
    @Nullable
    private HandlerRegistration handler;
    private boolean closed;
    private long generation;

    MessagingRequestReplyEndpoint(
        @NotNull MessagingRequestReplyTransport<P> transport,
        @NotNull MessagingRequestReplyOptions options,
        @NotNull LongSupplier nanoTime
    ) throws MessagingRequestReplyException {
        this.transport = Objects.requireNonNull(transport);
        this.options = Objects.requireNonNull(options);
        this.nanoTime = Objects.requireNonNull(nanoTime);
        this.subscription = Objects.requireNonNull(transport.subscribe(new MessagingRequestReplyTransport.Listener<>() {
            @Override
            public void onMessage(@NotNull MessagingRequestReplyMessage<P> message) {
                receive(message, transport::send);
            }

            @Override
            public void onRequest(
                @NotNull MessagingRequestReplyMessage<P> request,
                @NotNull MessagingRequestReplyTransport.ReplySender<P> replySender
            ) {
                receive(request, replySender);
            }

            @Override
            public void onDisconnect() {
                disconnect();
            }
        }));
    }

    @NotNull
    public static <P> MessagingRequestReplyEndpoint<P> open(
        @NotNull MessagingRequestReplyTransport<P> transport
    ) throws MessagingRequestReplyException {
        return open(transport, MessagingRequestReplyOptions.DEFAULT);
    }

    @NotNull
    public static <P> MessagingRequestReplyEndpoint<P> open(
        @NotNull MessagingRequestReplyTransport<P> transport,
        @NotNull MessagingRequestReplyOptions options
    ) throws MessagingRequestReplyException {
        return new MessagingRequestReplyEndpoint<>(transport, options, System::nanoTime);
    }

    @Nullable
    public P request(@NotNull P payload) throws MessagingRequestReplyException, InterruptedException {
        return request(payload, options.timeout());
    }

    @Nullable
    public P request(@NotNull P payload, @NotNull Duration timeout) throws MessagingRequestReplyException, InterruptedException {
        Objects.requireNonNull(payload);
        long nanos = MessagingRequestReplyOptions.requireTimeout(timeout);
        if (Thread.interrupted()) {
            throw new InterruptedException();
        }
        long started = nanoTime.getAsLong();
        UUID requestId = UUID.randomUUID();
        Pending call = new Pending(started, nanos);
        long traceStarted = log.isLoggable(Level.FINE) ? System.nanoTime() : 0;
        String outcome = "success";
        try {
            registerPending(requestId, call);
            sendRequest(requestId, payload, call);
            try {
                return call.result.get(Math.max(0, call.remaining()), TimeUnit.NANOSECONDS);
            } catch (TimeoutException e) {
                fail(requestId, call, new MessagingRequestReplyException(MessagingRequestReplyException.Reason.TIMEOUT, null, requestId));
                return call.result.get();
            }
        } catch (ExecutionException e) {
            if (e.getCause() instanceof MessagingRequestReplyException failure) {
                outcome = failure.reason().name();
                throw failure;
            }
            outcome = MessagingRequestReplyException.Reason.SEND_FAILED.name();
            throw new MessagingRequestReplyException(MessagingRequestReplyException.Reason.SEND_FAILED, e.getCause(), requestId);
        } catch (MessagingRequestReplyException e) {
            outcome = e.reason().name();
            throw e;
        } catch (InterruptedException e) {
            outcome = "INTERRUPTED";
            throw e;
        } finally {
            synchronized (lock) {
                pending.remove(requestId, call);
            }
            if (traceStarted != 0) {
                log.log(Level.FINE, "RPC request {0} outcome={1} durationMs={2}",
                    new Object[] {requestId, outcome, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - traceStarted)});
            }
        }
    }

    @NotNull
    public MessagingSubscription handle(@NotNull MessagingRequestHandler<P> requestHandler) {
        Objects.requireNonNull(requestHandler);
        return handleReplies(request -> new Reply<>(requestHandler.handle(request), null));
    }

    @NotNull
    public MessagingSubscription handleReplies(@NotNull MessagingRequestHandler.Managed<P> requestHandler) {
        Objects.requireNonNull(requestHandler);
        synchronized (lock) {
            if (closed || handler != null) {
                throw new IllegalStateException("Request/reply handler registration is unavailable");
            }
            handler = new HandlerRegistration(requestHandler);
            return handler;
        }
    }

    private void registerPending(@NotNull UUID requestId, @NotNull Pending call) throws MessagingRequestReplyException {
        synchronized (lock) {
            if (closed) {
                throw new MessagingRequestReplyException(MessagingRequestReplyException.Reason.CLOSED, null, requestId);
            }
            if (pending.size() >= options.maxPendingRequests()) {
                throw new MessagingRequestReplyException(MessagingRequestReplyException.Reason.OVERLOADED, null, requestId);
            }
            pending.put(requestId, call);
        }
    }

    private void sendRequest(@NotNull UUID requestId, @NotNull P payload, @NotNull Pending call) {
        long remaining = call.remaining();
        if (remaining <= 0) {
            fail(requestId, call, new MessagingRequestReplyException(MessagingRequestReplyException.Reason.TIMEOUT, null, requestId));
            return;
        }
        synchronized (lock) {
            if (pending.get(requestId) != call) {
                return;
            }
        }
        try {
            transport.sendRequest(MessagingRequestReplyMessage.request(requestId, payload), Duration.ofNanos(remaining))
                .whenComplete((ignored, error) -> {
                    if (error != null) {
                        fail(requestId, call, sendFailure(requestId, error));
                    }
                });
        } catch (RuntimeException e) {
            fail(requestId, call, sendFailure(requestId, e));
        }
    }

    @NotNull
    private static MessagingRequestReplyException sendFailure(@NotNull UUID requestId, @NotNull Throwable error) {
        Throwable cause = error;
        while ((cause instanceof CompletionException || cause instanceof ExecutionException) && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause instanceof MessagingRequestReplyException failure
            ? failure.forRequest(requestId)
            : new MessagingRequestReplyException(MessagingRequestReplyException.Reason.SEND_FAILED, error, requestId);
    }

    private void fail(
        @NotNull UUID requestId,
        @NotNull Pending expected,
        @NotNull MessagingRequestReplyException failure
    ) {
        synchronized (lock) {
            if (pending.remove(requestId, expected)) {
                expected.result.completeExceptionally(failure);
            }
        }
    }

    private void receive(
        @NotNull MessagingRequestReplyMessage<P> message,
        @NotNull MessagingRequestReplyTransport.ReplySender<P> replySender
    ) {
        if (message.type() == MessagingRequestReplyMessage.Type.REQUEST) {
            accept(message, replySender);
            return;
        }
        synchronized (lock) {
            if (!closed) {
                Pending call = pending.remove(message.requestId());
                if (call != null) {
                    if (call.remaining() <= 0) {
                        call.result.completeExceptionally(
                            new MessagingRequestReplyException(MessagingRequestReplyException.Reason.TIMEOUT, null, message.requestId()));
                    } else if (message.type() == MessagingRequestReplyMessage.Type.RESPONSE) {
                        call.result.complete(message.payload());
                    } else {
                        call.result.completeExceptionally(
                            new MessagingRequestReplyException(Objects.requireNonNull(message.error()), message.requestId()));
                    }
                }
            }
        }
    }

    private void accept(
        @NotNull MessagingRequestReplyMessage<P> message,
        @NotNull MessagingRequestReplyTransport.ReplySender<P> replySender
    ) {
        Incoming accepted = null;
        MessagingRequestReplyMessage.Error rejection = MessagingRequestReplyMessage.Error.OVERLOADED;
        synchronized (lock) {
            if (closed) {
                return;
            }
            UUID requestId = message.requestId();
            if (incoming.containsKey(requestId)) {
                return;
            }
            if (handler == null) {
                rejection = MessagingRequestReplyMessage.Error.NO_HANDLER;
            } else if (incoming.size() < options.maxConcurrentHandlers()) {
                accepted = new Incoming(message, handler.requestHandler, replySender, generation);
                incoming.put(requestId, accepted);
            }
        }
        if (accepted != null) {
            try {
                transport.executeRequest(accepted);
                return;
            } catch (RejectedExecutionException e) {
                accepted.task.cancel(false);
                synchronized (lock) {
                    incoming.remove(message.requestId(), accepted);
                }
            }
        }
        sendReply(new Reply<>(message.failure(rejection), null), replySender);
    }

    private void sendReply(
        @NotNull Reply<MessagingRequestReplyMessage<P>> reply,
        @NotNull MessagingRequestReplyTransport.ReplySender<P> replySender
    ) {
        var message = Objects.requireNonNull(reply.payload());
        try {
            replySender.send(message).whenComplete((ignored, error) -> {
                if (error != null) {
                    discardReply(message.requestId(), reply);
                }
            });
        } catch (RuntimeException e) {
            discardReply(message.requestId(), reply);
        }
    }

    private static void discardReply(@NotNull UUID requestId, @NotNull Reply<?> reply) {
        log.log(Level.FINE, "Reply for request {0} could not be sent", requestId);
        try {
            reply.discard();
        } catch (RuntimeException e) {
            log.log(Level.WARNING, "Could not release undelivered reply", e);
        }
    }

    private void disconnect() {
        List<Incoming> stopped;
        synchronized (lock) {
            generation++;
            failPending(MessagingRequestReplyException.Reason.DISCONNECTED);
            stopped = List.copyOf(incoming.values());
        }
        stopped.forEach(request -> request.task.cancel(true));
    }

    private void failPending(@NotNull MessagingRequestReplyException.Reason reason) {
        pending.forEach((requestId, call) ->
            call.result.completeExceptionally(new MessagingRequestReplyException(reason, null, requestId)));
        pending.clear();
    }

    @Override
    public void close() {
        List<Incoming> stopped;
        synchronized (lock) {
            if (closed) {
                return;
            }
            closed = true;
            handler = null;
            failPending(MessagingRequestReplyException.Reason.CLOSED);
            stopped = List.copyOf(incoming.values());
        }
        stopped.forEach(request -> request.task.cancel(true));
        subscription.close();
    }

    private final class Pending {
        private final long started;
        private final long nanos;
        private final CompletableFuture<P> result = new CompletableFuture<>();

        private Pending(long started, long nanos) {
            this.started = started;
            this.nanos = nanos;
        }

        private long remaining() {
            return nanos - (nanoTime.getAsLong() - started);
        }
    }

    private final class HandlerRegistration implements MessagingSubscription {
        private final MessagingRequestHandler.Managed<P> requestHandler;

        private HandlerRegistration(@NotNull MessagingRequestHandler.Managed<P> requestHandler) {
            this.requestHandler = requestHandler;
        }

        @Override
        public void close() {
            synchronized (lock) {
                if (handler == this) {
                    handler = null;
                }
            }
        }
    }

    private final class Incoming implements Runnable {
        private final MessagingRequestReplyMessage<P> message;
        private final MessagingRequestHandler.Managed<P> requestHandler;
        private final MessagingRequestReplyTransport.ReplySender<P> replySender;
        private final long acceptedGeneration;
        private final FutureTask<Void> task;

        private Incoming(
            @NotNull MessagingRequestReplyMessage<P> message,
            @NotNull MessagingRequestHandler.Managed<P> requestHandler,
            @NotNull MessagingRequestReplyTransport.ReplySender<P> replySender,
            long acceptedGeneration
        ) {
            this.message = message;
            this.requestHandler = requestHandler;
            this.replySender = replySender;
            this.acceptedGeneration = acceptedGeneration;
            this.task = new FutureTask<>(() -> {
                process();
                return null;
            });
        }

        @Override
        public void run() {
            try {
                task.run();
            } finally {
                synchronized (lock) {
                    incoming.remove(message.requestId(), this);
                }
            }
        }

        private void process() {
            Reply<MessagingRequestReplyMessage<P>> reply;
            try {
                var result = requestHandler.handle(Objects.requireNonNull(message.payload()));
                reply = new Reply<>(message.response(result.payload()), result.onDiscard());
            } catch (Exception e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                reply = new Reply<>(message.failure(MessagingRequestReplyMessage.Error.HANDLER_FAILED), null);
            }
            boolean deliver;
            synchronized (lock) {
                deliver = !closed && acceptedGeneration == generation;
                incoming.remove(message.requestId(), this);
            }
            if (deliver) {
                sendReply(reply, replySender);
            } else {
                discardReply(message.requestId(), reply);
            }
        }
    }
}
