<p align="center">
  <img src="app/src/main/res/drawable-nodpi/ic_mithaq_brand.png" width="132" alt="Mithaq app icon">
</p>

<h1 align="center">Mithaq</h1>

<p align="center">
  <strong>Private, direct connections between Android devices.</strong><br>
  An app for approved contacts and approved apps—and an SDK for developers who want to build on the same private connection layer.<br>
  No account. No Mithaq cloud. No ads.
</p>

<p align="center">
  <img alt="Platform" src="https://img.shields.io/badge/platform-Android%208.0%2B-3DDC84?logo=android&logoColor=white">
  <img alt="License" src="https://img.shields.io/badge/license-Apache%202.0-0F4D3A">
  <img alt="Version" src="https://img.shields.io/badge/version-1.0.1-0F4D3A">
</p>

---

## ✨ What is Mithaq?

Mithaq is the secure connection layer for compatible Android apps. It finds another approved device nearby or across the internet, chooses the best available route, and gives apps a private connection to use.

Think of it as the road, not the cargo: Mithaq does not read, store or acknowledge the data an app sends through a connection.

- **If you are using the app:** approve devices and apps, then connect through compatible apps such as Najwa.
- **If you are building an app:** add the Mithaq SDK to your Android project and get approved, encrypted, socket-like connections without building your own discovery, pairing or transport layer. See the [SDK guide](docs/SDK.md).

Mithaq is designed for everyday privacy:

- **Every device approves you first.** No device can connect until both sides accept.
- **You choose which apps may connect.** Every app starts locked and waits for your permission.
- **No account and no Mithaq cloud.** Your identity lives on your device. Optional pairing codes use a small rendezvous server only to swap connection tickets; relays, STUN and DHT help establish paths when needed.
- **Connections adapt automatically.** Shared Wi-Fi, Bluetooth, Wi-Fi Direct, a local hotspot or the internet — Mithaq keeps the link working and upgrades it when a faster path appears.

## How it works

1. **Add a device.** Find a nearby device, scan a QR code, use a 6-character pairing code or invite code, or import a Mithaq identity from your phonebook. The other device confirms the request.
2. **Allow your apps.** Open **Apps**, review what is asking for access, and allow only the apps you trust.
3. **Connect.** Compatible apps—such as Najwa, or your own app built with the SDK—use Mithaq to reach your approved devices. Mithaq picks the route, encrypts the connection end to end with Noise, and keeps it alive when the network changes.

## Ways Mithaq connects

| Route | Best for | What you need |
|---|---|---|
| **Shared Wi-Fi / LAN** | Same home, office or hotspot | Both phones on the same network |
| **Bluetooth** | Nearby phones with no shared network | Bluetooth on and nearby-device permission |
| **Wi-Fi Direct** | Direct phone-to-phone Wi-Fi | Wi-Fi on; no router required |
| **Wi-Fi Aware** | Compatible phones, no router | Hardware support on both phones |
| **Local-only hotspot** | No shared network and no internet | Share your hotspot QR and let the other phone scan it |
| **Internet (Iroh)** | Devices in different places | Internet; direct when possible, selected relays as fallback |

Mithaq tries the available paths in parallel and keeps the strongest one, switching transparently if your network changes.

## 🔒 Private by design

- **End-to-end authentication and encryption.** Every device has a unique identity key, and sessions are protected with Noise IK.
- **Explicit approval.** Unknown devices must solve a small proof of work, requests are rate-limited, and nothing is shared before you tap **Allow**.
- **No message storage.** Mithaq forwards opaque streams and does not keep app data.
- **Universal suspend switch.** One tap closes every connection and pauses discovery. Your identity, contacts, devices, settings and phone radios stay untouched. Updates still work while connections are suspended.
- **Visibility control.** Turn off **Visible to nearby devices** when you do not want to be found on the local network.
- **App lock.** Protect Mithaq with a PIN and fingerprint.
- **Private backup.** Back up identity, contacts and settings to a password-protected file that can only be restored once.

## 📱 Handy features

- **Nearby discovery** for phones on the same Wi-Fi or Bluetooth, without listing your own device.
- **MithaqDrop**: hold two phones close to share a contact; both devices confirm before anything is shared.
- **Add-device step:** keep a newly added device on its own, file it under an existing contact, give it a name, or link it to a phone contact.
- **Phonebook import and contact photo sync:** linked phone contacts store every device public key of that contact; photo sync supports Off, Phone to Mithaq, Mithaq to phone and Bi-directional options.
- **Connection test** with plain-language checks for network, routes, radios, pairing, listeners, direct transports, relay paths, STUN/NAT and recent activity.
- **Share app logs** for support, with seven days of local history and no automatic upload.
- **Optional update checks** — Hourly, Daily, Weekly or Off. **Auto-download updates** is on by default while checks are enabled: Mithaq fetches the release APK in the background, then asks before opening Android's installer. The prompt shows the GitHub release description. **Later** asks again in four hours, and **Skip this version** hides that release and removes its download. Without a downloaded APK, **Install** opens the release page in your browser.
- **Detailed device screen** showing status, live paths, last connected path and muted-grey `Up:` / `Down:` traffic totals.

## 🛠️ Build with Mithaq

Mithaq is also a platform for Android developers. Add the SDK to your app to use the same approved, encrypted connections the Mithaq app uses.

```kotlin
dependencies {
    implementation("io.github.iamfaizankhalid.mithaq:sdk:1.0.2")
}
```

With the SDK your app can:

- Open socket-style, ordered byte streams with `MithaqClient.connect()` and `listen()`, complete with `InputStream`/`OutputStream`, half-close and standard Java socket errors.
- Serve and consume a blocking HTTP/1.1 client and server over `mithaq://DEVICE_ID:PORT/path`.
- Register automatically for approval and receive app-state, contact and reachability callbacks.

Mithaq owns identity, contact approval, discovery, transport selection and Noise encryption. Your app owns its own data and protocol.

Start here:

- **[SDK guide](docs/SDK.md)** — dependency setup, approval and lifecycle, contacts, raw connections and complete HTTP client/server examples.
- **[Developer guide](docs/DEVELOPERS.md)** — repository modules, local builds, SDK publishing and platform details.

## 📦 Install

Mithaq **1.0.1** requires **Android 8.0 or newer**.

Download the signed APK for your phone's architecture (or the universal APK) from the [Releases page](https://github.com/IamFaizanKhalid/Mithaq/releases) when published. Remaining release checks are tracked in [`docs/VALIDATION.md`](docs/VALIDATION.md).

## 📚 Documentation

- [`docs/SDK.md`](docs/SDK.md) — use the Mithaq SDK in your Android app, with usage examples
- [`docs/DEVELOPERS.md`](docs/DEVELOPERS.md) — repository layout, build and publishing details
- [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) — how identity, discovery, transports and connections work
- [`docs/SCOPE.md`](docs/SCOPE.md) — locked v1 scope and API contract
- [`docs/VALIDATION.md`](docs/VALIDATION.md) — release checks and validation evidence
- [`docs/SECURITY_REVIEW.md`](docs/SECURITY_REVIEW.md) — security review
- [`docs/FUTURE.md`](docs/FUTURE.md) — post-v1 plans, including My devices, contact labels and P2P servers
- [`docs/IDEAS.md`](docs/IDEAS.md) — uncommitted ideas

## License

Mithaq is released under the [Apache License 2.0](LICENSE).
