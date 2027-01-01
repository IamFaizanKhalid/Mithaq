# P2P servers (app-hosted services over Mithaq)

**Status:** design note only. Not implemented, not approved, and post-v1.
This document records the proposed "Allow p2p servers" feature discussed on
2026-12-31. No wire format, API or UI is committed yet.

## Goal

Let an app on one device act as a server that an approved contact can reach
through Mithaq, using a normal browser or another app on the contact's device.

The user-facing shape is:

- A setting named **Allow p2p servers**, off by default.
- When enabled, Mithaq listens on one fixed loopback HTTP port, for example
  `127.0.0.1:8787` (and `::1` where available).
- Apps register a service handler with Mithaq. They do **not** open their own
  localhost port and do not bind an OS socket.
- Mithaq advertises those registered services to approved contacts as part of
  peer presence.
- A contact opens a URL such as:

  ```text
  https://<contact-device>.<service>.localhost:8787/some/page.html
  ```

- Local Mithaq reads only the routing host (`Host` for plain HTTP, TLS SNI for
  HTTPS), opens/reuses a Mithaq stream to that contact, and forwards the
  entire protocol stream unchanged.
- Peer Mithaq hands that stream to the registered app for that service. The
  app is the actual server: it terminates TLS, speaks HTTP/WebSocket/whatever,
  reads the path and writes the response back through Mithaq.

Mithaq is a peer-to-peer stream router and service registry, not a protocol
server or reverse proxy. The app owns the protocol and the response; Mithaq
only provides the stream and routing context.

## Explicit boundaries

- **No per-app localhost port.** Mithaq itself is the listening endpoint.
- **No protocol handling by Mithaq.** Mithaq does not terminate TLS, decrypt
  HTTPS, parse HTTP semantics, rewrite paths, or inject headers. It forwards
  the protocol bytes end to end. It may peek at the minimum needed for routing
  (SNI or the HTTP `Host` header) and must forward the peeked bytes unchanged.
- **No arbitrary localhost forwarding.** A service is reachable only when an
  app explicitly registered it with Mithaq, the setting is enabled, the
  contact is approved, and that contact is allowed to use the service.
- **No exposure to unknown devices.** The service directory is shared only
  with approved contacts. Discovery from Nearby alone must not grant access.

## Routing model

### Why hostname/SNI, not path

A path-based URL works for plain HTTP because the request target is visible
before the app handles it:

```text
http://localhost:8787/http/<contact-device>/<service>/some/page.html
```

For HTTPS and other encrypted protocols, the path is inside TLS and is not
visible to local Mithaq. Local Mithaq must choose which contact/service to
forward to before the peer app can decrypt anything. Putting a protocol label
inside the HTTP path (`http://localhost:8787/https://...`) does not make the
browser speak HTTPS; it is only metadata on a plain HTTP request.

The chosen general model therefore puts the route in the hostname:

```text
<scheme>://<contact-device>.<service>.localhost:8787/<path>
```

- `<scheme>` is whatever the client/browser actually speaks (for example
  `http`, `https`, `ws`, `wss`). Mithaq does not interpret it.
- `*.localhost` normally resolves to loopback on modern browsers. Verify this
  on the target Android browsers before relying on it.
- For plain HTTP and `ws`, local Mithaq routes on the `Host` header.
- For HTTPS and `wss`, local Mithaq routes on the hostname in the TLS
  ClientHello (SNI), then forwards the whole TLS stream unchanged.
- `<path>` is passed through to the app unchanged.
- `<contact-device>` and `<service>` must be DNS-label safe (lowercase,
  no dots, at most 63 bytes). Contact IDs are already short enough; if a
  human-friendly alias is used, it must resolve to the current device record.
- Path-based routing remains a possible HTTP-only convenience layer later,
  but it is not the foundation for encrypted protocols.

### Initial protocol scope

- HTTP and WebSocket over plain HTTP: route by `Host`.
- HTTPS and WSS: route by SNI; the app is the TLS server.
- Other TLS-based protocols: route by SNI when the app provides a suitable
  certificate for the hostname.
- Arbitrary non-TLS protocols have no SNI or `Host`. They need a separate
  route hint, a per-service local port, or are out of scope for the first
  slice. A browser cannot speak them from a URL anyway; a native app could
  only use them if Mithaq defines a routing envelope.

## Service registration and advertisement

An app registers a service with Mithaq through the SDK or an internal API:

- service ID (stable per app/service; DNS-label safe)
- app identity
- protocol expectations or documentation (advisory; Mithaq forwards bytes)
- which contacts or groups may use it (default: none, explicit grant)
- optional display name/description for the settings/consent UI
- enabled/disabled state

Registration means the app is always ready to receive streams through
Mithaq while the feature is active. It does not create a local listening
socket.

Mithaq advertises only registered services the user has shared, and only to
the contacts allowed for each service. Removing a contact, disabling the
setting, disabling the service, or revoking the grant must remove it from the
advertised directory immediately.

On the peer side, Mithaq must reject a request when:

- the contact is not approved
- the setting or service is disabled
- the service is unknown on that device
- the contact does not have a grant for that service
- the Host/SNI does not match a registered route
- the request exceeds stream or rate limits

## Request flow

1. User enables **Allow p2p servers** on the server device.
2. The app registers `<service>` with Mithaq; Mithaq advertises it to allowed
   contacts.
3. Contact opens
   `https://<contact-device>.<service>.localhost:8787/some/page.html`.
4. Browser resolves `*.localhost` to loopback and connects to the local
   Mithaq listener on port 8787.
5. Local Mithaq reads the routing host (SNI or `Host`), finds the contact and
   service, and opens or reuses a Mithaq app stream to that contact.
6. Local Mithaq forwards the stream bytes unchanged, including the original
   TLS ClientHello or HTTP request.
7. Peer Mithaq validates the contact, service and grant, then hands the stream
   to the registered app handler.
8. The app acts as the server, handles the protocol/path, and writes the
   response through the same stream.
9. Local Mithaq forwards the bytes back to the browser unchanged.

Streams should support reuse/keep-alive where the protocol allows it,
backpressure, cancellation when the browser disconnects, bounded concurrent
streams and timeouts. Mithaq does not cache responses.

## TLS and certificate constraints

Because Mithaq does not terminate TLS:

- The app must present a certificate trusted by the browser for the local
  hostname `<contact-device>.<service>.localhost`.
- A self-signed certificate will produce browser warnings unless the user has
  installed a local CA or the app uses another trusted scheme.
- A locally trusted CA or per-service certificate is a UX problem that needs
  its own decision. Mithaq must not silently disable certificate checking.
- A wildcard `*.localhost` certificate can enable HTTP/2 connection
  coalescing: a browser may reuse one TLS connection for several hostnames.
  Mithaq routed that TCP connection on the first SNI, so later coalesced hosts
  could land on the wrong service. Avoid wildcard certificates across
  services or require HTTP/1.1 for these routes unless this is solved.
- QUIC/HTTP/3 needs separate consideration. Browsers normally start a new
  localhost URL over TCP, but if HTTP/3 is used Mithaq would also need a UDP
  listener and a way to route QUIC Initial packets.

## Security and privacy

- Bind only to loopback (`127.0.0.1` / `::1`), never `0.0.0.0`.
- Default the setting to off; show an ongoing notification or foreground
  service indicator while the listener is active.
- Any web page or local app on the phone can send requests to localhost.
  Validate `Host`/SNI against registered routes; use per-install or
  per-service tokens/cookies and reject unexpected `Origin` values. Consider
  confirmation on first access from an untrusted origin. Localhost requests
  are not automatically safe from CSRF or DNS rebinding.
- Keep contact grants per service (or per contact or contact label where
  explicitly chosen); never expose every service to every contact.
- Revocation and suspension must take effect immediately. While connections
  are suspended, the local listener should return a clear error (for HTTP, a
  503) or close opaque streams rather than hanging.
- Avoid leaking long-lived identity keys in browser history and logs; prefer
  short local labels or an installation-scoped alias if possible.
- Never forward to an arbitrary localhost port supplied by a contact. Only
  explicitly registered app handlers are reachable.
- Apply per-contact and per-service rate limits and bound request/stream
  sizes.

## Open questions

- Should the local port be fixed at 8787, configurable, or fall back when the
  port is taken? A changing port breaks saved bookmarks.
- What is the stable user-facing label for `<contact-device>` and
  `<service>`? How does it survive identity rotation, renames and multiple
  devices per contact?
- Should grants be per device, per contact, or per service with a
  contact picker?
- How are locally trusted certificates provisioned without making the user
  install a CA manually? Is HTTP-only acceptable for the first slice?
- Should the first slice support only HTTP/HTTPS/WebSocket, or also arbitrary
  TLS protocols via SNI?
- What is the SDK surface for a registered handler? Does it receive a
  bidirectional byte stream, or request/response callbacks with path/metadata?
- How should the listener lifecycle interact with Android background limits,
  app standby, battery optimization and Mithaq's suspension switch?
- Should `*.localhost` be the only hostname form, or should Mithaq also offer
  a separate loopback hostname fallback for browsers that do not resolve
  arbitrary subdomains of `localhost`?
- How should HTTP/2 coalescing and QUIC/HTTP/3 be handled?

## Testing plan (when implemented)

- Registration: app registers/unregisters a service; disable setting removes
  the listener and advertisement; revoke grant removes access immediately.
- Routing: HTTP `Host` routing, HTTPS SNI routing, WebSocket upgrade, path
  preservation and binary-safe passthrough.
- Security: unknown contact, unregistered service, revoked grant, wrong Host
  or SNI, malformed requests, rate limit, backpressure and browser disconnect.
- TLS: trusted local certificate; failure when certificate is untrusted;
  HTTP/2 coalescing case.
- Lifecycle: app backgrounded, device locked, network change, Mithaq
  suspended and restarted, port already in use.
- Cross-device validation on the A35 and A07 debug builds with debug packages
  only, preserving release apps/data and device network settings.
