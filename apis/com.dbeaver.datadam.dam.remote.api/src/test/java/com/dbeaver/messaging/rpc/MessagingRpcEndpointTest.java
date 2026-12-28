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
package com.dbeaver.messaging.rpc;

import com.dbeaver.messaging.requestreply.MessagingRequestReplyEndpoint;
import com.dbeaver.messaging.requestreply.MessagingRequestReplyException;
import com.dbeaver.messaging.requestreply.MessagingRequestReplyMessage;
import com.dbeaver.messaging.requestreply.MessagingRequestReplyOptions;
import com.dbeaver.messaging.requestreply.MessagingRequestReplyTransport;
import com.dbeaver.messaging.requestreply.MessagingSubscription;
import com.dbeaver.messaging.rpc.fixtures.PublicInheritedService;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Modifier;
import java.lang.reflect.Type;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(30)
public class MessagingRpcEndpointTest extends MessagingRpcTestSupport {
    @Test
    void supportsSynchronousReentrantCallbacksOnIndependentReceivingThreads() throws Exception {
        var leftTransport = new MemoryTransport();
        var rightTransport = new MemoryTransport();
        var serviceThread = new AtomicReference<Thread>();
        var callbackThread = new AtomicReference<Thread>();
        connect(leftTransport, rightTransport);
        try (var left = MessagingRpcEndpoint.open(leftTransport, OPTIONS);
             var right = MessagingRpcEndpoint.open(rightTransport, OPTIONS);
             var callback = left.register("echo", EchoService.class, value -> {
                 callbackThread.set(Thread.currentThread());
                 return "callback:" + value;
             }, new TestCodec());
             var service = right.register("echo", EchoService.class, value -> {
                 serviceThread.set(Thread.currentThread());
                 return right.proxy("echo", EchoService.class, new TestCodec()).echo(value);
             }, new TestCodec())) {
            assertEquals("callback:value", left.proxy("echo", EchoService.class, new TestCodec()).echo("value"));
            assertNotEquals(Thread.currentThread(), serviceThread.get());
            assertNotEquals(serviceThread.get(), callbackThread.get());
            assertNotEquals(Thread.currentThread(), callbackThread.get());
        }
    }

    @Test
    void servesIndependentServicesInBothDirectionsAndAcrossTopics() throws Exception {
        var leftTransport = new MemoryTransport();
        var rightTransport = new MemoryTransport();
        connect(leftTransport, rightTransport);
        try (var left = MessagingRpcEndpoint.open(leftTransport);
             var right = MessagingRpcEndpoint.open(rightTransport, OPTIONS);
             var leftService = left.register("echo", EchoService.class, value -> "left:" + value, new TestCodec());
             var rightService = right.register("echo", EchoService.class, value -> "right:" + value, new TestCodec());
             var otherService = right.register("other", EchoService.class, value -> "other:" + value, new TestCodec())) {
            EchoService fromLeft = left.proxy("echo", EchoService.class, new TestCodec());
            EchoService fromRight = right.proxy("echo", EchoService.class, new TestCodec());

            assertEquals("right:first", fromLeft.echo("first"));
            assertEquals("left:second", fromRight.echo("second"));
            assertEquals("other:third", left.proxy("other", EchoService.class, new TestCodec()).echo("third"));
            assertEquals(2, leftTransport.listeners.size());
            assertEquals(2, rightTransport.listeners.size());
        }
        assertEquals(2, leftTransport.subscriptionCloses.get());
        assertEquals(2, rightTransport.subscriptionCloses.get());
    }

    @Test
    void releasesEncodedArgumentsOnceTheCallHasFailed() throws Exception {
        var clientTransport = new MemoryTransport();
        var serverTransport = new MemoryTransport();
        var clientCodec = new TestCodec();
        connect(clientTransport, serverTransport);
        try (var client = MessagingRpcEndpoint.open(clientTransport, OPTIONS);
             var server = MessagingRpcEndpoint.open(serverTransport, OPTIONS);
             var service = server.register("echo", EchoService.class, value -> {
                 throw new IllegalStateException("failed");
             }, new TestCodec())) {
            remoteFailure(MessagingRpcMessage.Error.HANDLER_FAILED,
                () -> client.proxy("echo", EchoService.class, clientCodec).echo("value"));
        }
        assertEquals(List.of("value"), clientCodec.released);
    }

    @Test
    void releasesOnlyUndeliveredReplies() throws Exception {
        var transport = new MemoryTransport();
        var codec = new TestCodec();
        codec.encoder = (value, type) -> "encoded:" + value;
        var failed = new CompletableFuture<Void>();
        try (var server = MessagingRpcEndpoint.open(transport, OPTIONS);
             var service = server.register("echo", EchoService.class, value -> value, codec)) {
            var listener = transport.listeners.keySet().iterator().next();
            listener.onRequest(echoRequest("failed"), message -> failed);
            listener.onRequest(echoRequest("accepted"), message -> CompletableFuture.completedFuture(null));
            assertTrue(codec.released.isEmpty());

            failed.completeExceptionally(new IllegalStateException("No longer awaiting a reply"));
            listener.onRequest(echoRequest("rejected"), message -> {
                throw new IllegalStateException("Send rejected");
            });
        }
        assertEquals(List.of("encoded:failed", "encoded:rejected"), codec.released);
    }

    @Test
    void releasesRepliesWhenDisconnectOrClosePreventsSending() throws Exception {
        var transport = new MemoryTransport();
        var codec = new TestCodec();
        try (var server = MessagingRpcEndpoint.open(transport, OPTIONS);
             var service = server.register("echo", EchoService.class, value -> value, codec)) {
            codec.encoder = (value, type) -> {
                if ("disconnect".equals(value)) {
                    transport.disconnect();
                } else {
                    server.close();
                }
                return value;
            };
            for (String value : List.of("disconnect", "close")) {
                result(async(() -> {
                    transport.deliver("echo", echoRequest(value));
                    return null;
                }));
            }
        }
        assertTrue(transport.sent.isEmpty());
        assertEquals(List.of("disconnect", "close"), codec.released);
    }

    @NotNull
    private static MessagingRequestReplyMessage<MessagingRpcMessage<Object>> echoRequest(@NotNull String value) {
        return MessagingRequestReplyMessage.request(UUID.randomUUID(),
            MessagingRpcMessage.request("echo(java.lang.String)", List.of(value)));
    }

    @Test
    void passesDeclaredParameterizedTypesAndNullValuesThroughEveryCodecBoundary() throws Exception {
        var clientTransport = new MemoryTransport();
        var serverTransport = new MemoryTransport();
        var clientCodec = new TestCodec();
        var serverCodec = new TestCodec();
        connect(clientTransport, serverTransport);
        try (var client = MessagingRpcEndpoint.open(clientTransport, OPTIONS);
             var server = MessagingRpcEndpoint.open(serverTransport, OPTIONS);
             var registration = server.register("collection", CollectionService.class,
                 values -> values == null ? null : Map.of("size", values.size()), serverCodec)) {
            CollectionService proxy = client.proxy("collection", CollectionService.class, clientCodec);
            var values = new ArrayList<>(List.of("one", "two"));
            Map<String, Integer> expected = Map.of("size", 2);

            assertEquals(expected, proxy.count(values));
            assertNull(proxy.count(null));

            var operation = CollectionService.class.getMethod("count", List.class);
            Type parameterType = operation.getGenericParameterTypes()[0];
            Type returnType = operation.getGenericReturnType();
            assertEquals(List.of(new CodecCall(values, parameterType), new CodecCall(null, parameterType)), clientCodec.encoded);
            assertEquals(clientCodec.encoded, serverCodec.decoded);
            assertEquals(List.of(new CodecCall(expected, returnType), new CodecCall(null, returnType)), serverCodec.encoded);
            assertEquals(serverCodec.encoded, clientCodec.decoded);
            assertEquals("count(java.util.List)", clientTransport.next().payload().operation());
            assertEquals(Arrays.asList((Object) null), clientTransport.next().payload().arguments());
            assertEquals(MessagingRpcMessage.Type.RESPONSE, serverTransport.next().payload().type());
            assertEquals(MessagingRpcMessage.response(null), serverTransport.next().payload());
        }
    }

    @Test
    void supportsEveryPrimitiveWithoutChangingItsDeclaredCodecType() throws Exception {
        var clientTransport = new MemoryTransport();
        var serverTransport = new MemoryTransport();
        var clientCodec = new TestCodec();
        var serverCodec = new TestCodec();
        connect(clientTransport, serverTransport);
        try (var client = MessagingRpcEndpoint.open(clientTransport, OPTIONS);
             var server = MessagingRpcEndpoint.open(serverTransport, OPTIONS);
             var registration = server.register("primitive", PrimitiveService.class, new PrimitiveEcho(), serverCodec)) {
            PrimitiveService proxy = client.proxy("primitive", PrimitiveService.class, clientCodec);

            assertTrue(proxy.echo(true));
            assertEquals((byte) 12, proxy.echo((byte) 12));
            assertEquals((short) 123, proxy.echo((short) 123));
            assertEquals('x', proxy.echo('x'));
            assertEquals(1234, proxy.echo(1234));
            assertEquals(12345L, proxy.echo(12345L));
            assertEquals(1.25f, proxy.echo(1.25f));
            assertEquals(2.5d, proxy.echo(2.5d));

            List<Type> expected = List.of(boolean.class, byte.class, short.class, char.class,
                int.class, long.class, float.class, double.class);
            assertEquals(expected, clientCodec.encoded.stream().map(CodecCall::type).toList());
            assertEquals(clientCodec.encoded, serverCodec.decoded);
            assertEquals(clientCodec.encoded, serverCodec.encoded);
            assertEquals(clientCodec.encoded, clientCodec.decoded);
        }
    }

    @Test
    void dispatchesOverloadsAndInheritedMethodsWithTheNarrowestCovariantReturn() throws Exception {
        assertTrue(Arrays.stream(OverloadedService.class.getDeclaredMethods()).anyMatch(method ->
            method.isBridge() && method.isSynthetic() && Arrays.equals(method.getParameterTypes(), new Class<?>[] {String.class})));
        var clientTransport = new MemoryTransport();
        var serverTransport = new MemoryTransport();
        var clientCodec = new TestCodec();
        var serverCodec = new TestCodec();
        connect(clientTransport, serverTransport);
        var implementation = new OverloadedService() {
            @NotNull
            @Override
            public String convert(@NotNull String value) {
                return "text:" + value;
            }

            @NotNull
            @Override
            public String convert(int value) {
                return "number:" + value;
            }

            @NotNull
            @Override
            public String inherited(@NotNull Long value) {
                return "inherited:" + value;
            }
        };
        try (var client = MessagingRpcEndpoint.open(clientTransport, OPTIONS);
             var server = MessagingRpcEndpoint.open(serverTransport, OPTIONS);
             var registration = server.register("overload", OverloadedService.class, implementation, serverCodec)) {
            OverloadedService proxy = client.proxy("overload", OverloadedService.class, clientCodec);
            BaseService base = proxy;

            assertEquals("text:value", base.convert("value"));
            assertEquals("text:child", proxy.convert("child"));
            assertEquals("number:42", proxy.convert(42));
            assertEquals("inherited:9", proxy.inherited(9L));

            assertEquals("convert(java.lang.String)", clientTransport.next().payload().operation());
            assertEquals("convert(java.lang.String)", clientTransport.next().payload().operation());
            assertEquals("convert(int)", clientTransport.next().payload().operation());
            assertEquals("inherited(java.lang.Long)", clientTransport.next().payload().operation());
            assertEquals(List.of(String.class, String.class, String.class, String.class),
                clientCodec.decoded.stream().map(CodecCall::type).toList());
            assertEquals(clientCodec.decoded, serverCodec.encoded);
        }
    }

    @Test
    void invokesAnOperationInheritedFromANonPublicParentInAnotherPackage() throws Exception {
        PublicInheritedService implementation = value -> "inherited:" + value;
        var operation = PublicInheritedService.class.getMethod("inherited", String.class);
        assertFalse(Modifier.isPublic(operation.getDeclaringClass().getModifiers()));
        assertNotEquals(MessagingRpcEndpoint.class.getPackageName(), operation.getDeclaringClass().getPackageName());
        assertFalse(operation.canAccess(implementation));
        var clientTransport = new MemoryTransport();
        var serverTransport = new MemoryTransport();
        connect(clientTransport, serverTransport);
        try (var client = MessagingRpcEndpoint.open(clientTransport, OPTIONS);
             var server = MessagingRpcEndpoint.open(serverTransport, OPTIONS);
             var registration = server.register("inherited", PublicInheritedService.class, implementation, new TestCodec())) {
            PublicInheritedService proxy = client.proxy("inherited", PublicInheritedService.class, new TestCodec());

            assertEquals("inherited:value", proxy.inherited("value"));
            assertEquals("inherited(java.lang.String)", clientTransport.next().payload().operation());
            assertEquals(MessagingRpcMessage.response("inherited:value"), serverTransport.next().payload());
        }
    }

    @Test
    void voidCallsWaitForHandlerCompletionAndDoNotEncodeOrDecodeAResult() throws Exception {
        var clientTransport = new MemoryTransport();
        var serverTransport = new MemoryTransport();
        var clientCodec = new TestCodec();
        var serverCodec = new TestCodec();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        connect(clientTransport, serverTransport);
        try (var client = MessagingRpcEndpoint.open(clientTransport, OPTIONS);
             var server = MessagingRpcEndpoint.open(serverTransport, OPTIONS);
             var registration = server.register("void", VoidService.class, value -> {
                 assertEquals("work", value);
                 entered.countDown();
                 await(release);
             }, serverCodec)) {
            try {
                Future<?> pending = async(() -> {
                    client.proxy("void", VoidService.class, clientCodec).accept("work");
                    return null;
                });
                await(entered);
                assertFalse(pending.isDone());
                assertTrue(serverTransport.sent.isEmpty());

                release.countDown();

                assertNull(result(pending));
                assertEquals(MessagingRpcMessage.response(null), serverTransport.next().payload());
                assertEquals(List.of(new CodecCall("work", String.class)), clientCodec.encoded);
                assertEquals(clientCodec.encoded, serverCodec.decoded);
                assertTrue(serverCodec.encoded.isEmpty());
                assertTrue(clientCodec.decoded.isEmpty());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void reportsOriginalHandlerExceptionDetailsWithoutSerializingTheThrowableOrRetrying() throws Exception {
        var clientTransport = new MemoryTransport();
        var serverTransport = new MemoryTransport();
        var calls = new AtomicInteger();
        connect(clientTransport, serverTransport);
        try (var client = MessagingRpcEndpoint.open(clientTransport, OPTIONS);
             var server = MessagingRpcEndpoint.open(serverTransport, OPTIONS)) {
            for (Throwable cause : List.of(new Exception("private checked detail"),
                new IllegalStateException("private runtime detail"), new AssertionError("private error detail"))) {
                try (var registration = server.register("failure", FailingService.class, value -> {
                    calls.incrementAndGet();
                    if (cause instanceof Exception exception) {
                        throw exception;
                    }
                    throw (Error) cause;
                }, new TestCodec())) {
                    MessagingRpcException failure = remoteFailure(MessagingRpcMessage.Error.HANDLER_FAILED,
                        () -> client.proxy("failure", FailingService.class, new TestCodec()).fail("secret argument"));

                    MessagingRpcExceptionDetails details = failure.remoteException();
                    assertNotNull(details);
                    assertEquals(cause.getClass().getName(), details.type());
                    assertEquals(cause.getMessage(), details.message());
                    assertTrue(details.stackTrace().contains(cause.toString()));
                    assertFalse(details.stackTrace().contains(InvocationTargetException.class.getName()));
                    assertNotSame(cause, failure.getCause());
                    assertFalse(failure.toString().contains("secret"));
                    assertEquals(MessagingRpcMessage.failure(MessagingRpcMessage.Error.HANDLER_FAILED, details),
                        serverTransport.next().payload());
                    assertEquals(List.of("secret argument"), clientTransport.next().payload().arguments());
                    assertTrue(clientTransport.sent.isEmpty());
                    assertTrue(serverTransport.sent.isEmpty());
                }
            }
            assertEquals(3, calls.get());
        }
    }

    @Test
    void distinguishesLocalAndRemoteCodecFailuresAtAllFourBoundariesAndRecovers() throws Exception {
        for (int boundary = 0; boundary < 4; boundary++) {
            var clientTransport = new MemoryTransport();
            var serverTransport = new MemoryTransport();
            var clientCodec = new TestCodec();
            var serverCodec = new TestCodec();
            var cause = new Exception("private codec detail");
            var calls = new AtomicInteger();
            Conversion broken = (value, type) -> {
                throw cause;
            };
            switch (boundary) {
                case 0 -> clientCodec.encoder = broken;
                case 1 -> serverCodec.decoder = broken;
                case 2 -> serverCodec.encoder = broken;
                case 3 -> clientCodec.decoder = broken;
                default -> throw new AssertionError("Unexpected codec boundary");
            }
            connect(clientTransport, serverTransport);
            try (var client = MessagingRpcEndpoint.open(clientTransport, OPTIONS);
                 var server = MessagingRpcEndpoint.open(serverTransport, OPTIONS);
                 var registration = server.register("echo", EchoService.class, value -> {
                     calls.incrementAndGet();
                     return value;
                 }, serverCodec)) {
                EchoService proxy = client.proxy("echo", EchoService.class, clientCodec);
                if (boundary == 0 || boundary == 3) {
                    MessagingRpcException failure = failure(MessagingRpcException.Reason.CODEC_FAILED, () -> proxy.echo("secret argument"));
                    assertSame(cause, failure.getCause());
                    assertNull(failure.remoteError());
                    assertNull(failure.remoteException());
                } else {
                    MessagingRpcException failure = remoteFailure(MessagingRpcMessage.Error.CODEC_FAILED,
                        () -> proxy.echo("secret argument"));
                    MessagingRpcExceptionDetails details = failure.remoteException();
                    assertNotNull(details);
                    assertEquals(cause.getClass().getName(), details.type());
                    assertEquals(cause.getMessage(), details.message());
                    assertNotSame(cause, failure.getCause());
                    assertEquals(MessagingRpcMessage.failure(MessagingRpcMessage.Error.CODEC_FAILED, details),
                        serverTransport.next().payload());
                }
                assertEquals(boundary < 2 ? 0 : 1, calls.get());
                assertEquals(boundary == 0 ? 0 : 1, clientTransport.sent.size());

                clientCodec.encoder = (value, type) -> value;
                clientCodec.decoder = (value, type) -> value;
                serverCodec.encoder = (value, type) -> value;
                serverCodec.decoder = (value, type) -> value;
                assertEquals("recovered", proxy.echo("recovered"));
                assertEquals(boundary < 2 ? 1 : 2, calls.get());
            }
        }
    }

    @Test
    void rejectsPrimitiveNullsAndWrongDecodedArgumentTypesBeforeInvokingAService() throws Exception {
        var clientTransport = new MemoryTransport();
        var serverTransport = new MemoryTransport();
        var codec = new TestCodec();
        var calls = new AtomicInteger();
        connect(clientTransport, serverTransport);
        try (var client = MessagingRpcEndpoint.open(clientTransport, OPTIONS);
             var server = MessagingRpcEndpoint.open(serverTransport, OPTIONS);
             var references = server.register("reference", EchoService.class, value -> {
                 calls.incrementAndGet();
                 return value;
             }, codec);
             var primitives = server.register("primitive", IntService.class, value -> {
                 calls.incrementAndGet();
                 return value;
             }, codec)) {
            for (Object invalid : Arrays.asList(null, "wrong primitive", 1L)) {
                codec.decoder = (value, type) -> invalid;
                remoteFailure(MessagingRpcMessage.Error.INVALID_REQUEST,
                    () -> client.proxy("primitive", IntService.class, new TestCodec()).echo(1));
            }
            codec.decoder = (value, type) -> 42;
            remoteFailure(MessagingRpcMessage.Error.INVALID_REQUEST,
                () -> client.proxy("reference", EchoService.class, new TestCodec()).echo("value"));

            assertEquals(0, calls.get());
            assertTrue(codec.encoded.isEmpty());
        }
    }

    @Test
    void rejectsPrimitiveNullsAndWrongDecodedResultTypesAsInvalidResponses() throws Exception {
        var clientTransport = new MemoryTransport();
        var serverTransport = new MemoryTransport();
        var codec = new TestCodec();
        connect(clientTransport, serverTransport);
        try (var client = MessagingRpcEndpoint.open(clientTransport, OPTIONS);
             var server = MessagingRpcEndpoint.open(serverTransport, OPTIONS);
             var references = server.register("reference", EchoService.class, value -> value, new TestCodec());
             var primitives = server.register("primitive", IntService.class, value -> value, new TestCodec())) {
            for (Object invalid : Arrays.asList(null, "wrong primitive", 1L)) {
                codec.decoder = (value, type) -> invalid;
                MessagingRpcException failure = failure(MessagingRpcException.Reason.INVALID_RESPONSE,
                    () -> client.proxy("primitive", IntService.class, codec).echo(1));
                assertNull(failure.remoteError());
            }
            codec.decoder = (value, type) -> 42;
            failure(MessagingRpcException.Reason.INVALID_RESPONSE,
                () -> client.proxy("reference", EchoService.class, codec).echo("value"));
        }
    }

    @Test
    void rejectsUnknownOperationsAndNonRequestEnvelopesBeforeDecoding() throws Exception {
        var clientTransport = new MemoryTransport();
        var serverTransport = new MemoryTransport();
        var codec = new TestCodec();
        var calls = new AtomicInteger();
        connect(clientTransport, serverTransport);
        try (var client = MessagingRequestReplyEndpoint.open(clientTransport.forTopic("echo"), OPTIONS);
             var server = MessagingRpcEndpoint.open(serverTransport, OPTIONS);
             var registration = server.register("echo", EchoService.class, value -> {
                 calls.incrementAndGet();
                 return value;
             }, codec)) {
            for (String operation : List.of("missing(java.lang.String)", "echo(int)")) {
                assertEquals(MessagingRpcMessage.failure(MessagingRpcMessage.Error.UNKNOWN_OPERATION),
                    client.request(MessagingRpcMessage.request(operation, List.of("value"))));
            }
            for (MessagingRpcMessage<Object> invalid : List.of(MessagingRpcMessage.<Object>response("not a request"),
                MessagingRpcMessage.<Object>failure(MessagingRpcMessage.Error.HANDLER_FAILED))) {
                assertEquals(MessagingRpcMessage.failure(MessagingRpcMessage.Error.INVALID_REQUEST), client.request(invalid));
            }
            assertEquals(0, calls.get());
            assertTrue(codec.encoded.isEmpty());
            assertTrue(codec.decoded.isEmpty());
        }
    }

    @Test
    void rejectsMissingResponseEnvelopesRequestsUsedAsRepliesAndNonemptyVoidReplies() throws Exception {
        var transport = new MemoryTransport();
        var codec = new TestCodec();
        try (var endpoint = MessagingRpcEndpoint.open(transport, OPTIONS)) {
            EchoService proxy = endpoint.proxy("echo", EchoService.class, codec);
            List<MessagingRpcMessage<Object>> invalid = Arrays.asList(null,
                MessagingRpcMessage.request("echo(java.lang.String)", List.of("value")));
            for (MessagingRpcMessage<Object> reply : invalid) {
                transport.sender = request -> {
                    transport.deliver(request.response(reply));
                    return CompletableFuture.completedFuture(null);
                };
                failure(MessagingRpcException.Reason.INVALID_RESPONSE, () -> proxy.echo("value"));
            }
            transport.sender = request -> {
                transport.deliver(request.response(MessagingRpcMessage.response("unexpected void payload")));
                return CompletableFuture.completedFuture(null);
            };
            failure(MessagingRpcException.Reason.INVALID_RESPONSE,
                () -> endpoint.proxy("void", VoidService.class, codec).accept("value"));
            assertTrue(codec.decoded.isEmpty());
            assertEquals(3, transport.sent.size());
        }
    }

    @Test
    void scopesRegistrationHandlesByIdentityAndLetsAcceptedCallsFinishAfterUnregistering() throws Exception {
        var clientTransport = new MemoryTransport();
        var serverTransport = new MemoryTransport();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var originalCodec = new TestCodec();
        var replacementCodec = new TestCodec();
        originalCodec.encoder = (value, type) -> "old-codec:" + value;
        replacementCodec.encoder = (value, type) -> "new-codec:" + value;
        connect(clientTransport, serverTransport);
        try (var client = MessagingRpcEndpoint.open(clientTransport, OPTIONS);
             var server = MessagingRpcEndpoint.open(serverTransport, OPTIONS);
             var other = server.register("other", EchoService.class, value -> "other:" + value, new TestCodec());
             var original = server.register("echo", EchoService.class, value -> {
                 entered.countDown();
                 await(release);
                 return "original:" + value;
             }, originalCodec)) {
            try {
                EchoService proxy = client.proxy("echo", EchoService.class, new TestCodec());
                assertThrows(IllegalStateException.class,
                    () -> server.register("echo", EchoService.class, value -> value, new TestCodec()));
                Future<String> accepted = async(() -> proxy.echo("accepted"));
                await(entered);

                original.close();
                remoteFailure(MessagingRpcMessage.Error.UNKNOWN_SERVICE, () -> proxy.echo("unregistered"));
                try (var replacement = server.register("echo", EchoService.class, value -> "replacement:" + value, replacementCodec)) {
                    original.close();
                    assertEquals("new-codec:replacement:next", proxy.echo("next"));
                    assertEquals("other:next", client.proxy("other", EchoService.class, new TestCodec()).echo("next"));
                    release.countDown();
                    assertEquals("old-codec:original:accepted", result(accepted));
                }
                remoteFailure(MessagingRpcMessage.Error.UNKNOWN_SERVICE, () -> proxy.echo("removed replacement"));
                assertEquals("other:surviving", client.proxy("other", EchoService.class, new TestCodec()).echo("surviving"));
                assertEquals(2, serverTransport.listeners.size());
                assertEquals(0, serverTransport.subscriptionCloses.get());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void closingAnEndpointFailsPendingCallsAndClosesItsTopicSubscriptions() throws Exception {
        var transport = new MemoryTransport();
        var codec = new TestCodec();
        try (var endpoint = MessagingRpcEndpoint.open(transport, OPTIONS)) {
            EchoService proxy = endpoint.proxy("echo", EchoService.class, codec);
            Future<String> pending = async(() -> proxy.echo("pending"));
            transport.next();

            endpoint.close();

            MessagingRpcException failure = failure(MessagingRpcException.Reason.CLOSED, pending);
            assertNull(failure.remoteError());
            failure(MessagingRpcException.Reason.CLOSED, () -> proxy.echo("closed"));
            failure(MessagingRpcException.Reason.CLOSED, () -> endpoint.proxy("echo", EchoService.class, codec));
            failure(MessagingRpcException.Reason.CLOSED, () -> endpoint.register("echo", EchoService.class, value -> value, codec));
            assertTrue(transport.listeners.isEmpty());
            assertTrue(transport.sent.isEmpty());
            assertEquals(1, transport.subscriptionCloses.get());
            assertEquals(1, codec.encoded.size());
            endpoint.close();
            assertEquals(1, transport.subscriptionCloses.get());
        }
    }

    @Test
    void failedTopicOpeningReleasesItsReservationAndAllowsRetry() throws Exception {
        var transport = new MemoryTransport();
        var attempts = new AtomicInteger();
        var expected = new MessagingRequestReplyException(MessagingRequestReplyException.Reason.DISCONNECTED);
        try (var endpoint = MessagingRpcEndpoint.<Object>open(topic -> {
            if (attempts.getAndIncrement() == 0) {
                throw expected;
            }
            return transport.forTopic(topic);
        }, OPTIONS)) {
            assertSame(expected,
                failure(MessagingRpcException.Reason.DISCONNECTED,
                    () -> endpoint.proxy("echo", EchoService.class, new TestCodec())).getCause());
            endpoint.proxy("echo", EchoService.class, new TestCodec());
            assertEquals(2, attempts.get());
            assertEquals(1, transport.listeners.size());
        }
    }

    @Test
    void disconnectFailsPendingCallsAndFreshCallsDoNotReplayThem() throws Exception {
        var transport = new MemoryTransport();
        try (var endpoint = MessagingRpcEndpoint.open(transport, OPTIONS)) {
            EchoService proxy = endpoint.proxy("echo", EchoService.class, new TestCodec());
            Future<String> pending = async(() -> proxy.echo("old"));
            final var oldRequest = transport.next();

            transport.disconnect();

            MessagingRpcException failure = failure(MessagingRpcException.Reason.DISCONNECTED, pending);
            assertNull(failure.remoteError());
            assertTrue(transport.sent.isEmpty());
            Future<String> fresh = async(() -> proxy.echo("fresh"));
            var freshRequest = transport.next();
            assertEquals(List.of("fresh"), freshRequest.payload().arguments());
            transport.deliver(oldRequest.response(MessagingRpcMessage.response("late")));
            assertFalse(fresh.isDone());
            transport.deliver(freshRequest.response(MessagingRpcMessage.response("fresh reply")));

            assertEquals("fresh reply", result(fresh));
            assertTrue(transport.sent.isEmpty());
            assertEquals(0, transport.subscriptionCloses.get());
        }
    }

    @Test
    void usesTheConfiguredTimeoutWithoutRetryingTheEncodedRequest() throws Exception {
        var transport = new MemoryTransport();
        var codec = new TestCodec();
        var options = new MessagingRequestReplyOptions(Duration.ofMillis(100), 1, 1);
        try (var endpoint = MessagingRpcEndpoint.open(transport, options)) {
            MessagingRpcException failure = failure(MessagingRpcException.Reason.TIMEOUT,
                () -> endpoint.proxy("echo", EchoService.class, codec).echo("expire"));

            assertNull(failure.remoteError());
            assertEquals(List.of("expire"), transport.next().payload().arguments());
            assertTrue(transport.sent.isEmpty());
            assertEquals(List.of(new CodecCall("expire", String.class)), codec.encoded);
            assertTrue(codec.decoded.isEmpty());
        }
    }

    @Test
    void mapsSendFailureAndPendingOverloadWithoutSendingAnExtraRequest() throws Exception {
        var transport = new MemoryTransport();
        var cause = new IllegalStateException("send failed");
        var options = new MessagingRequestReplyOptions(WAIT, 1, 1);
        transport.sender = request -> CompletableFuture.failedFuture(cause);
        try (var endpoint = MessagingRpcEndpoint.open(transport, options)) {
            EchoService proxy = endpoint.proxy("echo", EchoService.class, new TestCodec());
            MessagingRpcException failed = failure(MessagingRpcException.Reason.SEND_FAILED, () -> proxy.echo("failed"));
            assertSame(cause, assertInstanceOf(MessagingRequestReplyException.class, failed.getCause()).getCause());
            assertNull(failed.remoteError());
            transport.next();
            assertTrue(transport.sent.isEmpty());

            transport.sender = request -> CompletableFuture.completedFuture(null);
            final Future<String> pending = async(() -> proxy.echo("pending"));
            var request = transport.next();
            failure(MessagingRpcException.Reason.OVERLOADED, () -> proxy.echo("excess"));
            assertTrue(transport.sent.isEmpty());
            transport.deliver(request.response(MessagingRpcMessage.response("completed")));
            assertEquals("completed", result(pending));
        }
    }

    @Test
    void preservesTypedSendFailureReasonsAtTheProxyBoundary() throws Exception {
        for (var mapping : Map.of(
            MessagingRequestReplyException.Reason.OVERLOADED, MessagingRpcException.Reason.OVERLOADED,
            MessagingRequestReplyException.Reason.DISCONNECTED, MessagingRpcException.Reason.DISCONNECTED,
            MessagingRequestReplyException.Reason.CLOSED, MessagingRpcException.Reason.CLOSED).entrySet()) {
            var expected = new MessagingRequestReplyException(mapping.getKey());
            var transport = new MemoryTransport();
            try (var endpoint = MessagingRpcEndpoint.open(transport, OPTIONS)) {
                EchoService proxy = endpoint.proxy("echo", EchoService.class, new TestCodec());
                for (Throwable error : List.of(expected, new CompletionException(new ExecutionException(expected)))) {
                    transport.sender = request -> CompletableFuture.failedFuture(error);

                    var actual = assertInstanceOf(MessagingRequestReplyException.class,
                        failure(mapping.getValue(), () -> proxy.echo("asynchronous failure")).getCause());
                    assertSame(expected, actual.getCause());
                    assertEquals(transport.next().requestId(), actual.requestId());
                }
                transport.sender = request -> {
                    throw new CompletionException(expected);
                };
                var actual = assertInstanceOf(MessagingRequestReplyException.class,
                    failure(mapping.getValue(), () -> proxy.echo("synchronous failure")).getCause());
                assertSame(expected, actual.getCause());
                assertEquals(transport.next().requestId(), actual.requestId());
                assertTrue(transport.sent.isEmpty());
            }
        }
    }

    @Test
    void mapsRequestReplyRemoteFailuresWithoutInventingAnRpcErrorCode() throws Exception {
        var transport = new MemoryTransport();
        transport.sender = request -> {
            transport.deliver(request.failure(MessagingRequestReplyMessage.Error.OVERLOADED));
            return CompletableFuture.completedFuture(null);
        };
        try (var endpoint = MessagingRpcEndpoint.open(transport, OPTIONS)) {
            MessagingRpcException failure = failure(MessagingRpcException.Reason.REMOTE_ERROR,
                () -> endpoint.proxy("echo", EchoService.class, new TestCodec()).echo("value"));
            assertNull(failure.remoteError());
            assertEquals(MessagingRequestReplyMessage.Error.OVERLOADED,
                assertInstanceOf(MessagingRequestReplyException.class, failure.getCause()).remoteError());
            assertEquals(1, transport.sent.size());
        }
    }

    @Test
    void restoresTheCallerInterruptFlagWhenAPendingRequestIsInterrupted() throws Exception {
        var transport = new MemoryTransport();
        try (var endpoint = MessagingRpcEndpoint.open(transport, OPTIONS)) {
            EchoService proxy = endpoint.proxy("echo", EchoService.class, new TestCodec());
            var pending = new FutureTask<>(() -> {
                MessagingRpcException failure = failure(MessagingRpcException.Reason.INTERRUPTED, () -> proxy.echo("interrupt"));
                assertInstanceOf(InterruptedException.class, failure.getCause());
                assertNull(failure.remoteError());
                return Thread.currentThread().isInterrupted();
            });
            Thread caller = start(pending);
            transport.next();

            caller.interrupt();

            assertEquals(Boolean.TRUE, result(pending));
            assertTrue(transport.sent.isEmpty());
        }
    }

    @Test
    void alreadyInterruptedCallersKeepTheirFlagWithoutInvokingTheCodecOrSending() throws Exception {
        var transport = new MemoryTransport();
        var codec = new TestCodec();
        try (var endpoint = MessagingRpcEndpoint.open(transport, OPTIONS)) {
            EchoService proxy = endpoint.proxy("echo", EchoService.class, codec);
            Future<Boolean> flag = async(() -> {
                Thread.currentThread().interrupt();
                try {
                    failure(MessagingRpcException.Reason.INTERRUPTED, () -> proxy.echo("value"));
                    return Thread.currentThread().isInterrupted();
                } finally {
                    Thread.interrupted();
                }
            });

            assertEquals(Boolean.TRUE, result(flag));
            assertTrue(codec.encoded.isEmpty());
            assertTrue(codec.decoded.isEmpty());
            assertTrue(transport.sent.isEmpty());
        }
    }

    @Test
    void restoresTheCallerInterruptFlagWhenEitherLocalCodecBoundaryIsInterrupted() throws Exception {
        for (boolean encoding : List.of(false, true)) {
            var transport = new MemoryTransport();
            var codec = new TestCodec();
            Conversion interrupted = (value, type) -> {
                throw new InterruptedException("codec interrupted");
            };
            if (encoding) {
                codec.encoder = interrupted;
            } else {
                codec.decoder = interrupted;
            }
            transport.sender = request -> {
                transport.deliver(request.response(MessagingRpcMessage.response("value")));
                return CompletableFuture.completedFuture(null);
            };
            try (var endpoint = MessagingRpcEndpoint.open(transport, OPTIONS)) {
                Future<Boolean> flag = async(() -> {
                    failure(MessagingRpcException.Reason.INTERRUPTED,
                        () -> endpoint.proxy("echo", EchoService.class, codec).echo("value"));
                    return Thread.currentThread().isInterrupted();
                });

                assertEquals(Boolean.TRUE, result(flag));
                assertEquals(encoding ? 0 : 1, transport.sent.size());
            }
        }
    }

    @Test
    void processesParallelCallsAndConcurrentDecodesWithOutOfOrderCompletion() throws Exception {
        var clientTransport = new MemoryTransport();
        var serverTransport = new MemoryTransport();
        var serverCodec = new TestCodec();
        var decoding = new CountDownLatch(4);
        var releaseDecoding = new CountDownLatch(1);
        var entered = new CountDownLatch(4);
        var release = new LinkedHashMap<String, CountDownLatch>();
        for (String value : List.of("one", "two", "three", "four")) {
            release.put(value, new CountDownLatch(1));
        }
        serverCodec.decoder = (value, type) -> {
            decoding.countDown();
            await(releaseDecoding);
            return value;
        };
        connect(clientTransport, serverTransport);
        try (var client = MessagingRpcEndpoint.open(clientTransport, OPTIONS);
             var server = MessagingRpcEndpoint.open(serverTransport, OPTIONS);
             var registration = server.register("echo", EchoService.class, value -> {
                 entered.countDown();
                 await(release.get(value));
                 return "reply:" + value;
             }, serverCodec)) {
            try {
                EchoService proxy = client.proxy("echo", EchoService.class, new TestCodec());
                var results = new LinkedHashMap<String, Future<String>>();
                for (String value : release.keySet()) {
                    results.put(value, async(() -> proxy.echo(value)));
                }
                var order = new ArrayList<String>();
                for (int index = 0; index < results.size(); index++) {
                    order.add(assertInstanceOf(String.class, clientTransport.next().payload().arguments().get(0)));
                }
                await(decoding);
                releaseDecoding.countDown();
                await(entered);
                assertTrue(results.values().stream().noneMatch(Future::isDone));

                for (int index = order.size() - 1; index >= 0; index--) {
                    String value = order.get(index);
                    release.get(value).countDown();
                    assertEquals("reply:" + value, result(results.get(value)));
                    assertEquals(MessagingRpcMessage.response("reply:" + value), serverTransport.next().payload());
                }
                assertEquals(4, serverCodec.decoded.size());
                assertEquals(4, serverCodec.encoded.size());
                assertTrue(serverTransport.sent.isEmpty());
            } finally {
                releaseDecoding.countDown();
                release.values().forEach(CountDownLatch::countDown);
            }
        }
    }

    @Test
    void objectMethodsRemainLocalAndUseProxyIdentityEvenAfterClosing() throws Exception {
        var transport = new MemoryTransport();
        var codec = new TestCodec();
        try (var endpoint = MessagingRpcEndpoint.open(transport, OPTIONS)) {
            EchoService first = endpoint.proxy("echo", EchoService.class, codec);
            EchoService second = endpoint.proxy("echo", EchoService.class, codec);

            assertTrue(first.equals(first));
            assertFalse(first.equals(second));
            assertFalse(first.equals(null));
            assertFalse(first.equals(new Object()));
            assertEquals(System.identityHashCode(first), first.hashCode());
            assertTrue(first.toString().contains("echo"));
            assertTrue(first.toString().contains(EchoService.class.getName()));
            assertNotEquals(first, second);
            endpoint.close();
            assertTrue(first.equals(first));
            assertEquals(System.identityHashCode(first), first.hashCode());
            assertTrue(first.toString().contains("echo"));

            assertTrue(codec.encoded.isEmpty());
            assertTrue(codec.decoded.isEmpty());
            assertTrue(transport.sent.isEmpty());
        }
    }

    @Test
    void rejectsInvalidTopicsNullArgumentsAndOptionsBeforeSubscribingOrSending() throws Exception {
        var transport = new MemoryTransport();
        var codec = new TestCodec();
        assertThrows(NullPointerException.class, () -> MessagingRpcEndpoint.open(transport, (MessagingRequestReplyOptions) null));
        assertThrows(NullPointerException.class, () -> MessagingRpcEndpoint.open(transport, null, OPTIONS));
        assertThrows(NullPointerException.class, () -> MessagingRpcEndpoint.open(null, OPTIONS));
        assertTrue(transport.listeners.isEmpty());

        try (var endpoint = MessagingRpcEndpoint.open(transport, OPTIONS)) {
            for (String topic : List.of("", " ", "\n", "t".repeat(257))) {
                assertThrows(IllegalArgumentException.class, () -> endpoint.proxy(topic, EchoService.class, codec));
                assertThrows(IllegalArgumentException.class, () -> endpoint.register(topic, EchoService.class, value -> value, codec));
            }
            assertThrows(NullPointerException.class, () -> endpoint.proxy(null, EchoService.class, codec));
            assertThrows(NullPointerException.class, () -> endpoint.proxy("echo", null, codec));
            assertThrows(NullPointerException.class, () -> endpoint.proxy("echo", EchoService.class, (MessagingRpcCodec<?>) null));
            assertThrows(NullPointerException.class, () -> endpoint.register(null, EchoService.class, value -> value, codec));
            assertThrows(NullPointerException.class, () -> endpoint.register("echo", EchoService.class, null, codec));
            assertThrows(NullPointerException.class, () -> endpoint.register("echo", EchoService.class, value -> value, null));
            assertTrue(transport.listeners.isEmpty());
            assertTrue(transport.sent.isEmpty());
            assertTrue(codec.encoded.isEmpty());
        }
    }

    @Test
    void propagatesSubscriptionFailureWithoutSending() {
        var expected = new MessagingRequestReplyException(MessagingRequestReplyException.Reason.DISCONNECTED);
        var transport = new MessagingRequestReplyTransport<MessagingRpcMessage<Object>>() {
            @NotNull
            @Override
            public MessagingSubscription subscribe(
                @NotNull Listener<MessagingRpcMessage<Object>> listener
            ) throws MessagingRequestReplyException {
                throw expected;
            }

            @NotNull
            @Override
            public CompletionStage<Void> send(@NotNull MessagingRequestReplyMessage<MessagingRpcMessage<Object>> message) {
                throw new AssertionError("Subscription failure must prevent sending");
            }
        };

        try (var endpoint = MessagingRpcEndpoint.open(topic -> transport, OPTIONS)) {
            assertSame(expected,
                failure(MessagingRpcException.Reason.DISCONNECTED,
                    () -> endpoint.proxy("echo", EchoService.class, new TestCodec())).getCause());
        }
    }

    /** Defines nullable reference calls and redeclares local object methods. */
    public interface EchoService {
        @Nullable
        String echo(@Nullable String value) throws InterruptedException;

        boolean equals(@Nullable Object value);

        int hashCode();

        @NotNull
        String toString();
    }

    /** Defines a concrete parameterized request and response. */
    public interface CollectionService {
        @Nullable
        Map<String, Integer> count(@Nullable List<String> values);
    }

    /** Defines synchronous completion without a result. */
    public interface VoidService {
        void accept(@Nullable String value) throws InterruptedException;
    }

    /** Defines an operation that may fail with a checked exception. */
    public interface FailingService {
        @NotNull
        String fail(@NotNull String value) throws Exception;
    }

    /** Defines an integer request and response. */
    public interface IntService {
        int echo(int value);
    }

    /** Defines inherited and covariant remote operations. */
    public interface BaseService {
        @NotNull
        CharSequence convert(@NotNull String value);

        @NotNull
        String inherited(@NotNull Long value);
    }

    /** Narrows an inherited return type and adds a primitive overload. */
    public interface OverloadedService extends BaseService {
        @NotNull
        @Override
        String convert(@NotNull String value);

        @NotNull
        String convert(int value);
    }

    /** Defines overloads for every primitive request and response. */
    public interface PrimitiveService {
        boolean echo(boolean value);

        byte echo(byte value);

        short echo(short value);

        char echo(char value);

        int echo(int value);

        long echo(long value);

        float echo(float value);

        double echo(double value);
    }

    private static final class PrimitiveEcho implements PrimitiveService {
        @Override
        public boolean echo(boolean value) {
            return value;
        }

        @Override
        public byte echo(byte value) {
            return value;
        }

        @Override
        public short echo(short value) {
            return value;
        }

        @Override
        public char echo(char value) {
            return value;
        }

        @Override
        public int echo(int value) {
            return value;
        }

        @Override
        public long echo(long value) {
            return value;
        }

        @Override
        public float echo(float value) {
            return value;
        }

        @Override
        public double echo(double value) {
            return value;
        }
    }
}
