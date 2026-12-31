# Mithaq developer guide

This guide keeps build, SDK and platform details for contributors. For the end-user overview see the [project README](../README.md).

Mithaq is an application-agnostic peer-to-peer connectivity platform for
Android. It owns identity, contacts, on-demand discovery, transport selection,
Noise-authenticated sessions, socket-equivalent byte-stream connections,
per-port listeners, an SDK-native HTTP/1.1 client/server, and routing. It does
not parse, store, or acknowledge application data.

## Modules

| Module | Public | Contents |
|---|---|---|
| `:sdk` | yes | Socket-equivalent client SDK, HTTP/1.1 client/server, AIDL contract and constants |
| `:core` | no | Identity, contacts, discovery, transports, sessions, routing |
| `:app` | no | Compose UI and the exported bound service |

Applications depend only on `io.github.iamfaizankhalid.mithaq:sdk`. They never link
`:core`.

## Build

Requires JDK 21 and Android SDK platform 36.

```sh
./gradlew :app:assembleDebug
./gradlew :sdk:publishToMavenLocal
```

Debug builds use the `com.iamfaizankhalid.mithaq.debug` application ID,
permission and service action, and are labelled "Mithaq Debug", so they can be
installed beside the release app without sharing identity, approvals or data.
Debug builds do not run GitHub update checks. The local `:sdk` debug variant
targets that debug app; only the release SDK artifact is published, and it keeps
the release address (`com.iamfaizankhalid.mithaq`).

The app release version is `1.0.0` (`versionCode` 1). The SDK version is set by
`mithaqSdkVersion` in the root `gradle.properties` (currently `1.0.1`). Version
`1.0.1` is prepared for the v1 release, but publishing to Maven Central is
deferred until v1 ships. The existing `1.0.0` SDK artifact is an abandoned
pre-release that predates the numeric-port and socket-equivalent API.

To run the CI-equivalent local verification, including the signed release app
and a local SDK publication:

```sh
./gradlew :core:testDebugUnitTest :app:testDebugUnitTest :sdk:testDebugUnitTest \
  :app:assembleDebug :app:assembleRelease :sdk:publishToMavenLocal
```

When publishing is enabled, the SDK coordinate is:

```text
io.github.iamfaizankhalid.mithaq:sdk:1.0.1
```

SDK releases are published to Maven Central from GitHub Actions
(`.github/workflows/publish-sdk.yml`) on `sdk-v*` tags or manual dispatch. The
workflow needs these repository secrets:

- `MAVEN_CENTRAL_USERNAME` and `MAVEN_CENTRAL_PASSWORD`: a Central Portal user
  token for the verified `io.github.iamfaizankhalid` namespace.
- `MAVEN_SIGNING_KEY` and `MAVEN_SIGNING_PASSWORD`: an ASCII-armored GPG
  private key and its passphrase for signing the SDK artifacts.

```sh
./gradlew :core:testDebugUnitTest :sdk:assembleRelease publishAggregationToCentralPortal
```

To publish from a local machine, copy `.env.example` to `.env`, fill in the
Central Portal token and GPG key settings, and run:

```sh
./scripts/publish-sdk.sh
```

`.env` and `*.asc` are git-ignored; never commit secrets or signing keys.

v1 scope, the frozen API contract, and the remaining release gates are in
[`V1.md`](V1.md).

## SDK usage

Applications depend only on the SDK and never link against `:core`:

```kotlin
dependencies {
    implementation("io.github.iamfaizankhalid.mithaq:sdk:1.0.1")
}
```

### Lifecycle and approval

Create one `MithaqClient`, call `bind()`, and call `unbind()` when the
application is finished. Binding registers the application automatically, so
outbound-only and HTTP-only applications receive state, contact, and
reachability callbacks without opening a listener. The first registration is
pending until the user allows the application in Mithaq; use
`openMithaqAppAccess(context)` to take the user to the Apps tab. `unbind()`
unregisters the application and closes its ports and live connections.

```kotlin
val client = MithaqClient(
    context,
    object : MithaqEvents {
        override fun onApplicationState(state: Int) {
            // Update app state; call openMithaqAppAccess(context) from a user action
            // when state == MithaqSdk.APP_STATE_PENDING.
        }

        override fun onContactChanged(deviceId: String, reachability: Int) {
            // REACHABILITY_UNREACHABLE, CONNECTING, or REACHABLE
        }
    },
)
client.bind()

// When the app is done:
client.unbind()
```

Callbacks run on binder threads: hand blocking work to another thread and do
not block in callbacks. `contacts()` returns a snapshot of approved contacts;
re-query it after contact changes. `requestReachability(deviceId)` asks Mithaq
to refresh reachability and reports changes through `onContactChanged`.

### Raw connections

Device IDs are addresses and ports are numeric endpoints `1..65535` inside the
peer application. Both calls block; run them off the main thread.

```kotlin
val listener = client.listen(8080) { connection ->
    // Each accepted connection is an ordered, duplicate-free byte stream.
    connection.use {
        val request = it.getInputStream().bufferedReader().readText()
        it.getOutputStream().write("hello".toByteArray())
    }
}

val connection = client.connect(deviceId, 8080, timeoutMs = 30_000)
connection.use {
    it.getOutputStream().write("ping".toByteArray())
    it.shutdownOutput()
    val reply = it.getInputStream().readBytes()
}
listener.close()
```

`Connection` provides blocking reads and writes, read timeouts,
`InputStream`/`OutputStream`, `shutdownOutput()` (FIN), `shutdownInput()`, and
standard Java socket exceptions for unknown devices, refused ports, timeouts,
and resets.

### HTTP/1.1

The SDK includes a blocking HTTP/1.1 client and single-port server over the
same connections. Pass a shared `MithaqClient` to mix HTTP and raw connections,
or use the `Context` constructors to own and bind a client automatically.

```kotlin
val server = MithaqHttpServer(client, port = 8080)
server.start { request ->
    when (request.path) {
        "/echo" -> MithaqHttpResponse(200)
            .header("Content-Type", "text/plain")
            .body(request.bodyText())
        else -> MithaqHttpResponse(404)
    }
}

val http = MithaqHttpClient(client, connectTimeoutMs = 30_000, readTimeoutMs = 30_000)
val response = http.get("mithaq://$deviceId:8080/echo?name=x").execute()
val body = response.bodyText()

http.close()
server.close()
client.unbind() // only when the application is finished
```

The layer supports `mithaq://DEVICE_ID[:PORT]/path?query` (default port 80),
normal HTTP methods, headers and status codes, `Content-Length`, chunked
decoding, and configurable header/body limits. Each connection carries one
request and closes; there is no TLS, HTTP/2, WebSocket, redirect, cookie, or
JSON handling. `execute()` is blocking and throws
`NetworkOnMainThreadException` if called on the main thread. The `Context`
constructors also close and unregister their owned client when closed.

## Platform

- `minSdk` 26, `compileSdk`/`targetSdk` 36.
- `ACCESS_LOCAL_NETWORK` is intentionally **not** declared while targeting 36;
  it becomes mandatory at target 37.
- Transports: LAN TCP/UDP and Wi-Fi Direct first, then Bluetooth LE L2CAP when
  there is no shared network. All carry the same Noise-authenticated session.
  A Bluetooth session upgrades itself to the LAN when both devices
  share a network; only one active path is kept. Iroh adds internet paths when
  the user turns it on.
- Discovery uses UDP broadcast, IPv6 multicast and mDNS, so a network that
  filters one of them still works. If the two phones share no network at all,
  either can share a local-only hotspot and the other joins it by scanning a QR
  code; nothing touches the internet.
- Discovery and opening the app never dial saved contacts. Connections start
  only on an explicit user or app request; a contact that is visible on the
  LAN is shown as "Nearby".
- Apps must be allowed in Mithaq before they can read contacts or open
  connections. Until then they stay registered as pending and receive no data.
  Per-app limits on mobile data, Wi-Fi and internet are not part of v1; see
  [`V1.md`](V1.md) and [`FUTURE.md`](FUTURE.md).
- Adding someone sends an authenticated connection request. The new contact
  stays blocked until the recipient taps **Allow**; no app connections,
  availability, or messages flow before that.
- Unknown requesters must solve a small SHA-256 proof of work, and requests
  are rate-limited per identity, per source host, and globally. Pending
  requests expire after 24 hours.
- With Wi-Fi, Wi-Fi Direct and Bluetooth all off, and Iroh off too, there is no
  radio or internet path. Iroh is on by default and prefers direct paths; it
  uses a selected relay only when no direct path works.
- Iroh relays are on by default as a fallback. Mithaq uses only the relay
  servers the user selected. The built-in n0 list is ordered nearest to
  Pakistan first (Singapore, Europe, US East, US West); Asia Pacific and Europe
  start selected. Every server is individually selectable, and at least one
  stays selected while Relay or Relay signaling is on. Iroh homes on the
  lowest-latency relay it can reach. Iroh's own DNS/pkarr address discovery is
  off by default. STUN is on by default, sends no key or contact ID, and stops
  probing when turned off. Custom relays must use `https://`.
- Settings > **Internet** has **Iroh**, **Pairing**, **STUN** and **DHT** entries with on/off switches. **Iroh** contains Iroh, TCP fallback, Discovery and Relay. Under **DHT**, all bootstrap nodes are listed together; one or more can be selected (at least one stays selected) and `router.bittorrent.com:6881` is selected by default. `host:port` nodes can be added and removed. Selection changes apply immediately to later publishes and lookups.
- Under **Iroh** > **Relay**, **Relay signaling** (on by default) lets the selected relays
  introduce a direct path even when Relay traffic is off; Mithaq waits for a
  direct path to be selected and rejects relayed traffic. With Relay off,
  saved tickets and **Fresh addresses (DHT)** still try direct Iroh paths.
  With both **Relay** and **Relay signaling** off, tickets are dialled using
  direct addresses only and no relay is contacted.
- Under **Iroh** > **Discovery**, **Fresh addresses (DHT)** is on by default. It publishes
  a short-lived signed reachability record for approved contacts on the public
  BitTorrent Mainline DHT under a pairwise-salted target, and looks up a
  contact's current record only when a connection is requested and saved
  addresses fail. It uses no Mithaq server and runs no timer or background
  refresh. Turning it off shows a warning first; without it, stale saved
  addresses can fail to connect. **Iroh address discovery** is off by default;
  turning it on shows a privacy warning and enables Iroh's public DNS/pkarr
  discovery, which continuously publishes and looks up this device's addresses
  through Iroh's infrastructure.
- Invite codes carry the Iroh ticket when Iroh is on, so a contact can be
  added across the internet without any rendezvous server.
- Under **Pairing**, short pairing codes are on by default. They need
  Rendezvous and Iroh, and Mithaq creates one only when another device has a
  way to reach this phone (a selected relay or a public direct address). The
  pairing server (`rendezvous.wisp.mooo.com` by default) only swaps the ticket
  for a code and carries no messages.
- Under **STUN**, the STUN toggle, server list and last measurement live
  alongside Iroh.

## Documentation

See [`V1.md`](V1.md) for the locked v1 scope, frozen API contract,
and remaining release gates, [`ARCHITECTURE.md`](ARCHITECTURE.md) for
the current design (including the DHT endpoint refresh),
[`FUTURE.md`](FUTURE.md) for captured field failures, design notes
and post-v1 work such as per-app network permissions, and
[`IDEAS.md`](IDEAS.md) for uncommitted ideas that are not tasks or
plans.

## Licence

Apache License 2.0. See [`LICENSE`](LICENSE).
