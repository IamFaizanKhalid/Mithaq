# Future work

These are designs we have discussed but **not implemented**. Nothing here
describes current behaviour; treat it as a plan that still needs approval and
testing. For uncommitted ideas that are not tasks or plans, see
[`IDEAS.md`](IDEAS.md).

## Next in line: authenticated endpoint refresh (fresh peer addresses)

**Status:** next in line. Design captured 2026-12. Not implemented.
**Field failure captured:** 2026-12-18 (see below).

### Why this is next

Mithaq already has the internet transport pieces: Iroh QUIC, relay fallback,
STUN, PCP/NAT-PMP/UPnP, a fixed UDP port and a TCP fallback. The missing piece
is not another transport. It is addressing.

A contact stores the Iroh ticket captured at pairing. That ticket contains the
endpoint id, the relay URL and the direct addresses that were valid at the
time. A newer ticket is exchanged only when a session already exists. After a
network change, the saved direct addresses can therefore be stale. Relay may
rescue the connection, but then the path is relayed rather than direct. If
relay is off or blocked, the contact can look unreachable even though both
phones are online.

The next milestone is to resolve a fresh, signed endpoint record before
dialing, try the peer's current direct candidates first, and keep relay as the
fallback.

### Field failure captured 2026-12-18

This is a record of an observed failure, not a fix. Two paired phones
(Galaxy A35 and Galaxy A07) last had a live session at 07:53 PKT. Later both
were online on different networks with no shared LAN, and relay was the only
viable path. Relay, STUN, rendezvous and TCP fallback were enabled.

A35 could not reach A07:

- One direct message stayed `SENDING` from 14:24:10 PKT; an earlier group
  message ended `FAILED` with `could not open a Mithaq stream to
  K436CQM4VZIKBS7VC4FEFFQGEY`.
- A call attempt failed with the same stream-open error.
- A35's Iroh dials repeated every ~12 s and ended `Timed out waiting for
  12000 ms`; TCP fallback failed with `Host unreachable` or 3 s timeouts;
  Wi-Fi Direct attempts to the stale `192.168.49.200:47821` failed;
  reachability logged repeated failures (up to `#43`) with a 60 s cooldown.
- A07 recorded no incoming stream from A35 until the relay session at
  14:28:43.

The stored ticket on A35 for A07 disagreed with A07's current ticket, most
importantly in its relay URL:

```text
Stored on A35 for A07 (lastConnectedAt 07:53:15 PKT):
  relay=https://euc1-1.relay.n0.iroh.link./
  addrs=[10.130.156.92:47822, 223.123.13.218:18170, 223.123.13.218:47822,
         [2402:ad80:ad:5e3:1:0:2641:38e1]:34710,
         [2402:ad80:198:c040:1:0:25f7:5924]:34710]

A07's current ticket (logged 14:26:39 PKT):
  relay=https://aps1-1.relay.n0.iroh.link./
  addrs=[10.135.51.25:51586, 100.116.145.121:51586,
         [2402:ad80:b3:afcb::89]:60972,
         [2402:ad80:b3:afcb:1:0:27af:8e64]:60972,
         [2402:ad80:190:8f08:1:0:27af:95a6]:60972]
```

A07's stored ticket for A35 was stale in its addresses too
(`lastConnectedAt` 07:53:16 PKT; old addrs included `100.153.61.4:54246`,
`151.123.144.163:40743` and `192.168.100.80:54246`; A35's current ticket at
14:28:14 had `relay=https://aps1-1.relay.n0.iroh.link./` with
`100.159.105.249:47822`, `192.168.1.64:47822` and IPv6 port `57371`). Its
relay URL happened to still match A35's current relay; A35's stored relay URL
for A07 did not. Both phones had the same default n0 relay set selected
(Asia Pacific and Europe), yet the ticket records whichever single relay
Iroh currently homes on, and that can change between sessions.

Why the stale tickets blocked the connection:

- A contact stores the peer's ticket `{id, relay, addrs, tcp}` in
  `contacts.json` (`iroh`). `IrohTransport.ticket()` fills it from the
  endpoint's current direct addresses and single currently selected relay.
- Tickets are exchanged only over a live session. `ConnectionManager` sends
  `ENDPOINT_INFO` when a session or standby starts and through
  `broadcastEndpointInfo()`, and only stores a fresh ticket in
  `onEndpointInfo`. `MithaqEngine` calls `broadcastEndpointInfo()` on start,
  network change and rebound, but with no live session there is no peer to
  send it to. Rendezvous is used only to create or claim pairing codes for
  adding contacts (`createPairingCode`/`joinWithCode`).
- `ConnectionManager.connect()` and `dialIroh()` dial the stored
  `contact.irohTicket` as-is with a 12 s timeout. `dialTcpFallback()` derives
  its TCP candidates from the same stored ticket, and reachability retries
  reuse it behind `ReachabilityBackoff` (30 s rising to 60 s max). A stale
  relay/address set can therefore keep every outbound attempt failing until
  an inbound session happens to arrive.

Observed recovery, not a fix: at 14:28:43 PKT A07's retry connected to A35
over the `aps1-1` relay URL it still had; the live session then exchanged
fresh tickets and the two pending messages (one stuck `SENDING`, one
`FAILED`) were delivered at 14:28:56–57. Both stored tickets refreshed after
the session came up (`lastConnectedAt` 14:28:43/44 PKT). TCP 443 to both n0
relay hosts succeeded from both phones, so the failure was the stale
ticket/relay state, not the network being offline.

### Endpoint record

A signed, short-lived record rather than an opaque ticket string:

```text
contactId, endpointId, relay, directAddresses, tcpAddresses,
issuedAt, expiresAt, signature
```

- Signed with the identity key and verified against the contact's public key.
- Short TTL, for example 10–15 minutes.
- Reachability data only. It never contains application payload.
- Expired or badly signed records are rejected and the saved ticket is used.

### Flow

1. Publish the record on app start, network change, relay change and public-IP
   change. Refresh it while internet is enabled.
2. Before dialing a saved contact, fetch the latest record and verify its
   signature and expiry.
3. Try its direct candidates first.
4. Fall back to the saved ticket.
5. Fall back to relay if direct fails.
6. If the session starts relayed, exchange fresh endpoint information and let
   Iroh attempt the direct upgrade.

### Lookup service

- Reuse the rendezvous server, but add an authenticated endpoint-record store.
- Key records by a pairwise lookup token derived from the shared contact
  secret, not the raw contact id, so the server does not learn the contact
  graph.
- Store only the signed opaque record, with a short TTL and read/write rate
  limits.
- Self-hosting must remain possible.
- Optional later: opt-in Iroh pkarr/DNS publication for users who accept
  public exposure of the node id and addresses.

### What not to do

- Do not add another transport or reimplement hole punching. Iroh already does
  QUIC, UDP hole punching, relay fallback and path migration.
- Do not make TCP fallback the main internet path. It is useful for IPv6 and
  port-mapped networks, but most mobile carriers block inbound TCP.
- Do not publish endpoint records by default.
- Do not keep trying a direct address that has failed repeatedly; move it
  behind the relay until it is refreshed.
- Do not treat a relay connection as proof that the direct address is bad;
  the peer may simply be offline.
- Do not make the lookup mandatory. The saved ticket remains a fallback.

### First slice

1. Add the signed record and its TTL.
2. Publish on network change.
3. Fetch before the Iroh dial.
4. Keep the saved ticket as fallback.

No DHT, no pkarr and no public DNS publication in the first slice.

### Acceptance criteria

- After one side changes from Wi-Fi to mobile data, the other side connects
  directly without a relay when NAT allows it.
- If direct fails, relay still connects.
- A stale or tampered record is rejected and the saved ticket is used.
- The lookup service stores no application payload.
- Diagnostics show record age and whether the path is direct or relayed.

### Testing

- Two devices on different networks; move one from Wi-Fi to mobile data and
  connect.
- Restart one device and connect from the saved contact.
- Disable relay and verify a direct-only connection.
- Test a symmetric-NAT pair and verify relay fallback.
- Tamper with a signature and expire a record; verify both are rejected.
- Confirm the pairwise token does not expose the contact graph.

## Identity backup and restore

**Status:** needs a proper design before publishing. The current restore must
not ship as-is. Captured 2026-12.

### Problem

Mithaq currently treats one X25519 key pair (`identity.json`) as both the
device and the person. `IdentityBackup` copies that key pair, and restore
overwrites `identity.json` while leaving contacts, settings, sessions and app
grants in place. Nothing distinguishes two live copies of that key.

Restoring the same backup on a second phone gives both phones the same
ContactID, public key and Bluetooth tag, but different endpoints, tickets and
local stores. Peers cannot tell them apart: tickets flap, sessions and prekeys
collide, duplicate links are closed, and messages/acks split. Restoring over an
existing install also mixes the old identity's contacts and settings with the
restored key. Neither copy can be revoked on its own.

The backup screen also promises "moving to a new device", which the current
device-key model cannot support safely.

### Goal

Make backup and restore a first-class, non-destructive operation that:

- never creates two devices that claim to be the same device;
- can move a person to a new phone without silently leaving a live copy;
- can recover after loss, reinstall or a broken phone;
- carries Mithaq-owned data completely and atomically;
- never carries application payloads;
- has a clear answer for an old device that stays offline.

This is not a destructive "backup means reset" workaround. If the identity
model cannot support a safe non-destructive restore, fix the identity model
first.

### Recommended direction: identity root plus device keys

Separate the stable thing a contact trusts from the key a device uses:

- A long-lived identity root key defines the person. `ContactID` derives from
  this key and stays stable across devices.
- Every installation generates its own device key pair and random `deviceId`.
- The root key signs a device certificate:
  `{contactId, deviceId, devicePublicKey, issuedAt, capabilities}`.
- Noise sessions authenticate the device key, bind the device certificate and
  ContactID into the handshake, and expose the verified device id.
- Contacts pin the root public key and keep the set of certified devices with
  the highest signed roster and revocation record.
- A device can be added or revoked with a signed roster update. A session from
  an unknown or revoked device is rejected.
- Backup exports the root key and Mithaq data. Restore generates a fresh device
  key and certificate; it never copies a device private key.
- Restoring the same backup twice creates two certified devices, not two
  copies of one device. That is a visible multi-device state the user can
  revoke, not a silent duplicate.

This also gives My devices a proper foundation: own devices are certified
devices under one identity, not a collection of unrelated contact identities.
The existing My devices roster design must be reconciled with this before
implementation.

### Backup contents

Include:

- identity root key pair and display name;
- contacts: ContactID/public key, alias, person grouping, blocked state;
- safe Mithaq settings: transport toggles, privacy choices, relay selection;
- schema version, KDF parameters and creation time.

Exclude:

- device private keys, session keys, tickets, endpoints and BLE state;
- pending or rejected requests, connection history and replay state;
- app registrations and granted permissions (re-approve on the new device);
- the app-lock PIN (set it again);
- MithaqDrop, visibility and other device-specific state;
- every application payload, including Najwa messages and its E2EE state.

Contacts and settings are optional at export, but a bundle containing them
must be encrypted. A bundle with contacts or a private key must require a
password. Use a versioned file bundle rather than a QR-sized string once
contacts and settings are included.

### Restore flow

1. Validate and decrypt the bundle completely before changing local state.
2. Show the identity being restored and the current device being replaced.
3. Stop the engine and write a reset/restore journal marker.
4. Reset identity-bound state, not just `identity.json`.
5. Write the restored root identity and data atomically.
6. Generate a new device key and certificate for this installation.
7. Notify registered apps that the identity context changed.
8. Restart the engine.
9. When the old device reconnects, deliver the signed roster or revocation so
   it locks or shows "this identity was moved" instead of continuing silently.

A failure must leave either the old state or a resumable reset, never a
half-restored identity.

### Old device and offline copies

- A signed roster or revocation record is authoritative when devices meet.
- An old device that stays offline cannot be stopped. On its next contact it
  must learn it is superseded or revoked and stop using the identity.
- Do not promise remote wipe without an online authority.
- Do not rely on `ANDROID_ID`, hardware serials or Keystore device binding for
  a "same device only" rule. They are unreliable across reinstall/reset and are
  not a security boundary.

### What not to do

- Do not keep the current copy-the-key restore.
- Do not ship destructive "backup means reset" as the final design.
- Do not treat a restored backup as a second live copy of one device.
- Do not silently replace a contact's device set when a new device appears.
- Do not put application payloads in the Mithaq backup.
- Do not make a QR code the only transport for a contacts bundle.
- Do not make a server the only way to restore.

### Acceptance criteria

- Restoring on a second device while the first is online results in two
  certified devices under one identity; the user sees both and can revoke one.
- Revoking the old device stops its sessions; on reconnect it locks itself.
- A backup never includes application payloads.
- Restore is atomic across process death, disk-full and bad-password failures.
- Contacts and settings survive a move; stale endpoints and tickets do not.
- An unencrypted bundle containing contacts is refused.
- Duplicate `(contactId, deviceId)` cannot create two active sessions.
- A restored device has a new device key; the old device key is not reused.

### Testing

- Back up on A, restore on B, both online: two devices visible; revoke A; A
  reconnects and locks.
- Restore the same bundle on C: three certified devices, each visible and
  individually revocable.
- Restore with a wrong password, corrupt bundle or truncated bundle: no local
  state changes.
- Kill the process during reset and during import; verify recovery.
- Move contacts and settings, then confirm endpoints and tickets are
  re-discovered rather than restored.
- Confirm Najwa data is untouched by Mithaq's backup and that the app is told
  the identity changed.
- Migrate two devices that share an old v1 key: detect the conflict and require
  one copy to reset.

### Open questions

- Is the stable identity a person/account, or does ContactID remain per device
  and My devices stays a separate grouping? Pick one before coding.
- Does the root key live on every device, or only on a primary device that
  certifies others? A revoked device must not be able to re-authorise itself.
- How is a lost-phone recovery authorised without the old device: root backup
  password only, or an additional recovery key?
- Should contacts and settings be in the default bundle or opt-in?
- How do apps receive an identity-changed event, and what must they clear?
- How do legacy v1 identities migrate to device certificates?

## Per-app network permissions

**Status:** not implemented. Idea captured 2026-12.

### Goal

Let the user decide, per allowed application, where that application's Mithaq
traffic may go:

- stay on the local network,
- use the internet over Wi-Fi,
- use the internet over mobile data,
- or fall back to Bluetooth and Wi-Fi Direct only.

Today every allowed app can use every path the engine has. The permission is
per app, not per contact, because the same contact connection is shared by all
apps.

### Recommended model: three scopes, not two radios

Expose three independent toggles:

| Toggle | Allows | Notes |
|---|---|---|
| **Wi-Fi network** | Same-network LAN, plus internet over Wi-Fi | Does **not** include Wi-Fi Direct |
| **Mobile data** | Internet over cellular | Only meaningful when Internet is on |
| **Internet** | Leaving the local network (Iroh direct or relayed) | Off means LAN/BT/Wi-Fi Direct only |

Bluetooth and Wi-Fi Direct remain available as the nearby fallback. Defaults
are all on.

| Wi-Fi network | Mobile data | Internet | Effective |
|---|---|---|---|
| On | On | On | Everything |
| On | Off | On | LAN + internet over Wi-Fi + nearby |
| Off | On | On | Internet over cellular + nearby |
| On | Off | Off | LAN + nearby only |
| Off | Off | On/Off | Nearby only (Bluetooth / Wi-Fi Direct) |

This covers the original request (block mobile data, block Wi-Fi, or both)
while also allowing the most useful case: **local network only**.

The toggle UI should gray out **Mobile data** when Internet is off, and gray
out **Internet** when both physical links are off. A one-line summary under the
toggles should state the result in plain words, for example
`Allowed: nearby + this Wi-Fi` or `Nearby only`.

### Alternative considered: four explicit tiles

- **Nearby** — Bluetooth and Wi-Fi Direct
- **This Wi-Fi** — same-network LAN
- **Internet over Wi-Fi**
- **Internet over mobile data**

This is more precise but harder to explain and to enforce cleanly for Iroh,
because an Iroh path does not always report whether the physical link is Wi-Fi
or cellular. Not recommended for the first version.

### Why not just "Wi-Fi" and "Mobile data"

`Wi-Fi` is a link type, not a scope. It covers both the local LAN and internet
over Wi-Fi. Two radio switches cannot express "LAN allowed, internet blocked",
which is the most useful privacy setting. Adding **Internet** as a scope fixes
that without adding another radio control.

### Enforcement

Connections are per contact and shared by every app. Permission therefore
cannot block the Noise session itself, or one restricted app would cut off
every other app using the same contact. Enforce per virtual stream:

1. **Outgoing stream:** refuse `openStream` when the current path is not
   allowed for that app. Return a distinct `BLOCKED_BY_POLICY` result rather
   than a timeout or an empty error.
2. **Incoming stream:** reject the offer for a restricted app on a disallowed
   path; do not deliver a stream ID. Rate-limit retries so a peer cannot spam
   rejections.
3. **Open streams:** re-check whenever the path changes. If an Iroh stream
   migrates from Wi-Fi to cellular and the app has mobile data off, close it
   immediately with a clear reason. A policy that only applies at open time
   would leak data after a path change.
4. **Availability:** do not advertise an app on a path that app cannot use.
   Re-broadcast availability when the path or the app policy changes, so the
   peer does not keep trying a blocked app.
5. **Reachability:** report per app. A contact should look reachable to an app
   only when at least one allowed path exists. Otherwise the app sees
   connecting/unreachable and receives `BLOCKED_BY_POLICY` if it tries anyway.
6. **Contact list:** keep contacts visible. Do not hide contacts based on app
   policy; apps need to know the contact exists.

Policy changes take effect immediately. Apps should expect streams to close
when the user changes a toggle or the active path changes.

### SDK impact

- No new transport, address or relay details are exposed to apps. The policy
  stays inside Mithaq.
- Add a stream-open result code (for example `BLOCKED_BY_POLICY`) so the app
  can explain the failure.
- `getConnectionType` and `onConnectionTypeChanged` remain direct/relayed only;
  they do not need to say Wi-Fi, mobile, Bluetooth or Wi-Fi Direct.
- Existing apps remain allowed everywhere by default.
- Possible later addition: a per-app **No relay** toggle for privacy-sensitive
  apps, since the SDK already reports relayed paths. Not part of the first
  version.

### UI

Three icon tiles fit the Settings/app-detail screen:

- **Wi-Fi network** — wifi icon
- **Mobile data** — cellular icon
- **Internet** — globe icon

Highlighted with the accent colour when allowed, gray when blocked. Every tile
must also show `Allowed` or `Blocked` text; do not rely on colour alone.
Grayed-out and disabled must look different: gray means the user blocked it,
disabled means another toggle makes it irrelevant. Show a plain-language
summary underneath.

### Caveats and risks

- **Iroh path classification is the hard part.** Local Wi-Fi, Bluetooth and
  Wi-Fi Direct are easy to classify. For Iroh we need to know whether the
  current path uses Wi-Fi or cellular. Under a VPN, or when Wi-Fi and cellular
  are both active, that can be ambiguous. Treat VPN as internet and use the
  active network; test before promising exact mobile-data blocking.
- **Metered Wi-Fi** is not covered by these toggles. A future "metered networks"
  option could cover hotel and hotspot Wi-Fi.
- **Wi-Fi Direct naming.** It uses the Wi-Fi radio but is intentionally exempt
  from the Wi-Fi network block. The subtitle must say
  "Bluetooth and Wi-Fi Direct stay available".
- **No relay detail.** An app allowed on the internet may still use a relay.
  Apps that must avoid relays need the optional No relay control later.
- **Not a firewall.** This controls Mithaq streams only. An app can still open
  its own sockets, and Mithaq cannot inspect encrypted stream contents.
- **Multiple apps, one connection.** The underlying contact connection remains
  shared; only streams are gated. Presence and discovery are unchanged.
- **Policy and stream lifetime.** Closing streams on path change is the safe
  choice for data cost; a future option could let the user finish the current
  stream first.

### What not to do

- Do not block the shared contact connection.
- Do not hide contacts or reachability data entirely.
- Do not conflate Wi-Fi Direct with the Wi-Fi network.
- Do not build a full transport-by-scope matrix.
- Do not fail silently; return a policy reason.
- Do not promise exact mobile-data enforcement under VPN or dual-network
  conditions without reliable link information.
- Do not present this as app isolation or a security boundary.

### Open questions

- Is three toggles (Wi-Fi network, Mobile data, Internet) enough, or is
  Nearby-only also worth an explicit fourth toggle?
- Should the setting live in the Apps detail screen only, or also appear in a
  global "Default for new apps" place?
- Do we need a "No relay" toggle at the same time?
- How should policy interact with metered Wi-Fi and roaming?
- Should a restricted app see `UNREACHABLE` or a new `BLOCKED_BY_POLICY`
  reachability value before it opens a stream?

### Testing plan (when implemented)

Single device:

- Toggle combinations and summary text.
- Blocked outgoing stream returns the policy error.
- Blocked incoming stream is rejected and not delivered.
- Changing a toggle closes open streams on disallowed paths.
- Availability is re-broadcast after policy/path changes.
- Accessibility: icon state is readable without colour.

Two devices:

- Mobile data on/off while the peer is only reachable over cellular.
- Wi-Fi network on/off while the peer is on the same LAN.
- Both off, peer reachable over Bluetooth and Wi-Fi Direct.
- Iroh path migration from Wi-Fi to cellular mid-stream.
- VPN on one side (Tab S5e uses Rethink DNS).

## My devices

**Status:** not implemented. Idea captured 2026-12. Depends on the identity
backup/restore design above; the current roster assumes each device has its own
identity and must be reconciled before implementation.

### Goal

Let one person group their own devices (phone, tablet, second phone) as a
trusted set, visible to each other and optionally to apps. Contacts stay as
they are; a device in **My devices** is your hardware, not a person you talk
to.

Distinct from a **person**: a person is a local grouping of devices you talk
to and is never shared. My devices is a shared membership that every member
sees. Devices in My devices are hidden from the Contacts list and shown in
Settings → Identity → My devices, with the current device pinned and not
removable.

### Add flow

Pairing stays exactly as today. Classification is the only new step.

On the requesting device (A), right after the request is sent:

- show the existing destination picker with **My devices** pinned at the top,
  then existing contacts, then **Create new contact** (name only).
- the request is already sent, so backing out changes nothing: the device
  stays a normal pending contact, as it does today.

The ordinary add flow already ends with the same picker, without the
**My devices** row: after a device is added, Mithaq offers the existing
contacts and **New contact**, which asks for the name to store the device
under. Backing out leaves the device as its own contact with its default
name, exactly as before. My devices adds the pinned ownership row to that
step rather than introducing a second picker.

On the approving device (B), the allow dialog gains the same destination
selector, defaulting to **New contact**.

The canonical action also lives in the device screen ("Move to My devices"), so
an existing contact can be reclassified later. Both paths call the same
operation.

### Membership is mutual

Ownership must be accepted by both sides, otherwise a contact could claim your
device. Whichever side proposes, the other accepts:

- both pick My devices during the same request/approval → accepted, no extra
  prompt;
- one side proposes, the other accepts the connection but not ownership →
  remains a normal contact;
- one side picks My devices after the connection exists → send an ownership
  invite; the other gets one prompt.

### Roster

One random `groupId` per identity, created at the first My-devices pairing. A
signed roster is the member list plus what a member needs to reach the others:

```
{contactId, publicKey, name, deviceKind, ticket, epoch, signature}
```

Any member-to-member session exchanges the roster. Merge is union by
`contactId`, newest epoch wins per mutable field. When B adds C, B sends the
roster to A and C; C learns A's identity and ticket and can connect directly
without re-pairing. No server is involved.

Roster entries carry the public key and current ticket so members that never
paired directly can still reach each other. Refresh tickets in the roster as
they change.

### Removal and tombstones

Removing a device from My devices **revokes membership and reverts it to a
normal contact**; it is not deleted. The contact record keeps tickets and
reachability, and its person/photo/phone link is preserved if other devices
remain.

Deletion does not propagate on its own, so a removal is recorded as a signed
**tombstone** with an epoch and merged by the same "newest wins" rule. Without
it, an offline member's old roster would resurrect the removed device. The
tombstone can be compacted once no member still lists the device.

Removal policy for the first version: any current member may remove another
member. Recoverable and simple; revisit if a stolen device becomes a concern.

### App permissions

Since the SDK is not published, change the original contract instead of adding
a V2: fold a permission list into `registerApplication` and bump the declared
API version.

- `CONTACTS` gates `listContacts()`.
- `MY_DEVICES` gates `listMyDevices()`, returning the current device plus
  members with their reachability and connection type.
- The approval prompt lists requested permissions.
- A re-register that requests a new permission triggers a fresh "wants new
  permission" prompt; ungranted APIs return empty.
- App details lets each permission be removed individually.

`listContacts()` must not include My-device members unless `MY_DEVICES` is
granted, so a contacts-only app never sees your hardware.

### Suggested implementation order

1. Data model (`ownerGroupId`, `ownerSinceEpochMs`), list filters, Identity
   "My devices" section with only the current device.
2. Add-flow pickers on both sides, mutual handshake, reclassify and remove.
3. Roster frames, signed epoch merge and tombstones, so 3+ devices agree.
4. Permission model and `listMyDevices()`.

Steps 1–2 deliver the visible feature on two phones; step 3 makes it correct
for three; step 4 opens it to apps.

### Deferred: contact sync between own devices

Later task, not part of the first version. Members would replicate their
contact book over the same authenticated roster channel:

- sync: contact id and public key (verified hash), display name/alias, person
  grouping, blocked state, added time, app list;
- do not sync: tickets/endpoints (per-device network facts), pending or
  rejected requests, `removedByPeer`, phone-contact ids, avatars;
- per-field last-write-wins with a monotonic counter, signed tombstones for
  deletions;
- person grouping travels as name + member set; local person ids are
  regenerated and never shared.

Keep the roster entries carrying public key + ticket so contact sync can be
added later without reworking membership.

### Caveats and risks

- **Trust concentration.** A linked own device can see your group and, after
  contact sync, your whole contact book. Require the app to be unlocked to add
  or remove a device. Show members clearly.
- **Offline revocation.** A removed device that stays offline keeps thinking it
  is a member until it reconnects. Stop syncing to it immediately and
  re-validate on every session.
- **Inviter removed early.** If the device that added C is removed while C is
  offline, C may not learn the full roster until it talks to another member.
- **Group merge.** If two independent groups meet, require an explicit user
  confirmation; do not silently union them.
- **Clock skew.** Prefer a per-device monotonic counter alongside any
  timestamp used for last-write-wins.
- **Hidden, not deleted.** A My device still exists as a contact internally so
  transports and tickets keep working. "Remove contact" stays a separate,
  explicit action.

### Open questions

- Should adding or removing a My device require biometric/PIN unlock every
  time, or only when the app lock is on?
- Is one group per identity enough, or do we need separate groups (for
  example work vs personal devices)?
- Should own devices auto-connect by default, or stay manual like contacts?
- Should the current device's My-devices entry show anything beyond its name
  and identity?

### Testing plan (when implemented)

Two devices:

- Add as a normal contact, then move to My devices from both sides; confirm it
  leaves the contact list on both and requires one mutual acceptance.
- Back out of the picker; confirm the pending contact is unchanged.
- Remove from My devices; confirm it returns to Contacts on both and stays
  reachable.

Three devices:

- A adds C while B is online; confirm B and C both learn the full roster.
- A adds C while B is offline; confirm B catches up on its next session.
- Remove C while B is offline; confirm B applies the tombstone and does not
  resurrect C.
- Confirm no device needs the inviter to stay online to reach the others.

Permissions:

- Contacts-only app cannot see My devices; granting `MY_DEVICES` exposes them
  and revoking it hides them immediately.
- App requesting a new permission is prompted again.
- Removed permission returns empty instead of throwing.

## MithaqDrop (nearby sharing)

**Status:** implemented 2026-12 as the BLE v1. NFC remains deferred.

### Goal

Share a Mithaq identity with a phone that is physically close, the way
NameDrop shares a contact card: hold the phones near each other, both confirm,
and the device is added. The payload is the Mithaq identity (name, contact ID,
ticket), with an optional "also save to phone contacts".

### Trigger: BLE signal strength only

- Proximity is estimated from Bluetooth LE RSSI. No NFC in the first version;
  NFC tap is a separate future task.
- **Continuous scanning only while Mithaq is open, on any screen.** There is
  no dedicated share screen: being anywhere in the app counts. The background
  scan loop keeps its current low duty when the app is closed.
- The other phone is not required to have Mithaq open. It already advertises
  in the background and accepts inbound connections, so it can be detected
  and prompted while the app is closed.
- A sighting is smoothed over the last 1.5 s (median), so one multipath spike
  cannot raise the prompt. The prompt enters at -55 dBm sustained for 600 ms;
  once shown it is kept until -62 dBm, and it disappears on the first report
  below that or after 4 s without an advertisement. This tracks a hand
  bringing the phones together and moving them apart while still tolerating
  the roughly one-second advertising interval of a phone that does not have
  Mithaq open.
- Enabling MithaqDrop also enables **Bluetooth** and **Turn on automatically**
  (`bluetooth = true`, `autoBluetooth = true`), because the feature is
  meaningless without the radio. Disabling MithaqDrop leaves those settings
  as they are rather than silently turning Bluetooth back off.
- No new background service. The existing foreground service keeps the
  advertisement alive; the app only needs to scan continuously while it is
  open.

### Consent: decided on the receiving side, no advertisement flag

The first version does **not** change the BLE advertisement. Today it already
carries the L2CAP PSM, the per-key tag, the device kind and the display name,
and it runs whether or not Mithaq is open. Adding a "MithaqDrop is on" flag
would only reduce wasted offers; it would not add consent, because the target
still has to approve.

Instead, the willingness to be asked lives in the target's own settings:

- Scanner has MithaqDrop on: continuous scan, proximity detection, and it
  sends a distinct "share offer" frame over the existing connection.
- Target receives the offer as a normal inbound connection. It then checks
  **its own** MithaqDrop setting:
  - on: show the full-screen approval (overlay first, see below),
  - off: ignore it silently.
- The advertisement stays byte-for-byte what it is today. Only a new offer
  frame and a local check are added.

If unsolicited offers from non-participants ever become a real annoyance, add
the advertisement flag later as an optimisation. It is not needed for the
first version.

### Roles

- **Initiator:** the phone with Mithaq open. It scans continuously, watches
  RSSI, and raises the full-screen approval when a peer stays strong for a
  short window. Because only one side scans, there is exactly one initiator
  and no duplicate prompts.
- **Target:** does not need to scan and does not need Mithaq open. It already
  advertises in the background and accepts inbound connections. With
  MithaqDrop on it raises the same full-screen approval; with it off it
  ignores the offer.
- Both sides confirm. The target must be **unlocked** before anything is
  added; a locked phone gets no share screen.

### Background UI on the target

`SYSTEM_ALERT_WINDOW` is granted on both test phones, and Android documents it
as a background-activity-launch exemption. Still, Android 15+ blocks launches
justified only by a non-visible window, so the safe order is:

1. Show a compact visible overlay ("Device nearby - share?").
2. Expand it into the full-screen approval in the same gesture.

If the expansion is blocked by the OEM, the overlay stays usable and the tap
opens the approval normally. Never depend on the auto-start alone.

### Flow

1. Both phones are near each other. MithaqDrop is on for the target; Mithaq is
   open on the initiating phone.
2. Strong RSSI for ~1-2 s (debounced) marks the closest peer.
3. Initiator shows the full-screen approval: a large device icon, the peer
   name, and Share and Cancel. There is no match code to compare.
4. The target receives the share offer and raises the same full-screen
   "wants to connect" approval (overlay first if Mithaq is closed), with the
   same name and icon.
5. On both confirm, exchange identity and ticket over the existing transport
   and add the contact. Optionally attach the Mithaq identity to a phone
   contact.
6. If either side declines, the target has MithaqDrop off, the target is
   locked, or the window expires, nothing changes.

### What already exists

- A foreground service started at boot that keeps a connectable BLE
  advertisement alive, low power when the UI is not visible.
- Bursty background scanning, with a fast scan boost while the Mithaq window
  is in front.
- The inbound request overlay/notification path.
- Identity, tickets and the add-contact flow.
- QR/invite codes as an always-available fallback.

### What is missing

- A distinct "share offer" frame and a target-side check of its own
  MithaqDrop setting. No advertisement change.
- Continuous scanning (instead of the current bursts) while Mithaq is open and
  MithaqDrop is on.
- RSSI threshold plus debounce and a "closest peer" selection.
- The full-screen approval on both sides, with the overlay-first path on a
  closed target.
- Rate limiting, a short offer window, and a rotating offer token per attempt,
  so consecutive offers cannot be correlated by an observer.
- Identity exchange restricted until both sides confirm.

### Privacy and battery

- Do not expose the contact ID or public key before confirmation. The offer
  frame carries only what the approval screen needs plus a short-lived token.
- Rate-limit offers and use a short window (about 30-60 s) so the feature
  cannot be used to spam or enumerate nearby phones.
- Scanning runs only while Mithaq is open, so the battery cost is paid only by
  the initiating side and no always-on scan is introduced. The target pays
  nothing extra: it already advertises.
- The stable per-key BLE tag used today is linkable over time. That is an
  existing property of discovery, not something MithaqDrop makes worse, but
  the share offer itself should not reuse the contact ID or key.
- MithaqDrop off on the target means the offer produces no UI at all, so a
  non-participant cannot be interrupted.

### As implemented

- Detection: a **1.5 s median** sighting at **-55 dBm or closer** for
  **600 ms**, so bringing the phones together raises the prompt in about half
  a second. A visible prompt is kept while the smoothed signal stays at or
  above **-62 dBm** and clears after **4 s** without an advertisement. The
  same phone is not offered again for **2 minutes** after Cancel.
- The initiator sends BLE offer type `3` over the existing L2CAP connection,
  then the normal contact request with a boolean `drop` marker in the
  encrypted payload. No match code is generated or shown anywhere. The target
  checks its own setting and ignores the offer silently when it is off.
- Both sides see a full-screen approval: the initiator gets a minimal
  "Share your contact" screen with the device icon, name, Cancel and Share;
  the target gets a "wants to connect" screen with the same icon and name,
  Decline and Allow. A locked target gets no visible share screen
  (notification fallback); the screen appears when the phone is unlocked.
- If both apps are open and both offer at once, tapping Share on a phone that
  already has the other's offer approves that offer instead of starting a
  second one.
- A share, or an incoming offer that is allowed, ends with the same optional
  picker as the rest of the Add flow: the new device can be filed under an
  existing contact, named as a new contact, or left with its default name by
  backing out. On the approving phone the picker follows **Allow**; it is
  skipped when Mithaq is not in front, so an approval from a notification does
  not open a dialog later.
- Values above are the v1 defaults and are expected to be tuned in the field.

### Open questions

- What RSSI threshold and debounce are reliable across cases, hands and
  orientation? Needs field tuning.
- Should the approval appear automatically at strong signal, or only after
  the user taps a "Share nearby" button that then lists the closest peer?
- Does MithaqDrop share only the Mithaq identity, or also a phone contact card?
- Does the offer need a short-lived token in the frame itself, or is the
  existing per-connection authentication enough?

### Future: NFC tap

Deferred. NFC would cover the asymmetric case (app open on one device only)
via a Host Card Emulation service on the closed side, and a reader on the open
side. It needs two NFC-capable phones to test, and Android does not allow a
phone-to-phone NDEF launch with both apps closed. Not part of the BLE version.

### Testing plan (when implemented)

- Two phones near each other, Mithaq open on one; confirm the target is
  detected with Mithaq closed and the offer reaches it.
- Target with MithaqDrop off: confirm no UI appears and nothing is added.
- Weak RSSI from across a room does not trigger; strong signal does.
- Target locked: no share screen, no add.
- Mithaq closed on the initiator: confirm scanning stays at the current low
  duty and no approval appears.
- Cancel on either side; confirm nothing is added.
- Window expiry; confirm no stale offer remains on either phone.
- Disable MithaqDrop mid-window; confirm scanning stops.
- Confirm the advertisement is unchanged from today's build and that no
  identity is exposed before confirmation.
