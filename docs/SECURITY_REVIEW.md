# Security review (2026-12-28)

This review covered the v1 threat model, release dependency graph, remote and
file parsers, backup/restore key handling and encryption, DHT records, and the
exported bound service. No new background work, probes, polling timers, or
persisted stores were added.

## Threat model

**Assets.** Identity private and signing keys; contact labels, public keys and
known-local-key history; app access policy; connection bytes; connection
reachability and transport metadata; backup files and passwords.

**Adversaries and boundaries.**

- **Local applications.** Any app can declare the normal
  `ACCESS_SERVICE` permission and bind the exported service. Registration
  alone grants nothing: the calling package comes from the Binder UID, and
  identity, contacts, reachability and connections are returned only after the
  user allows that app in Mithaq. Connection handles are checked against their
  recorded owner and current approval. Unapproved and revoked apps do not
  receive incoming connections or device/contact changes. Contact
  filtering is enforced in `MithaqService` and the engine's public phonebook.
  Service-state and connection-reset callbacks are still delivered for that
  app's own handles because they tell a pending, revoked or reset client why
  access ended. Public contacts and callbacks never expose pending, blocked,
  removed, mismatched or unpaired devices, endpoints, apps or diagnostics.
- **Network and peer attackers.** All Mithaq sessions use Noise IK
  (`Noise_IK_25519_ChaChaPoly_BLAKE2s` via `noise-java`) with the remote static
  key pinned from the contact book. The public keys and ContactID are checked
  to agree before a contact or hotspot invite is used. Replay of a first
  handshake message is rejected by a ten-minute hash cache and per-contact
  (5/min) and global (30/min) token buckets before handshake work starts.
  Handshake messages are capped at 4 KiB and encrypted frames at 512 KiB of
  payload. Payloads are opaque to Mithaq.
- **Malicious local input.** QR codes, invite codes, pairing tickets, hotspot
  codes, identity cards, backup files and copied relay/DHT/STUN settings are
  treated as untrusted input and handled by bounded parsers (see below).
- **Malicious DHT and rendezvous peers.** DHT records are accepted only after
  BEP 44 signature and target verification plus the signed endpoint-record
  checks (see below). The rendezvous service only exchanges opaque pairing
  tickets; Mithaq's traffic does not pass through it. Relay and STUN servers
  are contacted only when the user selects/enables them or a diagnostic runs.
- **Device/backup thief.** New identity backups are encrypted with a
  password-derived key and authenticated encryption.

**Accepted residual risks for v1.**

- The service permission is `normal`, so binding is not restricted to a
  signing-certificate allowlist. Data and connections remain gated by per-app user
  approval and UID/package registration. Apps sharing a Linux UID are treated
  as one package identity via `getPackagesForUid(uid).firstOrNull()`; Android
  requires packages sharing a UID to be signed by the same certificate.
- Legacy plaintext backup bundles (`mithaq-key:v1:`) remain readable for
  compatibility, and contacts/settings-only backups may be saved without a
  password. New backups containing identity keys always require a password.
  Users must still treat backup files as sensitive.
- Fresh-address metadata published to the public DHT (the pairwise target,
  issuance/expiry window, relay URLs, direct/TCP addresses and an endpoint ID)
  is visible to DHT nodes. It contains no app payload or contact display name.
  Relay/ticket metadata and connection timing are likewise visible to network
  observers. Mithaq does not add padding or cover traffic in v1.
- Bencode decoding tolerates non-canonical dictionary ordering, duplicate keys
  and trailing bytes for interoperability with lenient DHT nodes. This does
  not bypass authentication because BEP 44 verifies the signature over the
  parsed `salt`/`seq`/`v` and the target over the parsed key and salt.

## Dependency audit

Release runtime graphs were inspected with Gradle dependency reports.

- `:sdk` has only `kotlin-stdlib` at runtime (Apache-2.0), with no `:core`
  dependency and no copyleft code. `:core` adds `kotlinx-coroutines`
  (Apache-2.0), `noise-java` (MIT), and `iroh-android`/`iroh` (MIT or
  Apache-2.0), which brings `jna` (LGPL-2.1-or-later/Apache-2.0) and
  `annotations` (Apache-2.0). `:app` adds AndroidX/Compose/CameraX/activity/
  lifecycle/core (Apache-2.0) and `zxing:core` (Apache-2.0). No GPL/AGPL
  component is present; JNA is an unmodified transitive dependency of Iroh in
  the app runtime only. Unit-test-only `org.json` is not shipped.
- OSV queries on 2026-12-28 for the resolved versions of `noise-java`,
  `iroh`, `iroh-android`, `jna`, `kotlin-stdlib`, coroutines, core-ktx,
  Compose UI/Material3, CameraX, activity, lifecycle, annotations and
  `zxing:core` returned no advisories.
- `com.google.zxing:core` was updated from `3.5.3` to `3.6.0` (released
  2026-12-19) as a preventive current-release update; Mithaq only decodes QR
  codes, while the 3.6.0 fixes cover other barcode formats. No other
  dependency version changed.

## Parser fuzzing and hostile input

`core/src/test/.../security/ParserFuzzTest.kt` adds deterministic seeded
mutations (fixed seeds, reproducible failures) plus focused checks:

- 2,000 mutated/truncated bencode and endpoint-record inputs, including depth
  10,000, oversized string lengths and integer overflow, checking that no
  `Error` escapes and accepted records have a 64-byte signature.
- 3,000 mutated/random invite, pairing-ticket, hotspot and backup inputs; any
  accepted identity must keep the 32-byte key and
  `ContactId.fromPublicKey(key) == contactId` invariant, display names stay
  within bounds, and restored identities have consistent key pairs.
- 3,000 mutated/random encrypted frame, STUN, PCP, mDNS and Wi-Fi Aware
  packets, plus Base32/Base64, DHT/STUN server, TCP fallback, Iroh ticket,
  relay/server URL and identity-handshake parsing. Accepted values are checked
  for bounded sizes/ports/nonces.
- Deeply nested JSON (8,192 levels) is rejected as an ordinary failure rather
  than an escaping `Error` in `InviteCode.parse`, `IdentityBackup.decode`,
  `PairingTicket.parse`, `HotspotCode.parse`, `EndpointRecord.fromBytes`,
  `TcpFallback` and `IrohTicket`.
- `HotspotCode.parse` now rejects a code whose advertised ContactID does not
  match its public key, matching `PairingTicket.parse` and the existing
  consume-time check.
- `InviteCode.parse` now wraps JSON parser failures as
  `IllegalArgumentException`; the inbound Bluetooth identity-card reader wraps
  parser failures before its channel cleanup; `IdentityBackup.decryptJson` and
  `RendezvousClient` reject malformed JSON without leaking parser errors.

Existing bounds remain in force: bencode nesting depth 16 and string length
64 KiB; KRPC UDP packets 16 KiB; BEP 44 values 1,000 bytes and salts 64 bytes;
Wi-Fi Aware payloads 255 bytes; identity cards 8 KiB; backup identity bundles
require a non-blank password at encode time.

## Backup/restore key handling and encryption

- Encoding an identity bundle without a password is rejected. Encrypted
  bundles use PBKDF2-HMAC-SHA256 (150,000 iterations, 16-byte random salt,
  256-bit key) and AES-256-GCM (12-byte random IV, 16-byte tag). Salt and IV
  are fresh per encode; decryption authenticates before parsing, so a wrong
  password or any ciphertext/header tamper fails with `WrongPasswordException`.
- Restoring an identity always creates a fresh active key pair via
  `Identity.successorOf`; the backed-up key is never reactivated as the
  current identity. Old full key pairs are retained only while an unsynced
  contact still needs them and are pruned once acknowledged or removed.
- The "already restored" marker is stored inside the encrypted payload with
  `restoredAt`; a second restore is rejected before any data is applied.
- Tests cover full bundle round trips (X25519 + Ed25519 + previous pairs +
  contacts/settings/app settings), password requirement for identity bundles,
  contacts-only password-less backups, pruning old pairs, restored-marker
  rejection with the right password, wrong password, tampered ciphertext,
  rejection of identity backups missing signing keys, and legacy
  `previousPrivateKeys` migration. Legacy plaintext identity bundles remain
  readable by design (accepted risk above) and are covered by the legacy test.

## DHT records

- Mithaq publishes only signed reachability data for approved, non-blocked
  paired contacts with a signing key. The pairwise target is
  `SHA-1(publisherSigningKey || salt)` with the pairwise HMAC salt; the BEP 44
  signature binds `salt`, `seq` and `v`, and lookup verifies the key, target,
  sequence, signature, value-size limit and signed endpoint record before a
  ticket replaces the saved one.
- `EndpointRecord.rejectionReason` verifies contact ID and signing key, record
  version, endpoint ID and relay/address formats and counts, a positive
  validity window no longer than 30 minutes, expiry, five-minute future clock
  skew and a 64-byte Ed25519 signature. Malformed or unverifiable records are
  ignored; a failed lookup leaves the saved ticket unchanged.
- DHT queries remain short-lived, on-demand UDP exchanges with no listening
  socket, routing table, background loop or republish timer. Bounded rounds
  and timeouts apply, and oversized/truncated bencode or KRPC responses are
  ignored.

## Exported bound service

- `MithaqService` is exported with the normal `ACCESS_SERVICE` permission and
  with `allowBackup="false"`; its AIDL surface remains API version 1. Every
  data/connection method resolves the calling package from the UID and gates
  on current approval. Handle ownership is recorded from the calling package;
  unknown, foreign-owner and terminal handles are rejected or return their
  recorded reset/closed state. Numeric ports are routing metadata only and are
  validated to `1..65535`; an app can open only its own listeners, and incoming
  connections are delivered only for an approved app with that exact port
  open. Revocation, contact removal/block, unregister and the shutdown switch
  reset that app's handles and send RST to peers.
- Callback death removes the registration, handle ownership and engine
  callbacks; `RemoteException` and runtime callback failures cannot crash the
  shared service. Malformed callbacks cannot inject an app ID because
  callbacks are bound to the registering UID/package.
- Pending and revoked apps receive no `onDeviceReachabilityChanged` or
  `onContactChanged` events. Public device reachability changes are filtered to
  approved, usable devices so pending, blocked, removed or mismatched device
  IDs are not leaked; contact change events name only contacts that were in or
  are in the public book. Incoming
  connections are delivered only while the app is approved with that exact
  port open, and their handles are reset if the registration disappears.
- The service rejects access to a handle owned by another application without
  disturbing the real owner (covered by the instrumentation ownership test).
- The pre-port pass on Samsung SM-A356E (Android 16 / API 36, serial
  `RFCXC0JWEWL`) on 2026-12-28 passed 10/10 from a fresh install (9
  `MithaqServiceTest` cases plus `DhtSettingsTest`); A35 app data was restored
  from the pre-test backup afterward.
- After the numeric-port and HTTP work, instrumentation on Samsung SM-A075F
  (API 37, serial `R8VY800T1ZR`) on 2026-12-29 passed all 11
  `MithaqServiceTest` cases against a temporary debug install (per-port
  listeners, incoming/outgoing connections, failover, ownership and socket
  error mapping, and SDK HTTP client/server exchange, chunked decoding, limits
  and refused ports). The temporary debug and test packages were removed
  afterward, leaving release apps untouched.
- The same updated instrumentation passed on Samsung SM-A356E (Android 16 /
  API 36, serial `RFCXC0JWEWL`) on 2026-12-29: all 11 `MithaqServiceTest`
  cases plus `DhtSettingsTest` (12 tests). A35 debug app data was backed up,
  restored from the pre-test tarball after the run, and its runtime permissions
  were restored; the temporary test package was removed. All four A35 apps
  (release and debug Mithaq and Najwa) then launched cleanly in a smoke check,
  and the release pair retained its existing identity, contacts, preferences
  and chat history.
- A35 release Najwa to A07 release Najwa one-way delivery was verified on
  2026-12-29 after A07's Rethink rule began routing Mithaq UID `10360` as
  `Exit`: the message `A35 to A07 check 1612` reached `Delivered`, A07 logged
  incoming Mithaq stream `#10`, and Najwa posted the message notification.
  This used the installed release pair (`0.17.5` / `0.6.13`), which predates
  the numeric-port wire change; cross-device delivery with the new port wire
  format remains to be rechecked after a Najwa release build using SDK
  `1.0.1`. At that check, Najwa's release dependency declared `1.0.1`,
  resolved it from Maven Central, and its release Kotlin compilation passed;
  Najwa was not released.
- Local verification on 2026-12-29 for the port and HTTP work: `./gradlew
  :sdk:testDebugUnitTest :core:testDebugUnitTest :app:testDebugUnitTest
  :app:compileDebugAndroidTestKotlin` and debug/release app and SDK assembly
  passed; `:sdk:testDebugUnitTest` exercises HTTP URL, request, response,
  chunked, malformed-input and limit cases.
- Re-verification on 2026-12-31: all 12 `MithaqServiceTest` cases passed on
  both debug targets (A35 and A07), including the two HTTP client/server cases
  and the new outbound-only lifecycle test. Unit tests, debug app assembly and
  SDK release assembly passed, and the generated SDK POM reports version
  `1.0.1` driven by `mithaqSdkVersion`; no Maven Central publication task was
  run during that check (SDK `1.0.1` was published afterward).
- Phone-contact device sharing verification on 2027-01-01: on A35 debug,
  `PhoneContactsTest` (3 tests: per-device row upsert/removal, legacy migration
  and preservation, remove-all without deleting the phone contact) and
  `PhoneLinkMergeTest` (1 test: linking imports older saved devices into the
  target Mithaq contact) passed. A later guard keeping an already-stored
  device's approval/alias unchanged compiled, but its repeat device run could
  not start because A35 left `adb`; the test asserts that guard. Core/app/SDK
  unit tests and debug/release app assembly passed.
- After rewriting the SDK device and contact APIs on 2027-01-01 (`deviceId()`,
  `deviceName()`, immutable `ContactBook` snapshot lookups,
  `refreshReachability()`, separate `onDeviceReachabilityChanged` and
  `onContactChanged` callbacks, and no `available` field on `Device`),
  core/app/SDK unit tests and debug/release app
  assembly passed. Debug instrumentation on A07 (`R8VY800T1ZR`) passed 16/16:
  `PhoneContactsTest` (3), `PhoneLinkMergeTest` (1) and `MithaqServiceTest`
  (12), including the own-device, contact/device lookup and
  reachability/contact callback paths. The final release APK hash is recorded
  in [`VALIDATION.md`](VALIDATION.md#release-engineering-and-security).

