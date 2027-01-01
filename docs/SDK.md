# Mithaq SDK guide

The Mithaq SDK lets an Android application talk to approved contacts through the
Mithaq app. Mithaq handles identity, contacts, discovery, transport selection
and Noise encryption; your application gets socket-equivalent byte streams and
an HTTP/1.1 client/server over the same approved connections. Application data
is opaque to Mithaq.

Applications depend only on `io.github.iamfaizankhalid.mithaq:sdk` and never
link against Mithaq's private `:core` module. The public API lives in the
`com.iamfaizankhalid.mithaq.sdk` package.

## Requirements

- Android 8.0 (API 26) or newer.
- The Mithaq app installed on the device.
- The user has approved your app in Mithaq's **Apps** tab.
- At least one approved contact with a reachable device before a connection can
  be opened.

Debug builds of the SDK talk to the debug Mithaq app
(`com.iamfaizankhalid.mithaq.debug`), and the published release SDK talks to
the release Mithaq app. See the [developer guide](DEVELOPERS.md) for local SDK
publication and debug builds.

## Add the dependency

The SDK is published to Maven Central:

```kotlin
dependencies {
    implementation("io.github.iamfaizankhalid.mithaq:sdk:1.0.2")
}
```

Make sure your project includes `mavenCentral()` in its repositories.

For local development against this repository, publish the SDK to your Maven
local repository and use the same version with `mavenLocal()`:

```sh
./gradlew :sdk:publishToMavenLocal
```

## Quick start

### 1. Bind and request approval

Create one long-lived `MithaqClient`, pass callbacks, and call `bind()`.
Binding automatically registers your application with Mithaq. The first
registration is **pending** until the user allows your app in Mithaq; until
then your app receives no contact or connection data.

```kotlin
private val client = MithaqClient(
    context = applicationContext,
    events = object : MithaqEvents {
        override fun onApplicationState(state: Int) {
            when (state) {
                MithaqSdk.APP_STATE_PENDING -> {
                    // Explain why access is needed and offer a button that calls:
                    // openMithaqAppAccess(context)
                }
                MithaqSdk.APP_STATE_REGISTERED -> {
                    // Approved and ready to use.
                }
                MithaqSdk.APP_STATE_SUSPENDED -> {
                    // Approved, but Mithaq's universal suspend switch is active.
                }
                MithaqSdk.APP_STATE_UNAVAILABLE -> {
                    // Mithaq is not installed, not running, or otherwise unavailable.
                }
            }
        }

        override fun onDeviceReachabilityChanged(deviceId: String, reachability: Int) {
            // REACHABILITY_UNKNOWN, REACHABILITY_UNREACHABLE, REACHABILITY_CONNECTING
            // or REACHABILITY_REACHABLE.
        }

        override fun onContactChanged(contactId: String) {
            // A contact was added, changed or removed; re-query contacts().
        }
    },
)

client.bind()

// From a user action while the app is pending:
openMithaqAppAccess(context)

// Call when your application is finished:
client.unbind()
```

`bind()` is asynchronous. Use `onServiceConnected()` to know when the binder
is ready for `listen()` or other calls, or call methods that wait for the
service where applicable. `unbind()` unregisters your application, closes its
ports and resets live connections.

Callbacks run on binder threads. Do not block in them; hand blocking work to a
background thread or coroutine dispatcher.

### 2. Read contacts, devices and reachability

`deviceId()` and `deviceName()` return this device's own Mithaq identity.
`contacts()` fetches one immutable `ContactBook` snapshot of approved contacts
and their linked devices. It also behaves as a `List<Contact>` and provides
`contact(id)`, `devices(contactId)`, `device(deviceId)` and
`contactForDevice(deviceId)` lookups without additional binder calls; each
returns `null` or an empty list when the contact or device is not public.
Re-query `contacts()` after `onContactChanged(contactId)` to get a fresh
snapshot.

`Contact` and `Device` contain contact-book metadata only. Reachability is
separate: `reachability(deviceId)` reads the last known state without network
work, while `refreshReachability(deviceId)` asks Mithaq to try reaching the
device and returns the current state. Updates arrive through
`onDeviceReachabilityChanged(deviceId, reachability)`.

```kotlin
val ownDeviceId = client.deviceId()
val ownDeviceName = client.deviceName()
val contacts = client.contacts()
for (contact in contacts) {
    for (device in contact.devices) {
        val state = client.reachability(device.id)
        val owner = contacts.contactForDevice(device.id)
        // Use device.id as the address when calling connect().
    }
}

client.refreshReachability(deviceId)
```

Device IDs are opaque, case-sensitive addresses. Ports are numeric endpoints
from `1` to `65535` inside the peer application; they are not operating-system
ports.

### 3. Raw byte streams

`connect()` and `listen()` give you blocking, ordered, duplicate-free byte
streams. Both `connect()` and stream reads/writes block, so run them off the
main thread. A listener callback also runs on a binder thread; hand off long
work before reading or writing.

```kotlin
private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)

// Start listening once the Mithaq service is connected.
val listener = client.listen(8080) { connection ->
    io.launch {
        connection.use { conn ->
            val request = conn.getInputStream().bufferedReader().readLine()
            conn.getOutputStream().write("echo: $request\n".toByteArray())
            conn.shutdownOutput()
        }
    }
}

// On a background thread:
val connection = client.connect(deviceId, 8080, timeoutMs = 30_000)
connection.use { conn ->
    conn.getOutputStream().write("hello\n".toByteArray())
    conn.shutdownOutput()
    val reply = conn.getInputStream().bufferedReader().readText()
}

listener.close()
```

`Connection` supports:

- Blocking `read()` / `write()` plus `InputStream` and `OutputStream`.
- `readTimeoutMs` for read timeouts.
- `shutdownOutput()` to send FIN while still reading.
- `shutdownInput()` to discard incoming bytes while still writing.
- Standard Java socket exceptions for unknown devices, refused ports, timeouts,
  no route and resets.

A peer port with no listener refuses the connection. Closing the `Closeable`
returned by `listen()` stops accepting new connections on that port; existing
connections continue until closed.

### Waking a background app (optional manifest declaration)

By default a port with no listener refuses new connections. An approved app
that wants Mithaq to wake it when a connection arrives can declare a wake
service in its manifest; no SDK or AIDL change is required:

```xml
<service
    android:name=".MyWakeService"
    android:exported="true"
    android:permission="com.iamfaizankhalid.mithaq.permission.ACCESS_SERVICE">
    <intent-filter>
        <action android:name="com.iamfaizankhalid.mithaq.action.WAKE" />
    </intent-filter>
    <meta-data
        android:name="com.iamfaizankhalid.mithaq.WAKE_PORTS"
        android:value="8080,8081" />
</service>
```

Debug Mithaq builds use `<mithaqPackage>.debug` and its matching permission.
Mithaq discovers the service through its package-visibility queries, accepts
the first incoming stream for that app and contact without reading it (the
sender is back-pressured by the normal receive window), and binds the service
explicitly. The service must verify the caller UID against the installed
Mithaq package by handling binder transaction
`IBinder.FIRST_CALL_TRANSACTION + 0x57` and returning `true` only for Mithaq;
its `onTransact` should then start the app/repository and open the declared
ports. `onBind` must return `null` for any other intent action. Mithaq releases
the held stream once the app calls `listen(port)` for the target port, and
resets it if this does not happen within 15 seconds. Further streams for the
same app and contact are rejected as busy while one is held.

The wake binding stays until no held or live stream needs the app. A
force-stopped app cannot be woken by Mithaq (Android stops its services and
bindings until the user acts); background restrictions and OEM battery
policies may also delay or refuse process start, so keep a visible
notification/fallback where the platform requires it.

### 4. HTTP/1.1 client and server

The SDK includes a blocking HTTP/1.1 client and a single-port server on top of
the same connections. Each request uses one connection and closes it
(`Connection: close`). The `MithaqHttpServer` and `MithaqHttpClient`
constructors that accept a `Context` own and bind their own `MithaqClient`; pass
an existing `MithaqClient` instead if your app also uses raw connections.

```kotlin
val server = MithaqHttpServer(context, port = 8080)
server.start { request ->
    when (request.path) {
        "/echo" -> MithaqHttpResponse(200)
            .header("Content-Type", "text/plain")
            .body(request.bodyText())
        else -> MithaqHttpResponse(404)
    }
}

// Run blocking HTTP calls on a background thread.
val http = MithaqHttpClient(context)
val response = http.get("mithaq://$deviceId:8080/echo?name=x").execute()
val body = response.bodyText()

http.close()
server.close()
```

The URL format is `mithaq://DEVICE_ID[:PORT]/path?query`. If the port is
omitted, port `80` is used. `MithaqHttpServer.start()` can be called before the
owned client finishes connecting; when sharing an external `MithaqClient`, make
sure its service connection is ready first.

The HTTP layer supports normal HTTP methods, request/response headers, status
codes, `Content-Length`, chunked body decoding and configurable header/body
limits. It does not add TLS, HTTP/2, WebSocket, redirects, cookies or JSON
handling. Mithaq already encrypts and authenticates the underlying connection.
`execute()` throws `NetworkOnMainThreadException` if called on the main thread.

## Threading and errors

- Perform `connect()`, stream reads/writes and HTTP `execute()` calls on a
  background thread.
- Callbacks from `MithaqEvents` and `MithaqConnectionListener` run on binder
  threads; never block them.
- Connections fail with standard Java exceptions: `UnknownHostException` for
  an unknown device, `ConnectException` when the peer port is closed,
  `NoRouteToHostException` when no path is available, `SocketTimeoutException`
  on timeout, `SecurityException` when your app is not allowed, and
  `SocketException` on resets or closed streams.
- Your app can only see approved contacts and connect after Mithaq has approved
  it. Until then it remains registered as pending and receives no data.
- Mithaq's universal suspend switch pauses connections and discovery. When it
  is active, applications see `APP_STATE_SUSPENDED`; resuming restores normal
  connections.
- Per-app limits on mobile data, Wi-Fi and internet are not part of v1. See
  [`SCOPE.md`](SCOPE.md) for the frozen API contract and [`FUTURE.md`](FUTURE.md) for
  later plans.

## Reference

The public API lives in the `:sdk` module:

- `MithaqSdk` — constants, status codes and `openMithaqAppAccess()`
- `MithaqClient` — binding, registration, `deviceId()`, `deviceName()`, `contacts()`, reachability, `listen()` and `connect()`
- `Contact`, `Device`, `ContactBook` — approved contact-book snapshot and lookups
- `MithaqEvents` — service, application-state, device-reachability and contact-book callbacks
- `Connection` — blocking byte stream with socket-style semantics
- `MithaqHttpClient`, `MithaqHttpServer`, `MithaqHttpRequest`, `MithaqHttpResponse`,
  `MithaqHttpCall` and `MithaqHttpUrl` — HTTP/1.1 client and server

Source: [`sdk/src/main/java/com/iamfaizankhalid/mithaq/sdk`](../sdk/src/main/java/com/iamfaizankhalid/mithaq/sdk).
For repository build and publishing instructions, see the
[developer guide](DEVELOPERS.md).
