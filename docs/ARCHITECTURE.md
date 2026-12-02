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
BLE L2CAP   BleTransport (advertised PSM, tag + display name)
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

- A passive UDP listener on 47820 answers probes. A device that has "Visible to
  nearby devices" on (default) answers any LAN peer with an unsigned identity
  card `{id, name, key, port}`. With it off, only known contacts are answered.
- The Mithaq UI sends one small announce probe every 3 s **only while the app is
  in the foreground**; there is still no background polling.
- Discovery is passive with respect to connections: it updates addresses and
  shows a contact as "Nearby", but opening the app or seeing a peer never dials
  a saved contact. A connection starts only when the user or a registered app
  asks for one.
- Cards are dropped unless `ContactID(key) == id`. Tapping Add pins the key and
  the observed endpoint; the other side accepts the incoming Noise handshake
  only from a peer in its current nearby cache and pins the same key, so one
  tap on one device completes mutual pairing.
- Automatic pairing is limited to peers that (a) announced within the 20 s
  nearby window and (b) are dialing while this device is visible. Blocked
  contacts are always rejected. Already-added contacts are hidden from the
  Nearby list; they appear only under Contacts.
- Manual add paths: scan a QR code containing an invite code (ZXing + CameraX,
  camera permission required, nothing is captured beyond the frame in memory),
  or type the last octet of a local IP (the subnet prefix is prefilled from the
  device's Wi-Fi IPv4 address). The IP path probes that host on UDP 47820 and
  adds the identity card it returns.
- The invite code remains for peers on another network or when visibility is off.
- Responses are authenticated by the Noise handshake, not by discovery.

### Bluetooth transport (no Wi-Fi)

- Used when there is no shared Wi-Fi and the peer is reachable by radio.
  No internet, account, or third-party service is involved.
- Each device opens an insecure LE L2CAP CoC listener, advertises its current
  PSM plus an 8-byte tag of its identity key and its display name, and scans in
  short bursts so incoming connections stay reliable.
- Both sides exchange a signed-by-key identity card (`MTHQ-BT1` frame) before
  Noise; the card is accepted only if `ContactID(key) == id`, then the normal
  Noise IK handshake and `EncryptedFrameCodec` run unchanged.
- Advertisement data is limited to 24 bytes, so the display name is truncated
  to 14 UTF-8 bytes. The tag is what maps a sighting to a saved contact; BLE
  addresses rotate, so the freshest sighting for a tag is used when dialing.
- One tap on the visible peer pairs and connects; a saved contact connects
  automatically when no Wi-Fi path works. The UI labels the session
  "Bluetooth · direct" and shows the Bluetooth address.
- Permissions: `BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`, `BLUETOOTH_ADVERTISE`
  (Android 12+), with legacy `BLUETOOTH`/`BLUETOOTH_ADMIN` capped at API 30.
- With both Wi-Fi and Bluetooth off there is no physical radio path; Mithaq
  does not fall back to a cloud relay.

### Path upgrade and selection

- A session starts on whichever path is available. When a Bluetooth session is
  adopted, the peer with the lexicographically smaller ContactID probes the LAN
  for the same contact and dials TCP; only one side dials, so no duplicate
  connection is created. The Wi-Fi session supersedes the Bluetooth session on
  both sides, and only the faster path remains active.
- The upgrade waits until no application stream is open, so a send that is in
  progress is not cut off. If the contact is not on a shared LAN yet, the
  Bluetooth session stays usable and the probe is retried with backoff up to
  60 s.
- A faster transport always wins over a slower one. Between two links of the
  same kind, the lexicographically smaller ContactID keeps its outbound
  connection. This prevents two simultaneous dials from leaving two sessions.
- If the Wi-Fi path cannot be established, the Bluetooth path remains. There is
  no background dialing to saved contacts; upgrades only run while a session
  created by the user or an app is alive.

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
- Simultaneous dials are resolved deterministically: a faster transport wins;
  between links of the same kind the lexicographically smaller ContactID keeps
  its outbound connection and the other side closes its outbound.

## AIDL contract (API version 2)

`IMithaqService` exposes identity/profile, invite codes, contact add/remove/
block/list, on-demand scan/list, nearby visibility and one-tap add, reachability
request/get, and stream open/write/read/close. Lists and contact views are JSON
arrays so the surface stays stable while fields are added. API version is 3.

`IMithaqCallback` delivers service state, incoming streams, stream closure and
contact reachability changes. Callbacks run on binder threads and must not
block.

## M1 status

Working: identity and invite codes, contact exchange, on-demand LAN discovery,
authenticated Noise sessions, reachability, app registration, availability
broadcast, virtual streams, Bluetooth LE pairing/transport, automatic
Bluetooth-to-Wi-Fi path upgrade, and the Mithaq UI (identity, contacts,
discovery, registered apps, activity log).

Not yet: Bluetooth RFCOMM, Wi-Fi Direct, routing across non-adjacent peers,
persistent availability sync across restarts, and per-app stream quotas.
