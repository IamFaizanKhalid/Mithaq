# Ideas to explore

This is a parking lot for directions worth investigating. Nothing here is
planned, designed, approved or scheduled. Unlike [`FUTURE.md`](FUTURE.md),
these entries are not tasks and do not carry an implementation plan.

## Mithaq Find — open crowd finding (true FMDN alternative)

**Status:** idea only, captured 2026-12. Not scheduled.

**Concept:** an opt-in, Mithaq-native alternative to Google's Find My Device
network. A device that agrees to be findable advertises a rotating,
privacy-preserving beacon. Any nearby Mithaq device that sees the beacon
reports an encrypted sighting to a relay, and only the owner can decrypt and
read the approximate location. This is the full crowd-sourced model, not just
contact-to-contact proximity.

**Why it might fit:** Mithaq already owns device identity, approved contacts,
BLE discovery, internet relay access and path selection. The missing pieces
are a finder mode, a sighting store and the beacon protocol.

**What a real exploration would have to cover:**

- Rotating ephemeral beacon IDs so finders cannot identify or link the owner.
- Owner-key encryption for sighting reports, so the relay cannot read location.
- A self-hostable or federated sighting mailbox with expiry and rate limits.
- Two-sided consent: the found user opts in to being findable, and finders opt
  in to scanning and uploading sightings.
- Anti-stalking controls and unwanted-tracker detection.
- Background BLE scanning and coarse location on finder devices.
- Coverage and battery cost, which depend on install density and OEM limits.

**Tensions with the current design:**

- MithaqDrop is deliberately on-demand and foreground-only; a finder network
  needs continuous scanning, or at least a separate opt-in finder mode.
- Mithaq does not persist application payloads; a sighting mailbox is a new
  persistent service, even if it only stores encrypted platform metadata.
- Third-party background BLE and location are throttled in ways that the
  OS-level Find My Device network does not face.

**Not the same as:** contact-scoped presence or proximity ("which of my
contacts are nearby?"), which needs far less: no crowd, no sighting store and
no rotating beacon protocol.

**Open questions:**

- Start with a trusted-circle version (only approved contacts act as finders)
  before opening finder participation to any Mithaq device?
- Should the sighting relay be run by Mithaq, self-hosted, or federated?
- Is there a consent model that makes finder participation fair without
  rewarding surveillance?
- Can the beacon protocol reuse Mithaq identity keys, or does it need a
  separate owner key hierarchy?

**Related:** [`FUTURE.md`](FUTURE.md) sections on MithaqDrop and My devices.

## Internet gateway for offline mesh peers (post-v1)

**Status:** idea only, captured 2026-12. Explicitly out of v1 scope because
Mithaq defers multi-hop routing across non-adjacent peers.

**Concept:** an internet-connected Mithaq peer could act as a gateway for a
nearby BLE-only peer, carrying signed messages to and from the internet (the
role `bitchat-android` calls its Mesh Bridge and Internet Gateway). Adopting
that role would change Mithaq's routing and threat model, not just add a
transport, so it needs its own design and approval.

**Patterns worth borrowing if it is ever pursued** (from
`bitchat-android`'s `bridge/` and `docs/MESH_BRIDGE_AND_GATEWAY.md`):

- Carry signed payloads end-to-end and authenticate them at the receiver; the
  gateway only forwards what it cannot read or forge.
- Keep bounded loop-prevention caches so an event learned from the mesh is
  never echoed back, and a relay-delivered event is rebroadcast at most once.
- Validate structure and deduplicate cheaply before verifying signatures, with
  a bounded rate limit on expensive verification.
- Apply per-peer and per-direction rate limits and short message freshness
  windows so a gateway cannot be used to flood the mesh or the internet.
- Jitter downlink broadcasts so multiple gateways in one area stand down
  instead of doubling airtime.
- Fail closed on malformed or unexpected packets, and gate the whole feature
  behind an explicit opt-in with a clear privacy statement.

**Tensions with the current design:**

- Multi-hop routing is explicitly post-v1; Mithaq currently treats every
  session as direct between paired contacts.
- A gateway sees metadata (who sent when, roughly where nearby) and spends its
  internet relay bandwidth for someone else.
- It needs an abuse story (rate limits, blocking, consent) before it can be
  enabled by default, if ever.

**Not the same as:** Mithaq's existing internet transport (Iroh direct/relay,
TCP fallback, DHT endpoint records), which stays peer-to-peer and does not
forward other peers' traffic.
