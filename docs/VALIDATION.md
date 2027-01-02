# Validation and release evidence

## Release gates

Hardening still required before tagging v1:

- [x] v1 scope locked and release-blocking future work separated.
- [x] API version 1 frozen and documented.
- [x] App, SDK, and documentation release versions finalized and aligned
      (app 1.1.0, SDK 1.0.2).
      - On 2026-12-31 the app moved to `1.0.0` with `versionCode` 1, then on
        2027-01-01 to `1.0.1` with `versionCode` 2, then on 2027-01-02 to
        `1.0.2` with `versionCode` 3 and `1.1.0` with `versionCode` 4 for
        manifest-declared app wake support; the SDK moved to `1.0.2` in
        `gradle.properties` and the README, developer guide, architecture and
        release docs were aligned.
- [x] Dependent-app settings hidden from the v1 backup/restore UI.
- [x] Signed release build configured; R8/ProGuard output verified on device.
- [x] CI runs core unit tests, app assembly, and SDK publication.
- [x] Instrumentation tests cover service registration, approval, blocking
      IO, half-close, reset, backpressure, failover, listener control, and
      binder ownership checks.
- [x] Security review covers the threat model, dependency audit, parser
      fuzzing, backup/restore key handling, backup encryption, DHT records, and the
      exported bound service.
- [x] Diagnostics and documentation final pass.

Field validation still required before tagging v1:

- [ ] Two devices on a shared LAN and over a local-only hotspot.
- [ ] Bluetooth-only, Wi-Fi Direct, and Wi-Fi Aware paths.
- [ ] Iroh direct over IPv4 and IPv6.
- [ ] Relay fallback; Relay off with Relay signaling on; Relay and signaling
      both off; Fresh addresses (DHT) off.
- [ ] Wi-Fi to cellular transitions, process death, reboot, and background
      restrictions.
- [x] Reconnect/failover soak test and a large transfer.
- [ ] OEM battery/background behavior on supported Android versions
      (API 26-36).

The 2026-12-31 debug passes recorded evidence for two-way/background delivery,
process death, forced Doze, relay/signaling/DHT toggles, multi-kilobyte text
transfer, Wi-Fi↔cellular transitions, shared/local-only hotspots,
Bluetooth-only delivery, Wi-Fi Direct delivery, an 8-cycle reconnect/failover
soak, and bidirectional 260,000-character transfers within Najwa's 256 KiB
application frame ceiling. The first near-limit run exposed an ANR in Najwa's
chat-list UI; Najwa was updated to cap previews and page long bubbles behind
an inline "Read more" control, and the transfer was re-run on the updated
debug build without an ANR. Wi-Fi Aware could not be exercised because the A07
test device lacks the hardware feature, and reboot, non-charging, and
other-API-version tests were skipped by instruction. No field-validation group
above is fully closed; see
[Debug field validation evidence](VALIDATION.md#debug-field-validation-evidence-2026-12-31)
for the exact scope and remaining gaps.

## v1 release checklist

This is the execution checklist for the gates above. Check an item only when
its evidence is recorded; do not tag v1 while any item remains open.

### Code changes to land first

- [x] Fix Wi-Fi Direct group ownership: record the exact group Mithaq created,
      re-query the owner and name immediately before removal, and never remove
      a foreign or unknown group.
- [x] Commit the pending stream-ACK retention changes in Mithaq and Najwa,
      rerun both test suites, and include them in the v1 candidate.
- [x] Resolve the diagnostics gap: the Connection test's Activity section
      shows per-transport dial counters, transport-boundary bytes including
      handshake/control and session traffic, path changes and failovers,
      reachability/cooldown state, active route/relay and the last
      endpoint-publish result from existing signals only, with no probes,
      polling timers or persisted counters (0.17.4; core unit tests and debug
      APK assembly pass).

### Release engineering and security

- [x] Configure a signed release build with signing material outside the
      repository, and verify the R8/ProGuard release APK on a device.
      - Mithaq and Najwa read the git-ignored root `keystore.properties` for
        release signing and fall back to debug signing when it is absent.
      - The `0.17.5` release APK signed with the release key (certificate
        SHA-256 `c2c4ac89…ecda5b`) was installed on a Samsung SM-A356E
        (Android 16 / API 36). Home, Settings, Connection test and the Activity
        diagnostics rendered; `MithaqService` ran in the foreground; Iroh
        endpoint/relay connectivity, STUN mapping, discovery and the update
        check succeeded; no fatal, class-loading or R8 errors were logged.
      - The final `1.0.1` (`versionCode` 2) release APK was rebuilt on
        2027-01-01 with the same release key (certificate SHA-256
        `c2c4ac89…ecda5b`). APK SHA-256:
        `b10f177fa19baef71fc25cac310987ea874f4e0cac0dbf2cf99a9f2bfc3eda84`.
        The SDK sources jar duplicate-AIDL-placeholder failure was fixed so
        `:sdk:publishToMavenLocal` succeeds. The 1.0.1 debug and release apps
        were installed on A07 (`R8VY800T1ZR`) and A35 (`RFCXC0JWEWL`) on
        2027-01-01; exercising the updater path on device remains pending.
- [x] Add CI that runs core unit tests, assembles the app, and publishes the
      SDK.
      - `.github/workflows/ci.yml` runs core/app unit tests, debug/release app
        assembly (debug-signing fallback when release signing is absent), and
        `:sdk:publishToMavenLocal`; a hosted GitHub Actions run passed on
        `dbe3556` (with app unit tests added in `93210e5`).
      - `.github/workflows/publish-sdk.yml` publishes the SDK to Maven Central
        on `sdk-v*` tags or manual dispatch, using the verified
        `io.github.iamfaizankhalid` namespace.
      - POM metadata (`developers`, `scm`), sources/javadoc jars and GPG
        signing are configured for Maven Central.
      - Local CI-equivalent run on 2026-12-31 passed:
        `./gradlew :core:testDebugUnitTest :app:testDebugUnitTest
        :sdk:testDebugUnitTest :app:assembleDebug :app:assembleRelease
        :sdk:publishToMavenLocal`.
      - SDK `1.0.1` is published on Maven Central: metadata lists `1.0.1` as
        latest/release, and the POM, AAR and sources jar are served publicly.
        The public sources jar contains the real `MithaqResult.java` rather
        than the zero-byte AIDL placeholder. Najwa's release build resolves
        `1.0.1` from Maven Central and compiles successfully.
- [x] Add instrumentation tests for service registration, per-app approval,
      socket-equivalent connections, failover, and binder UID/ownership checks.
      - `app/src/androidTest/.../MithaqServiceTest.kt` was rewritten for the
        new SDK: registration/approval and filtered phonebook, blocking
        read/write and read timeouts, half-close and EOF, `shutdownInput`,
        concurrent reader/writer, receive-window backpressure, graceful close
        with unread data, reset on RST/contact removal/unregister/shutdown,
        failover preserving half-closes and offsets, per-port listener
        open/close, incoming failover, ownership rejection, standard socket
        errors, and SDK HTTP client/server exchange, chunked decoding, limits
        and refused ports.
      - `LoopbackLink.kt` runs the real Noise handshake and frame codec over
        in-memory pipes with a fake remote `PeerConnectionHost`, now tracking
        open, FIN, RST and ACK/backpressure behavior.
      - The pre-port instrumentation pass (10/10 on Samsung SM-A356E, serial
        `RFCXC0JWEWL`, 2026-12-28) covered the original socket redesign from a
        fresh install; A35 app data was backed up and restored afterward.
      - After the numeric-port and HTTP work, all 11 `MithaqServiceTest` cases
        passed on 2026-12-29 against a temporary debug install on Samsung
        SM-A075F (API 37, serial `R8VY800T1ZR`); the temporary debug and test
        packages were removed afterward, leaving the release apps untouched.
      - On 2026-12-31, after adding automatic SDK registration and HTTP-only
        lifecycle coverage, all 12 `MithaqServiceTest` cases passed on both
        SM-A356E (A35, API 36, serial `RFCXC0JWEWL`) and SM-A075F (A07,
        API 37, serial `R8VY800T1ZR`) using debug builds. This includes both
        HTTP client/server cases (chunked decoding, limits, refused ports) and
        the outbound-only/HTTP-only registration and unbind-cleanup test.
        Debug app data was backed up and restored on both devices afterward.
- [x] Complete the security review: threat model, dependency audit, parser
      fuzzing, backup/restore key handling, backup encryption, DHT records,
      and the exported bound service.
      - Evidence is recorded in [Security review](SECURITY_REVIEW.md#security-review-2026-12-28).
- [x] Complete the diagnostics and documentation final pass, including a
      decision on whether call-overhead packet capture is required for v1.
      - Final pass (2026-12-31): reviewed the Connection test plan, engine
        checks, screen, Activity counters and Share app logs. Fixed the
        summary so an all-skipped run (connections suspended) reports "All
        checks skipped" instead of "All checks passed"; added
        `DiagnosticsSummaryTest` for overall/group status aggregation. Local
        `:core:testDebugUnitTest`, `:app:testDebugUnitTest`,
        `:sdk:testDebugUnitTest` and debug APK assembly pass. The screen's
        earlier signed-release/device evidence above remains applicable to
        this summary-only change.
      - **Call-overhead packet capture decision:** not required for v1. The
        Connection test reports existing counters and paths with no packet
        capture, probes beyond the explicit checks, or persisted counters, and
        Share app logs exports the seven-day engine log with device/version
        metadata. Splitting voice-call bytes between codec, QUIC/relay/VPN and
        background traffic needs an external VPN/tcpdump setup and belongs to
        the Najwa call-media investigation; recorded as a post-v1 item in
        [`FUTURE.md`](FUTURE.md).
      - Documentation pass: moved developer/build/SDK details to
        [`DEVELOPERS.md`](DEVELOPERS.md), rewrote [`README.md`](../README.md)
        for end users, updated this file and
        [`ARCHITECTURE.md`](ARCHITECTURE.md) for Nearby self/endpoint
        filtering, add-device contact/linking, traffic/last-path display and
        the diagnostics summary. No app/SDK version bump, SDK publication,
        release build or release close-out was performed.

### Field validation

- [ ] Validate shared-LAN and local-only-hotspot delivery on two devices.
  - Partial (2026-12-29): A35→A07 message delivery succeeded with the installed
    release builds after A07's Rethink firewall rule was corrected; Delivered
    status, A07 incoming stream log and notification were observed. Local-only
    hotspot delivery and the new numeric-port wire format remain untested.
  - Debug pass (2026-12-31): both directions delivered and read over an
    A35-hosted shared hotspot (with internet) and over a local-only A35 hotspot
    with both phones' Wi-Fi/mobile data disabled. Release-pair numeric-port
    validation remains pending. See the evidence section below.
- [ ] Validate Bluetooth-only, Wi-Fi Direct, and Wi-Fi Aware paths.
  - Debug pass (2026-12-31): Bluetooth-only and Wi-Fi Direct delivered and read
    in both directions with the other transports isolated. Wi-Fi Aware was not
    testable on this pair because A07 lacks `android.hardware.wifi.aware`;
    A35 alone logged `wifi aware: ready/publishing/searching`. See the evidence
    section below.
- [ ] Validate Iroh direct over IPv4 and IPv6.
  - Partial (2026-12-31): cellular+VPN delivery worked through the default Iroh
    relay path with Relays and Relay signaling enabled; direct public IPv6
    attempts timed out during the direct-only check. An isolated IPv4-only or
    IPv6-only direct-path pass was not possible without changing network
    settings.
- [ ] Validate relay fallback; Relay off with Relay signaling on; Relay and
      signaling both off; Fresh addresses (DHT) off.
  - Debug pass (2026-12-31): Relay off + signaling on delivered both ways;
    Relay off + signaling off logged `relay=none ... direct required`, failed
    on the first direct-only attempt after public IPv6 timeouts, and delivered
    only after restoring Relay/signaling; DHT off delivered both ways and
    reconnected without `dht:` activity. All settings were restored to defaults
    afterward. See the evidence section below for exact messages and limits.
- [ ] Validate Wi-Fi-to-cellular transitions, process death, reboot, and
      background restrictions.
  - Debug pass (2026-12-31): background delivery, notification posting, forced
    Doze, service/app process death, and Wi-Fi↔cellular transitions (both Wi-Fi,
    A07 cellular/A35 Wi-Fi, both cellular, A07 Wi-Fi/A35 cellular, and back to
    both Wi-Fi) were exercised on debug builds, with both directions delivered
    and read. Reboot was skipped because the devices have secure lock
    credentials.
- [x] Complete the reconnect/failover soak and large transfer,
      including the connection-ACK retention path.
  - Complete (2026-12-31): service restarts reconnected and delivered; an
    8-cycle A35 Wi-Fi drop/restore soak delivered all 66 messages (sender
    `READ`, receiver `DELIVERED`) while A07's network was left unchanged.
    Bidirectional 260,000-character messages just below Najwa's 256 KiB frame
    ceiling delivered with matching SHA-256 and sender ACK state. The bodies
    were enqueued directly into the debug message store because `adb` input
    injection cannot carry that size. The first display pass exposed an ANR in
    Najwa's chat-list UI; Najwa now caps chat-list/notification previews and
    shows long bubbles as a 1,000-character page with an inline "Read more"
    that adds another page per tap and resets to one page when the chat is
    reopened. The re-run on that build delivered both directions with matching
    SHA-256, kept the UI responsive, expanded 1,001→2,001→3,001 characters, and
    reset to 1,001 on reopening. The large test rows were removed afterward.
- [ ] Validate OEM battery/background behavior across API 26-36, covering the
      currently untested API 26-27, 29-33, and 35; non-Samsung OEMs; Samsung
      devices without battery exemption/whitelisting; physical-device reboot;
      an actual hourly job run; peer delivery during Doze; long-duration soak;
      battery/wakeup measurement; and guidance beyond Honor/Huawei.
  - Partial (2026-12-31): peer delivery succeeded during `deviceidle force-idle`
    on A07 after removing Mithaq debug from the whitelist; this was with the
    screen on and charging, not deep Doze/screen-off. The whitelist was restored
    for subsequent UI tests. Existing coverage and gaps are recorded in the
    background validation log below.

### Debug field validation evidence (2026-12-31)

All testing below used the debug packages
`com.iamfaizankhalid.mithaq.debug` and
`com.iamfaizankhalid.najwa.debug` on Samsung SM-A356E (A35, Android 16 /
API 36, serial `RFCXC0JWEWL`) and Samsung SM-A075F (A07, API 37, serial
`R8VY800T1ZR`). Release packages, release data, app versions, and the
SDK `1.0.1` (unpublished at the time) were left unchanged. The initial pass ran with both
phones on LTE cellular with Wi-Fi disabled and `com.celzero.bravedns` active.
A later network-changing pass on the same day changed radios, hotspots, and
Mithaq transport toggles on both phones and restored them afterward. A35 lacks
`ACCESS_LOCAL_NETWORK`; A07 holds it.
A07's Rethink firewall reported `Rethink blocked recently installed app, Najwa
Debug.` during the pass, but Iroh delivery still succeeded.

- **Two-way smoke and background delivery.** Message delivery and read
  receipts succeeded in both directions with foreground chats
  (`smoke_a35_to_a07_0845`, `smoke_a07_to_a35_0845`). With each receiver
  backgrounded, delivery still completed and posted a Najwa notification:
  `smoke_background_a35_to_a07` and `smoke_background_a07_to_a35`. An initial
  A35→A07 attempt failed only because A07 Najwa debug had been force-stopped;
  it passed after reopening Najwa.
- **Mithaq service process death.** On A07, `kill -9` of Mithaq debug pids
  `10904` and later `13981` was followed by automatic service restart,
  `app: registered`, listening ports 1/2, endpoint/relay reconnect, and
  delivery/read of `smoke_process_death_a35_to_a07`. On A35, killing pid
  `17932` at 09:10:13 produced new pid `25888`, registered and opened ports
  1/2 by 09:10:13, reconnected, and delivered/read
  `smoke_a35_service_death_a07_to_a35`.
- **Najwa process death.** On A07, killing Najwa debug pid `10868` at 09:10
  removed the UI process while Mithaq remained running. A35→A07
  `smoke_najwa_death_a35_to_a07` was accepted, a Najwa notification
  (`id=174096141`, `channel=messages`) was posted, and the message appeared in
  the reopened chat as incoming `DELIVERED`. A reply,
  `smoke_after_najwa_death_a07_to_a35`, delivered and reached `READ`.
- **Forced Doze.** A07 Mithaq debug was temporarily removed from the
  device-idle whitelist, the launcher was opened, and
  `dumpsys deviceidle force-idle` reported `mState=IDLE` (`mScreenOn=true`,
  `mCharging=true`). `smoke_doze_a35_to_a07` delivered while forced idle.
  `dumpsys deviceidle unforce` and the whitelist were restored afterward.
- **Relay and signaling toggles.** With default settings (Iroh, TCP fallback,
  DHT refresh, Relay, and Relay signaling on; Iroh address discovery off),
  Relay off + signaling on logged `relay=false signaling=true` on both phones
  and both directions delivered (`smoke_relay_off_a35_to_a07`,
  `smoke_relay_off_a07_to_a35`). Relay off + signaling off logged
  `relay=false signaling=false` and rebound with `relay=none ... direct
  required`; `smoke_no_relay_a35_to_a07` initially failed after public IPv6
  direct attempts timed out with reachability failures, then delivered after
  Relay and signaling were restored. This is not a pass for direct-only
  cellular delivery.
- **DHT off.** DHT off logged
  `endpointRefresh=false irohDiscovery=false relay=true signaling=true`; no
  `dht:` lines were emitted after 08:55:25. A07 Mithaq was killed and
  reconnected without DHT, and both directions delivered
  (`smoke_dht_off_a35_to_a07`, `smoke_dht_off_a07_to_a35`). DHT and the other
  Iroh checkboxes were restored to defaults (`true, true, true, false, true,
  true`) on both phones, with settings log lines confirming the restore.
- **Large text transfer.** A07→A35 sent complete 4101-character
  (`large_4096_..._end`) and 10,961-character (`large_16000_..._end`) text
  messages through Najwa debug; the sender recorded `READ` and A35 recorded
  incoming `DELIVERED` with the full matching bodies. Input was chunked via
  repeated `adb shell input text` calls. An attempted 15,991-character draft
  was truncated to 10,961 characters by the UI input injection (same prefix and
  suffix, not a transfer failure); the near-limit transfer was covered by the
  later pass below.
- **Reconnect/failover observations.** Logs showed session close on keepalive
  timeout and a fresh relay connect after the A35 service restart, plus the
  service-restart reconnects above. The longer network-change soak was covered
  by the later pass below.
#### Network-changing debug pass (2026-12-31)

On the same debug packages and charging devices, radios and Mithaq transport
toggles were changed for each test and restored at the end. For every message
below, the sender recorded `READ` and the receiver recorded `DELIVERED`.

- **Wi-Fi ↔ cellular transitions.** Both directions delivered over: both phones
  on separate Wi-Fi networks (`net_wifi_both_a35_to_a07`,
  `net_wifi_both_a07_to_a35`); A07 cellular with A35 Wi-Fi
  (`net_a07_cell_to_a35_wifi`, `net_a35_wifi_to_a07_cell`); both cellular
  (`net_both_cell_a35_to_a07`, `net_both_cell_a07_to_a35`); A07 Wi-Fi with A35
  cellular (`net_a07_wifi_to_a35_cell`, `net_a35_cell_to_a07_wifi`); and back
  to both Wi-Fi (`net_wifi_back_a35_to_a07`, `net_wifi_back_a07_to_a35`). Logs
  showed network-change/rebind and relay activity; on cellular the A35 selected
  the direct IP path `10.22.212.207:57282(selected=true,relay=false,ip=true)`.
- **Shared hotspot LAN with internet.** A35 enabled its `Galaxy A35` hotspot
  while connected to `Protego`; A07 joined `Galaxy A35` and received
  `10.28.167.32`. `net_hotspot_shared_a07_to_a35` and
  `net_hotspot_shared_a35_to_a07` delivered both ways. Both logs recorded
  `session: connected ... over Wi-Fi`; A35 selected `10.28.167.32:41301` and
  A07 selected `10.28.167.135:58895` as direct paths.
- **Local-only hotspot without internet.** A35 disabled Wi-Fi and mobile data
  while its hotspot stayed active, leaving A35 with no default network; A07
  stayed on the hotspot and failed to ping `1.1.1.1`.
  `net_local_hotspot_a35_to_a07` and `net_local_hotspot_a07_to_a35` delivered
  both ways. A35 selected `10.28.167.32:46281` and A07 selected
  `10.28.167.135:50047`; relay fallback attempts were logged but direct
  delivery succeeded.
- **Bluetooth-only.** Both phones disabled Wi-Fi and mobile data and had no
  default network; Mithaq Wi-Fi and Wi-Fi Direct were off on both, Bluetooth
  stayed on, and Iroh dials timed out. Logs showed BLE L2CAP 130/142
  advertising/discovery, `Bluetooth ready as backup`, and `failed over to
  Bluetooth`. `net_bt_only_a35_to_a07` and `net_bt_only_a07_to_a35` delivered
  both ways over Bluetooth.
- **Wi-Fi Direct.** Both phones had device Bluetooth off and Mithaq Bluetooth
  and Iroh off, and were on separate Wi-Fi networks (A35 `Protego`
  `192.168.0.10`; A07 `Lumos` `192.168.100.89`); Mithaq Wi-Fi Direct was on.
  A07 has no Wi-Fi Aware hardware, so no Aware path could compete. Concurrent
  sends formed a P2P group: A07 logged
  `wifi direct: forming group with c6:77:64:16:48:6c`; both logged
  `session: connected ... over Wi-Fi Direct` and discovered each other on the
  P2P subnet (`192.168.49.200:42119` / `192.168.49.1:46751`). Logs also showed
  `upgrade: ... not on Wi-Fi yet`, confirming no shared-LAN upgrade.
  `net_wifidirect_a35_to_a07_v3` and `net_wifidirect_a07_to_a35_v1` delivered
  and read both ways; the earlier `net_wifidirect_a35_to_a07` and `_v2`
  attempts also completed as delivered/read after the group formed.
- **Wi-Fi Aware (not executable on this device pair).** With Mithaq Wi-Fi and
  Wi-Fi Aware on, Wi-Fi Direct and Bluetooth off, A35 logged
  `wifi aware: ready`, `publishing`, and `searching`. A07's Mithaq logged
  `wifi aware: not supported`, and `pm list features` shows
  `android.hardware.wifi.aware` on A35 but not on A07. No two-device Aware path
  or message could be formed or claimed as passed.
- **Restoration.** Mithaq defaults were restored on both phones (Iroh, Wi-Fi,
  Wi-Fi Direct, Wi-Fi Aware, and Bluetooth on; Relay, signaling, TCP fallback,
  endpoint refresh, and STUN on; Iroh discovery, automatic Wi-Fi/Bluetooth, and
  MithaqDrop off). Device Wi-Fi, mobile data, and Bluetooth are on; the hotspot
  is off. EyeCare's accessibility service is enabled and bound on both.
  Debug contacts are approved with `keyMismatch:false` and original display
  names restored.
- **Remaining gaps from this pass.** Reboot, non-charging, and other-API-version
  tests were skipped by instruction. Wi-Fi Aware remains untested because A07
  lacks the hardware feature. IPv4-only/IPv6-only direct paths were not
  isolated. The longer soak and near-wire-limit transfer that were still open
  at the end of this pass were run in the next section. Release-pair validation
  with the numeric-port wire format remains pending a Najwa release build and
  release-pair verification using SDK `1.0.1`.

#### Reconnect/failover and near-limit transfer pass (2026-12-31)

On the same debug packages and charging devices, the A07 network was left
unchanged (Wi-Fi off, Bluetooth off, mobile data on) as instructed. Only A35
Wi-Fi was toggled, and both directions were checked after every transition.

- **Reconnect/failover soak.** Eight cycles ran between 10:20 and 10:31. Each
  cycle delivered four messages in each direction while A35 was on Wi-Fi, then
  four in each direction after disabling A35 Wi-Fi, then four in each direction
  after re-enabling it. All 66 messages (warmup plus 8 cycles) ended with the
  sender `READ` and the receiver `DELIVERED`; A35 Wi-Fi disconnected and
  reconnected in all eight cycles. Logs recorded repeated session closures,
  reconnects, relay backups, direct-Iroh selection, stream resumptions, and
  failovers; A07 also logged keepalive-timeout closure and recovery during the
  cellular phases.
- **Near-limit large transfer.** A 260,000-character body was sent once in each
  direction with start/end markers and an `0123456789...` filler pattern.
  A07→A35 (`c074acc9-d930-4e73-a954-6da5408ed52e`,
  SHA-256 `66cdb3c04020bd07309bb8922d873e022c8678452fb1810e9457af00622be29f`)
  reached incoming `DELIVERED` with the full body at A35 and sender `READ` at
  A07. A35→A07 (`5e829610-0e6d-451c-b1af-df1bba6e3e09`,
  SHA-256 `ef3823a7c67570c020cf583c7b8c6744c17a779cf9186e15071619f3c536d6d3`)
  reached incoming `DELIVERED` with the full body at A07 and sender
  `DELIVERED` at A35; the stream resumed over Relay after the A35 restart. The
  received bodies matched in length and SHA-256 in both directions, and the
  sender's `DELIVERED`/`READ` state shows the peer ACK arrived before the stream
  closed. The message was enqueued directly as a queued row in the debug
  `najwa-messages.json` store so the exact payload survived, after which
  Najwa's normal outbox, crypto, and Mithaq stream paths ran.
- **App display issue found.** After the 260,000-character message reached A07,
  its Najwa debug main chat-list UI displayed "Najwa Debug isn't responding".
  Transport delivery had already completed and the body was intact in
  storage. The two large test rows were removed from both debug message stores
  and both apps were force-stopped and restarted; the normal UI was responsive
  again. The display fix and successful re-run are recorded below.
- **Restoration.** A35 Wi-Fi is on and connected, Bluetooth is on, mobile data
  is on, and the hotspot is off. A07 remains unchanged from the start of this
  pass: Wi-Fi off, Bluetooth off, mobile data on. Both devices are charging
  over USB, EyeCare's accessibility service is enabled and bound on both, and
  Mithaq settings were not changed from their restored defaults.

##### Near-limit display fix and rerun (2026-12-31)

The updated debug build (same package and version, installed on both phones)
caps chat-row previews and notification previews at 256 characters. A message
longer than 1,000 characters is rendered in the bubble as its first
1,000-character page followed by an inline "Read more" label; each tap adds
another 1,000 characters (with the ellipsis retained until the body is fully
shown), and the page count resets to one when the chat is left and reopened.
Long bodies skip the per-grapheme emoji scan and the extra timestamp-placement
measurement.

- **Final transfer rerun.** A07→A35
  (`e8dfac20-8c90-4c43-a5fb-9571a42faf43`, SHA-256
  `66cdb3c04020bd07309bb8922d873e022c8678452fb1810e9457af00622be29f`) and
  A35→A07 (`01f3cec5-2427-41ef-94e1-c81c6392415b`, SHA-256
  `ef3823a7c67570c020cf583c7b8c6744c17a779cf9186e15071619f3c536d6d3`) each
  carried 260,000 characters. Both reached `DELIVERED` with exact matching
  length and SHA-256 at the receiver, and opening each chat on the receiving
  phone produced `READ` at the sender (`readAt` at A07 1798696650546 and at
  A35 1798696584507).
- **UI check.** Both main chat lists stayed responsive and showed the
  truncated 256-character preview. Opening the A35→A07 chat on A07 showed
  1,001 characters including the ellipsis and a "Read more" label; two taps
  expanded it to 2,001 and then 3,001 characters without an ANR. Leaving and
  reopening the chat reset it to 1,001 characters. The same initial page and
  one-tap expansion to 2,001 characters were checked in the A07 chat on A35.
- **Cleanup and restoration.** The large test rows were removed from both
  debug message stores and both apps were restarted; normal message counts
  remained (105 rows each), no ANR/crash lines appeared during the final run,
  and both devices were charging over USB with EyeCare's accessibility service
  enabled and bound. A07's network settings were left untouched; A35 Wi-Fi,
  Bluetooth, and mobile data remained on and connected. Mithaq settings were
  not changed.

### Release close-out

- [ ] All release gates and field-validation groups above are checked with
      recorded evidence.
- [x] The app version moves to 1.0.1 and documentation is aligned; SDK 1.0.2
      is published on Maven Central, and API remains version 1.
      - App/docs are aligned at `1.0.1` (`versionCode` 2), SDK `1.0.2`, and
        Najwa `0.6.14` (`versionCode` 2); Maven Central metadata lists `1.0.2`
        as latest/release, and API version remains `1`.
- [ ] The signed 1.0.1 build is verified over the previous build where
      applicable, including the updater path.
      - Signed `1.0.1` debug and release builds are installed on A07
        (`R8VY800T1ZR`) and A35 (`RFCXC0JWEWL`); on-device updater
        verification is pending.

Out-of-scope post-v1 items (My devices, multi-hop routing, persistent
availability sync, per-app network permissions, courier forwarding, padding,
NFC, and similar work) are not release blockers.

## Background validation log (2026-12-23, partial)

- API 28 (TV-only emulator, OS behavior only): `0.16.16` foreground service
  survived screen-off and forced deep Doze; process stayed alive. A forced run
  of persisted job `9001` succeeded while active, but its network-constrained
  check was deferred in forced deep Doze until exit (observed before and after
  whitelisting). After reboot, the foreground service, notification `1001`, and
  persisted job `9001` were restored.
- API 34 (Pixel 3a emulator): nearby-device and notification permissions were
  granted; battery-exemption was denied first, then allowed (whitelisted,
  standby bucket 5). The foreground service survived HOME, screen-off, and
  forced deep Doze while network/Iroh logs continued. While unwhitelisted, a
  forced run of job `9001` in deep Doze was deferred until exit; after
  whitelisting, the forced run completed during deep Doze and updated prefs.
  Reboot and in-place upgrade were not tested.
- API 36 (Samsung SM-A356E): with battery optimization exempt, device-idle
  whitelisted, and standby bucket 5, task-swipe left the process, foreground
  service, and notification intact; forced job `9001` ran. Doze, reboot, and
  in-place upgrade were not exercised.
- API 37 (Samsung SM-A075F, outside the v1 target range): in-place upgrade from
  `0.16.9` to `0.16.16` restarted the process within 6 seconds; the foreground
  service was re-bound by the Najwa client, persisted job `9001` was restored,
  and both the startup update check and forced job run logged checks. Battery
  exemption, whitelist, and standby bucket 5 were already active; Doze, reboot,
  and task-swipe were not exercised.
- Remaining gaps: API 26-27, 29-33, and 35 are untested; API 28 coverage is a
  non-phone TV image; real devices are Samsung only and were tested while
  battery-exempt/whitelisted; no physical reboot, hourly-schedule wait, or
  unwhitelisted OEM battery-manager soak was run. OEM-specific background
  guidance currently exists only for Honor/Huawei.
