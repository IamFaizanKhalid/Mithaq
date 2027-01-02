# Mithaq — Architecture (v1)

Mithaq is an application-agnostic peer-to-peer connectivity platform. It owns
identity, contacts, discovery, connection management, transport selection,
application registration/availability, reachability on request, and
socket-equivalent virtual connections and a Kotlin-stdlib-only HTTP/1.1
client/server layer. It never interprets, stores, or
acknowledges application data.

## Modules

| Module | Public | Responsibility |
|---|---|---|
| `:sdk` | **yes** | AIDL contract, socket-equivalent client SDK, HTTP/1.1 client/server, API constants. Apache-2.0. |
| `:core` | no | Identity, contacts, discovery, transports, Noise sessions, virtual connections. |
| `:app` | no | Compose UI and the exported bound service. |

Applications depend only on `:sdk`. `:sdk` has no dependency on `:core`, and no
copyleft dependency. The SDK version is `1.0.2` (`mithaqSdkVersion` in
`gradle.properties`), published to Maven Central as
`io.github.iamfaizankhalid.mithaq:sdk:1.0.2`. The existing `1.0.0` artifact is
an abandoned pre-release.

## Implemented stack (v1)

```
UDP 47820   LanDiscovery (passive listener + bounded on-demand probe)
mDNS 5353   LanDiscovery (DNS-SD fallback when broadcast is blocked)
TCP 47821   TcpTransport (fallback to an ephemeral port)
Wi-Fi Direct WifiP2pTransport (group owner socket, same DuplexChannel)
Wi-Fi Aware WifiAwareTransport (NAN IPv6 data path, same DuplexChannel)
BLE L2CAP   BleTransport (advertised PSM, tag + display name)
Local AP    LocalHotspot (local-only hotspot, guest dials the host)
Iroh        IrohTransport (QUIC; direct or selected relays, mapped UDP port)
            → DuplexChannel
            → Noise_IK_25519_ChaChaPoly_BLAKE2s (prologue: MTHQ|v1|suite1|initiator|responder)
            → EncryptedFrameCodec (length-prefixed encrypted records)
            → PeerConnection (HELLO / AVAILABILITY / OPEN / OPEN_ACK / OPEN_REJECT / DATA / ACK / FIN / RST / ERROR)
            → MithaqEngine connection state and receive windows → AIDL
```

No socket or Noise type escapes a transport adapter. `MithaqEngine` is a
process-wide singleton shared by the UI and the bound service.

### Identity and restore

Mithaq follows a "phone number" model: a device has one stable identity that
is active on only one device at a time. There is no Mithaq-hosted server and
no root/device split.

- Each identity is an X25519 key pair (Noise static key) plus an Ed25519 key
  pair (signing key). `ContactID = base32(SHA-256(x25519PublicKey)[0..16])`,
  26 upper-case characters; the signing key is carried alongside it.
- `identity.json` is format version 1: the current X25519 private/public and
  Ed25519 private/public pairs plus `previousKeys`, complete old key pairs
  (X25519 and Ed25519 private/public), oldest first. An old pair is kept only
  while at least one unsynced contact still knows it as the local key to
  connect with; as soon as the last such contact syncs (or is removed), the
  old pair is deleted from memory and `identity.json` is rewritten without it.
  Legacy identity files that only have `previousPrivateKeys` (Noise private
  keys from older versions) still load; their old signing pair is not
  recoverable and the current signing pair is used as a fallback until the
  next restore.
- Backup stores the current identity pair, only the `previousKeys` pairs still
  needed by contacts not synced yet, and each contact's public key plus, for
  contacts not synced yet, the `knownLocalKeyId` of the local identity key
  pair last used to connect with that contact. Connections, endpoints,
  tickets and history are not backed up. Exporting prunes any old pair no
  contact still needs before sealing the file.
- Restoring an identity never makes the backed-up key active again.
  `Identity.successorOf(...)` generates a fresh X25519+Ed25519 pair and
  provisionally carries the backed-up identity and the live identity it
  replaces into `previousKeys`. Each restored or existing contact records
  which local key pair it already knows, and old pairs no contact needs are
  then pruned immediately. Each remaining old pair is deleted once the last
  contact that knew it has synced. A fresh backup can be restored to recover
  contacts and keys once; the backup file itself is marked restored (see
  below).
- Contacts are informed, not asked to confirm. The next handshake with a
  contact marked `awaitingMyRotation` uses the exact old local key pair that
  contact knows in the routing prefix, Noise prologue and Noise static key.
  The handshake payload announces the current X25519 and Ed25519 public keys.
  Because the Noise connection is authenticated by the old trusted key, the
  contact accepts the announced key, rekeys the contact record
  (`applyKeyChange`), clears stale endpoints/tickets, and shows a dismissible
  notice with old/new fingerprints plus a **"This wasn't X"** action that
  removes the contact. The restored device marks that contact synced
  (`awaitingMyRotation=false`, `knownLocalKeyId` updated to the current key).
  No signed rotation chain or tombstone is required.
- The same rule applies in the responder direction. A restored device accepts
  a dial made with an old local key pair for a contact that has not learned
  its new key yet, and announces its current keys in msg2. A peer that dials
  with the key it already trusted can adopt an announced new responder key
  from that response. Endpoint publication uses, per contact, the local key
  pair that contact knows, so unsynced contacts can still resolve the
  restored device until the handshake reaches them.
- A contact's old key stays stored only until the user dismisses the
  key-change notice. While stored it is never usable for a connection:
  `InboundIdentity` rejects any key listed in `previousKeys`, and
  `applyKeyChange` rejects rollback to a retired key or collision with another
  contact. Dismissing the notice deletes the old key(s) from that device.
- Invite codes (`MTHQ1.<base64url>`), pairing tickets, hotspot codes, LAN/mDNS
  cards and Bluetooth cards carry the current X25519 public key plus the
  Ed25519 signing key (`sign`). Adding a contact recomputes the ContactID and
  rejects a mismatch. A Bluetooth card from a restored peer may advertise its
  fresh key while the Noise handshake still pins the old stored key; the card
  is only accepted when it matches the authenticated handshake key or the
  announced new key.

### Noise payloads and identity changes

- Noise remains `Noise_IK_25519_ChaChaPoly_BLAKE2s`. The handshake payload is
  an `IdentityHandshake` envelope (version 2) carrying optional 32-byte
  current X25519 `publicKey` and Ed25519 `signingKey` fields. Empty or older
  payloads are treated as no announced key change.
- The dialer writes the ContactID of the local key pair the contact knows
  (the old ID while `awaitingMyRotation` is set), then Noise IK msg1 with the
  announced current keys. The responder resolves the prefix through current
  contacts or retired keys and tries the matching local key pair (the current
  pair and, for awaiting contacts, older pairs recorded for them) in the Noise
  prologue/static key. For a known contact, only the stored current static
  key authenticates a normal connection; a different static key is accepted
  only when it is announced in the payload of a handshake authenticated by the
  stored key. A key already in `previousKeys` is rejected as retired.
- LAN/BLE/Wi-Fi Direct/Wi-Fi Aware paths all converge on the same Noise
  handshake and identity checks.
- A responder that refuses a handshake names the reason: `KEY_MISMATCH`,
  `NOT_A_CONTACT`, `RETIRED_KEY`, `BLOCKED`, `RATE_LIMITED`, `REPLAY`, or
  `PROTOCOL_ERROR`. Rejections after msg1 decrypts (including identity checks)
  are carried inside Noise msg2 and authenticated by the responder's pinned
  key; only an undecryptable msg1 gets a plaintext length-prefixed hint frame.
  The dialer stops retrying and marks the contact "Not a contact" only for an
  explicit `KEY_MISMATCH` or `NOT_A_CONTACT`; `RETIRED_KEY` switches to the
  current local identity and retries instead, and timeouts or network errors
  remain ordinary retryable failures.
- After a key change, stale endpoints/tickets for the old device are cleared
  and live sessions exchange fresh endpoint tickets to repopulate them.
- A contact that is still marked `awaitingMyRotation` retries on the persisted
  `RotationSync` schedule (5m, 15m, 30m, hourly, then daily) until a handshake
  confirms it learned the new key. Both devices can restore from backup before
  either learns the other's new key: each still has its own old pair and the
  contact's old public key, so the old-key handshake completes and both sides
  announce and adopt the fresh keys.

### Backup and restore

- Backup bundles keep the v1 prefixes: `mithaq-key:v1:` (plain) and
  `mithaq-key:v1e:` (AES-GCM encrypted). A bundle is a manifest of four
  optional sections: Identity (current X25519 + Ed25519 keys, old full key
  pairs still needed by unsynced contacts, display name), Contacts (public
  keys, signing keys and labels, `knownLocalKeyId`/`awaitingMyRotation` for
  unsynced contacts, never runtime endpoints/tickets), Settings (Mithaq
  preferences, relays, servers, STUN choices, DHT bootstrap nodes and the per-app
  access policy: approved/revoked apps with approval timestamps) and Dependent app settings
  (opaque namespaced blobs).
- A password is mandatory when Identity is included and optional for
  contacts/settings-only bundles. Identity entries require all four keys
  (`sk`, `pk`, `ssk`, `spk`) and each previous pair requires all four keys;
  older backups that lack signing keys are rejected, while legacy backups
  with only `previousPrivateKeys` are migrated on load.
- Restoring contacts with identity keeps them active (`awaitingMyRotation`)
  and uses the old local key pair each contact knew (recorded in the backup,
  or the backed-up identity for contacts synced when the backup was made) on
  first contact. Restoring contacts without identity stores them as `unpaired`
  address-book entries (`approved=false`, `unpaired=true`, no signing
  key/endpoints) that are never dialled and must pair again. Restoring a
  contacts-only backup over existing unpaired entries upgrades them only when
  identity is also restored.
- After a successful restore the UI writes an encrypted `restored: true`
  marker (with `restoredAt`) back into the picked file, sealed with the same
  password. Selecting that file again decrypts it and blocks restore with
  an "already restored" error before any data is applied. If the file cannot
  be written back, the completion dialog tells the user to delete or move it.
  The marker is implemented by `IdentityBackup.markRestored` and enforced by
  `IdentityBackup.decode` (`AlreadyRestoredException`). Reading, decrypting,
  restoring and the marker write-back run off the UI thread while a
  non-dismissible progress dialog shows the current step ("Reading backup…",
  "Checking backup…", "Restoring backup…", "Finishing restore…").
- Restoring Settings replaces the app-access policy too, so approved apps
  (for example Najwa) stay approved without asking again, revoked apps stay
  blocked, and running app callbacks are told the restored state. Backups
  made before this field existed have no app-access section and clear
  approvals as before.
- `exportAppSettings`/`importAppSettings` remain reserved no-op hooks for
  dependent-app blobs; app access policy is part of Settings, while the v1
  backup/restore UI does not expose dependent-app settings until real blobs
  exist.
- "My devices" is deferred; if added later it will be a local set of
  separate identities, not one identity shared across devices.

### Discovery

- A passive UDP listener on 47820 answers probes. A device that has "Visible to
  nearby devices" on (default) answers any LAN peer with an unsigned identity
  card `{id, name, key, sign, port, kind}`. With it off, only known contacts are
  answered. `key` is the X25519 identity key and `sign` is the Ed25519 signing
  key; both are bound by the Noise handshake.
- IPv6 link-local multicast is probed and joined on every capable interface, so
  a dual-stack LAN works even when IPv4 broadcast is filtered. A global IPv6
  address is tried before IPv4 because it needs no NAT.
- Standard mDNS/DNS-SD (`_mithaq._tcp.local`, 224.0.0.251 and ff02::fb on 5353)
  is a second channel for access points that pass multicast but drop broadcast.
  The TXT record carries the same key-backed identity fields; the Noise
  handshake still authenticates the peer. mDNS answers are sent only while the
  device is visible, because the query carries no identity of the querier.
- The Mithaq UI sends one small announce probe every 3 s **only while the app is
  in the foreground**; there is still no background polling.
- Discovery is passive with respect to connections: it updates addresses and
  shows a contact as "Nearby", but opening the app or seeing a peer never dials
  a saved contact. A connection starts only when the user or a registered app
  asks for one.
- Cards are dropped unless `ContactID(key) == id`. Tapping Add pins the key and
  the observed endpoint and sends a connection request; the other side accepts
  the handshake only while it is visible, pins the same key, and asks its user
  before allowing the contact.
- A peer that is not yet a contact is accepted only while this device is
  visible. The Noise handshake proves the key; the request then needs a proof
  of work and explicit approval. Blocked contacts are always rejected.
  Already-added contacts are hidden from the Nearby list; they appear only
  under Contacts.
- A device never lists itself in Nearby: LAN cards from local addresses are
  ignored and BLE advertisements carrying the local tag are skipped, even when
  another installed Mithaq package on the same phone advertises a different
  identity. A peer found on both LAN and Bluetooth appears once; once a peer's
  IPv4 endpoint is recorded it is kept while the peer stays nearby, so an
  IPv4/IPv6 change does not resize or flicker the row.
- Manual add paths: scan a QR code containing an invite code (ZXing + CameraX,
  camera permission required, nothing is captured beyond the frame in memory),
  or type the last octet of a local IP (the subnet prefix is prefilled from the
  device's Wi-Fi IPv4 address). The IP path probes that host on UDP 47820 and
  adds the identity card it returns.
- The invite code remains for peers on another network or when visibility is off.
- Responses are authenticated by the Noise handshake, not by discovery.

### Iroh, relays and STUN network exposure

- Iroh is bound with the minimal preset and is on by default. It prefers
  direct paths (LAN, global IPv6 or a mapped port); Relay is only a fallback. The UDP port Iroh actually binds is requested from the router
  with PCP, NAT-PMP or UPnP and published as an external address, so it appears
  in the ticket; a failed mapping simply leaves the direct IPv6 path. Mappings
  are renewed before they expire and replaced when the router or WAN address
  changes. Mithaq does not enable Iroh's n0 DNS/pkarr address discovery by
  default: tickets are exchanged over Mithaq itself, so that discovery is
  redundant and its continuous background DNS/pkarr traffic would leave the
  device without a user action. **Iroh address discovery** is an opt-in toggle
  under Discovery (off by default) that shows a privacy confirmation before
  enabling: it continuously publishes this device's address and makes
  background lookups through Iroh's infrastructure. When on, the endpoint uses
  the n0 preset with default relays disabled (`presetN0DisableRelay`) while
  `relayMode` still applies only the explicitly selected relays.
- Relay is on by default as a fallback. Only the selected relay servers are
  used; unchecked servers are never probed or used. When the aps1 relay is
  selected it is staged as Iroh's only relay at bind, so a reachable aps1 is
  preferred over lower-latency alternatives. If aps1 has not become the home
  relay after a 5 s grace period, Mithaq rebinds with the other selected
  relays; network changes retry aps1 first. Turning Relay off leaves Iroh on
  direct paths only, but saved tickets and Fresh addresses (DHT) still try
  direct Iroh candidates. When Relay signaling is on, the selected relays only
  introduce the two devices so they can try a direct path; a relay-selected
  connection is kept open only while hole punching runs, and the Mithaq
  connection is not opened or read until a direct IP path is selected. A live path that
  later falls back to a relay is closed when Relay traffic is off. When Relay
  signaling is also off, the endpoint binds with relays disabled and dial
  targets carry direct addresses only. Relay signaling is on by default and
  is separate from Iroh address discovery: it does not publish or look up
  addresses through Iroh's public service. Built-in
  n0 relays are ordered nearest to Pakistan first (Singapore, Europe, US East,
  US West) and Asia Pacific plus Europe start selected. Iroh probes the
  selected set and homes on the lowest-latency relay. A running relay always
  keeps at least one server selected. Custom relays must be `https://` URLs.
- STUN is on by default and can be turned off in Settings. Requests carry no
  key or contact ID. Each binding uses a random transaction ID from an
  ephemeral UDP port; the server learns only the NAT mapping.

### Internet settings layout

- Settings > Connectivity has one **Internet** entry. The Internet screen is
  a menu with **Iroh**, **Pairing**, **STUN** and **DHT** entries. Each entry has a
  short description and a switch; tapping the row opens its sub-screen. The
  header back arrow and system back return to the Internet menu before closing
  it.
- **Iroh** contains the Iroh and TCP fallback switches, then **Discovery** and
  **Relay** sections.
- **Discovery** contains **Fresh addresses (DHT)** (on by default; turning it
  off shows a warning first) and **Iroh address discovery** (Iroh's n0
  DNS/pkarr discovery; off by default, with a privacy confirmation before
  enabling).
- **Relay** contains the Relay traffic switch, Relay signaling (on by
  default), the active relay, and the selectable relay server list.
- **Pairing** contains Rendezvous and the pairing server selector
  (`rendezvous.wisp.mooo.com` by default; custom `https://` servers can be
  added).
- **STUN** contains the STUN switch, the STUN server selector, and the last
  measurement result.
- **DHT** contains the Fresh addresses (DHT) switch and one unified node list
  (no built-in/custom split and no Automatic option) with a checkbox on each
  row, a remove button, and an add field. One or more nodes can be selected,
  at least one always stays selected, and only `router.bittorrent.com:6881`
  is selected by default; the other public routers start unselected. Removing
  the last selected node is rejected. Nodes accept host, `host:port`,
  `[ipv6]:port`, bare IPv6, or an optional `dht://`/`dht:` prefix; the default
  port is 6881. The persistent `mithaq_dht` store keeps the full node list and
  selected-node list, exports/imports with settings, and applies selection
  changes immediately by clearing the DhtClient bootstrap cache.

### Authenticated endpoint refresh (on by default)

- **Fresh addresses (DHT)** is on by default under Settings > Internet >
  DHT (also shown under Iroh > Discovery; `useEndpointRefresh`, included in
  settings export/import). Turning it off shows a warning and then stops
  publishing and lookups. It requires Iroh (not Relay), so it still publishes
  and looks up signed direct candidates while Relay is off, and lets a cold
  contact replace a stale ticket without waiting for an inbound session. No
  Mithaq server is involved and Iroh's n0 DNS/pkarr discovery stays off unless
  **Iroh address discovery** is separately enabled under Discovery.
- Transport is the public BitTorrent Mainline DHT (BEP 5 + BEP 44 mutable
  items). The initial node list contains the public bootstrap routers
  (`router.bittorrent.com`, `router.utorrent.com`, `dht.transmissionbt.com`,
  `dht.libtorrent.org`, `router.bitcomet.com`), with only
  `router.bittorrent.com` selected by default. The user can select any
  combination of nodes (at least one) and add or remove nodes. Queries are
  short-lived UDP requests from ephemeral sockets; there is no listening
  socket, routing table, background loop or periodic republish timer.
- **Pairwise target.** Both sides compute the X25519 shared secret from their
  identity keys and derive
  `salt = HMAC-SHA256(shared, "mithaq-endpoint-v1" || lowContactIdBytes || highContactIdBytes)` (lower/upper ordered by ContactID bytes).
  The DHT target is `SHA-1(publisherSigningKey || salt)`. The Ed25519 signing
  public key is the BEP 44 `k`; `seq` is the record's `issuedAt` in
  milliseconds; the signed BEP 44 value is the UTF-8 JSON record (bencoded
  value limited to 1000 bytes).
- **Signed record.** JSON fields `version=1`, `contactId`, `endpointId`,
  `relay` (optional), `relays`, `addrs` (direct Iroh addresses), `tcp`
  (public TCP fallback addresses), `issuedAt`, `expiresAt`, `signature`.
  `signature` is Ed25519 by the publisher's identity signing key over the
  domain-separated encoding `MTHQ-EP1` followed by all fields. Default TTL is
  12 minutes (max 30). Only signed reachability data is published; no app
  payload. [EndpointRecord.kt](../core/src/main/java/com/iamfaizankhalid/mithaq/core/endpoint/EndpointRecord.kt)
  trims excess extras so the record stays under the BEP 44 value limit.
- **Publishing.** When the option is on, the engine publishes for every
  approved, non-blocked, paired contact with a signing key. Events are engine
  start after Iroh is ready, network change/recovery after rebinding, relay
  selection/options changes, foreground, explicit connection opening and
  approval of a new contact. There is no timer and no background refresh.
  Publication is confirmed only when every eligible contact is stored by at
  least one DHT node or is already current in the publish cache. An
  unconfirmed attempt gets up to three retries with growing delays (30 s,
  60 s, 120 s) attached to the same trigger; a new trigger, shutdown switch,
  stop or disabling the option cancels it. A record older than its TTL is
  rejected by receivers until the next confirmed publish event.
- **On-demand lookup.** A DHT lookup runs only during an explicit connection
  attempt, after a 1.5 s head start for local/cached paths, and is cancelled if
  any other path wins. The lookup walks toward the target and accepts the
  highest-sequence BEP 44 item whose key hashes to the target, whose BEP 44
  signature and salt verify, and whose signed record matches the contact's
  current signing key and ContactID, is not future-dated beyond 5 minutes, and
  is not expired. A verified record's ticket (endpoint id, relay, relays,
  direct and TCP addresses) replaces the contact's saved ticket for this and
  later dials; any failure leaves the saved ticket untouched.
- **Dialling order and budget.** The saved ticket continues to dial in
  parallel. A fresh record dials its primary/direct candidates first and then
  the publisher's other selected relays within a 26 s budget (8 s per fallback
  relay). TCP fallback tries the saved ticket's public TCP addresses first; if
  those fail and the lookup is still running it waits up to 8 s for a fresh
  ticket and tries that once. A relayed live session still exchanges current
  tickets and lets Iroh upgrade to direct.
- **Diagnostics.** Successful lookups log
  `endpoint refresh: <name> record age=..s expiresIn=..s relay=.. relays=..
  addrs=.. tcp=.. nodes=.. <ms>ms`; rejections and no-record results log the
  reason while the saved ticket stays in use. The connection test also shows
  the last publish attempt's confirmation, counts and retry state.

### Pairing codes and rendezvous

- Rendezvous (`rendezvous.wisp.mooo.com`, shown as the pairing server in the
  Pairing section of Internet settings) exists only for first-time pairing
  with a 6-character code. It requires Iroh and carries no traffic after
  pairing; it is never used for endpoint lookup or background refresh.
  Turning it off keeps invite codes and direct connections working.
- A code is created only when the phone has a usable path for the other side:
  a selected relay when Relay is on, or a public direct address. Otherwise
  Mithaq explains that the other device cannot reach this phone yet.
- A legacy client that uploads the ticket as plain text is still accepted.
- Invite codes include the Iroh ticket when Iroh is on, giving server-free
  internet pairing.

### Bluetooth transport (no Wi-Fi)

- Used when there is no shared Wi-Fi and the peer is reachable by radio.
  No internet, account, or third-party service is involved.
- Each device opens an insecure LE L2CAP CoC listener and an insecure RFCOMM
  service, advertises its current PSM (or 0 when only RFCOMM is open) plus an
  8-byte tag of its identity key and its display name, and scans in short
  bursts so incoming connections stay reliable. Scanning is fast while the
  Mithaq window is visible or a dial is in progress; otherwise it runs for a
  couple of seconds a minute, which keeps a sleeping phone quiet.
- Advertising is **legacy-only**. Extended advertising moves the manufacturer
  data into an auxiliary packet, and some scanners (the Galaxy A07 among them)
  never fetch it, so the phone is invisible even at touching distance. The
  legacy payload is large enough for the PSM, tag, kind and a truncated name.
  Scans use **no hardware filters**: Samsung controllers exhaust their limited
  filter slots with system BLE apps and then silently block ours, so the
  callback checks the manufacturer id in software.
- The default is a medium TX power with a balanced 1M scan; **Higher power
  discovery** raises TX power and scans every PHY (coded included) so distant
  devices stay visible, falling back to the 1M scan when the chip rejects it.
  A sleeping phone advertises on a long interval and switches back when the
  screen is on.
- Dialing tries L2CAP first and falls back to the fixed RFCOMM service UUID
  when the CoC fails or was never advertised.
- Both sides exchange a signed-by-key identity card (`MTHQ-BT1` frame) before
  Noise; the card is accepted only if `ContactID(key) == id`, then the normal
  Noise IK handshake and `EncryptedFrameCodec` run unchanged.
- The advertisement is limited to 24 data bytes, so the name is truncated to
  13 UTF-8 bytes. The tag is what maps a sighting to a saved contact; BLE
  addresses rotate, so the freshest sighting for a tag is used when dialing.
  The advertised name is only a hint; the full name arrives over the
  authenticated connection.
- One tap on the visible peer sends a connection request; a saved contact
  connects only on an explicit user or app request. The UI labels the session
  "Bluetooth · direct" and shows the Bluetooth address.
- Permissions: `BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`, `BLUETOOTH_ADVERTISE`
  (Android 12+), with legacy `BLUETOOTH`/`BLUETOOTH_ADMIN` capped at API 30.
- With Wi-Fi, Wi-Fi Direct and Bluetooth all off, and Iroh off too, there is
  no radio or internet path.

### Wi-Fi Direct transport

- A single switch, on by default, allows Wi-Fi Direct without requiring a
  shared access point. The group owner opens the same TCP listener; both sides
  then run the ordinary Noise handshake and virtual connections.
- Group formation asks for a 5 GHz group when the phone supports it, and a
  6 GHz group on Android 16+ when supported, so the path avoids the crowded
  2.4 GHz band. Unsupported devices keep the framework's automatic choice.
- When the group comes up, multicast is joined on the new interface and a probe
  is sent, so discovery still works on chips that drop group broadcast.
- The transport is only dialed for an explicit request, like every other path,
  and the normal faster-path rule decides which link stays active.
- `removeGroup()` is device-scoped: it removes whichever Wi-Fi Direct group is
  current, including another app's. Mithaq records the exact network name and
  owner role of a group it formed during its own connect attempt, keeps that
  marker across process restarts, and removes a group only after a fresh
  framework snapshot matches it. A group merely joined or already present is
  never claimed, and a foreign or unverifiable group is left alone.

### Wi-Fi Aware transport

- Wi-Fi Aware (NAN) is tried before Wi-Fi Direct because it needs no shared
  access point and shows no system invitation. Peers publish their ContactID
  and TCP port in the NAN service record.
- A passphrase derived from the two contact ids creates the data path; the
  lower ContactID dials the other side's TCP port over the NAN IPv6 link. The
  Noise handshake still proves the contact identity.
- Hardware, permission or Wi-Fi absence only disables this path; the engine
  keeps using LAN, Bluetooth, Wi-Fi Direct and Iroh.

### Local hotspot (no shared network at all)

- Either phone can start Android's local-only hotspot from the Share screen.
  It never touches the internet and needs no access point.
- The share card carries the SSID, passphrase, host address and the ordinary
  identity fields in one QR code. The other phone scans it, joins the hotspot
  through `WifiNetworkSpecifier` (Android shows its normal one-tap approval,
  not the full network picker), dials the host, and sends the usual contact
  request.
- The guest process stays bound to the hotspot for a few minutes so the
  handshake and first connections can open, then returns to its normal network.
- The hotspot and Wi-Fi Direct compete for the same radio on phones without
  AP+STA concurrency. Starting a hotspot asks Mithaq to release its own
  recorded Wi-Fi Direct group and waits for the framework to confirm; a group
  belonging to another app is left alone. Android's `ERROR_INCOMPATIBLE_MODE`
  gets one retry after that release. While a hotspot is shared, Wi-Fi Direct
  and Wi-Fi Aware are skipped instead of tearing the user's hotspot down.

### Path upgrade and selection

- Public addresses are tried on every physical network the phone has, not just
  the default one. With Wi-Fi and mobile data both up, a peer's global IPv6
  candidate is dialed once over Wi-Fi and once over cellular, so a path that
  works only on one of them still succeeds. VPN interfaces are ignored because
  they hide the real interface.
- A session starts on whichever path answers first; every candidate runs in
  parallel (LAN, Bluetooth, direct/relayed Iroh, TCP fallback, and Wi-Fi Aware
  or Wi-Fi Direct when nothing else answered). The transport hierarchy then
  decides which live link carries traffic, so the first path to answer is not
  necessarily the one that stays active.
- Paths are ranked by speed and capability, not simply local-over-internet.
  With an application connection active the order is Wi-Fi (70) > Wi-Fi Aware
  (60) > Wi-Fi Direct (50) > direct Iroh (40) > TCP (30) > Relay (25) >
  Bluetooth (15). Without one, only Relay and Bluetooth trade places: Bluetooth (20)
  is preferred over spending relay bandwidth, while Iroh and TCP still outrank
  Bluetooth. Every LAN path outranks every internet path, so a peer on Iroh or
  Relay keeps looking for a shared Wi-Fi network or a P2P Wi-Fi link.
- Bluetooth is never allowed to supersede an active internet path while a
  connection is open, and a routed path may supersede an active Bluetooth link
  as soon as it is available. A warm relay and direct Iroh backup are kept
  while an internet connection runs so a route change becomes a rebind rather
  than a cold dial; `reviewStreamPaths` promotes the best warm standby after a
  connection has stayed open briefly.
- No active session is treated as final. Every slower local or internet link
  keeps probing for a shared Wi-Fi network (the only path above Wi-Fi Direct),
  and Wi-Fi Direct is tried for Bluetooth, Iroh and Relay sessions even without
  a fresh BLE sighting as long as the peer has not been seen on a shared LAN.
  If a shared network appears later, the Wi-Fi link upgrades over Wi-Fi Direct
  too. Only switching to plain Wi-Fi stops the LAN upgrade loop. Probes back
  off while the app is idle instead of dialing saved contacts.
- Between two links of the same transport the duplicate loser is always
  closed; the lexicographically smaller ContactID keeps its outbound
  connection. This prevents two simultaneous dials from leaving two active
  sessions or a same-transport standby fighting the winner.
- A connection is reopened by token across a path change, replaying every
  unacknowledged chunk and resending a pending FIN in order. A local failure
  (data gap, contact removal, revocation, shutdown switch, expired failover)
  resets the connection handle (`resetStreamHandle`), sending `RST` while a
  path is still alive so the matching connection fails on the other side
  instead of staying active.
  For internal UI diagnostics the connection-type hint reports `none` while
  any connection for the contact is unbound; it returns to direct or relayed
  only after the connection is attached to a live path. The public SDK does
  not expose transport type; path changes are transparent to applications.

### Authentication and session admission

- The dialer writes its 16-byte ContactID (or, while syncing after a restore,
  the old ContactID the peer knew), then Noise IK msg1 with an
  `IdentityHandshake` payload announcing the dialer's current public keys.
- The responder resolves the prefix through current contacts and retired
  keys. An unknown ContactID is accepted only while this device is visible; it
  later verifies the revealed static key against the key in the identity card.
  For a known contact, the stored static key authenticates the handshake; a
  different static key is accepted only when announced in the payload of a
  handshake authenticated by the stored key (a restore). A retired key is
  rejected. A changed signing key without an announced new identity key is
  rejected.
- Both sides check `ContactID(pubkey)` and the prologue IDs before `split()`.
- After `split()`, each side sends `HELLO` containing the handshake hash; a
  mismatch closes the connection. This is a cheap cross-check on top of the
  Noise transcript.
- Application frames are accepted only after the connection is adopted, and a
  new virtual connection is opened only for an approved app that is
  registered and listening.

### Contact requests and approval

- A user-initiated add stores the contact as `approved=false,
  pendingOutgoing=true` and sends an authenticated `CONTACT_REQUEST`.
- The recipient stores an inbound request as `approved=false, blocked=true,
  pendingIncoming=true` and shows it under "Connection requests" with
  **Allow** and **Block**. A local notification is posted when permission is
  granted.
- Nothing is shared before approval: `AVAILABILITY`, connection opens, and
  incoming connection requests are rejected while a contact is unapproved. The
  requester sees "Waiting for approval"; the recipient sees "Wants to
  connect". Contacts restored without identity are `unpaired` and rejected on
  inbound until they pair again.
- Unknown requesters must first solve an 18-bit SHA-256 proof of work issued
  in `CONTACT_CHALLENGE`; known identities skip the challenge. The solution
  is bound to the connection's nonce and must arrive within 10 s.
- `CONTACT_RESPONSE` carries `{approved, pending}`. A pending request closes
  the session after the answer; approval reconnects and both sides mark the
  contact allowed.
- Limits: one request per identity per 10 min, 3 per source host per 10 min,
  20 globally per hour, at most 8 pending requests, and a 4 KiB request
  payload cap. Pending requests that were never approved expire after 24 h.
- Approval can be delivered on the next connection if the requester was
  offline when the user tapped Allow; the approved side sends the decision
  when the session is adopted.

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
- At most 6 inbound handshakes run concurrently and at most 3 come from one
  source host; excess connections are closed before Noise. Unknown sessions
  that never send a contact request are closed after 12 s.
- Each connection accepts at most 1,000 frames/s; exceeding the window closes
  the connection. A contact is limited to 64 concurrent virtual connections.
- Rejections are logged and the socket is closed.

### Virtual connections

- Device IDs are host-like addresses; the calling package is an isolated
  namespace and numeric ports `1..65535` select an endpoint inside the peer
  application. A registered application opens individual ports with
  `listen(port)` and closes them with the returned `Closeable`; a port with no
  listener refuses new arrivals while existing connections stay alive,
  including across failover. Ports are routing metadata and remain opaque to
  Mithaq's payload handling.
- Stream IDs are per physical connection; the dialer uses odd IDs, the responder
  even IDs. `OPEN` carries `{appId, port u16, token}`, `OPEN_ACK`/`OPEN_REJECT`
  complete the open, `DATA` carries opaque bytes at a byte offset, `ACK` reports
  bytes consumed by the receiving application, and `FIN` closes one direction
  gracefully. `RST` aborts both directions and discards buffered bytes. A
  malformed or zero-port `OPEN` is rejected.
- Each connection is an ordered, duplicate-free byte stream with independent
  output and input shutdown. A sender blocks when its unacknowledged bytes
  reach the receiver's 256 KiB window; bytes are never silently dropped. The
  receiver acknowledges only bytes the application read or explicitly
  discarded, so an unread buffer back-pressures the writer.
- Unacknowledged chunks are retained for replay across a path change together
  with pending FIN/RST state. Half-closed directions survive failover; only
  after every path fails for the rebind window does the connection reset.
- A graceful local close delivers accepted writes and FIN; unread inbound data
  is acknowledged and discarded rather than turned into a reset.
- `AVAILABILITY` advertises approved app IDs that currently have at least one
  port open.
- Simultaneous dials are resolved deterministically: the better transport
  wins; between links of the same kind the lexicographically smaller
  ContactID keeps its outbound connection and the duplicate loser is closed on
  both sides.

### Application access

- A registered application starts as **pending**. Mithaq shows it in the Apps
  tab with an **Allow** action; until the user allows it, contact and identity
  calls are empty, `connect` is refused with `SecurityException`/error, incoming
  connections are rejected, and the app is not advertised in `AVAILABILITY`.
- Revoking an application resets its open connections and persists the denial.
  Allowing it again restores access and notifies the live callback.
- Approval is per app ID and is stored in Mithaq preferences. Apps are not
  granted access by merely binding to the service.
- While the universal shutdown switch is on, an approved app's service state is
  reported as `suspended` (`APP_STATE_SUSPENDED = 3`) and connections reset.

### Waking a background application

- An approved application may optionally declare a wake service in its
  manifest: an exported service guarded by Mithaq's
  `<mithaqPackage>.permission.ACCESS_SERVICE`, an intent filter for
  `com.iamfaizankhalid.mithaq.action.WAKE`, and string metadata
  `com.iamfaizankhalid.mithaq.WAKE_PORTS` listing comma-separated numeric ports.
  Mithaq's manifest declares the matching `<queries><intent>` so package
  visibility allows discovery. This is manifest-only; it changes neither the
  SDK API version 1 contract nor `Contact.apps` or `AVAILABILITY`.
- When a new incoming stream targets an approved app with no live listener on
  the port, Mithaq checks that declaration. If present, it accepts the stream
  and holds it unread: no inbound bytes are ACKed until the application opens
  the port, so the sender's normal receive window bounds buffering. Mithaq then
  explicitly binds the declared service component (no implicit intents).
- The wake service must verify the caller UID equals the installed Mithaq
  package before starting work. Mithaq sends one standard binder transaction
  (`IBinder.FIRST_CALL_TRANSACTION + 0x57`); a service that does not reply
  `true` is treated as refusing the wake. No AIDL interface is required. After
  verification, the service starts or binds its application process and opens
  the listening port(s); Mithaq releases the held stream only once the app is
  both registered and listening on the original port.
- At most one held stream exists per application and contact. Further streams
  for that pair, or from an app without a valid declaration or approval, are
  rejected as before (busy/no listener). Wake binds are rate-limited per
  application. A wake that does not register and listen within 15 seconds is
  reset toward the sender, as are held streams on stop, unregister, revocation
  or peer reset.
- The binding is kept while a held or live stream needs the application
  process and released once none remains, so the process can be reclaimed
  normally. Wake timeouts are capped by Android background-start and OEM
  restrictions: a force-stopped application cannot be woken by Mithaq itself,
  and incoming calls may fall back to a direct call-style notification when a
  background foreground-service start is refused. Mithaq reads only app ID,
  port and manifest metadata; it never inspects payload contents for wake
  decisions.

### Contacts and device details

- **Add contact** lists Nearby first, then other ways to add: a local IP
  address (subnet prefix prefilled), a 6-character pairing code, or an invite
  code. The QR scanner accepts invite codes, local-hotspot codes and identity
  QR codes. After a device is added on either phone, an optional contact step
  can keep it as its own contact, file it under an existing contact, give it a
  new contact name, or **Link phone contact** to attach a phonebook contact.
  Linking renames the contact to the phone contact name, stores the public key
  of every device in that contact on the phone contact as one custom data row
  per device (like several numbers on one contact), and imports its photo
  immediately. The device rows use a stable MIME type shared by debug and
  release builds, so they do not depend on the local app ID or identity.
  Syncing is additive: adding a device or merging devices after a restore adds
  missing rows without duplicating existing device IDs or deleting older
  identities, and moving a device leaves its row on the source phone contact.
  Explicitly linking a phone contact also imports any older identities already
  saved there and groups them under the linked Mithaq contact. Removing one
  device removes only that device's row; removing the final device of a Mithaq
  contact, rejecting its key change, or unlinking it removes every saved
  Mithaq device row from the linked phone contact while leaving the phone
  contact itself intact. Phone contacts not linked in Mithaq are never
  modified. New-contact saving is enabled whenever the name is non-blank,
  including the prefilled default name.
- While MithaqDrop is enabled, debug builds prefix their advertised and
  offer-card name with `(Debug) ` so a nearby release phone's Drop prompt,
  card, logs and saved contact clearly identify the debug app.
- **Contact and device details** show status, traffic, the last connected
  time, and live paths. Traffic is rendered as two muted grey monospace lines,
  `Up:` and `Down:`, with the byte totals right-aligned; when disconnected both
  values are `–`. When no path is live, the last connected path is shown with
  its real transport name (for example Wi-Fi, Bluetooth or Relay) marked
  `Closed`. The path is persisted with the contact without changing settings
  or updating the contact's `updatedAt` timestamp; legacy records that only
  kept an endpoint infer the transport name from a Bluetooth MAC or Wi-Fi
  address and never use a generic "Last path" label.
- **Phonebook sync** can import saved Mithaq device keys from phone contacts;
  all devices stored on one phone contact are grouped under that contact.
  Legacy single-identity rows and notes from older builds are readable and are
  replaced when their device is saved again. Restoring contacts merges their
  device keys into linked phone contacts without removing older rows, and
  contacts or identities not represented in Mithaq are left untouched. The
  photo sync selector supports Off, Phone to Mithaq, Mithaq to phone and
  Bi-directional. Unlinking a phone contact keeps both sides separate without
  deleting the phone contact, and removes all of its saved Mithaq device rows.

### Updates

- Settings has an Updates section after Backup and Restore: `Auto update
  checks` (Hourly, Daily, Weekly or Off; Hourly by default), `Auto-download
  updates` (on by default; shown only while automatic checks are not Off),
  `Check for updates now`, and `Share app logs` as its last row.
- Automatic checks are scheduled as a persisted `JobScheduler` job with a
  network constraint from `MithaqApplication`, using the selected interval
  (hourly, daily or weekly); Off cancels the job. It reads GitHub's latest
  release for `IamFaizanKhalid/Mithaq`, compares the release tag with
  `BuildConfig.VERSION_NAME` using numeric version comparison, and stays
  quiet when the repository has no published release (HTTP 404).
- Release builds produce per-ABI APKs named
  `Mithaq_vX.Y.Z_arm64-v8a.apk`, `Mithaq_vX.Y.Z_armeabi-v7a.apk` and
  `Mithaq_vX.Y.Z_x86_64.apk`, plus `Mithaq_vX.Y.Z_universal.apk`, via
  `scripts/build-release.sh` (`-PabiSplits=true`) into `build/release/`.
- When a newer release is available and both auto-download and automatic
  checks are enabled, Mithaq selects the asset matching the device's first
  supported ABI, otherwise the `_universal.apk` asset, otherwise the legacy
  `app-release.apk` asset (and falls back to the tag's `app-release.apk` URL
  when no matching asset is listed). The download goes through a validated
  `https://github.com/` asset URL; a redirecting GitHub download may land on
  GitHub's asset CDN. The archive is written to a temporary file under
  `cacheDir/update-downloads/`, capped at 200 MiB, checked as an APK with the
  expected package/version (release builds), then atomically renamed to
  `app-release.apk`. It is never installed silently.
  `REQUEST_INSTALL_PACKAGES` is declared only so the user's **Install** tap
  can open Android's package-installer confirmation; there is no
  `INSTALL_PACKAGES` permission, package-installer session, or background
  install.
- The downloaded APK is deleted when the installed app reaches that version,
  when the user selects **Skip this version**, or when a newer available
  release supersedes it. Startup also removes stale downloads, partial
  downloads and any legacy `filesDir/updates/` download, install preferences,
  the old install-reminder job (9002) and old "ready to install" state.
- With auto-download active, the prompt/notification waits until the download
  completes; if the download fails, the normal **Update available** prompt is
  shown so the release page remains usable. The prompt offers **Install**
  (opens Android's package-installer confirmation when the APK is ready, or
  the GitHub release page in the browser otherwise), the GitHub release
  description, **Later** (hides the prompt and asks again after four hours),
  and a small **Skip this version** action (never prompts for that release
  again and deletes its APK; a newer release still can). Background checks send one high-priority notification
  per prompt cycle when Mithaq is not in the foreground; tapping it opens
  Mithaq and shows the popup. Hourly checks do not repeat an unchanged
  notification. Opening Mithaq also triggers a check when the selected
  interval has elapsed since the last check and no prompt is already showing;
  Off disables automatic checks (the manual check still works).
- Update checks are independent of Mithaq's connection state: suspending
  connections does not disable checks, downloads, popups or notifications.
- Debug builds normally disable updates. For field testing, debug-only intent
  extras on `MainActivity` (`EXTRA_DEBUG_EMULATE_VERSION`, optionally
  `EXTRA_DEBUG_EMULATE_URL` and `EXTRA_DEBUG_EMULATE_APK_URL`; value `clear`
  removes emulation) inject an emulated newer release through the real
  check/download/prompt/notification pipeline without a GitHub API request.
  Release builds ignore the extras.
- Available version/release/tag/APK URL, downloaded APK version, skipped
  version, snooze deadline and notified state are persisted in
  `mithaq_updates`; "Later" clears the notified markers so one fresh
  notification can be sent after the snooze expires.
- Update checks, downloads, popup actions and skip/snooze choices are appended
  to the same seven-day app log shared by `Share app logs`.

### Universal shutdown switch

- The power icon beside the QR action is a persistent, process-wide switch
  stored in engine preferences as `connectionsSuspended` and exposed in
  `EngineSnapshot`. Tapping it while active shows a short confirmation; turning
  it on immediately closes every app connection and peer session, then cancels
  reconnect, reachability, rebind, rotation-sync, endpoint-publish, transport
  monitor, NAT/STUN and MithaqDrop jobs and stops LAN discovery, TCP/BLE/Wi-Fi
  Direct/Wi-Fi Aware listeners, Iroh/relays/DHT, NAT mappings, hotspot sharing
  and the MithaqDrop scan.
- While suspended, the engine and connection manager refuse reachability
  probes, dials, pairing codes, invite/hotspot joins, nearby adds, scans,
  diagnostics and app connections; app service state is `suspended` and
  reachability is reported unreachable. The UI keeps existing contacts and
  settings visible and shows a persistent "Connections suspended" banner plus a
  tinted top-bar icon.
- Suspending starts no network or radio operation and leaves identity, contacts,
  saved settings and device Wi-Fi/Bluetooth/VPN/security untouched. Tapping the
  icon again (or Resume on the banner) restarts the engine with the existing
  per-transport switches. A settings restore or clear preserves the current
  suspended flag instead of resuming connections as a side effect.

### Connection test diagnostics

The Connection test screen runs only when opened. Its **Activity** section is a
read-only view of signals the engine already gathers; these rows add no probes,
polling timers, background jobs or persistent counters.

- **Connection counters** record dial attempts, successes and failures per
  transport at each actual dial boundary. An Iroh dial starts as Iroh or relay
  based on the request and is reclassified once the selected path is known.
- **Transport bytes** count handshake, rejection, keepalive and app traffic at
  the transport streams already used by Noise and `PeerConnection`, attributed
  to the carrying transport. Iroh bytes follow the path selected at that moment,
  so traffic on an upgraded or fallback relay is attributed to Relay. Counters
  live only in memory and reset with the process.
- **Path changes** record a live link switching to another transport (including
  stream-triggered promotions) and separately count failovers where a warm
  standby takes over after the active link closes.
- **Reachability state** summarises approved contacts by current reachability
  and shows how many are in background-dial cooldown with the next retry wait.
- **Active paths** list the live transport mix, the active network route type
  from `ConnectivityManager` (Wi-Fi, mobile data, Ethernet, Bluetooth or VPN)
  and the relay name when a live link is currently relayed.
- **Endpoint publish** shows the last publish attempt: confirmed or unconfirmed,
  stored/skipped/failed contact counts, trigger reason, and whether the bounded
  retry is waiting, scheduled, or exhausted. It reads the same status the
  publishing job keeps.
- While the universal shutdown switch is on, the connection test reports every
  row as skipped and these counters are not consulted. The summary reports
  **All checks skipped** rather than passing; group and overall status
  aggregation are covered by app unit tests.
- The connection test performs no packet capture. A deeper call-media overhead
  capture is a post-v1 network-audit investigation, not a v1 requirement; see
  [`FUTURE.md`](FUTURE.md).

## AIDL contract (API version 1)

`IMithaqService` exposes application registration/approval state, this
device's identity (`getDeviceId()`, `getDeviceName()`), the approved contact
phonebook (`listContacts()`), reachability refresh/get, per-port listeners
(`listen(port)`, `closePort(port)`), and connection handle operations
`connect(deviceId, port, timeoutMs)`, `readConnection`, `writeConnection`,
`shutdownOutput`, `shutdownInput`, `closeConnection` and `available`. The
calling package identifies the application namespace; no app ID is supplied by
the caller, and ports are validated to `1..65535`. Operations that return data
plus status use the small `MithaqResult` parcelable. Contacts and devices are
returned as a filtered JSON phonebook containing only approved contacts:
`{id, name, devices: [{id, name, kind?}]}`. Pending, blocked,
removed, mismatched and unpaired entries and all internal endpoints,
diagnostics and transport types stay inside Mithaq.

API version 1 is the Mithaq v1 contract; see [`SCOPE.md`](SCOPE.md).
`getDeviceId()` and `getDeviceName()` return this device's own Mithaq identity;
contacts and devices are read from the filtered `listContacts()` phonebook. New
binder methods go only at the end of the interface, because transaction IDs
follow declaration order. Incompatible changes require a new API version, not
a v1 edit.

`IMithaqCallback` delivers service state, incoming connections (handle, device
ID and port), connection resets, approved-device reachability changes
(`onDeviceReachabilityChanged(deviceId, reachability)`) and public contact-book
changes (`onContactChanged(contactId)`). Application state is `0` registered,
`1` unavailable, `2` pending approval, or `3` suspended by the universal
shutdown switch. There is deliberately no transport-type callback or public
stream ID or name: path changes and repacketization are invisible to
applications. Callbacks run on binder threads and must not block.

The public SDK in `:sdk` maps this handle surface onto a blocking
socket-equivalent `Connection`: `deviceId` and `port` metadata, blocking
`read`/`write`/`flush`/`close`, `InputStream`/`OutputStream`, read timeout,
`shutdownOutput` (FIN awaiting EOF after buffered bytes) and `shutdownInput`
(discard inbound direction). `MithaqClient.bind()` automatically registers the
calling application, including outbound-only and HTTP-only clients; `register()`
re-registers after `unregister()` while the client stays bound, and `unbind()`
unregisters and closes ports and live connections. `deviceId()` and
`deviceName()` return this device's own identity; `contacts()` returns an
immutable `ContactBook` snapshot with `contact(id)`, `devices(contactId)`,
`device(deviceId)` and `contactForDevice(deviceId)` lookups, with reachability
kept separate. `listen(port) { connection -> ... }`
returns a `Closeable` for one port; `connect(deviceId, port, timeoutMs)` dials
one port on an approved device, and a port with no listener yields
`ConnectException`.
Errors follow standard Java meanings: `UnknownHostException` for unknown,
malformed, blocked or non-public device IDs; `ConnectException` when the peer
has no listener on that port; `NoRouteToHostException` when no path exists in
the connect window; `SocketTimeoutException` for connect or read timeouts;
`SocketException("Connection reset")` for peer RST, contact removal/block,
shutdown switch, revocation or exhausted failover;
`SocketException("Socket closed")` after local close;
`SocketException("Broken pipe")` on writes after reset or output shutdown;
plain EOF as `read() == -1`; and `SecurityException` when the calling app is
not approved or connections are suspended.

Unlike TCP, a transient physical path change does not break a Mithaq
connection: it resumes in place on another transport. TCP options such as
Nagle, keepalive tuning, SO_LINGER, urgent data and multicast are not modelled.

### SDK HTTP layer

`:sdk` includes a blocking HTTP/1.1 client and a single-port server built on
`MithaqClient`/`Connection`. `MithaqHttpUrl` parses
`mithaq://DEVICE_ID[:PORT][/path][?query]` with default port 80 and preserves
the device ID's case. The server handles one request per accepted connection
and always answers `Connection: close`; the client sends `Connection: close`
and uses a fresh Mithaq connection per request. Both support normal methods,
headers and status lines, `Content-Length` and chunked decoding (including
trailers), and bodies as `ByteArray`, `String` or `InputStream`. Requests and
responses are bounded by configurable header/body limits and read timeouts;
malformed, conflicting, folded, oversized or unsupported framing is rejected.
There is no TLS, HTTP/2, WebSocket, redirect, cookie or JSON handling. HTTP
classes accept an existing `MithaqClient` so applications can mix raw
connections, servers and HTTP clients under one package registration; context
constructors own and bind a client for HTTP-only applications. No new network
probes, background jobs, polling timers or persistent stores are introduced.

## v1 status

Mithaq v1 is scoped in [`SCOPE.md`](SCOPE.md). The working stack is: identity with
Ed25519 signing, selective backup/restore with old keys kept only for unsynced
contacts, unpaired contacts and unsynced-contact key tracking, invite codes,
contact
exchange, on-demand LAN discovery over broadcast, IPv6 multicast and mDNS,
authenticated Noise sessions with post-restore key announcement payloads,
reachability, app registration, availability broadcast, virtual connections,
Bluetooth L2CAP with RFCOMM fallback and long-range scanning, Wi-Fi Aware,
Wi-Fi Direct on a preferred high band, a local-only hotspot joined by QR,
Iroh internet paths with optional relays and a mapped UDP port, signed
endpoint refresh over the public DHT, automatic path upgrade and relay-free
direct connections when Relay traffic is off, contact-request approval with
proof of work and rate limits, MithaqDrop over BLE, and the Mithaq UI
(identity, contacts, requests, discovery, registered apps, settings,
diagnostics, activity log).

Future tasks are explicitly out of v1 scope: My devices, multi-hop routing
across non-adjacent peers, persistent availability sync across restarts,
per-app connection quotas, per-app network permissions, dependent-app settings
blobs, NFC MithaqDrop, and Mithaq Find. See [`FUTURE.md`](FUTURE.md) and
[`IDEAS.md`](IDEAS.md).
