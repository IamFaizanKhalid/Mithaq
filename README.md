# Mithaq

Mithaq is an application-agnostic peer-to-peer connectivity platform for
Android. It owns identity, contacts, on-demand discovery, transport selection,
Noise-authenticated sessions, generic virtual streams, and routing. It does not
parse, store, or acknowledge application data.

## Modules

| Module | Public | Contents |
|---|---|---|
| `:sdk` | yes | AIDL contract and client-facing constants |
| `:core` | no | Identity, contacts, discovery, transports, sessions, routing |
| `:app` | no | Compose UI and the exported bound service |

Applications depend only on `com.iamfaizankhalid.mithaq:sdk`. They never link
`:core`.

## Build

Requires JDK 21 and Android SDK platform 36.

```sh
./gradlew :app:assembleDebug
./gradlew :sdk:publishToMavenLocal
```

The SDK is published as:

```text
com.iamfaizankhalid.mithaq:sdk:0.2.0-m1
```

## Platform

- `minSdk` 26, `compileSdk`/`targetSdk` 36.
- `ACCESS_LOCAL_NETWORK` is intentionally **not** declared while targeting 36;
  it becomes mandatory at target 37.
- Transports: LAN TCP/UDP first, then Bluetooth LE L2CAP when there is no
  shared Wi-Fi. Both carry the same Noise-authenticated byte stream. A
  Bluetooth session upgrades itself to the LAN when both devices share a
  network; only one active path is kept.
- Discovery and opening the app never dial saved contacts. Connections start
  only on an explicit user or app request; a contact that is visible on the
  LAN is shown as "Nearby".
- Apps must be allowed in Mithaq before they can read contacts or open
  connections. Until then they stay registered as pending and receive no data.
- Adding someone sends an authenticated connection request. The new contact
  stays blocked until the recipient taps **Allow**; no app streams,
  availability, or messages flow before that.
- Unknown requesters must solve a small SHA-256 proof of work, and requests
  are rate-limited per identity, per source host, and globally. Pending
  requests expire after 24 hours.
- With Wi-Fi and Bluetooth both off there is no radio path; Mithaq never
  routes through a cloud relay.
- Optional decentralized discovery (off by default) can find a contact's
  current public endpoint or Iroh ticket through a user-configured Kademlia
  DHT. It carries no messages, does not traverse NAT, and Mithaq does not run
  or ship a public bootstrap node.
- Iroh relays are off by default: when Iroh is on, Mithaq uses direct paths
  (LAN, global IPv6 or a mapped port) unless the user enables a relay. Iroh's
  own DNS/pkarr address discovery is disabled. STUN is opt-in and sends no key
  or contact ID.
- Invite codes carry the Iroh ticket when Iroh is on, plus any router-mapped
  public IPv4 endpoint (the port mapping is required; a STUN address alone does
  not open the NAT). This lets a contact be added across the internet without
  any rendezvous server.
- Short pairing codes are optional and off by default. The ticket is sealed
  with a secret that stays between the two devices, so the rendezvous server
  only stores ciphertext and cannot read either endpoint.

## Documentation

See [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md).

## Licence

Apache License 2.0. See [`LICENSE`](LICENSE).
