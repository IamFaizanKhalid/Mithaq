# Mithaq — Architecture (M1)

Mithaq is an application-agnostic peer-to-peer connectivity platform. It owns
identity, contacts, discovery, connection management, transport selection,
application registration/availability, reachability on request, and generic
virtual streams. It never interprets, stores, or acknowledges application data.

## Modules

| Module | Public | Responsibility |
|---|---|---|
| `:sdk` | **yes** | AIDL contract, client helper, API constants. Apache-2.0. |
| `:core` | no | Identity, contacts, discovery, transports, Noise sessions, streams. |
| `:app` | no | Compose UI and the exported bound service. |

Applications depend only on `:sdk`. `:sdk` has no dependency on `:core`, and no
copyleft dependency. The SDK is published as
`com.iamfaizankhalid.mithaq:sdk:0.2.0-m1`.

## Implemented stack (M1)

```
UDP 47820   LanDiscovery (passive listener + bounded on-demand probe)
TCP 47821   TcpTransport (fallback to an ephemeral port)
            → DuplexChannel
            → Noise_IK_25519_ChaChaPoly_BLAKE2s (prologue: MTHQ|v1|suite1|initiator|responder)
            → EncryptedFrameCodec (length-prefixed encrypted records)
            → PeerConnection (HELLO / AVAILABILITY / OPEN / OPEN_ACK / OPEN_REJECT / DATA / CLOSE / ERROR)
            → MithaqEngine stream buffers → AIDL
```

No socket or Noise type escapes a transport adapter. `MithaqEngine` is a
process-wide singleton shared by the UI and the bound service.

### Identity

- One long-lived X25519 key pair per installation (`identity.json`).
- `ContactID = base32(SHA-256(publicKey)[0..16])`, 26 upper-case characters.
- Invite codes (`MTHQ1.<base64url>`) carry `{v, id, name, key}`. Adding a contact
  recomputes the ContactID from the key and rejects a mismatch.

### Discovery

- A passive UDP listener on 47820 answers probes **only** from contacts already
  in the contact book; unknown peers learn nothing.
- A probe is sent only when a specific contact is needed or the user presses
  Scan. There is no background polling or periodic broadcast.
- Responses are authenticated later by the Noise handshake, not by discovery.

### Authentication and session admission

- The dialer writes its 16-byte ContactID, then Noise IK msg1.
- The responder maps the ContactID to a stored, non-blocked contact and later
  verifies the revealed static key against the stored key.
- Both sides check `ContactID(pubkey)` and the prologue IDs before `split()`.
- After `split()`, each side sends `HELLO` containing the handshake hash; a
  mismatch closes the connection. This is a cheap cross-check on top of the
  Noise transcript.
- Application frames are accepted only after the connection is adopted, and a
  virtual stream is opened only for a registered app ID.

### Replay and rate limiting

A recorded Noise msg1 cannot produce a usable session because the initiator's
ephemeral private key never leaves the device, but replaying it still costs the
responder one DH. Mithaq therefore rejects it cheaply:

- `ReplayGuard` keeps the **full 10-minute window** of msg1 hashes (capacity
  1,024) and never evicts an unexpired entry. If the unexpired set is full the
  handshake is refused with `REPLAY_CACHE_FULL`; existing sessions are
  unaffected.
- Token buckets: 5 inbound handshakes/min per contact, 30/min globally. The
  admission check runs immediately after the ContactID header, before any Noise
  work.
- Rejections are logged and the socket is closed.

### Virtual streams

- Stream IDs are per connection; the dialer uses odd IDs, the responder even
  IDs. `OPEN` carries `{appId, streamName}`, `OPEN_ACK`/`OPEN_REJECT` complete
  the open, `DATA` carries opaque bytes, `CLOSE` ends the stream.
- Each stream has a bounded (2 MiB) ordered buffer with back-pressure. Overflow
  closes the stream instead of growing without bound.
- `AVAILABILITY` advertises the registered app IDs to the peer.
- Simultaneous dials are resolved deterministically: the lexicographically
  smaller ContactID keeps its outbound connection; the other side closes its
  outbound and adopts the inbound one.

## AIDL contract (API version 2)

`IMithaqService` exposes identity/profile, invite codes, contact add/remove/
block/list, on-demand scan/list, reachability request/get, and stream
open/write/read/close. Lists and contact views are JSON arrays so the surface
stays stable while fields are added.

`IMithaqCallback` delivers service state, incoming streams, stream closure and
contact reachability changes. Callbacks run on binder threads and must not
block.

## M1 status

Working: identity and invite codes, contact exchange, on-demand LAN discovery,
authenticated Noise sessions, reachability, app registration, availability
broadcast, virtual streams, and the Mithaq UI (identity, contacts, discovery,
registered apps, activity log).

Not yet: Bluetooth RFCOMM, Wi-Fi Direct, routing across non-adjacent peers,
persistent availability sync across restarts, and per-app stream quotas.
