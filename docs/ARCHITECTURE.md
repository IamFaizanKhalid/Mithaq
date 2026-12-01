# Mithaq — Architecture (M0)

Mithaq is an application-agnostic peer-to-peer connectivity platform. It owns
identity, contacts, discovery, connection management, transport selection,
application registration/availability, reachability on request, and generic
virtual streams. It never interprets, stores, or acknowledges application data.

## Modules

| Module | Public | Responsibility |
|---|---|---|
| `:sdk` | **yes** | AIDL contract, parcelables, client helpers. Apache-2.0. |
| `:core` | no | Identity, contacts, discovery, transports, Noise sessions, sync, routing. |
| `:app` | no | Compose UI and the exported bound service. |

Applications depend only on `:sdk`. `:sdk` has no dependency on `:core`, and no
copyleft dependency.

## Transport stack (planned)

```
DiscoverySource (UDP beacon / BT inquiry)  →  PeerAnnouncement
ConnectionPlanner → Transport (LAN TCP, RFCOMM) → DuplexChannel
DuplexChannel → Noise_IK_25519_ChaChaPoly_BLAKE2s → FrameCodec
FrameCodec → Sync / CONNECT / stream multiplexing → app sockets (PFD)
```

`NoiseSession`, framing and multiplexing only see `DuplexChannel`; no socket or
Bluetooth type escapes a transport adapter.

### Noise provenance

| Field | Value |
|---|---|
| Artifact | `org.signal.forks:noise-java:0.1.1` |
| Upstream | `github.com/signalapp/noise-java` (fork of `rweather/noise-java`) |
| Tag / commit | `noise-java-0.1.1` / `9ba25253c93ca3b0ea993efac2e3521e4a98ae33` |
| Licence | MIT |
| Test vectors | 480 official vectors incl. `Noise_IK_25519_ChaChaPoly_BLAKE2s` |
| Maintenance | Last commit 2024-02-29; dormant, pinned and vector-tested |

### Prologue

```
"MTHQ" | 0x01 (protocol) | 0x01 (suite) | initiatorContactId[16] | responderContactId[16]
```

Fixed width and explicit role ordering. Initiator is the dialing side.

### Authentication

- Initiator sets the stored contact key as the Noise remote static.
- Responder maps the revealed static key to a stored, non-blocked contact.
- Both verify `ContactID(pubkey)` and the prologue IDs before `split()`.
- Application data is accepted only after `CONNECT {appId, version, nonce}`
  authorization.

### Replay and duplicate policy

Noise nonces protect frames **within** a session; they do not prevent replay of
an entire handshake message.

- msg1 hash cache: full 10-minute window, **no early eviction**. The cache holds
  1,024 unexpired hashes; with the rate limit below, at most 300 handshakes can
  arrive in a 10-minute window, so the window is never truncated. If the cache
  is nevertheless full of unexpired entries, new handshakes are rejected
  (`REPLAY_CACHE_FULL`) and existing sessions are unaffected.
- Per-source token bucket (5 handshakes/min per contact, 30/min global) checked
  before the Noise handshake, to stop cache exhaustion. Rejections are counted
  and logged; they do not allocate cache entries.
- msg1 carries encrypted `{initNonce, timestamp}`; msg2 carries `respNonce`.
  The initiator's first `CONNECT` must include `H(handshakeHash || respNonce)`.
- One active session per contact; duplicates get `BUSY` unless the existing
  session is idle/closed. Simultaneous dials are resolved by the session layer
  (same `handshakeHash`/contact tie-break) and the losing transport is closed.
- `getOrConnect()` is single-flight; `openStream()` is idempotent per
  `(contactId, appId, requestId)`.

## M0 status

Project skeleton, AIDL v1 stub, exported service with a `normal` permission, and
build/install verification only. No identity, discovery, transport, or sync code
exists yet.
