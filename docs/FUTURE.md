# Future work

These are designs we have discussed but **not implemented**. Nothing here
describes current behaviour; treat it as a plan that still needs approval and
testing.

## Fresh peer addresses

**Status:** not implemented. Idea captured 2026-12.

### Problem

A contact stores the peer's Iroh ticket, which contains the endpoint id, the
relay URL and the direct addresses that were valid when the ticket was
exchanged. On a mobile network the public IPv4 address and port change often,
and a privacy IPv6 address can rotate. A saved ticket can therefore describe a
peer that is still online but no longer reachable at those addresses until the
peer reconnects and sends a newer ticket.

### Options

1. **Rendezvous ticket lookup.** The rendezvous server already knows the
   contact when a pairing code is claimed. Store the latest signed ticket per
   contact id and let an approved contact fetch it before dialing. This
   reuses existing infrastructure and does not publish anything to a third
   party. Needs a server-side record and an authenticated read path.
2. **Opt-in Iroh pkarr/DNS publication.** Iroh can publish a signed endpoint
   record so peers resolve fresh addresses through DNS. This is the most
   robust option but exposes the node id and addresses to public discovery,
   so it must stay opt-in with plain-language text.
3. **Refresh on every network change.** When the local network changes, send
   the new ticket to contacts that already have a session, and expire direct
   addresses older than a short TTL so a stale address is not preferred over
   a relay.

All three can be combined: option 3 for peers we are talking to, option 1 for
approved contacts we are not, and option 2 only for users who accept the
privacy trade-off.

### What not to do

- Do not publish endpoint records by default.
- Do not keep trying a direct address that has failed repeatedly; move it
  behind the relay until it is refreshed.
- Do not treat a relay connection as proof that the direct address is bad;
  the peer may simply be offline.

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
- `getConnectionPath` and `onConnectionPathChanged` remain direct/relayed only;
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
