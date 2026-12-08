# Remote DAM API

The `com.dbeaver.datadam.dam.remote.api` module contains Remote DAM WebSocket contracts
and transport-independent messaging packages. A Remote DAM peer can be a Desktop application or a future Managed cluster.
Its session identifies the authenticated DAM transport scope, independently of any database connection.

Java package names are `com.dbeaver.datadam.dam.remote.api.*` and `com.dbeaver.messaging.*`.
See [Messaging](MESSAGING.md) for the neutral request/reply and typed RPC contracts.

## Session identity and handshake

On `/ws`, `hello` and `resume` carry the integer `protocolVersion: 1` (`DDRemoteDamProtocol.PROTOCOL_VERSION`)
in their payload. The server confirms it in `ready`. A missing or incompatible version closes the upgraded socket
with code `1002` (`PROTOCOL_ERROR`) before registration or resume. Desktop does not accept `ready` without the
expected version. Application messages do not repeat the protocol version.

`DDRemoteDamHandshakeRequest` holds `hello` metadata: `appDeploymentId`, `appInstanceId`, `workspaceId`,
`clientDamId`, `product`, and the product `version`, in that constructor order. All six fields are mandatory.
An optional seventh field, `suggestedName`, proposes an initial display name. The six-argument constructor and
requests without this field remain supported; null means no suggestion and is omitted from encoded requests.
When supplied, the name uses the same normalization and 256-Unicode-code-point limit as Account renames;
blank, non-string, and oversized values are rejected.
`DDRemoteDamHandshakeResponse` returns the assigned `damSessionId` and `DDRemoteDamSettings`, containing immutable
`account` and `dam` string maps. Its required `accountId` is verified by the server.
The optional `authenticationRefresh` flag advertises in-place token renewal.
The desktop applies the settings snapshot before registering settings-dependent services and registers
`service.desktop.DDRemoteDamSettingsService` (`dbeaver.dam.settings`) for subsequent complete snapshots. A missing
settings field from an older broker produces empty maps; MCP remains disabled until explicitly enabled for the DAM.
Setting keys are declared in `DDRemoteDamSettingKeys`. Settings reads and writes use Account GraphQL.
DBeaver sends `hello` to start a session, `resume` to reconnect to a session,
and `authenticate` to renew the access token on an open connection. The server replies to `hello` or `resume` with
`ready`. Messages have `type` and an object `payload`. Topic messages also carry `topic` and may use any nonblank type,
including the control type names. Direct application messages omit `topic` and cannot use a control type name.

DBeaver includes the permanent `damSecret` in `hello` and reuses it for the same Dam in subsequent `hello` and `resume`
requests. `DDRemoteDamSecret` represents 32 random bytes encoded as canonical unpadded URL-safe Base64.
`encodeHandshakeRequest(metadata, damSecret)` adds the credential to `hello`, and `decodeRegistrationRequest` returns
`DDRemoteDamRegistrationRequest.Hello` for that frame. The metadata-only encoder and registration decoder still accept
versioned frames without `damSecret`; `decodeHandshakeRequest` returns only metadata regardless of the credential field.
The server requires the credential and uses the authenticated account and user to find the caller's Dam.
An existing registration requires the same credential. `ready` never includes a secret.

The server closes a rejected `hello` before `ready` with WebSocket code `4412` (`DAM_REGISTRATION_REJECTED`) when the
Dam credential is missing or the caller's existing registration does not accept it. The code does not distinguish
these cases.

If registration of a new Dam exceeds the account limit, the server closes the connection before `ready` with
WebSocket code `4409` (`REGISTRATION_LIMIT_EXCEEDED`) and a displayable reason. Clients should not automatically
retry this rejection.

`DDRemoteDamMessage` takes defensive payload snapshots.

`workspaceId` is required and must be a nonblank string of at most 256 UTF-16 units. Missing, null, blank, non-string,
and oversized values are rejected.

`clientDamId` is a required nonblank string of at most 2048 characters, using only the URL-safe Base64 alphabet
`[A-Za-z0-9_-]+`, without padding. The shared bound is `DDRemoteDamHandshakeRequest.MAX_CLIENT_DAM_ID_LENGTH`.
Missing, null, blank, non-string, oversized, and non-alphabet values are rejected; there is no fallback identifier.
Desktop generates this value as unpadded URL-safe Base64 of the UTF-8 bytes of
`workspaceId + ':' + lowercase hexadecimal MAC address`. Generation belongs to Desktop; the API and server treat the
encoded identifier as opaque and do not decode or interpret it.

A Dam is identified by the authenticated account and user together with `clientDamId`. Two users of the same account
on the same workspace get separate Dams even if they send the same `clientDamId`. The first authenticated registration
matching a legacy Dam with neither an owner nor a credential binds it to the caller and preserves its `damId`, name,
settings, and history.

Desktop reconnects and process restarts preserve the Dam identity for the same account, user, workspace, and MAC address.
`appInstanceId` identifies a process lifetime and changes when Desktop restarts. `damSessionId` identifies a session,
not an individual WebSocket connection. Each accepted `hello` creates a new session ID and cannot replace an open
session. Different application instances can have independent sessions for the same Dam.

### Reconnecting to a session

After `hello`, `ready` contains a new `damSessionId`. After a connection loss, DBeaver opens a new authenticated
WebSocket and sends `resume` (`DDRemoteDamRegistrationRequest.Resume`) with these required payload fields:

| Field | Meaning |
| --- | --- |
| `protocolVersion` | Protocol version offered for the new connection. |
| `damSessionId` | The ID returned in the initial `ready`. |
| `damSecret` | The permanent credential sent in `hello`. |

Remote Dam verifies the session owner's account and user and the permanent Dam credential before replacing the WebSocket.
Its `ready` response keeps the same `damSessionId`. The credential does not rotate, so a retry uses the same ID and secret.
The settled connection generation is nonsecret server-side state that tracks which connection owns the session.
It is never sent on the wire. A disconnected session can be resumed for five minutes.

Missing or malformed `resume` fields use close code `1007` (`BAD_DATA`). Owner or credential mismatches in a well-formed
request use `4410` (`RESUME_REJECTED`); DBeaver stops rather than automatically falling back to `hello`.
A temporary server failure (`1011`) allows retrying `resume` with backoff. On `4411` (`RESUME_EXPIRED`), the server
has verified the owner and credential, but the session has expired; DBeaver starts a new session with `hello` using
the same permanent credential. Reconnecting does not replay pending RPC calls.

`DDRemoteDamSessionInfo` contains the verified `accountId`, `appDeploymentId`, `appInstanceId`, `damSessionId`,
and the handshake settings snapshot. Transport identity includes the account and the three session identifiers;
updated settings do not replace a physical session.
`DDRemoteDamSession` adds `product` and `version` for registry presentation. All fields are nonblank strings.
Concurrent sessions may share deployment and instance IDs across different accounts, owners, or client Dam IDs.
Consumers must use `damSessionId` to distinguish transport sessions. Deployment ID, product, and version are
peer-supplied metadata, not authenticated identity or authorization claims; changing them does not create a new Dam.

## Persisted Dams and the Account API

The authenticated Account GraphQL API exposes lists, details, history, traffic, and display names for Dams owned
by the caller. These snapshots are distinct from live transport sessions used for messaging and RPC.

The public Account operations remain:

- `connectedRemoteDams`: the caller's registered Dams, including offline Dams.
- `connectedRemoteDam(damId)`: details and session history for an owned Dam using its technical UUID.
- `connectedRemoteDamByClientId(clientDamId)`: lookup by client ID within the authenticated account and owner.
- `renameConnectedRemoteDamByClientId(clientDamId, damName)`: update only the display name, returning updated metadata
  or null for a missing or foreign Dam, without creating a record.
- `connectedRemoteDamAccountTraffic`: cumulative traffic for the caller's Dams in the account, including per-Dam totals.
- `connectedRemoteDamTraffic(damId)`: Dam total and per-session counters, or null for a missing or foreign Dam.

Account derives both the account and owner from the authenticated user. Renaming requires ownership and `REMOTE_DAM_MANAGE`.
Names are normalized, limited to 256 Unicode code points, and do not need to be unique. Dams without a client ID
cannot be renamed. A lookup can return null until the DAM appears in the Account snapshot.

Registration persistence may apply `suggestedName` only when the stored name is unset or equals the stored
deployment ID. Other saved names are preserved.
Initial naming is part of registration and does not send a separate notification or require a follow-up request.
Later manual renames still use Account GraphQL. Servers without registration naming support may ignore the suggestion.

The shared models remain in this module: `DDRemoteDam`, `DDRemoteDamHistorySession`, `DDRemoteDamTraffic`,
`DDRemoteDamAccountTraffic`, and `DDRemoteDamTrafficDetails`. `DDRemoteDam` retains its nullable `damName`, shared name
validation, and constructor compatibility for unnamed records. These models do not imply a relay RPC contract.

- `damId` is the DAM's technical UUID, not `clientDamId`. `clientDamId` is null only for older records
  without that value; no replacement identity is generated for them.
- `product`, `version`, and `remoteAddress` describe the latest active session, or the latest session when all are offline.
  `remoteAddress` is the numeric IP address observed by the server's WebSocket session and is null when unavailable.
  It is not supplied by the peer handshake. The wire field names remain `product` and `version`.
- A DAM is `online` while the snapshot reports at least one active session. `damSessionId` identifies
  the latest active session while online and is null otherwise. This status does not guarantee that a send will succeed.
- `sessionCount` is the number of active sessions in the snapshot; `online` is exactly `sessionCount > 0`.
  `applications` contains unique product/version pairs as immutable `DDRemoteDam.Application` records, and `remoteAddresses`
  contains unique known IP addresses. Both immutable lists cover all stored sessions, including offline sessions.
- `firstConnectedAt` and `lastConnectedAt` describe the first and latest connection of the DAM identity.
  `lastDisconnectedAt` is nullable and includes known disconnects, supersession, or session expiry; it can
  describe a previous session while the DAM is online again. Timestamps are ISO-8601 instant strings on GraphQL and
  `Instant` values in Java.
- `DDRemoteDamHistorySession` describes one historical session. Deployment and instance IDs may be null for older records;
  no legacy values are fabricated. `connectedAt` is the connection instant. `endedAt` is null while online and otherwise
  is the effective close, supersession, or session-expiry instant. `durationSeconds` is a nonnegative whole-second duration
  from connection to the effective end, or to the snapshot time while online.
- Traffic counters are nonnegative 64-bit byte counts, cumulative for the returned scope.
  They count WebSocket frame bytes, including control frames and frame headers, but exclude HTTP upgrade, TLS, and
  lower-layer overhead. These statistics are for monitoring, not billing.
- Account snapshots can lag transport changes and live traffic; use the ready channel for messaging rather than treating
  these snapshots as transport readiness checks.

## Channels and request/reply

`DDRemoteDamChannel.getStatus()` returns immutable `DDRemoteDamChannelStatus` in `DISCONNECTED`, `CONNECTING`, `CONNECTED`,
or `CLOSED` state. Only `CONNECTED` carries `session()` information; `isReady()` tests readiness.
`observeState(observer)` delivers the current state and ordered changes without a snapshot/subscription race. Its returned
subscription closes only that observer. Initial notification can be synchronous; later callbacks run on the notifying
thread. Consumers derive connection transitions from these ordered state snapshots.

`DDRemoteDamRequestReplyTransport` adapts a scoped channel to `MessagingRequestReplyEndpoint<Map<String, Object>>`:

```java
var transport = DDRemoteDamRequestReplyTransport.forChannel(channel, "documents");
try (var requests = MessagingRequestReplyEndpoint.open(transport)) {
    var response = requests.request(payload);
}
```

Open a physical-channel endpoint after readiness. Opening while disconnected or closed fails without retaining
subscriptions. Endpoints can stay installed across reconnects, but pending calls fail at disconnection and are not replayed.
The peer installs `requests.handle(payload -> process(payload))`. Use distinct topics for independently handled services.
Requests carry the handler topic. Replies return without a topic on the same connection; the request/reply layer
matches them to pending calls by `requestId`.
Null responses represent successful completion without a value. This lower layer exposes protocol error codes without
application exception details; typed RPC adds its own diagnostics.

The bridge message type remains `datadam.requestreply.v1`. Its payload contains `requestId`, `type`, and either `data`
or `error`. Closing an endpoint removes its topic and direct subscriptions without closing a shared channel.

`request` blocks a worker or virtual thread. Ordinary sends confirm transport sending, not peer receipt or business
completion. Physical channels notify disconnection and fail pending calls.
Timeout or interruption can leave remote outcome unknown; requests and responses are never automatically retried.

The direct-channel adapter orders messages and disconnections through one bounded receiving mailbox. Source validation
and mailbox insertion share a lifecycle lock; callbacks run outside it. A newly visible source inserts its generation
boundary before its first message. Delayed observers read current status rather than reverting to an old source.
The mailbox holds 128 callbacks without an executor. Excess frames are dropped; disconnection takes priority over a full
batch. Listener failure closes the receiving routes.
The neutral endpoint owns no executor. Blocking handlers must stay off a serialized receiver needed for their replies.

## Stream frames

The stream format is part of protocol `v1`; there is no separate negotiation for streaming. The codec alone does
not connect a stream to a channel. Each JSON control omits `topic` and includes `transferId` (a UUID) in `payload`.

| Type | Other payload fields |
| --- | --- |
| `stream.start` | Optional `totalBytes`; omit it if the source length is unknown. |
| `stream.credit` | `limitOffset` and/or `receivedOffset`; at least one must be present. |
| `stream.end` | `bytesSent`, including zero for an empty stream. |
| `stream.error`, `stream.cancel` | None. |

The credit fields are exclusive byte positions measured from the start of the transfer. `limitOffset` permits bytes
before that position to be sent. `receivedOffset` acknowledges bytes before that position at the immediate receiver,
not at a destination beyond it. Both start at zero; omission means no update, not a reset. An acknowledgement alone
does not grant more credit.

Each chunk is one binary WebSocket message: a 16-byte UUID (most significant bits first), an 8-byte nonnegative
offset, then 1 to 32 KiB of raw data. The UUID and offset use big-endian byte order. The WebSocket message boundary
delimits the data; there is no Base64 or chunk count. Transfer state, routing, and credit enforcement sit above the
codec.

`DDRemoteDamStreams` holds the stream state of one connection. It routes frames by active `transferId` and limits
the number of incoming and outgoing transfers together. An incoming window is reserved against the connection's
receive budget before credit is granted. The reservation is kept until the last buffered byte is read after `END`,
or released immediately on failure, cancellation, or close. Frames that arrive after a transfer is removed
cannot recreate it. A data chunk for a removed transfer is dropped without releasing more credit. Outgoing frame
buffering remains the responsibility of the connection's writer.

`Incoming.read()` does not wait for data: zero means no progress, and `-1` means a valid `stream.end` was received
and the buffer is empty. A failed, cancelled, or prematurely closed transfer throws on read instead. Receiving a
chunk advances the acknowledgement but not the limit. Reading from the buffer can return a larger limit to send back.

Before reading a source, the caller checks `Outgoing.writableBytes()` for the maximum size of the next chunk.
The caller uses one producer and sends its chunks in order. Credit and acknowledgement updates are independent
and never move backwards. `Outgoing.end()` marks the end of the source; it neither waits for an acknowledgement
nor confirms that the destination consumed the data. The stream state does not send messages or run an executor.

To wait without polling, use `Incoming.whenReadable()` or `Outgoing.whenWritable()`. Readability means data or
a valid end is available to read. Writability returns a snapshot of the byte allowance, or zero once no more
bytes can be sent and only `end()` remains. An acknowledgement alone does not make a stream writable.
Failure, cancellation, and disconnect fail pending readiness instead of reporting a normal end. One consumer
or producer uses each handle; readiness does not reserve bytes. Continuations can run on the notifying thread
outside the connection state lock. Schedule blocking work on the caller's I/O executor.

## Typed RPC

Service contracts are grouped by their implementation side: `service.desktop` for Desktop and `service.web` for
the web server. `service.web.DDGatewayKeyService` reports whether an encrypted key bundle is configured and accepts
client-generated key material for registration; the recovery phrase stays on the client.
Registration returns a known outcome (`REGISTERED`, `ALREADY_EXISTS`, `INVALID_MATERIAL`, or `NOT_ALLOWED`);
communication failures still throw, since some leave it unknown whether the key was saved.

`com.dbeaver.messaging.rpc` supplies typed proxies and implementation registration independently of DataDam and WebSocket.
`DDRemoteDamRpcTransport` adapts request/reply to `MessagingRpcMessage<JsonElement>`. Application serialization is selected
through a codec, for example `new DDRemoteDamGsonRpcCodec(new Gson())`. The codec retains the application's Gson adapters
and naming policies except for `LocalDateTime` and `OffsetDateTime`: these types always use ISO-8601 on the RPC wire so
peers agree on their representation. It preserves declared generic types and handles each argument independently.
A varargs array is one argument; JSON null is a nullable payload. Each proxy and registration can use a different compatible codec.
Proxy timeout overloads accept `Duration`, without changing other proxies or the shared endpoint; the default is
30 seconds unless endpoint options specify otherwise.

```java
try (var rpc = MessagingRpcEndpoint.open(DDRemoteDamRpcTransport.forChannel(channel), codec);
     var registration = rpc.register("dam.projects", DamProjects.class, implementation)) {
    ServerDocuments documents = rpc.proxy("server.documents", ServerDocuments.class);
    serveApplication(documents);
}
```

An optional borrowed `requestExecutor` runs admitted incoming requests; otherwise the receiving thread runs them.
Responses and disconnects never use that executor. Application/platform owners must keep blocking handlers off WebSocket delivery.
The transport owns no execution service.

The developer's topic is the actual request topic. Routes open lazily and are locally reused, with no automatic service
prefix. Registering locally does not register a remote service. Arrange the intended receiver's subscription before
calling; local registration is not service discovery.

In Desktop, obtain the endpoint through `DDRemoteDamDesktopSessionService.getInstance().getRpc()` once the application
session is ready, and pass it to ordinary objects. Endpoint access does not start login or wait for readiness.
Register implementations at runtime and retain their registration handles until they
should stop accepting calls. Proxies need no separate close. The session owner owns the shared endpoint. Transient
reconnects retain endpoints and registrations; authentication identity changes and shutdown invalidate them. Replacing a
closed endpoint does not transfer registrations.

The inner envelope remains `protocol: "dbeaver.rpc.v2"`, `type`, and `data`, with `operation` on requests or a fixed `error`
code on failures. Request data is positional: `[]`, `[value]`, `[null]`, or `[value1, value2]`; varargs can be `[["a", "b"]]`.
Error `exception` is null or an object with string `type`, nullable `message`, string `stackTrace`, and boolean `truncated`.
Causes and suppressed exceptions are formatted remotely; no `Throwable` is serialized and application codecs are not used.
Each argument and response can be any JSON value, while the outer topic message remains an object. Existing correlation,
source validation, and authentication still apply. Malformed envelopes are ignored without exposing raw contents.

Desktop and Remote DAM currently limit each complete UTF-8 WebSocket message to 4 MiB, including the RPC envelope,
JSON, and Base64-encoded project ciphertext. This is not a 4 MiB raw-file limit: Base64 and framing reduce the
available space for file contents. Larger transfers need transparent transport chunking, which is not yet implemented.

Framing, snapshot copying, and outstanding sends are bounded to 128 operations without a waiting queue. Cancellation does
not release a send slot until its underlying operation finishes. Business contracts use ordinary synchronous methods;
`void` waits for completion. Failures become unchecked `MessagingRpcException`; remote handler/codec failures preserve
their codes and bounded `remoteException()` diagnostics, also exposed through a local diagnostic cause for logging.
Bounds are 256 UTF-16 units for type, 1,024 for message, and 8,192 for trace. `truncated` marks incomplete details; code-only
errors have null diagnostics. See [Messaging](MESSAGING.md) for contract shapes, concurrency, ownership, and timeout semantics.
