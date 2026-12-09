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

import com.dbeaver.datadam.dam.remote.api.DDRemoteDamProtocol;
import com.dbeaver.datadam.dam.remote.api.model.DDRemoteDamMessage;
import com.dbeaver.datadam.dam.remote.api.model.DDRemoteDamSessionInfo;
import com.dbeaver.datadam.dam.remote.api.model.DDRemoteDamSettings;
import com.dbeaver.datadam.dam.remote.api.requestreply.DDRemoteDamRequestReplyTransport;
import com.dbeaver.datadam.dam.remote.api.transport.*;
import com.dbeaver.messaging.requestreply.*;
import com.dbeaver.messaging.rpc.*;
import com.google.gson.*;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

@Timeout(10)
class DDRemoteDamRpcTransportTest {
    private static final String TOPIC = "custom.files";
    private static final DDRemoteDamSessionInfo SESSION = new DDRemoteDamSessionInfo("remoteDam", "run", "socket",
        DDRemoteDamSettings.EMPTY, UUID.fromString("11111111-1111-1111-1111-111111111111"));
    private static final MessagingRequestReplyOptions OPTIONS = new MessagingRequestReplyOptions(Duration.ofSeconds(2), 16, 8);
    private static final MessagingRpcCodec<Object> CODEC = new GsonCodec();

    @Test
    void preparesOnlyTheMatchedStreamResultBeforeDeliveryMovesToTheNextMessage() throws Exception {
        var clientChannel = new FakeChannel();
        var serverChannel = new FakeChannel();
        clientChannel.forward = serverChannel::deliver;
        serverChannel.forward = clientChannel::deliver;
        UUID transferId = UUID.randomUUID();
        var reservations = new AtomicInteger();
        var sourceClosed = new AtomicBoolean();
        var resultClosed = new AtomicBoolean();
        var source = new ByteArrayInputStream(new byte[] {42}) {
            @Override
            public void close() {
                sourceClosed.set(true);
            }
        };
        var result = new ByteArrayInputStream(new byte[] {42}) {
            @Override
            public void close() {
                resultClosed.set(true);
            }
        };
        try (var client = MessagingRpcEndpoint.openForStreams(DDRemoteDamRpcTransport.forChannel(clientChannel), CODEC, value -> {
                 Assertions.assertEquals(transferId.toString(), value);
                 reservations.incrementAndGet();
                 return result;
             });
             var server = MessagingRpcEndpoint.open(
                 topic -> DDRemoteDamRpcTransport.forChannelWithStreamReplies(serverChannel, topic, Runnable::run, (header, stream) -> {
                     Assertions.assertSame(source, stream);
                     Assertions.assertFalse(sourceClosed.get());
                     var reply = header.apply(transferId);
                     Assertions.assertNull(reply.topic());
                     serverChannel.send(reply).toCompletableFuture().join();
                     Assertions.assertEquals(1, reservations.get());
                     serverChannel.send(reply).toCompletableFuture().join();
                     Assertions.assertEquals(1, reservations.get());
                 }), CODEC);
             var download = server.register(TOPIC, Download.class, () -> source);
             var text = server.register("ordinary", Text.class, value -> transferId.toString())) {
            try (InputStream stream = client.proxy(TOPIC, Download.class).read()) {
                Assertions.assertTrue(sourceClosed.get());
                Assertions.assertFalse(resultClosed.get());
                Assertions.assertSame(result, stream);
                Assertions.assertEquals(42, stream.read());
                Assertions.assertEquals(transferId.toString(), client.proxy("ordinary", Text.class).apply("value"));
                Assertions.assertEquals(1, reservations.get());
            }
            Assertions.assertTrue(resultClosed.get());
        }
    }

    @Test
    void closesAStreamResultWhenTheTransportCannotSendIt() {
        var clientChannel = new FakeChannel();
        var serverChannel = new FakeChannel();
        clientChannel.forward = serverChannel::deliver;
        serverChannel.forward = clientChannel::deliver;
        var sourceClosed = new AtomicBoolean();
        try (var client = MessagingRpcEndpoint.openForStreams(DDRemoteDamRpcTransport.forChannel(clientChannel), CODEC, value -> {
                 throw new AssertionError("Unexpected stream result");
             });
             var server = MessagingRpcEndpoint.open(DDRemoteDamRpcTransport.forChannel(serverChannel), CODEC);
             var download = server.register(TOPIC, Download.class, () -> new ByteArrayInputStream(new byte[0]) {
                 @Override
                 public void close() {
                     sourceClosed.set(true);
                 }
             })) {
            var error = Assertions.assertThrows(MessagingRpcException.class, () -> client.proxy(TOPIC, Download.class).read());
            Assertions.assertEquals(MessagingRpcMessage.Error.CODEC_FAILED, error.remoteError());
            Assertions.assertTrue(sourceClosed.get());
        }
    }

    @Test
    void delegatesRequestExecutionUnlessAnExplicitExecutorIsSupplied() {
        MemoryTransport delegate = new MemoryTransport();
        List<Runnable> queued = new ArrayList<>();
        AtomicInteger calls = new AtomicInteger();
        delegate.requestExecutor = queued::add;
        DDRemoteDamRpcTransport adapter = new DDRemoteDamRpcTransport(delegate);
        adapter.executeRequest(calls::incrementAndGet);
        Assertions.assertEquals(1, queued.size());
        Assertions.assertEquals(0, calls.get());
        queued.removeFirst().run();
        Assertions.assertEquals(1, calls.get());

        RejectedExecutionException unavailable = new RejectedExecutionException("Request execution unavailable");
        delegate.requestExecutor = request -> {
            throw unavailable;
        };
        Assertions.assertSame(unavailable,
            Assertions.assertThrows(RejectedExecutionException.class, () -> adapter.executeRequest(calls::incrementAndGet)));

        DDRemoteDamRpcTransport inline = new DDRemoteDamRpcTransport(delegate, Runnable::run);
        inline.executeRequest(calls::incrementAndGet);
        Assertions.assertEquals(2, calls.get());
    }

    @Test
    void channelRequestsRunInlineByDefaultAndCanUseABorrowedExecutor() throws Exception {
        try (var executor = Executors.newSingleThreadExecutor()) {
            for (boolean supplied : List.of(false, true)) {
                FakeChannel channel = new FakeChannel();
                channel.forward = channel::deliver;
                AtomicReference<Thread> handlerThread = new AtomicReference<>();
                try (var endpoint = MessagingRpcEndpoint.open(topic -> supplied
                    ? DDRemoteDamRpcTransport.forChannel(channel, topic, executor)
                    : DDRemoteDamRpcTransport.forChannel(channel, topic), CODEC, OPTIONS);
                     var service = endpoint.register(TOPIC, Text.class, value -> {
                         handlerThread.set(Thread.currentThread());
                         return "reply:" + value;
                     })) {
                    Assertions.assertEquals("reply:value", endpoint.proxy(TOPIC, Text.class).apply("value"));
                    if (supplied) {
                        Assertions.assertNotEquals(Thread.currentThread(), handlerThread.get());
                    } else {
                        Assertions.assertSame(Thread.currentThread(), handlerThread.get());
                    }
                }
                Assertions.assertFalse(executor.isShutdown());
                Assertions.assertEquals("still available", executor.submit(() -> "still available").get(2, TimeUnit.SECONDS));
                Assertions.assertFalse(channel.closed);
            }
        }
    }

    @Test
    void mapsSuppliedExecutorRejectionToRemoteOverloadAndAllowsFreshCalls() {
        FakeChannel channel = new FakeChannel();
        channel.forward = channel::deliver;
        AtomicBoolean rejecting = new AtomicBoolean(true);
        AtomicInteger calls = new AtomicInteger();
        Executor executor = request -> {
            if (rejecting.get()) {
                throw new RejectedExecutionException("Request execution unavailable");
            }
            request.run();
        };
        var options = new MessagingRequestReplyOptions(Duration.ofSeconds(2), 1, 1);
        try (var endpoint = MessagingRpcEndpoint.open(
            topic -> DDRemoteDamRpcTransport.forChannel(channel, topic, executor), CODEC, options);
             var service = endpoint.register(TOPIC, Text.class, value -> {
                 calls.incrementAndGet();
                 return value;
             })) {
            Text proxy = endpoint.proxy(TOPIC, Text.class);
            MessagingRpcException failure = Assertions.assertThrows(MessagingRpcException.class, () -> proxy.apply("rejected"));
            Assertions.assertEquals(MessagingRpcException.Reason.REMOTE_ERROR, failure.reason());
            Assertions.assertNull(failure.remoteError());
            MessagingRequestReplyException outer = Assertions.assertInstanceOf(MessagingRequestReplyException.class, failure.getCause());
            Assertions.assertEquals(MessagingRequestReplyMessage.Error.OVERLOADED, outer.remoteError());
            Assertions.assertEquals(0, calls.get());

            rejecting.set(false);
            Assertions.assertEquals("recovered", proxy.apply("recovered"));
            Assertions.assertEquals(1, calls.get());
        }
    }

    @Test
    void supportsSynchronousCallbacksWithBorrowedRequestExecutorsAndIndependentChannelDelivery() throws Exception {
        try (var deliveries = Executors.newCachedThreadPool();
             var requests = Executors.newCachedThreadPool()) {
            FakeChannel left = new FakeChannel();
            FakeChannel right = new FakeChannel();
            left.forward = message -> deliveries.execute(() -> right.deliver(message));
            right.forward = message -> deliveries.execute(() -> left.deliver(message));
            try (var caller = MessagingRpcEndpoint.open(
                topic -> DDRemoteDamRpcTransport.forChannel(left, topic, requests), CODEC, OPTIONS);
                 var handler = MessagingRpcEndpoint.open(
                     topic -> DDRemoteDamRpcTransport.forChannel(right, topic, requests), CODEC, OPTIONS);
                 var callback = caller.register(TOPIC, Text.class, value -> "callback:" + value);
                 var service = handler.register(TOPIC, Text.class, value -> handler.proxy(TOPIC, Text.class).apply(value))) {
                Assertions.assertEquals("callback:value", caller.proxy(TOPIC, Text.class).apply("value"));
            }
            Assertions.assertFalse(requests.isShutdown());
            Assertions.assertFalse(deliveries.isShutdown());
            Assertions.assertFalse(left.closed);
            Assertions.assertFalse(right.closed);
        }
    }

    @Test
    void servesIndependentBidirectionalTopicsWithoutClosingTheBorrowedChannel() throws Exception {
        FakeChannel left = new FakeChannel();
        FakeChannel right = new FakeChannel();
        left.forward = right::deliver;
        right.forward = left::deliver;
        AtomicInteger nullArguments = new AtomicInteger();
        AtomicInteger notifications = new AtomicInteger();
        final DDRemoteDamSubscription borrowed = left.subscribe("other", (session, message) -> { });
        try (var caller = MessagingRpcEndpoint.open(
            topic -> new DDRemoteDamRpcTransport(DDRemoteDamRequestReplyTransport.forChannel(left, topic)), CODEC, OPTIONS);
             var handler = MessagingRpcEndpoint.open(DDRemoteDamRpcTransport.forChannel(right), CODEC, OPTIONS);
             var leftNames = caller.register("names", Names.class, values -> List.of("left", values.getFirst()));
             var rightNames = handler.register("names", Names.class, values -> List.of("right", values.getFirst()));
             var otherNames = handler.register("other-names", Names.class, values -> List.of("other"));
             var records = handler.register("records", Records.class, value -> new Item(value.name(), List.of("record")));
             var nullable = handler.register("nullable", Text.class, value -> {
                 if (value == null) {
                     nullArguments.incrementAndGet();
                 }
                 return null;
             });
             var notification = handler.register("notifications", Notification.class, value -> notifications.incrementAndGet())) {
            Assertions.assertEquals(List.of("right", "request"), caller.proxy("names", Names.class).apply(List.of("request")));
            Assertions.assertEquals(List.of("left", "reverse"), handler.proxy("names", Names.class).apply(List.of("reverse")));
            Assertions.assertEquals(List.of("other"), caller.proxy("other-names", Names.class).apply(List.of()));
            Assertions.assertEquals(new Item("name", List.of("record")),
                caller.proxy("records", Records.class).apply(new Item("name", List.of("argument"))));
            Assertions.assertNull(caller.proxy("nullable", Text.class).apply(null));
            Assertions.assertEquals(1, nullArguments.get());
            caller.proxy("notifications", Notification.class).accept(null);
            Assertions.assertEquals(1, notifications.get());
            Assertions.assertEquals(11, left.subscriptions.size());
            Assertions.assertEquals(10, right.subscriptions.size());
            Assertions.assertEquals("notifications", left.subscriptions.getLast().topic);
            Assertions.assertEquals("notifications", right.subscriptions.getLast().topic);
            otherNames.close();
            MessagingRpcException missing = Assertions.assertThrows(MessagingRpcException.class,
                () -> caller.proxy("other-names", Names.class).apply(List.of()));
            Assertions.assertEquals(MessagingRpcMessage.Error.UNKNOWN_SERVICE, missing.remoteError());
            Assertions.assertEquals(List.of("right", "still-open"),
                caller.proxy("names", Names.class).apply(List.of("still-open")));
        }
        Assertions.assertFalse(left.closed);
        Assertions.assertFalse(right.closed);
        Assertions.assertTrue(left.observers.isEmpty());
        Assertions.assertTrue(right.observers.isEmpty());
        Assertions.assertTrue(left.subscriptions.getFirst().active);
        Assertions.assertEquals(1, left.subscriptions.stream().filter(subscription -> subscription.active).count());
        Assertions.assertTrue(right.subscriptions.stream().noneMatch(subscription -> subscription.active));
        borrowed.close();
    }

    @Test
    void isolatesGsonArgumentsAndResultsAcrossRealMessageChannels() throws Exception {
        FakeChannel left = new FakeChannel();
        FakeChannel right = new FakeChannel();
        left.forward = right::deliver;
        right.forward = left::deliver;
        AtomicReference<Item> received = new AtomicReference<>();
        Item argument = new Item("argument", new ArrayList<>(List.of("initial")));
        try (var caller = MessagingRpcEndpoint.open(DDRemoteDamRpcTransport.forChannel(left), CODEC, OPTIONS);
             var handler = MessagingRpcEndpoint.open(DDRemoteDamRpcTransport.forChannel(right), CODEC, OPTIONS);
             var service = handler.register("records", Records.class, value -> {
                 received.set(value);
                 value.tags().add("handler");
                 return value;
             })) {
            Item result = caller.proxy("records", Records.class).apply(argument);
            Assertions.assertEquals(List.of("initial"), argument.tags());
            Assertions.assertEquals(List.of("initial", "handler"), result.tags());
            argument.tags().add("caller");
            Assertions.assertEquals(List.of("initial", "handler"), received.get().tags());
            received.get().tags().add("later");
            Assertions.assertEquals(List.of("initial", "handler"), result.tags());
            result.tags().add("result");
            Assertions.assertEquals(List.of("initial", "handler", "later"), received.get().tags());
        }
    }

    @Test
    void roundTripsZeroArgumentsAndOverloadsUsingEveryParameterAcrossJsonFraming() {
        FakeChannel left = new FakeChannel();
        FakeChannel right = new FakeChannel();
        left.forward = message -> right.deliver(DDRemoteDamProtocol.decode(DDRemoteDamProtocol.encode(message)));
        right.forward = message -> left.deliver(DDRemoteDamProtocol.decode(DDRemoteDamProtocol.encode(message)));
        var codec = new DDRemoteDamGsonRpcCodec(new Gson());
        Overloaded implementation = new Overloaded() {
            @Override
            @NotNull
            public String apply() {
                return "zero";
            }

            @Override
            @NotNull
            public String apply(@Nullable String first) {
                return "one:" + first;
            }

            @Override
            @NotNull
            public String apply(@Nullable String first, @Nullable String second) {
                return "two:" + first + ":" + second;
            }

            @Override
            @NotNull
            public String apply(@Nullable String first, int second) {
                return "number:" + first + ":" + second;
            }

            @Override
            @NotNull
            public String apply(@Nullable String first, @Nullable String second, @Nullable String third) {
                return "three:" + first + ":" + second + ":" + third;
            }
        };
        try (var caller = MessagingRpcEndpoint.open(DDRemoteDamRpcTransport.forChannel(left), codec, OPTIONS);
             var handler = MessagingRpcEndpoint.open(DDRemoteDamRpcTransport.forChannel(right), codec, OPTIONS);
             var service = handler.register(TOPIC, Overloaded.class, implementation)) {
            Overloaded proxy = caller.proxy(TOPIC, Overloaded.class);
            Assertions.assertEquals("zero", proxy.apply());
            Assertions.assertEquals("one:first", proxy.apply("first"));
            Assertions.assertEquals("two:first:second", proxy.apply("first", "second"));
            Assertions.assertEquals("number:first:2", proxy.apply("first", 2));
            Assertions.assertEquals("three:first:null:third", proxy.apply("first", null, "third"));
            Assertions.assertEquals("one:null", proxy.apply(null));
            Assertions.assertEquals("two:null:null", proxy.apply(null, null));
            List<String> expectedData = List.of("[]", "[\"first\"]", "[\"first\",\"second\"]", "[\"first\",2]",
                "[\"first\",null,\"third\"]", "[null]", "[null,null]");
            String text = String.class.getTypeName();
            List<String> expectedOperations = List.of("apply()", "apply(" + text + ")", "apply(" + text + "," + text + ")",
                "apply(" + text + ",int)", "apply(" + text + "," + text + "," + text + ")", "apply(" + text + ")",
                "apply(" + text + "," + text + ")");
            Assertions.assertEquals(expectedData.size(), left.sent.size());
            Assertions.assertEquals(expectedData.size(), right.sent.size());
            for (int i = 0; i < expectedData.size(); i++) {
                JsonObject request = json(left.sent.get(i).payload()).getAsJsonObject("data");
                Assertions.assertEquals(Set.of("protocol", "type", "operation", "data"), request.keySet());
                Assertions.assertEquals(expectedOperations.get(i), request.get("operation").getAsString());
                Assertions.assertEquals(JsonParser.parseString(expectedData.get(i)), request.get("data"));
                JsonObject response = json(right.sent.get(i).payload()).getAsJsonObject("data");
                Assertions.assertEquals(Set.of("protocol", "type", "data"), response.keySet());
                Assertions.assertEquals("RESPONSE", response.get("type").getAsString());
                Assertions.assertTrue(response.get("data").isJsonPrimitive());
            }
        }
    }

    @Test
    void roundTripsVarargsAsOneArrayArgumentAcrossJsonFraming() {
        FakeChannel left = new FakeChannel();
        FakeChannel right = new FakeChannel();
        left.forward = message -> right.deliver(DDRemoteDamProtocol.decode(DDRemoteDamProtocol.encode(message)));
        right.forward = message -> left.deliver(DDRemoteDamProtocol.decode(DDRemoteDamProtocol.encode(message)));
        var codec = new DDRemoteDamGsonRpcCodec(new Gson());
        try (var caller = MessagingRpcEndpoint.open(DDRemoteDamRpcTransport.forChannel(left), codec, OPTIONS);
             var handler = MessagingRpcEndpoint.open(DDRemoteDamRpcTransport.forChannel(right), codec, OPTIONS);
             var service = handler.register(TOPIC, Varargs.class,
                 (prefix, values) -> prefix + ":" + (values == null ? "null" : Arrays.toString(values)))) {
            Varargs proxy = caller.proxy(TOPIC, Varargs.class);
            Assertions.assertEquals("empty:[]", proxy.apply("empty"));
            Assertions.assertEquals("many:[first, null, third]", proxy.apply("many", "first", null, "third"));
            Assertions.assertEquals("null:null", proxy.apply("null", (String[]) null));
            List<String> expectedData = List.of("[\"empty\",[]]", "[\"many\",[\"first\",null,\"third\"]]", "[\"null\",null]");
            Assertions.assertEquals(expectedData.size(), left.sent.size());
            for (int i = 0; i < expectedData.size(); i++) {
                JsonObject request = json(left.sent.get(i).payload()).getAsJsonObject("data");
                Assertions.assertEquals("apply(" + String.class.getTypeName() + "," + String[].class.getTypeName() + ")",
                    request.get("operation").getAsString());
                Assertions.assertEquals(JsonParser.parseString(expectedData.get(i)), request.get("data"));
                Assertions.assertEquals(2, request.getAsJsonArray("data").size());
            }
        }
    }

    @Test
    void roundTripsEachArgumentsDeclaredRecordAndGenericTypesAcrossJsonFraming() throws Exception {
        FakeChannel left = new FakeChannel();
        FakeChannel right = new FakeChannel();
        left.forward = message -> right.deliver(DDRemoteDamProtocol.decode(DDRemoteDamProtocol.encode(message)));
        right.forward = message -> left.deliver(DDRemoteDamProtocol.decode(DDRemoteDamProtocol.encode(message)));
        CountingCodec callerCodec = new CountingCodec(new DDRemoteDamGsonRpcCodec(new Gson()));
        CountingCodec handlerCodec = new CountingCodec(new DDRemoteDamGsonRpcCodec(new Gson()));
        Item selected = new Item("selected", List.of("chosen"));
        List<Item> items = List.of(new Item("nested", List.of("tag")));
        List<Integer> numbers = List.of(7, 8);
        try (var caller = MessagingRpcEndpoint.open(DDRemoteDamRpcTransport.forChannel(left), callerCodec, OPTIONS);
             var handler = MessagingRpcEndpoint.open(DDRemoteDamRpcTransport.forChannel(right), handlerCodec, OPTIONS);
             var service = handler.register(TOPIC, RecordArguments.class, (label, item, values, counts) -> {
                 Assertions.assertEquals(items, values);
                 Assertions.assertEquals(numbers, counts);
                 Assertions.assertInstanceOf(Item.class, values.getFirst());
                 Assertions.assertInstanceOf(Integer.class, counts.getFirst());
                 return new Item(label + ":" + (item == null ? "null" : item.name()) + ":" + counts.getFirst(),
                     values.getFirst().tags());
             })) {
            RecordArguments proxy = caller.proxy(TOPIC, RecordArguments.class);
            Assertions.assertEquals(new Item("label:selected:7", List.of("tag")), proxy.apply("label", selected, items, numbers));
            Assertions.assertEquals(new Item("null:null:7", List.of("tag")), proxy.apply(null, null, items, numbers));
            List<Type> argumentTypes = Arrays.asList(RecordArguments.class
                .getMethod("apply", String.class, Item.class, List.class, List.class).getGenericParameterTypes());
            Assertions.assertEquals(8, callerCodec.encodedTypes.size());
            Assertions.assertEquals(argumentTypes, callerCodec.encodedTypes.subList(0, 4));
            Assertions.assertEquals(argumentTypes, callerCodec.encodedTypes.subList(4, 8));
            Assertions.assertEquals(callerCodec.encodedTypes, handlerCodec.decodedTypes);
            Assertions.assertEquals(List.of(Item.class, Item.class), handlerCodec.encodedTypes);
            Assertions.assertEquals(handlerCodec.encodedTypes, callerCodec.decodedTypes);
            Assertions.assertEquals(JsonParser.parseString("[\"label\",{\"name\":\"selected\",\"tags\":[\"chosen\"]},"
                + "[{\"name\":\"nested\",\"tags\":[\"tag\"]}],[7,8]]"),
                json(left.sent.getFirst().payload()).getAsJsonObject("data").get("data"));
            Assertions.assertEquals(JsonParser.parseString("[null,null,[{\"name\":\"nested\",\"tags\":[\"tag\"]}],[7,8]]"),
                json(left.sent.getLast().payload()).getAsJsonObject("data").get("data"));
        }
    }

    @Test
    void rejectsWrongArgumentCountsAndNullPrimitiveArgumentsAcrossJsonFraming() throws Exception {
        FakeChannel left = new FakeChannel();
        FakeChannel right = new FakeChannel();
        left.forward = message -> right.deliver(DDRemoteDamProtocol.decode(DDRemoteDamProtocol.encode(message)));
        right.forward = message -> left.deliver(DDRemoteDamProtocol.decode(DDRemoteDamProtocol.encode(message)));
        AtomicInteger calls = new AtomicInteger();
        var codec = new DDRemoteDamGsonRpcCodec(new Gson());
        try (var caller = MessagingRequestReplyEndpoint.open(DDRemoteDamRpcTransport.forChannel(left, TOPIC), OPTIONS);
             var handler = MessagingRpcEndpoint.open(DDRemoteDamRpcTransport.forChannel(right), codec, OPTIONS);
             var service = handler.register(TOPIC, Numbers.class, (first, second, third) -> {
                 calls.incrementAndGet();
                 return first + second + third;
             })) {
            for (List<JsonElement> arguments : List.<List<JsonElement>>of(List.of(), List.of(new JsonPrimitive(1)),
                List.of(new JsonPrimitive(1), new JsonPrimitive(2)),
                List.of(new JsonPrimitive(1), new JsonPrimitive(2), new JsonPrimitive(3), new JsonPrimitive(4)),
                Arrays.asList(new JsonPrimitive(1), null, new JsonPrimitive(3)))) {
                Assertions.assertEquals(MessagingRpcMessage.failure(MessagingRpcMessage.Error.INVALID_REQUEST),
                    caller.request(MessagingRpcMessage.request("sum(int,int,int)",
                        arguments.stream().map(DDRemoteDamRpcTransportTest::plain).toList())));
            }
            Assertions.assertEquals(0, calls.get());
            Assertions.assertEquals(MessagingRpcMessage.response(new BigDecimal("6")),
                caller.request(MessagingRpcMessage.request("sum(int,int,int)",
                    List.of(1, 2, 3))));
            Assertions.assertEquals(1, calls.get());
        }
    }

    @Test
    void preservesCorrelationOuterTypesAndBothErrorNamespaces() throws Exception {
        MemoryTransport delegate = new MemoryTransport();
        DDRemoteDamRpcTransport adapter = new DDRemoteDamRpcTransport(delegate);
        Received received = new Received();
        MessagingRequestReplyMessage<MessagingRpcMessage<Object>> request = request(new JsonPrimitive("argument"));
        try (var subscription = adapter.subscribe(received)) {
            adapter.send(request).toCompletableFuture().join();
            MessagingRequestReplyMessage<Map<String, Object>> sent = delegate.sent.getLast();
            Assertions.assertEquals(request.requestId(), sent.requestId());
            Assertions.assertEquals(MessagingRequestReplyMessage.Type.REQUEST, sent.type());
            Assertions.assertEquals("dbeaver.rpc.v2", Objects.requireNonNull(sent.payload()).get("protocol"));
            JsonObject expectedRequest = requestEnvelope();
            expectedRequest.add("data", JsonParser.parseString("[\"argument\"]"));
            Assertions.assertEquals(expectedRequest, json(sent.payload()));
            Assertions.assertFalse(sent.payload().containsKey("topic"));
            delegate.deliver(sent);
            Assertions.assertEquals(request, received.messages.getLast());
            MessagingRequestReplyMessage<MessagingRpcMessage<Object>> response =
                request.response(MessagingRpcMessage.response(new BigDecimal("42")));
            adapter.send(response).toCompletableFuture().join();
            JsonObject expectedResponse = responseEnvelope();
            expectedResponse.addProperty("data", 42);
            Assertions.assertEquals(expectedResponse, json(delegate.sent.getLast().payload()));
            delegate.deliver(delegate.sent.getLast());
            Assertions.assertEquals(response, received.messages.getLast());
            for (MessagingRpcMessage.Error error : MessagingRpcMessage.Error.values()) {
                MessagingRequestReplyMessage<MessagingRpcMessage<Object>> failure =
                    request.response(MessagingRpcMessage.failure(error));
                adapter.send(failure).toCompletableFuture().join();
                MessagingRequestReplyMessage<Map<String, Object>> wire = delegate.sent.getLast();
                Assertions.assertEquals(request.requestId(), wire.requestId());
                Assertions.assertEquals(MessagingRequestReplyMessage.Type.RESPONSE, wire.type());
                Assertions.assertNull(wire.error());
                Assertions.assertFalse(Objects.requireNonNull(wire.payload()).containsKey("data"));
                Assertions.assertEquals(error.name(), wire.payload().get("error"));
                Assertions.assertNull(wire.payload().get("exception"));
                Assertions.assertTrue(wire.payload().containsKey("exception"));
                Assertions.assertEquals(errorEnvelope(error), json(wire.payload()));
                delegate.deliver(wire);
                Assertions.assertEquals(failure, received.messages.getLast());
            }
            for (MessagingRequestReplyMessage.Error error : MessagingRequestReplyMessage.Error.values()) {
                MessagingRequestReplyMessage<MessagingRpcMessage<Object>> failure = request.failure(error);
                adapter.send(failure).toCompletableFuture().join();
                MessagingRequestReplyMessage<Map<String, Object>> wire = delegate.sent.getLast();
                Assertions.assertNull(wire.payload());
                Assertions.assertEquals(error, wire.error());
                delegate.deliver(wire);
                Assertions.assertEquals(failure, received.messages.getLast());
            }
            adapter.send(request.response(null)).toCompletableFuture().join();
            delegate.deliver(delegate.sent.getLast());
            Assertions.assertEquals(request.response(null), received.messages.getLast());
        }
        Assertions.assertTrue(delegate.closed);
    }

    @Test
    void roundTripsStructuredDiagnosticsAndExplicitNullMessagesWithoutChangingOuterFrames() throws Exception {
        MemoryTransport delegate = new MemoryTransport();
        DDRemoteDamRpcTransport adapter = new DDRemoteDamRpcTransport(delegate);
        Received received = new Received();
        MessagingRequestReplyMessage<MessagingRpcMessage<Object>> request = request(null);
        List<MessagingRpcExceptionDetails> diagnostics = List.of(
            new MessagingRpcExceptionDetails("application.Failure", "quoted \"message\"\n雪😀", "trace\r\n\t\0\\雪😀", false),
            new MessagingRpcExceptionDetails("application.Failure", null, "", false),
            new MessagingRpcExceptionDetails("application.Failure", "", "bounded trace", true)
        );
        try (var subscription = adapter.subscribe(received)) {
            for (MessagingRpcMessage.Error error : MessagingRpcMessage.Error.values()) {
                for (MessagingRpcExceptionDetails details : diagnostics) {
                    MessagingRequestReplyMessage<MessagingRpcMessage<Object>> failure =
                        request.response(MessagingRpcMessage.failure(error, details));
                    adapter.send(failure).toCompletableFuture().join();
                    MessagingRequestReplyMessage<Map<String, Object>> wire = delegate.sent.getLast();
                    Assertions.assertEquals(request.requestId(), wire.requestId());
                    Assertions.assertEquals(MessagingRequestReplyMessage.Type.RESPONSE, wire.type());
                    Assertions.assertNull(wire.error());
                    JsonObject envelope = json(Objects.requireNonNull(wire.payload()));
                    Assertions.assertEquals(Set.of("protocol", "type", "error", "exception"), envelope.keySet());
                    final JsonObject expected = errorEnvelope(error);
                    JsonObject exception = new JsonObject();
                    exception.addProperty("type", details.type());
                    exception.add("message", details.message() == null ? JsonNull.INSTANCE : new JsonPrimitive(details.message()));
                    exception.addProperty("stackTrace", details.stackTrace());
                    exception.addProperty("truncated", details.truncated());
                    expected.add("exception", exception);
                    Assertions.assertEquals(expected, envelope);
                    delegate.deliver(new MessagingRequestReplyMessage<>(wire.requestId(), wire.type(),
                        JsonParser.parseString(envelope.toString()).getAsJsonObject(), wire.error()));
                    Assertions.assertEquals(failure, received.messages.getLast());
                }
            }
            Assertions.assertEquals(MessagingRpcMessage.Error.values().length * diagnostics.size(), received.messages.size());
        }
    }

    @Test
    void maximumDiagnosticsFitTheFullFramedMessageBudgetUnderEscapingAndUnicode() throws Exception {
        FakeChannel channel = new FakeChannel();
        DDRemoteDamRpcTransport adapter = DDRemoteDamRpcTransport.forChannel(channel, "x".repeat(256));
        Received received = new Received();
        MessagingRequestReplyMessage<MessagingRpcMessage<Object>> request = request(null);
        try (var subscription = adapter.subscribe(received)) {
            for (String unit : List.of("\0", "\"\\\n\r\t\b\f\37", "\u2028x\u2029x", "雪", "😀")) {
                MessagingRpcExceptionDetails details = new MessagingRpcExceptionDetails(
                    unit.repeat(MessagingRpcExceptionDetails.MAX_TYPE_LENGTH / unit.length()),
                    unit.repeat(MessagingRpcExceptionDetails.MAX_MESSAGE_LENGTH / unit.length()),
                    unit.repeat(MessagingRpcExceptionDetails.MAX_STACK_TRACE_LENGTH / unit.length()), true);
                Assertions.assertEquals(256, details.type().length());
                Assertions.assertEquals(1024, Objects.requireNonNull(details.message()).length());
                Assertions.assertEquals(8192, details.stackTrace().length());
                MessagingRequestReplyMessage<MessagingRpcMessage<Object>> failure = request.response(
                    MessagingRpcMessage.failure(MessagingRpcMessage.Error.UNKNOWN_OPERATION, details));
                adapter.send(failure).toCompletableFuture().join();
                DDRemoteDamMessage wire = channel.sent.getLast();
                Assertions.assertEquals("datadam.requestreply.v1", wire.type());
                JsonObject outer = json(wire.payload());
                Assertions.assertEquals(Set.of("requestId", "type", "data"), outer.keySet());
                Assertions.assertEquals(request.requestId().toString(), outer.get("requestId").getAsString());
                Assertions.assertEquals("RESPONSE", outer.get("type").getAsString());
                Assertions.assertEquals("dbeaver.rpc.v2", outer.getAsJsonObject("data").get("protocol").getAsString());
                String encoded = DDRemoteDamProtocol.encode(wire);
                Assertions.assertTrue(encoded.getBytes(StandardCharsets.UTF_8).length <= 65_536);
                channel.deliver(DDRemoteDamProtocol.decode(encoded));
                Assertions.assertEquals(failure, received.messages.getLast());
            }
            Assertions.assertEquals(5, channel.sent.size());
            Assertions.assertEquals(5, received.messages.size());
        }
    }

    @Test
    void rejectsMalformedExceptionDetailsInErrorEnvelopes() throws Exception {
        MemoryTransport delegate = new MemoryTransport();
        DDRemoteDamRpcTransport adapter = new DDRemoteDamRpcTransport(delegate);
        Received received = new Received();
        MessagingRequestReplyMessage<Map<String, Object>> request =
            MessagingRequestReplyMessage.request(UUID.randomUUID(), map(requestEnvelope()));
        List<JsonElement> malformed = malformedExceptions();
        try (var subscription = adapter.subscribe(received)) {
            for (MessagingRpcMessage.Error error : MessagingRpcMessage.Error.values()) {
                for (JsonElement details : malformed) {
                    JsonObject envelope = errorEnvelope(error);
                    envelope.add("exception", details);
                    delegate.deliver(request.response(map(envelope)));
                }
            }
            Assertions.assertTrue(received.messages.isEmpty());
        }
    }

    @Test
    void roundTripsZeroSingleAndMultipleArgumentsAsJsonArrays() throws Exception {
        MemoryTransport delegate = new MemoryTransport();
        DDRemoteDamRpcTransport adapter = new DDRemoteDamRpcTransport(delegate);
        Received received = new Received();
        List<List<JsonElement>> cases = List.of(List.of(), Collections.singletonList(null), List.of(new JsonPrimitive("single")),
            Arrays.asList(new JsonPrimitive("first"), null, new JsonPrimitive(3)),
            List.of(JsonParser.parseString("[1,null,3]"), JsonNull.INSTANCE, JsonParser.parseString("{\"name\":\"record\"}")));
        try (var subscription = adapter.subscribe(received)) {
            for (List<JsonElement> arguments : cases) {
                MessagingRequestReplyMessage<MessagingRpcMessage<Object>> request = MessagingRequestReplyMessage.request(
                    UUID.randomUUID(), MessagingRpcMessage.request("apply",
                        arguments.stream().map(DDRemoteDamRpcTransportTest::plain).toList()));
                adapter.send(request).toCompletableFuture().join();
                MessagingRequestReplyMessage<Map<String, Object>> wire = delegate.sent.getLast();
                JsonObject envelope = json(Objects.requireNonNull(wire.payload()));
                Assertions.assertEquals(Set.of("protocol", "type", "operation", "data"), envelope.keySet());
                JsonArray expected = new JsonArray();
                arguments.forEach(expected::add);
                Assertions.assertEquals(expected, envelope.get("data"));
                delegate.deliver(new MessagingRequestReplyMessage<>(wire.requestId(), wire.type(), envelope, wire.error()));
                MessagingRequestReplyMessage<MessagingRpcMessage<Object>> decoded = received.messages.getLast();
                Assertions.assertEquals(request.requestId(), decoded.requestId());
                Assertions.assertEquals(MessagingRequestReplyMessage.Type.REQUEST, decoded.type());
                MessagingRpcMessage<Object> rpc = Objects.requireNonNull(decoded.payload());
                Assertions.assertEquals(MessagingRpcMessage.Type.REQUEST, rpc.type());
                Assertions.assertEquals("apply", rpc.operation());
                Assertions.assertEquals(arguments.stream().map(DDRemoteDamRpcTransportTest::plain).toList(),
                    rpc.arguments());
                Assertions.assertNull(rpc.payload());
                Assertions.assertNull(rpc.error());
                Assertions.assertNull(rpc.exception());
            }
            Assertions.assertEquals(cases.size(), received.messages.size());
        }
    }

    @Test
    void acceptsArbitraryJsonValuesAndNormalizesEncodedNull() throws Exception {
        MemoryTransport delegate = new MemoryTransport();
        DDRemoteDamRpcTransport adapter = new DDRemoteDamRpcTransport(delegate);
        Received received = new Received();
        List<JsonElement> values = List.of(JsonParser.parseString("{\"items\":[1,true,null]}"),
            JsonParser.parseString("[\"a\",2,null]"), new JsonPrimitive("text"), new JsonPrimitive(42),
            new JsonPrimitive(true), JsonNull.INSTANCE);
        try (var subscription = adapter.subscribe(received)) {
            for (JsonElement value : values) {
                MessagingRequestReplyMessage<MessagingRpcMessage<Object>> request = request(value);
                adapter.send(request).toCompletableFuture().join();
                MessagingRequestReplyMessage<Map<String, Object>> wire = delegate.sent.getLast();
                JsonArray arguments = json(Objects.requireNonNull(wire.payload())).getAsJsonArray("data");
                Assertions.assertEquals(1, arguments.size());
                Assertions.assertEquals(value, arguments.get(0));
                delegate.deliver(wire);
                MessagingRpcMessage<Object> decoded = Objects.requireNonNull(received.messages.getLast().payload());
                Assertions.assertNull(decoded.payload());
                Assertions.assertEquals(1, decoded.arguments().size());
                Assertions.assertEquals(plain(value),
                    decoded.arguments().getFirst());
                adapter.send(request.response(MessagingRpcMessage.response(plain(value)))).toCompletableFuture().join();
                Assertions.assertEquals(value, json(Objects.requireNonNull(delegate.sent.getLast().payload())).get("data"));
                delegate.deliver(delegate.sent.getLast());
                Assertions.assertEquals(MessagingRpcMessage.Type.RESPONSE,
                    Objects.requireNonNull(received.messages.getLast().payload()).type());
                Assertions.assertTrue(received.messages.getLast().payload().arguments().isEmpty());
                Assertions.assertEquals(plain(value), received.messages.getLast().payload().payload());
            }
        }
    }

    @Test
    void isolatesSnapshotsEvenWhenTheBorrowedDelegateDoesNotCopy() throws Exception {
        MemoryTransport delegate = new MemoryTransport();
        DDRemoteDamRpcTransport adapter = new DDRemoteDamRpcTransport(delegate);
        Received received = new Received();
        try (var subscription = adapter.subscribe(received)) {
            for (MessagingRequestReplyMessage.Type type : List.of(
                MessagingRequestReplyMessage.Type.REQUEST, MessagingRequestReplyMessage.Type.RESPONSE)) {
                List<String> items = new ArrayList<>(List.of("original"));
                Map<String, Object> argument = Map.of("items", items);
                MessagingRequestReplyMessage<MessagingRpcMessage<Object>> request = MessagingRequestReplyMessage.request(
                    UUID.randomUUID(), MessagingRpcMessage.request("apply", List.of(argument)));
                adapter.send(type == MessagingRequestReplyMessage.Type.REQUEST
                    ? request : request.response(MessagingRpcMessage.response(argument)));
                Map<String, Object> wire = Objects.requireNonNull(delegate.sent.getLast().payload());
                Map<?, ?> wireValue = (Map<?, ?>) (type == MessagingRequestReplyMessage.Type.REQUEST
                    ? ((List<?>) wire.get("data")).getFirst() : wire.get("data"));
                items.add("caller");
                Assertions.assertEquals(List.of("original"), wireValue.get("items"));
                delegate.deliver(delegate.sent.getLast());
                MessagingRpcMessage<Object> receivedMessage = Objects.requireNonNull(received.messages.getLast().payload());
                Map<?, ?> decoded = (Map<?, ?>) Objects.requireNonNull(type == MessagingRequestReplyMessage.Type.REQUEST
                    ? receivedMessage.arguments().getFirst() : receivedMessage.payload());
                Assertions.assertThrows(UnsupportedOperationException.class, () -> ((List<?>) wireValue.get("items")).clear());
                Assertions.assertEquals(List.of("original"), decoded.get("items"));
                Assertions.assertThrows(UnsupportedOperationException.class, () -> ((List<?>) decoded.get("items")).clear());
                Assertions.assertEquals(List.of("original", "caller"), items);
            }
        }
    }

    @Test
    void dropsMalformedVersionsStringFieldsNamesAndRequestShapes() throws Exception {
        MemoryTransport delegate = new MemoryTransport();
        DDRemoteDamRpcTransport adapter = new DDRemoteDamRpcTransport(delegate);
        Received received = new Received();
        MessagingRequestReplyMessage<Map<String, Object>> request =
            MessagingRequestReplyMessage.request(UUID.randomUUID(), map(requestEnvelope()));
        List<JsonElement> nonStrings = List.of(new JsonPrimitive(1), new JsonPrimitive(true), JsonNull.INSTANCE,
            new JsonObject(), new JsonArray());
        try (var subscription = adapter.subscribe(received)) {
            for (String field : List.of("protocol", "type", "operation")) {
                JsonObject missing = requestEnvelope();
                missing.remove(field);
                delegate.deliver(MessagingRequestReplyMessage.request(request.requestId(), missing));
                for (JsonElement value : nonStrings) {
                    JsonObject invalid = requestEnvelope();
                    invalid.add(field, value);
                    delegate.deliver(MessagingRequestReplyMessage.request(request.requestId(), invalid));
                }
            }
            List<Consumer<JsonObject>> malformed = List.of(
                envelope -> envelope.addProperty("protocol", "dbeaver.rpc.v1"),
                envelope -> envelope.addProperty("protocol", "unrelated"),
                envelope -> envelope.addProperty("type", "OTHER"),
                envelope -> envelope.addProperty("type", "request"),
                envelope -> envelope.addProperty("type", "RESPONSE"),
                envelope -> envelope.addProperty("type", "ERROR"),
                envelope -> envelope.addProperty("topic", "legacy.topic"),
                envelope -> envelope.addProperty("operation", "\t"),
                envelope -> envelope.addProperty("operation", "x".repeat(1025)),
                envelope -> envelope.remove("data"),
                envelope -> envelope.add("error", JsonNull.INSTANCE),
                envelope -> envelope.add("exception", exceptionEnvelope()),
                envelope -> envelope.addProperty("extra", true)
            );
            for (Consumer<JsonObject> mutation : malformed) {
                JsonObject invalid = requestEnvelope();
                mutation.accept(invalid);
                delegate.deliver(MessagingRequestReplyMessage.request(request.requestId(), invalid));
            }
            for (JsonElement data : List.of(JsonNull.INSTANCE, new JsonPrimitive("legacy scalar"),
                new JsonPrimitive("[]"), new JsonPrimitive(1), new JsonPrimitive(true), new JsonObject())) {
                JsonObject invalid = requestEnvelope();
                invalid.add("data", data);
                delegate.deliver(MessagingRequestReplyMessage.request(request.requestId(), invalid));
            }
            Assertions.assertTrue(received.messages.isEmpty());
            JsonObject boundary = requestEnvelope();
            boundary.addProperty("operation", "x".repeat(1024));
            delegate.deliver(MessagingRequestReplyMessage.request(request.requestId(), boundary));
            Assertions.assertEquals(1, received.messages.size());
            MessagingRpcMessage<Object> accepted = Objects.requireNonNull(received.messages.getLast().payload());
            Assertions.assertEquals("x".repeat(1024), accepted.operation());
            Assertions.assertEquals(Collections.singletonList(null), accepted.arguments());
            Assertions.assertNull(accepted.payload());
        }
    }

    @Test
    void dropsMalformedResponseAndNestedErrorShapes() throws Exception {
        MemoryTransport delegate = new MemoryTransport();
        DDRemoteDamRpcTransport adapter = new DDRemoteDamRpcTransport(delegate);
        Received received = new Received();
        MessagingRequestReplyMessage<Map<String, Object>> request =
            MessagingRequestReplyMessage.request(UUID.randomUUID(), map(requestEnvelope()));
        try (var subscription = adapter.subscribe(received)) {
            List<Consumer<JsonObject>> malformedResponses = List.of(
                envelope -> envelope.remove("data"),
                envelope -> envelope.add("topic", JsonNull.INSTANCE),
                envelope -> envelope.addProperty("operation", "apply"),
                envelope -> envelope.add("error", JsonNull.INSTANCE),
                envelope -> envelope.add("exception", exceptionEnvelope()),
                envelope -> envelope.addProperty("protocol", 1),
                envelope -> envelope.addProperty("type", true),
                envelope -> envelope.addProperty("type", "OTHER")
            );
            for (Consumer<JsonObject> mutation : malformedResponses) {
                JsonObject invalid = responseEnvelope();
                mutation.accept(invalid);
                delegate.deliver(request.response(map(invalid)));
            }
            delegate.deliver(request.response(map(requestEnvelope())));
            List<Consumer<JsonObject>> malformedErrors = List.of(
                envelope -> envelope.remove("error"),
                envelope -> envelope.remove("exception"),
                envelope -> envelope.addProperty("error", "OTHER"),
                envelope -> envelope.addProperty("error", 1),
                envelope -> envelope.addProperty("error", true),
                envelope -> envelope.add("error", JsonNull.INSTANCE),
                envelope -> envelope.add("error", new JsonObject()),
                envelope -> envelope.addProperty("protocol", "dbeaver.rpc.v1"),
                envelope -> envelope.addProperty("type", "OTHER"),
                envelope -> envelope.add("data", JsonNull.INSTANCE),
                envelope -> envelope.addProperty("topic", "names"),
                envelope -> envelope.add("operation", JsonNull.INSTANCE)
            );
            for (Consumer<JsonObject> mutation : malformedErrors) {
                for (JsonElement details : List.of(JsonNull.INSTANCE, exceptionEnvelope())) {
                    JsonObject invalid = errorEnvelope(MessagingRpcMessage.Error.HANDLER_FAILED);
                    invalid.add("exception", details);
                    mutation.accept(invalid);
                    delegate.deliver(request.response(map(invalid)));
                }
            }
            Assertions.assertTrue(received.messages.isEmpty());
            delegate.deliver(request.response(map(responseEnvelope())));
            delegate.deliver(request.response(map(errorEnvelope(MessagingRpcMessage.Error.HANDLER_FAILED))));
            Assertions.assertEquals(2, received.messages.size());
        }
    }

    @Test
    void requiresObjectEnvelopesThroughExistingDataDamFraming() throws Exception {
        FakeChannel channel = new FakeChannel();
        DDRemoteDamRpcTransport adapter = DDRemoteDamRpcTransport.forChannel(channel, TOPIC);
        Received received = new Received();
        try (var subscription = adapter.subscribe(received)) {
            adapter.send(request(null)).toCompletableFuture().join();
            DDRemoteDamMessage valid = channel.sent.getLast();
            for (JsonElement value : List.of(new JsonPrimitive("text"), new JsonArray(), JsonNull.INSTANCE)) {
                JsonObject invalid = json(valid.payload());
                invalid.add("data", value);
                channel.deliver(new DDRemoteDamMessage(valid.topic(), valid.type(), map(invalid)));
            }
            Assertions.assertTrue(received.messages.isEmpty());
            channel.deliver(valid);
            Assertions.assertEquals(1, received.messages.size());
        }
    }

    @Test
    void neutralRpcDistinguishesNestedErrorsOuterErrorsAndInvalidResponses() throws Exception {
        MemoryTransport delegate = new MemoryTransport();
        try (var endpoint = MessagingRpcEndpoint.open(topic -> new DDRemoteDamRpcTransport(delegate), CODEC, OPTIONS)) {
            Text proxy = endpoint.proxy("text", Text.class);
            for (MessagingRpcMessage.Error error : MessagingRpcMessage.Error.values()) {
                delegate.forward = request -> delegate.deliver(request.response(map(errorEnvelope(error))));
                MessagingRpcException failure = Assertions.assertThrows(MessagingRpcException.class, () -> proxy.apply("request"));
                Assertions.assertEquals(MessagingRpcException.Reason.REMOTE_ERROR, failure.reason());
                Assertions.assertEquals(error, failure.remoteError());
                Assertions.assertNull(failure.remoteException());
                Assertions.assertNull(failure.getCause());
                Assertions.assertEquals("Remote RPC call failed: " + error, failure.getMessage());
            }
            for (MessagingRequestReplyMessage.Error error : MessagingRequestReplyMessage.Error.values()) {
                delegate.forward = request -> delegate.deliver(request.failure(error));
                MessagingRpcException failure = Assertions.assertThrows(MessagingRpcException.class, () -> proxy.apply("request"));
                Assertions.assertEquals(MessagingRpcException.Reason.REMOTE_ERROR, failure.reason());
                Assertions.assertNull(failure.remoteError());
                Assertions.assertNull(failure.remoteException());
                MessagingRequestReplyException outer =
                    Assertions.assertInstanceOf(MessagingRequestReplyException.class, failure.getCause());
                Assertions.assertEquals(error, outer.remoteError());
            }
            delegate.forward = request -> delegate.deliver(request.response(null));
            MessagingRpcException invalid = Assertions.assertThrows(MessagingRpcException.class, () -> proxy.apply("request"));
            Assertions.assertEquals(MessagingRpcException.Reason.INVALID_RESPONSE, invalid.reason());
        }
    }

    @Test
    void malformedAndUnknownVersionRepliesRemainUnansweredUntilTimeout() throws Exception {
        MemoryTransport delegate = new MemoryTransport();
        MessagingRequestReplyOptions options = new MessagingRequestReplyOptions(Duration.ofMillis(100), 4, 2);
        try (var endpoint = MessagingRpcEndpoint.open(topic -> new DDRemoteDamRpcTransport(delegate), CODEC, options)) {
            for (Consumer<JsonObject> mutation : List.<Consumer<JsonObject>>of(
                envelope -> envelope.addProperty("protocol", "dbeaver.rpc.v1"),
                envelope -> envelope.addProperty("type", "UNKNOWN"),
                envelope -> envelope.remove("data")
            )) {
                JsonObject invalid = responseEnvelope();
                mutation.accept(invalid);
                delegate.forward = request -> delegate.deliver(request.response(map(invalid)));
                MessagingRpcException failure = Assertions.assertThrows(MessagingRpcException.class,
                    () -> endpoint.proxy("text", Text.class).apply("request"));
                Assertions.assertEquals(MessagingRpcException.Reason.TIMEOUT, failure.reason());
            }
            Assertions.assertEquals(3, delegate.sent.size());
        }
    }

    @Test
    void dispatchesRealRpcFailuresInsideSuccessfulRequestReplyResponses() throws Exception {
        FakeChannel left = new FakeChannel();
        FakeChannel right = new FakeChannel();
        left.forward = right::deliver;
        right.forward = left::deliver;
        try (var caller = MessagingRequestReplyEndpoint.open(DDRemoteDamRpcTransport.forChannel(left, TOPIC), OPTIONS);
             var missingCaller = MessagingRequestReplyEndpoint.open(DDRemoteDamRpcTransport.forChannel(left, "missing"), OPTIONS);
             var handler = MessagingRpcEndpoint.open(DDRemoteDamRpcTransport.forChannel(right), CODEC, OPTIONS);
             var service = handler.register(TOPIC, Text.class, value -> {
                 throw new IllegalStateException("Handler failed");
             })) {
            handler.proxy("missing", Text.class);
            MessagingRpcMessage<Object> missingService =
                missingCaller.request(MessagingRpcMessage.request("apply", Collections.singletonList(null)));
            Assertions.assertEquals(MessagingRpcMessage.failure(MessagingRpcMessage.Error.UNKNOWN_SERVICE), missingService);
            MessagingRpcMessage<Object> missingOperation =
                caller.request(MessagingRpcMessage.request("missing", Collections.singletonList(null)));
            Assertions.assertEquals(MessagingRpcMessage.failure(MessagingRpcMessage.Error.UNKNOWN_OPERATION), missingOperation);
            String operation = "apply(" + String.class.getTypeName() + ")";
            final JsonSyntaxException expectedCodecFailure = Assertions.assertThrows(JsonSyntaxException.class,
                () -> CODEC.decode(new JsonObject(), String.class));
            MessagingRpcMessage<Object> codecFailure =
                caller.request(MessagingRpcMessage.request(operation, List.of(Map.of())));
            Assertions.assertEquals(MessagingRpcMessage.Error.CODEC_FAILED, codecFailure.error());
            MessagingRpcExceptionDetails codecDetails = Objects.requireNonNull(codecFailure.exception());
            Assertions.assertEquals(expectedCodecFailure.getClass().getName(), codecDetails.type());
            Assertions.assertEquals(expectedCodecFailure.getMessage(), codecDetails.message());
            Assertions.assertTrue(codecDetails.stackTrace().startsWith(expectedCodecFailure + System.lineSeparator()));
            MessagingRpcMessage<Object> handlerFailure =
                caller.request(MessagingRpcMessage.request(operation, List.of("value")));
            Assertions.assertEquals(MessagingRpcMessage.Error.HANDLER_FAILED, handlerFailure.error());
            MessagingRpcExceptionDetails handlerDetails = Objects.requireNonNull(handlerFailure.exception());
            Assertions.assertEquals(IllegalStateException.class.getName(), handlerDetails.type());
            Assertions.assertEquals("Handler failed", handlerDetails.message());
            Assertions.assertTrue(handlerDetails.stackTrace().contains("IllegalStateException: Handler failed"));
            Assertions.assertTrue(right.sent.stream().allMatch(message ->
                "RESPONSE".equals(message.payload().get("type"))));
        }
    }

    @Test
    void proxyFailuresExposeApplicationDiagnosticsWithNestedAndSuppressedTracesAcrossReferenceFraming() {
        FakeChannel left = new FakeChannel();
        FakeChannel right = new FakeChannel();
        left.forward = message -> right.deliver(DDRemoteDamProtocol.decode(DDRemoteDamProtocol.encode(message)));
        right.forward = message -> left.deliver(DDRemoteDamProtocol.decode(DDRemoteDamProtocol.encode(message)));
        Throwable root = new UnsupportedOperationException("root cause");
        Throwable nested = new IllegalArgumentException("nested cause", root);
        Throwable suppressed = new IllegalArgumentException("suppressed failure");
        IllegalStateException application = new IllegalStateException("application \"failure\"\n雪😀", nested);
        application.addSuppressed(suppressed);
        for (Throwable failure : List.of(root, nested, suppressed, application)) {
            failure.setStackTrace(new StackTraceElement[] {new StackTraceElement("Application", "execute", "Application.java", 42)});
        }
        StringWriter trace = new StringWriter();
        application.printStackTrace(new PrintWriter(trace));
        CountingCodec callerCodec = new CountingCodec();
        CountingCodec handlerCodec = new CountingCodec();
        AtomicInteger calls = new AtomicInteger();
        try (var caller = MessagingRpcEndpoint.open(DDRemoteDamRpcTransport.forChannel(left), callerCodec, OPTIONS);
             var handler = MessagingRpcEndpoint.open(DDRemoteDamRpcTransport.forChannel(right), handlerCodec, OPTIONS);
             var service = handler.register(TOPIC, Text.class, value -> {
                 calls.incrementAndGet();
                 throw application;
             })) {
            MessagingRpcException failure = Assertions.assertThrows(MessagingRpcException.class,
                () -> caller.proxy(TOPIC, Text.class).apply("request"));
            Assertions.assertEquals(MessagingRpcException.Reason.REMOTE_ERROR, failure.reason());
            Assertions.assertEquals(MessagingRpcMessage.Error.HANDLER_FAILED, failure.remoteError());
            Assertions.assertEquals(new MessagingRpcExceptionDetails(application.getClass().getName(), application.getMessage(),
                trace.toString(), false), failure.remoteException());
            Assertions.assertTrue(failure.getMessage().contains(application.getClass().getName()));
            Assertions.assertTrue(failure.getMessage().contains(application.getMessage()));
            Throwable remote = Objects.requireNonNull(failure.getCause());
            Assertions.assertEquals("Remote stack trace:\n" + trace, remote.getMessage());
            Assertions.assertNull(remote.getCause());
            Assertions.assertEquals(0, remote.getStackTrace().length);
            Assertions.assertEquals(0, remote.getSuppressed().length);
            Assertions.assertEquals(0, failure.getSuppressed().length);
            Assertions.assertEquals(1, calls.get());
            Assertions.assertEquals(1, callerCodec.encodes.get());
            Assertions.assertEquals(0, callerCodec.decodes.get());
            Assertions.assertEquals(0, handlerCodec.encodes.get());
            Assertions.assertEquals(1, handlerCodec.decodes.get());
            Assertions.assertEquals(1, left.sent.size());
            Assertions.assertEquals(1, right.sent.size());
            JsonObject request = json(left.sent.getFirst().payload());
            JsonObject response = json(right.sent.getFirst().payload());
            Assertions.assertEquals(request.get("requestId"), response.get("requestId"));
            Assertions.assertNull(right.sent.getFirst().topic());
            Assertions.assertEquals("datadam.requestreply.v1", right.sent.getFirst().type());
            Assertions.assertEquals(Set.of("requestId", "type", "data"), response.keySet());
            Assertions.assertEquals("RESPONSE", response.get("type").getAsString());
            JsonObject rpc = response.getAsJsonObject("data");
            Assertions.assertEquals("dbeaver.rpc.v2", rpc.get("protocol").getAsString());
            Assertions.assertEquals("ERROR", rpc.get("type").getAsString());
            Assertions.assertEquals("HANDLER_FAILED", rpc.get("error").getAsString());
        }
    }

    @Test
    void remoteArgumentAndResultCodecFailuresCarryDiagnosticsWithoutEncodingErrorsOrRetrying() {
        for (boolean encoding : List.of(false, true)) {
            FakeChannel left = new FakeChannel();
            FakeChannel right = new FakeChannel();
            left.forward = message -> right.deliver(DDRemoteDamProtocol.decode(DDRemoteDamProtocol.encode(message)));
            right.forward = message -> left.deliver(DDRemoteDamProtocol.decode(DDRemoteDamProtocol.encode(message)));
            CountingCodec callerCodec = new CountingCodec();
            AtomicInteger encodes = new AtomicInteger();
            AtomicInteger decodes = new AtomicInteger();
            AtomicInteger calls = new AtomicInteger();
            IllegalStateException unavailable = new IllegalStateException(encoding ? "Result encoding failed" : "Argument decoding failed");
            MessagingRpcCodec<Object> handlerCodec = new MessagingRpcCodec<>() {
                @Override
                @Nullable
                public Object encode(@Nullable Object value, @NotNull Type type) {
                    encodes.incrementAndGet();
                    throw unavailable;
                }

                @Override
                @Nullable
                public Object decode(@Nullable Object payload, @NotNull Type type) throws Exception {
                    decodes.incrementAndGet();
                    if (!encoding) {
                        throw unavailable;
                    }
                    return CODEC.decode(payload, type);
                }
            };
            try (var caller = MessagingRpcEndpoint.open(DDRemoteDamRpcTransport.forChannel(left), callerCodec, OPTIONS);
                 var handler = MessagingRpcEndpoint.open(DDRemoteDamRpcTransport.forChannel(right), handlerCodec, OPTIONS);
                 var service = handler.register(TOPIC, Text.class, value -> {
                     calls.incrementAndGet();
                     return value;
                 })) {
                MessagingRpcException failure = Assertions.assertThrows(MessagingRpcException.class,
                    () -> caller.proxy(TOPIC, Text.class).apply("request"));
                Assertions.assertEquals(MessagingRpcException.Reason.REMOTE_ERROR, failure.reason());
                Assertions.assertEquals(MessagingRpcMessage.Error.CODEC_FAILED, failure.remoteError());
                MessagingRpcExceptionDetails details = Objects.requireNonNull(failure.remoteException());
                Assertions.assertEquals(IllegalStateException.class.getName(), details.type());
                Assertions.assertEquals(unavailable.getMessage(), details.message());
                Assertions.assertTrue(details.stackTrace().contains("IllegalStateException: " + unavailable.getMessage()));
                Assertions.assertTrue(Objects.requireNonNull(failure.getCause()).getMessage().contains(unavailable.getMessage()));
                Assertions.assertEquals(encoding ? 1 : 0, calls.get());
                Assertions.assertEquals(encoding ? 1 : 0, encodes.get());
                Assertions.assertEquals(1, decodes.get());
                Assertions.assertEquals(1, callerCodec.encodes.get());
                Assertions.assertEquals(0, callerCodec.decodes.get());
                Assertions.assertEquals(1, left.sent.size());
                Assertions.assertEquals(1, right.sent.size());
            }
        }
    }

    @Test
    void rejectsMismatchedOutgoingFramesBeforeCallingTheDelegate() {
        MemoryTransport delegate = new MemoryTransport();
        DDRemoteDamRpcTransport adapter = new DDRemoteDamRpcTransport(delegate);
        MessagingRequestReplyMessage<MessagingRpcMessage<Object>> request = request(null);
        List<MessagingRequestReplyMessage<MessagingRpcMessage<Object>>> malformed = List.of(
            MessagingRequestReplyMessage.request(request.requestId(), MessagingRpcMessage.response(null)),
            MessagingRequestReplyMessage.request(request.requestId(),
                MessagingRpcMessage.failure(MessagingRpcMessage.Error.INVALID_REQUEST)),
            request.response(request.payload())
        );
        for (MessagingRequestReplyMessage<MessagingRpcMessage<Object>> message : malformed) {
            ExecutionException failure = Assertions.assertThrows(ExecutionException.class,
                () -> adapter.send(message).toCompletableFuture().get(2, TimeUnit.SECONDS));
            Assertions.assertInstanceOf(IllegalArgumentException.class, failure.getCause());
        }
        Assertions.assertTrue(delegate.sent.isEmpty());
    }

    @Test
    void preservesAsynchronousAndSynchronousSendFailuresWithoutRetriesOrWrapping() throws Exception {
        MemoryTransport delegate = new MemoryTransport();
        DDRemoteDamRpcTransport adapter = new DDRemoteDamRpcTransport(delegate);
        MessagingRequestReplyMessage<MessagingRpcMessage<Object>> request = request(null);
        CompletableFuture<Void> pending = new CompletableFuture<>();
        delegate.sendResult = pending;
        CompletionStage<Void> pendingResult = adapter.send(request);
        Assertions.assertFalse(pendingResult.toCompletableFuture().isDone());
        pending.complete(null);
        Assertions.assertNull(pendingResult.toCompletableFuture().get(2, TimeUnit.SECONDS));
        for (MessagingRequestReplyException.Reason reason : List.of(MessagingRequestReplyException.Reason.DISCONNECTED,
            MessagingRequestReplyException.Reason.CLOSED, MessagingRequestReplyException.Reason.OVERLOADED,
            MessagingRequestReplyException.Reason.SEND_FAILED)) {
            MessagingRequestReplyException unavailable = new MessagingRequestReplyException(reason);
            delegate.sendResult = CompletableFuture.failedFuture(unavailable);
            CompletionStage<Void> result = adapter.send(request);
            ExecutionException failure = Assertions.assertThrows(ExecutionException.class,
                () -> result.toCompletableFuture().get(2, TimeUnit.SECONDS));
            Assertions.assertSame(unavailable, failure.getCause());
        }
        IllegalStateException unavailable = new IllegalStateException("Unavailable");
        delegate.sendFailure = unavailable;
        for (int i = 0; i < 129; i++) {
            CompletionStage<Void> result = Assertions.assertDoesNotThrow(() -> adapter.send(request));
            assertSendFailure(unavailable, result);
        }
        delegate.sendFailure = null;
        delegate.sendResult = CompletableFuture.completedFuture(null);
        adapter.send(request).toCompletableFuture().get(2, TimeUnit.SECONDS);
        Assertions.assertEquals(135, delegate.sent.size());
    }

    @Test
    void boundsFramingBeforeCopyingAndHoldsPermitsUntilActualSendCompletion() throws Exception {
        MemoryTransport delegate = new MemoryTransport();
        DDRemoteDamRpcTransport adapter = new DDRemoteDamRpcTransport(delegate);
        AtomicInteger copies = new AtomicInteger();
        Map<String, Object> value = new AbstractMap<>() {
            @Override
            @NotNull
            public Set<Entry<String, Object>> entrySet() {
                copies.incrementAndGet();
                return Map.<String, Object>of("value", "snapshot").entrySet();
            }
        };
        MessagingRequestReplyMessage<MessagingRpcMessage<Object>> request = request(value);
        MessagingRequestReplyMessage<MessagingRpcMessage<Object>> response = request.response(MessagingRpcMessage.response(value));
        List<CompletableFuture<Void>> pending = new ArrayList<>();
        List<CompletableFuture<Void>> results = new ArrayList<>();
        try {
            for (int i = 0; i < 128; i++) {
                CompletableFuture<Void> send = new CompletableFuture<>();
                pending.add(send);
                delegate.sendResult = send;
                results.add(adapter.send(response).toCompletableFuture());
            }
            Assertions.assertEquals(128, delegate.sent.size());
            Assertions.assertEquals(128, copies.get());
            Assertions.assertTrue(results.stream().noneMatch(CompletableFuture::isDone));
            assertOverloaded(adapter.send(response));
            assertOverloaded(adapter.send(request));
            assertOverloaded(adapter.send(request.failure(MessagingRequestReplyMessage.Error.OVERLOADED)));
            Assertions.assertEquals(128, delegate.sent.size());
            Assertions.assertEquals(128, copies.get());

            pending.getFirst().complete(null);
            Assertions.assertNull(results.getFirst().get(2, TimeUnit.SECONDS));
            CompletableFuture<Void> afterCompletion = new CompletableFuture<>();
            pending.add(afterCompletion);
            delegate.sendResult = afterCompletion;
            results.add(adapter.send(request).toCompletableFuture());
            Assertions.assertEquals(129, delegate.sent.size());
            assertOverloaded(adapter.send(response));

            MessagingRequestReplyException unavailable =
                new MessagingRequestReplyException(MessagingRequestReplyException.Reason.DISCONNECTED);
            pending.get(1).completeExceptionally(unavailable);
            assertSendFailure(unavailable, results.get(1));
            CompletableFuture<Void> afterFailure = new CompletableFuture<>();
            pending.add(afterFailure);
            delegate.sendResult = afterFailure;
            results.add(adapter.send(response).toCompletableFuture());
            Assertions.assertEquals(130, delegate.sent.size());
            assertOverloaded(adapter.send(response));

            Assertions.assertTrue(results.get(2).cancel(false));
            Assertions.assertFalse(pending.get(2).isDone());
            assertOverloaded(adapter.send(response));
            Assertions.assertEquals(130, delegate.sent.size());
            Assertions.assertEquals(130, copies.get());
            pending.get(2).complete(null);
            Assertions.assertTrue(results.get(2).isCancelled());
            CompletableFuture<Void> afterCancellation = new CompletableFuture<>();
            pending.add(afterCancellation);
            delegate.sendResult = afterCancellation;
            results.add(adapter.send(response).toCompletableFuture());
            Assertions.assertEquals(131, delegate.sent.size());
            Assertions.assertEquals(131, copies.get());
            assertOverloaded(adapter.send(response));
        } finally {
            pending.forEach(send -> send.complete(null));
        }
    }

    @Test
    void releasesPermitsAfterSnapshotFramingFailures() throws Exception {
        MemoryTransport delegate = new MemoryTransport();
        DDRemoteDamRpcTransport adapter = new DDRemoteDamRpcTransport(delegate);
        IllegalStateException unavailable = new IllegalStateException("Snapshot unavailable");
        Map<String, Object> value = new AbstractMap<>() {
            @Override
            @NotNull
            public Set<Entry<String, Object>> entrySet() {
                throw unavailable;
            }
        };
        MessagingRequestReplyMessage<MessagingRpcMessage<Object>> request = request(value);
        for (int i = 0; i < 129; i++) {
            CompletionStage<Void> result = Assertions.assertDoesNotThrow(() -> adapter.send(request));
            assertSendFailure(unavailable, result);
        }
        Assertions.assertTrue(delegate.sent.isEmpty());
        adapter.send(request(new JsonPrimitive("recovered"))).toCompletableFuture().get(2, TimeUnit.SECONDS);
        Assertions.assertEquals(1, delegate.sent.size());
    }

    @Test
    void forwardsDisconnectsAndDelegatesSubscriptionOwnership() throws Exception {
        MemoryTransport delegate = new MemoryTransport();
        DDRemoteDamRpcTransport adapter = new DDRemoteDamRpcTransport(delegate);
        Received received = new Received();
        MessagingSubscription subscription = adapter.subscribe(received);
        Assertions.assertSame(delegate.subscription, subscription);
        Objects.requireNonNull(delegate.listener).onDisconnect();
        Assertions.assertEquals(1, received.disconnects);
        subscription.close();
        Assertions.assertTrue(delegate.closed);
        MessagingRequestReplyException unavailable = new MessagingRequestReplyException(MessagingRequestReplyException.Reason.DISCONNECTED);
        MemoryTransport failing = new MemoryTransport();
        failing.subscribeFailure = unavailable;
        MessagingRequestReplyException failure = Assertions.assertThrows(MessagingRequestReplyException.class,
            () -> new DDRemoteDamRpcTransport(failing).subscribe(new Received()));
        Assertions.assertSame(unavailable, failure);
    }

    @Test
    void rollsBackDelegatedChannelSubscriptionsWithoutClosingTheBorrowedChannel() {
        FakeChannel channel = new FakeChannel();
        channel.failTopic = TOPIC;
        DDRemoteDamRpcTransport adapter = DDRemoteDamRpcTransport.forChannel(channel, TOPIC);
        MessagingRequestReplyException failure = Assertions.assertThrows(MessagingRequestReplyException.class,
            () -> adapter.subscribe(new Received()));
        Assertions.assertSame(channel.subscriptionFailure, failure.getCause());
        Assertions.assertEquals(1, channel.subscriptions.size());
        Assertions.assertFalse(channel.subscriptions.getFirst().active);
        Assertions.assertTrue(channel.observers.isEmpty());
        Assertions.assertFalse(channel.closed);
        Assertions.assertThrows(IllegalStateException.class, () -> adapter.subscribe(new Received()));
    }

    @Test
    void failedLazyTopicSubscriptionRollsBackAndCanBeRetried() {
        FakeChannel channel = new FakeChannel();
        channel.failTopic = TOPIC;
        try (var endpoint = MessagingRpcEndpoint.open(DDRemoteDamRpcTransport.forChannel(channel), CODEC, OPTIONS)) {
            MessagingRpcException failure = Assertions.assertThrows(MessagingRpcException.class, () -> endpoint.proxy(TOPIC, Text.class));
            Assertions.assertEquals(MessagingRpcException.Reason.SEND_FAILED, failure.reason());
            Assertions.assertSame(channel.subscriptionFailure, failure.getCause().getCause());
            Assertions.assertTrue(channel.observers.isEmpty());
            Assertions.assertTrue(channel.subscriptions.stream().noneMatch(subscription -> subscription.active));
            channel.failTopic = null;
            endpoint.proxy(TOPIC, Text.class);
            Assertions.assertEquals(2, channel.subscriptions.stream().filter(subscription -> subscription.active).count());
        }
        Assertions.assertFalse(channel.closed);
        Assertions.assertTrue(channel.observers.isEmpty());
        Assertions.assertTrue(channel.subscriptions.stream().noneMatch(subscription -> subscription.active));
    }

    @Test
    void incompatibleCodecPayloadsUseNormalSendAndRemoteCodecFailures() {
        FakeChannel left = new FakeChannel();
        FakeChannel right = new FakeChannel();
        left.forward = right::deliver;
        right.forward = left::deliver;
        MessagingRpcCodec<Object> incompatible = new MessagingRpcCodec<>() {
            @Override
            @Nullable
            public Object encode(@Nullable Object value, @NotNull Type type) {
                return new Object();
            }

            @Override
            @Nullable
            public Object decode(@Nullable Object payload, @NotNull Type type) {
                return ((UUID) payload).toString();
            }
        };
        try (var caller = MessagingRpcEndpoint.open(DDRemoteDamRpcTransport.forChannel(left), CODEC, OPTIONS);
             var handler = MessagingRpcEndpoint.open(DDRemoteDamRpcTransport.forChannel(right), CODEC, OPTIONS);
             var service = handler.register(TOPIC, Text.class, value -> value)) {
            MessagingRpcException sendFailure = Assertions.assertThrows(MessagingRpcException.class,
                () -> caller.proxy(TOPIC, Text.class, incompatible).apply("incompatible"));
            Assertions.assertEquals(MessagingRpcException.Reason.SEND_FAILED, sendFailure.reason());
            Assertions.assertEquals("compatible", caller.proxy(TOPIC, Text.class).apply("compatible"));
            service.close();
            try (var replacement = handler.register(TOPIC, Text.class, value -> value, incompatible)) {
                MessagingRpcException codecFailure = Assertions.assertThrows(MessagingRpcException.class,
                    () -> caller.proxy(TOPIC, Text.class).apply("incompatible"));
                Assertions.assertEquals(MessagingRpcException.Reason.REMOTE_ERROR, codecFailure.reason());
                Assertions.assertEquals(MessagingRpcMessage.Error.CODEC_FAILED, codecFailure.remoteError());
                MessagingRpcExceptionDetails details = Objects.requireNonNull(codecFailure.remoteException());
                Assertions.assertEquals(ClassCastException.class.getName(), details.type());
                Assertions.assertTrue(details.stackTrace().contains(ClassCastException.class.getName()));
                Assertions.assertTrue(Objects.requireNonNull(codecFailure.getCause()).getMessage()
                    .contains(ClassCastException.class.getName()));
            }
        }
    }

    @Test
    void channelDisconnectTerminatesPendingRpcAndClosingLeavesTheChannelIntact() throws Exception {
        FakeChannel channel = new FakeChannel();
        channel.forward = message -> channel.setStatus(new DDRemoteDamChannelStatus(DDRemoteDamChannelState.DISCONNECTED, null));
        try (var endpoint = MessagingRpcEndpoint.open(DDRemoteDamRpcTransport.forChannel(channel), CODEC, OPTIONS)) {
            MessagingRpcException failure = Assertions.assertThrows(MessagingRpcException.class,
                () -> endpoint.proxy("text", Text.class).apply("request"));
            Assertions.assertEquals(MessagingRpcException.Reason.DISCONNECTED, failure.reason());
        }
        Assertions.assertFalse(channel.closed);
        Assertions.assertTrue(channel.observers.isEmpty());
        Assertions.assertTrue(channel.subscriptions.stream().noneMatch(subscription -> subscription.active));
    }

    @NotNull
    private static MessagingRequestReplyMessage<MessagingRpcMessage<Object>> request(
        @Nullable Object value
    ) {
        return MessagingRequestReplyMessage.request(UUID.randomUUID(),
            MessagingRpcMessage.request("apply", Collections.singletonList(value instanceof JsonElement element ? plain(element) : value)));
    }

    @Nullable
    private static Object plain(@Nullable JsonElement value) {
        return new GsonBuilder().serializeNulls()
            .setObjectToNumberStrategy(ToNumberPolicy.BIG_DECIMAL).create().fromJson(value, Object.class);
    }

    @NotNull
    private static Map<String, Object> map(@NotNull JsonObject value) {
        return DDRemoteDamProtocol.decodePayload(value.toString());
    }

    @NotNull
    private static JsonObject json(@Nullable Object value) {
        return new GsonBuilder().serializeNulls().create().toJsonTree(value).getAsJsonObject();
    }

    private static void assertSendFailure(@NotNull Throwable expected, @NotNull CompletionStage<Void> result) {
        ExecutionException failure = Assertions.assertThrows(ExecutionException.class,
            () -> result.toCompletableFuture().get(2, TimeUnit.SECONDS));
        Assertions.assertSame(expected, failure.getCause());
    }

    private static void assertOverloaded(@NotNull CompletionStage<Void> result) {
        ExecutionException failure = Assertions.assertThrows(ExecutionException.class,
            () -> result.toCompletableFuture().get(2, TimeUnit.SECONDS));
        MessagingRequestReplyException unavailable = Assertions.assertInstanceOf(MessagingRequestReplyException.class, failure.getCause());
        Assertions.assertEquals(MessagingRequestReplyException.Reason.OVERLOADED, unavailable.reason());
    }

    @NotNull
    private static JsonObject requestEnvelope() {
        return JsonParser.parseString("{\"protocol\":\"dbeaver.rpc.v2\",\"type\":\"REQUEST\","
            + "\"operation\":\"apply\",\"data\":[null]}").getAsJsonObject();
    }

    @NotNull
    private static JsonObject responseEnvelope() {
        return JsonParser.parseString("{\"protocol\":\"dbeaver.rpc.v2\",\"type\":\"RESPONSE\",\"data\":null}").getAsJsonObject();
    }

    @NotNull
    private static JsonObject errorEnvelope(@NotNull MessagingRpcMessage.Error error) {
        JsonObject result = JsonParser.parseString("{\"protocol\":\"dbeaver.rpc.v2\",\"type\":\"ERROR\"}").getAsJsonObject();
        result.addProperty("error", error.name());
        result.add("exception", JsonNull.INSTANCE);
        return result;
    }

    @NotNull
    private static JsonObject exceptionEnvelope() {
        return JsonParser.parseString("{\"type\":\"application.Failure\",\"message\":\"failure\","
            + "\"stackTrace\":\"trace\",\"truncated\":false}").getAsJsonObject();
    }

    @NotNull
    private static List<JsonElement> malformedExceptions() {
        List<JsonElement> invalid = new ArrayList<>(List.of(new JsonPrimitive("failure"),
            new JsonPrimitive(1), new JsonPrimitive(true), new JsonArray(), new JsonObject()));
        List<JsonElement> nonStrings = List.of(new JsonPrimitive(1), new JsonPrimitive(true), JsonNull.INSTANCE,
            new JsonObject(), new JsonArray());
        for (String field : List.of("type", "message", "stackTrace", "truncated")) {
            JsonObject missing = exceptionEnvelope();
            missing.remove(field);
            invalid.add(missing);
            JsonObject unknown = missing.deepCopy();
            unknown.addProperty("extra", "unexpected");
            invalid.add(unknown);
            List<JsonElement> wrongTypes = field.equals("truncated")
                ? List.of(new JsonPrimitive("true"), new JsonPrimitive(1), JsonNull.INSTANCE, new JsonObject(), new JsonArray())
                : nonStrings;
            for (JsonElement value : wrongTypes) {
                if (field.equals("message") && value.isJsonNull()) {
                    continue;
                }
                JsonObject wrongType = exceptionEnvelope();
                wrongType.add(field, value);
                invalid.add(wrongType);
            }
        }
        List<Consumer<JsonObject>> malformed = List.of(
            exception -> exception.addProperty("type", ""),
            exception -> exception.addProperty("type", " \t\n\u2003"),
            exception -> exception.addProperty("type", "x".repeat(MessagingRpcExceptionDetails.MAX_TYPE_LENGTH + 1)),
            exception -> exception.addProperty("message", "x".repeat(MessagingRpcExceptionDetails.MAX_MESSAGE_LENGTH + 1)),
            exception -> exception.addProperty("stackTrace", "x".repeat(MessagingRpcExceptionDetails.MAX_STACK_TRACE_LENGTH + 1)),
            exception -> exception.addProperty("type", "😀".repeat(MessagingRpcExceptionDetails.MAX_TYPE_LENGTH / 2 + 1)),
            exception -> exception.addProperty("message", "😀".repeat(MessagingRpcExceptionDetails.MAX_MESSAGE_LENGTH / 2 + 1)),
            exception -> exception.addProperty("stackTrace", "😀".repeat(MessagingRpcExceptionDetails.MAX_STACK_TRACE_LENGTH / 2 + 1)),
            exception -> exception.addProperty("extra", true)
        );
        for (Consumer<JsonObject> mutation : malformed) {
            JsonObject exception = exceptionEnvelope();
            mutation.accept(exception);
            invalid.add(exception);
        }
        return invalid;
    }

    /** Exchanges concretely typed generic values. */
    public interface Names {
        @NotNull
        List<String> apply(@NotNull List<String> values);
    }

    /** Exchanges application records. */
    public interface Records {
        @NotNull
        Item apply(@NotNull Item value);
    }

    /** Exchanges nullable application values. */
    public interface Text {
        @Nullable
        String apply(@Nullable String value);
    }

    public interface Download {
        @NotNull
        InputStream read();
    }

    /** Completes calls without an application result. */
    public interface Notification {
        void accept(@Nullable String value);
    }

    public interface Overloaded {
        @NotNull
        String apply();

        @NotNull
        String apply(@Nullable String first);

        @NotNull
        String apply(@Nullable String first, @Nullable String second);

        @NotNull
        String apply(@Nullable String first, int second);

        @NotNull
        String apply(@Nullable String first, @Nullable String second, @Nullable String third);
    }

    public interface Varargs {
        @NotNull
        String apply(@NotNull String prefix, @Nullable String... values);
    }

    public interface RecordArguments {
        @NotNull
        Item apply(@Nullable String label, @Nullable Item selected, @NotNull List<Item> items, @NotNull List<Integer> numbers);
    }

    public interface Numbers {
        int sum(int first, int second, int third);
    }

    public record Item(@NotNull String name, @NotNull List<String> tags) {
    }

    private static final class GsonCodec implements MessagingRpcCodec<Object> {
        private final Gson gson = new Gson();

        @Override
        @Nullable
        public Object encode(@Nullable Object value, @NotNull Type type) {
            return plain(gson.toJsonTree(value, type));
        }

        @Override
        @Nullable
        public Object decode(@Nullable Object payload, @NotNull Type type) {
            return gson.fromJson(gson.toJsonTree(payload), type);
        }
    }

    private static final class CountingCodec implements MessagingRpcCodec<Object> {
        private final MessagingRpcCodec<Object> codec;
        private final AtomicInteger encodes = new AtomicInteger();
        private final AtomicInteger decodes = new AtomicInteger();
        private final List<Type> encodedTypes = new ArrayList<>();
        private final List<Type> decodedTypes = new ArrayList<>();

        private CountingCodec() {
            this(CODEC);
        }

        private CountingCodec(@NotNull MessagingRpcCodec<Object> codec) {
            this.codec = codec;
        }

        @Override
        @Nullable
        public Object encode(@Nullable Object value, @NotNull Type type) throws Exception {
            encodes.incrementAndGet();
            encodedTypes.add(type);
            return codec.encode(value, type);
        }

        @Override
        @Nullable
        public Object decode(@Nullable Object payload, @NotNull Type type) throws Exception {
            decodes.incrementAndGet();
            decodedTypes.add(type);
            return codec.decode(payload, type);
        }
    }

    private static final class Received implements MessagingRequestReplyTransport.Listener<MessagingRpcMessage<Object>> {
        private final List<MessagingRequestReplyMessage<MessagingRpcMessage<Object>>> messages = new ArrayList<>();
        private int disconnects;

        @Override
        public void onMessage(@NotNull MessagingRequestReplyMessage<MessagingRpcMessage<Object>> message) {
            messages.add(message);
        }

        @Override
        public void onDisconnect() {
            disconnects++;
        }
    }

    private static final class MemoryTransport implements MessagingRequestReplyTransport<Map<String, Object>> {
        private final List<MessagingRequestReplyMessage<Map<String, Object>>> sent = new ArrayList<>();
        private final MessagingSubscription subscription = () -> this.closed = true;
        private CompletionStage<Void> sendResult = CompletableFuture.completedFuture(null);
        private Executor requestExecutor = Runnable::run;
        @Nullable
        private Listener<Map<String, Object>> listener;
        @Nullable
        private Consumer<MessagingRequestReplyMessage<Map<String, Object>>> forward;
        @Nullable
        private MessagingRequestReplyException subscribeFailure;
        @Nullable
        private RuntimeException sendFailure;
        private boolean closed;

        @Override
        @NotNull
        public MessagingSubscription subscribe(@NotNull Listener<Map<String, Object>> receiver)
                throws MessagingRequestReplyException {
            if (subscribeFailure != null) {
                throw subscribeFailure;
            }
            listener = receiver;
            return subscription;
        }

        @Override
        @NotNull
        public CompletionStage<Void> send(@NotNull MessagingRequestReplyMessage<Map<String, Object>> message) {
            sent.add(message);
            if (sendFailure != null) {
                throw sendFailure;
            }
            if (forward != null) {
                forward.accept(message);
            }
            return sendResult;
        }

        @Override
        public void executeRequest(@NotNull Runnable request) {
            requestExecutor.execute(request);
        }

        @SuppressWarnings("unchecked")
        private void deliver(@NotNull MessagingRequestReplyMessage<?> message) {
            Objects.requireNonNull(listener).onMessage(new MessagingRequestReplyMessage<>(
                message.requestId(), message.type(),
                message.payload() == null ? null : message.payload() instanceof JsonObject object ? map(object)
                    : (Map<String, Object>) message.payload(), message.error()));
        }
    }

    private static final class FakeChannel implements DDRemoteDamChannel {
        private final List<TopicSubscription> subscriptions = new CopyOnWriteArrayList<>();
        private final List<Consumer<DDRemoteDamChannelStatus>> observers = new CopyOnWriteArrayList<>();
        private final List<DDRemoteDamMessage> sent = new CopyOnWriteArrayList<>();
        private final RuntimeException subscriptionFailure = new IllegalStateException("Subscription unavailable");
        private DDRemoteDamChannelStatus status = new DDRemoteDamChannelStatus(DDRemoteDamChannelState.CONNECTED, SESSION);
        @Nullable
        private String failTopic;
        @Nullable
        private Consumer<DDRemoteDamMessage> forward;
        private boolean closed;

        @Override
        @NotNull
        public DDRemoteDamChannelStatus getStatus() {
            return status;
        }

        @Override
        @NotNull
        public DDRemoteDamSubscription observeState(@NotNull Consumer<DDRemoteDamChannelStatus> observer) {
            observers.add(observer);
            observer.accept(status);
            return () -> observers.remove(observer);
        }

        @Override
        @NotNull
        public CompletionStage<Void> send(@NotNull DDRemoteDamMessage message) {
            sent.add(message);
            if (forward != null) {
                forward.accept(message);
            }
            return CompletableFuture.completedFuture(null);
        }

        @Override
        @NotNull
        public DDRemoteDamSubscription subscribe(@NotNull String topic, @NotNull DDRemoteDamMessageListener listener) {
            if (topic.equals(failTopic)) {
                throw subscriptionFailure;
            }
            return addSubscription(topic, listener);
        }

        @Override
        @NotNull
        public DDRemoteDamSubscription subscribeDirect(@NotNull DDRemoteDamMessageListener listener) {
            return addSubscription(null, listener);
        }

        @NotNull
        private DDRemoteDamSubscription addSubscription(@Nullable String topic, @NotNull DDRemoteDamMessageListener listener) {
            TopicSubscription subscription = new TopicSubscription(topic, listener);
            subscriptions.add(subscription);
            return () -> subscription.active = false;
        }

        private void deliver(@NotNull DDRemoteDamMessage message) {
            for (TopicSubscription subscription : subscriptions) {
                if (subscription.active && Objects.equals(subscription.topic, message.topic())) {
                    subscription.listener.onMessage(SESSION, message);
                }
            }
        }

        private void setStatus(@NotNull DDRemoteDamChannelStatus next) {
            status = next;
            observers.forEach(observer -> observer.accept(next));
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    private static final class TopicSubscription {
        @Nullable
        private final String topic;
        private final DDRemoteDamMessageListener listener;
        private volatile boolean active = true;

        private TopicSubscription(@Nullable String topic, @NotNull DDRemoteDamMessageListener listener) {
            this.topic = topic;
            this.listener = listener;
        }
    }
}
