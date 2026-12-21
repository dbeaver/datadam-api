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

import com.dbeaver.datadam.dam.remote.api.model.DDConnectedRemoteDam;
import com.dbeaver.datadam.dam.remote.api.model.DDRemoteDamMessage;
import com.dbeaver.datadam.dam.remote.api.model.DDRemoteDamSessionInfo;
import com.dbeaver.datadam.dam.remote.api.model.DDRemoteDamSettings;
import com.dbeaver.datadam.dam.remote.api.transport.*;
import com.dbeaver.messaging.requestreply.MessagingRequestReplyOptions;
import com.dbeaver.messaging.rpc.MessagingRpcCodec;
import com.dbeaver.messaging.rpc.MessagingRpcEndpoint;
import com.dbeaver.messaging.rpc.MessagingRpcException;
import com.dbeaver.messaging.rpc.MessagingRpcMessage;
import com.google.gson.Gson;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.lang.reflect.Type;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

@Timeout(10)
class DDRemoteDamRpcTopicsIntegrationTest {
    private static final DDRemoteDamSessionInfo SESSION = new DDRemoteDamSessionInfo("remoteDam", "run", "physical-session",
        DDRemoteDamSettings.EMPTY, UUID.fromString("11111111-1111-1111-1111-111111111111"));
    private static final MessagingRequestReplyOptions OPTIONS = new MessagingRequestReplyOptions(Duration.ofSeconds(2), 16, 8);

    @Test
    void routesExactDeveloperTopicsBidirectionallyWithIndependentBindingCodecs() {
        Channel remoteDam = new Channel();
        Channel firstBackend = new Channel();
        Channel secondBackend = new Channel();
        remoteDam.forward = message -> {
            firstBackend.receive(message);
            secondBackend.receive(message);
        };
        firstBackend.forward = remoteDam::receive;
        secondBackend.forward = remoteDam::receive;
        var codec = new DDRemoteDamGsonRpcCodec(new Gson());
        OffsetDateTime now = OffsetDateTime.parse("2026-01-01T10:00:00Z");
        var dam = new DDConnectedRemoteDam("dam", "deployment", "instance", "workspace", null, true, 1,
            List.of(new DDConnectedRemoteDam.Application("Desktop", "1.0")), now, now, null, "client", List.of(), "Desktop", null);
        Assertions.assertEquals(dam, codec.decode(codec.encode(dam, DDConnectedRemoteDam.class), DDConnectedRemoteDam.class));
        LocalDateTime revisionTime = LocalDateTime.parse("2026-01-01T10:00:00");
        Assertions.assertEquals(revisionTime,
            codec.decode(codec.encode(revisionTime, LocalDateTime.class), LocalDateTime.class));
        String firstTopic = "hello.files.v2";
        String secondTopic = "developer..chosen-topic";
        var serviceCodec = new PrefixCodec("response:", "argument:");
        var firstProxyCodec = new PrefixCodec("first:", "one:");
        var secondProxyCodec = new PrefixCodec("second:", "two:");
        try (var remoteDamRpc = MessagingRpcEndpoint.open(DDRemoteDamRpcTransport.forChannel(remoteDam), codec, OPTIONS);
             var firstRpc = MessagingRpcEndpoint.open(DDRemoteDamRpcTransport.forChannel(firstBackend), OPTIONS);
             var secondRpc = MessagingRpcEndpoint.open(DDRemoteDamRpcTransport.forChannel(secondBackend), OPTIONS);
             var firstGreeting = firstRpc.register(firstTopic, Greeting.class, value -> value, serviceCodec);
             var secondGreeting = secondRpc.register(secondTopic, Greeting.class, value -> "other:" + value, codec);
             var reverseGreeting = remoteDamRpc.register(firstTopic, Greeting.class, value -> "remoteDam:" + value)) {
            Greeting first = remoteDamRpc.proxy(firstTopic, Greeting.class, firstProxyCodec);
            Greeting second = remoteDamRpc.proxy(firstTopic, Greeting.class, secondProxyCodec);
            Assertions.assertEquals("one:response:argument:first:Hello", first.hello("Hello"));
            Assertions.assertEquals("two:response:argument:second:Hello", second.hello("Hello"));
            Assertions.assertEquals("other:Hello", remoteDamRpc.proxy(secondTopic, Greeting.class).hello("Hello"));
            Assertions.assertEquals("remoteDam:reverse", firstRpc.proxy(firstTopic, Greeting.class, codec).hello("reverse"));
            Assertions.assertEquals("response:argument:fallback", remoteDamRpc.proxy(firstTopic, Greeting.class).hello("fallback"));
            Assertions.assertEquals(4, remoteDam.subscriptions.size());
            Assertions.assertEquals(2, firstBackend.subscriptions.size());
            Assertions.assertEquals(2, secondBackend.subscriptions.size());
            Assertions.assertTrue(remoteDam.subscriptions.stream().anyMatch(value -> firstTopic.equals(value.topic())));
            Assertions.assertTrue(remoteDam.subscriptions.stream().anyMatch(value -> secondTopic.equals(value.topic())));
            for (DDRemoteDamMessage message : remoteDam.sent) {
                if ("REQUEST".equals(message.payload().get("type"))) {
                    Assertions.assertTrue(List.of(firstTopic, secondTopic).contains(message.topic()));
                    Map<?, ?> envelope = (Map<?, ?>) message.payload().get("data");
                    Assertions.assertFalse(envelope.containsKey("topic"));
                    Assertions.assertEquals("dbeaver.rpc.v2", envelope.get("protocol"));
                    Assertions.assertEquals(1, ((List<?>) envelope.get("data")).size());
                }
            }
            firstGreeting.close();
            MessagingRpcException missing = Assertions.assertThrows(MessagingRpcException.class,
                () -> first.hello("closed"));
            Assertions.assertEquals(MessagingRpcMessage.Error.UNKNOWN_SERVICE, missing.remoteError());
            Assertions.assertEquals("other:still", remoteDamRpc.proxy(secondTopic, Greeting.class).hello("still"));
        }
        for (Channel channel : List.of(remoteDam, firstBackend, secondBackend)) {
            Assertions.assertFalse(channel.closed);
            Assertions.assertTrue(channel.subscriptions.isEmpty());
            Assertions.assertTrue(channel.observers.isEmpty());
        }
    }

    /** Answers a greeting on the selected backend. */
    public interface Greeting {
        @NotNull
        String hello(@NotNull String value);
    }

    private record PrefixCodec(@NotNull String encodedPrefix, @NotNull String decodedPrefix) implements MessagingRpcCodec<Object> {
        @Override
        @NotNull
        public Object encode(@Nullable Object value, @NotNull Type type) {
            return encodedPrefix + value;
        }

        @Override
        @NotNull
        public Object decode(@Nullable Object payload, @NotNull Type type) {
            return decodedPrefix + payload;
        }
    }

    private static final class Channel implements DDRemoteDamChannel {
        private final List<Subscription> subscriptions = new CopyOnWriteArrayList<>();
        private final List<Consumer<DDRemoteDamChannelStatus>> observers = new CopyOnWriteArrayList<>();
        private final List<DDRemoteDamMessage> sent = new CopyOnWriteArrayList<>();
        private Consumer<DDRemoteDamMessage> forward = message -> { };
        private boolean closed;

        @Override
        @NotNull
        public DDRemoteDamChannelStatus getStatus() {
            return new DDRemoteDamChannelStatus(
                closed ? DDRemoteDamChannelState.CLOSED : DDRemoteDamChannelState.CONNECTED, closed ? null : SESSION);
        }

        @Override
        @NotNull
        public DDRemoteDamSubscription observeState(@NotNull Consumer<DDRemoteDamChannelStatus> observer) {
            observers.add(observer);
            observer.accept(getStatus());
            return () -> observers.remove(observer);
        }

        @Override
        @NotNull
        public CompletionStage<Void> send(@NotNull DDRemoteDamMessage message) {
            sent.add(message);
            forward.accept(message);
            return CompletableFuture.completedFuture(null);
        }

        private void receive(@NotNull DDRemoteDamMessage message) {
            for (Subscription subscription : subscriptions) {
                if (Objects.equals(subscription.topic, message.topic())) {
                    subscription.listener.onMessage(SESSION, message);
                }
            }
        }

        @Override
        @NotNull
        public DDRemoteDamSubscription subscribe(@NotNull String topic, @NotNull DDRemoteDamMessageListener listener) {
            return addSubscription(topic, listener);
        }

        @Override
        @NotNull
        public DDRemoteDamSubscription subscribeDirect(@NotNull DDRemoteDamMessageListener listener) {
            return addSubscription(null, listener);
        }

        @NotNull
        private DDRemoteDamSubscription addSubscription(@Nullable String topic, @NotNull DDRemoteDamMessageListener listener) {
            var subscription = new Subscription(topic, listener);
            subscriptions.add(subscription);
            return () -> subscriptions.remove(subscription);
        }

        @Override
        public void close() {
            closed = true;
            observers.forEach(observer -> observer.accept(getStatus()));
            subscriptions.clear();
            observers.clear();
        }
    }

    private record Subscription(@Nullable String topic, @NotNull DDRemoteDamMessageListener listener) {
    }
}
