# Mithaq v1 scope and API contract

**Status:** scope locked; API version 1 frozen.

Mithaq v1 is the first release of the application-agnostic peer-to-peer
connectivity platform. Its job is to let an approved Android application reach
an approved contact over the best available path and exchange opaque byte
streams. Mithaq never parses, stores, or retains application payloads.

## In scope

- Identity: X25519 Noise key plus Ed25519 signing key, post-restore key
  announcement over old-key handshakes, old keys deleted once no unsynced
  contact needs them, and the v1 selective backup/restore format with
  already-restored backup protection.
- Contacts: authenticated connection requests, explicit approval, blocking,
  proof of work, rate limits, pending-request expiry, and unpaired restored
  address-book entries.
- Discovery: LAN UDP broadcast, IPv6 multicast, mDNS, BLE sightings, Wi-Fi
  Direct, Wi-Fi Aware, local-only hotspot QR, invite codes, Iroh tickets, and
  on-demand signed endpoint refresh over the public BitTorrent DHT.
- Transports: LAN TCP/UDP, Bluetooth LE L2CAP with RFCOMM fallback, Wi-Fi
  Direct, Wi-Fi Aware, Iroh direct, selected Iroh relays, and TCP fallback.
- Path selection: parallel candidate dials, transport ranking, live path
  upgrade and failover, duplicate-session resolution, and the relay-free
  direct-connect policy when Relay traffic is off.
- Relay policy: user-selected relays only, aps1 preference when selected,
  Relay signaling separate from Relay traffic, and rejection of relayed Mithaq
  traffic when Relay is off.
- Sessions and connections: Noise IK authentication, post-restore key
  announcement payloads, replay protection, handshake and frame rate limits,
  ordered byte streams with receiver-window back-pressure, per-direction FIN
  and explicit RST, and connection reopen across path changes.
- Applications: registration, per-app approval, per-port listeners
  (`1..65535`), availability broadcast, registered/pending/unavailable/suspended
  app states, reachability callbacks, socket-equivalent connection semantics,
  handle ownership checks, and an SDK-native HTTP/1.1 client/server layer.
  Public contacts are approved-only `Contact -> Device` entries.
- UI: identity, contacts and requests, apps, discovery, diagnostics,
  Internet/relay/discovery/STUN/pairing settings, MithaqDrop over BLE, a
  persistent universal shutdown switch that suspends all connection
  operations without changing identity, contacts, settings, or phone radios,
  and an Updates section with automatic GitHub release checks, manual check,
  and app log sharing.
- Backup/restore: identity, contacts, Mithaq settings, and per-app access
  policy (approved/revoked apps with approval times).
- Updates: auto update checks are configurable from Hourly, Daily, Weekly and
  Off (Hourly by default), with **Auto-download updates** on by default and
  available only while checks are not Off. A persisted JobScheduler job
  compares `https://github.com/IamFaizanKhalid/Mithaq`'s latest release with
  the running version at the selected interval, and opening Mithaq also
  checks once that interval has elapsed when no update popup is already
  showing; Off disables automatic checks while the manual check remains
  available. When auto-download is active, Mithaq fetches the release's APK
  for the device ABI (or its universal APK, or legacy `app-release.apk`) in
  the background into its app cache, validates and stores it, and then shows an **Update ready to install** popup whenever
  Mithaq is opened or one high-priority notification when Mithaq is in the
  background; if the download fails, the normal **Update available** prompt
  is used. The popup offers **Install** (opens Android's package-installer
  confirmation when the APK is downloaded, otherwise the GitHub release page
  in the browser), displays the release description from GitHub in the update
  prompt, **Later** (hides the popup and asks again after four hours), and a
  small **Skip this version** action (never prompts or notifies for that
  version again and deletes its APK; a newer release still can).
  `REQUEST_INSTALL_PACKAGES` is declared solely to let the user's Install
  action open the system installer; Mithaq never installs silently and holds
  no `INSTALL_PACKAGES` permission. Downloaded APKs are deleted when the
  installed app reaches that version, when the version is skipped, or when a
  newer release supersedes them; legacy downloads are removed on startup.
  Background checks do not repeat an unchanged notification for the same
  prompt cycle. Update checks and downloads are independent of the universal
  connection-suspension switch.

## Out of scope for v1

These are future tasks, not missing v1 requirements:

- Per-app network permissions (Wi-Fi network, mobile data, internet scopes).
- **My devices** device set and roster sync.
- Multi-hop routing across non-adjacent peers.
- Persistent availability sync across restarts.
- Per-app connection quotas.
- Dependent-app settings export/import. The backup format keeps the section
  reserved, but v1 does not expose it in the UI because no dependent app
  settings blobs exist yet. Mithaq's own per-app access policy is included in
  Settings and is backed up/restored.
- NFC MithaqDrop, Mithaq Find, PEX, ISP-local discovery, cellular sidelink, or
  domestic-path research.

There is no legacy migration for v1: identity, backup, and API version 1 are
the only supported formats.

## API freeze

- `IMithaqService`, `IMithaqCallback`, `MithaqResult`, `MithaqSdk`, and the
  AIDL client helper are the v1 public contract at API version 1.
  `MithaqSdk.API_VERSION` remains `1`. The pre-release `1.0.0` test Maven
  publish predates the socket-equivalent and numeric-port redesign; no shipped
  client depends on the old stream methods.
- The public surface is socket-equivalent: device IDs are addresses, the
  calling package is an isolated namespace, and numeric ports `1..65535`
  select endpoints inside the peer application. `MithaqClient.listen(port)`
  opens one port at a time (returning a `Closeable`), `connect(deviceId, port,
  timeoutMs)` dials a port, and an accepted `Connection` exposes `deviceId` and
  `port`. `Connection` remains an ordered, duplicate-free byte stream with
  blocking `read`/`write`/`flush`/`close`, `InputStream`/`OutputStream`, read
  timeout, real `shutdownOutput` (FIN) and `shutdownInput` (discard). Errors use
  standard Java socket exceptions; no listener on a port refuses the open.
  `protocolVersion`, `discoverable`, `streamId`, `streamName`, raw contact JSON
  and direct/relayed transport hints are not part of the public SDK.
- `MithaqClient.deviceId()` and `deviceName()` return this device's own Mithaq
  identity. `contacts()` returns an immutable `ContactBook` snapshot with
  `contact(id)`, `devices(contactId)`, `device(deviceId)` and
  `contactForDevice(deviceId)` lookups. Device reachability is separate:
  `reachability(deviceId)` is a cached read, `refreshReachability(deviceId)`
  triggers a probe and returns current state, and
  `onDeviceReachabilityChanged(deviceId, reachability)` pushes changes.
  Contact-book additions, changes and removals use
  `onContactChanged(contactId)`.
- `MithaqClient.bind()` automatically registers the calling application, so
  outbound-only and HTTP-only applications receive state, device and contact
  callbacks without opening a listener. `MithaqClient.register()`
  re-registers after `unregister()` while the client remains bound.
  `unbind()` unregisters the application and closes its ports and live
  connections.
- The SDK also provides a Kotlin-stdlib-only HTTP/1.1 client and server over
  those Mithaq connections: `mithaq://DEVICE_ID[:PORT]/path?query` (default port
  80), normal HTTP methods, headers/status, `Content-Length` and chunked
  decoding, bounded bodies exposed as `InputStream`/`String`/`ByteArray`, one
  request per connection, and strict header/body limits and timeouts. TLS,
  HTTP/2, WebSockets, redirects, cookies and a JSON parser are deliberately not
  included. The HTTP layer accepts a shared `MithaqClient` or owns/binds its
  own.
- Public contacts are approved only and grouped as `Contact(id, name,
  devices)` with `Device(id, name, kind?, available)`. Pending, blocked,
  removed, mismatched and unpaired entries and all endpoints/diagnostics stay
  in Mithaq's UI.
- New binder methods go only at the end of the interface. Methods are never
  reordered or inserted earlier, because binder transaction codes follow
  declaration order.
- JSON contact entries may gain new fields; existing field names and meanings
  stay stable. The internal diagnostics connection-type hint remains
  `none`/`direct`/`relayed` and is not exposed through the public SDK.
- The SDK version is `1.0.2`, configured by `mithaqSdkVersion` in the root
  `gradle.properties`, and is published to Maven Central; `1.0.0` is the
  abandoned pre-release. The app release version is `1.0.2` with
  `versionCode` 3.
  Release builds keep the release application ID and service address; debug
  builds use the separate `.debug` application ID, permission and service
  action, and debug builds do not check for GitHub updates.
- Any incompatible change after this point requires a new API version and a
  versioned contract; it is not a v1 change.

