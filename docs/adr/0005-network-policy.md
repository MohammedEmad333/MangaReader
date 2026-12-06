# ADR 0005: Keep cleartext for sources, but never send credentials over it

- **Date:** 2026-12-06
- **Status:** Proposed (PR: fix/network-cookie-removal-and-cleartext-guard)

## Context

The manifest set `usesCleartextTraffic="true"` because some sources and
self-hosted servers (Komga, Kavita and similar on a home network) only speak
HTTP. With cleartext allowed globally, a source configured with a username
and password over `http://` sent them readable by anyone on the path, and
nothing warned the user.

A related bug: clearing Cloudflare clearance removed only host-only cookies,
while Cloudflare sets `cf_clearance` with a `Domain=` attribute, so "clear"
did not clear.

## Decision

1. Replace `usesCleartextTraffic` with an explicit
   `network_security_config.xml`: cleartext still permitted (sources need
   it), trust anchors stated explicitly as **system** CAs (the existing default
   for targetSdk 24+, now written down).
2. An OkHttp **network interceptor** refuses any request that carries
   `Authorization` or `Proxy-Authorization` over HTTP to a non-local host
   (`CleartextCredentialException`). Local hosts — loopback, RFC 1918,
   link-local, CGNAT, IPv6 ULA, `.local`, `.lan`, `.home.arpa`,
   `.internal`, single-label names — stay allowed for self-hosted servers.
   Running as a network interceptor means redirects are checked too.
3. Source settings show a warning when the source's site is HTTP.
4. Cookie removal expires a cookie under every scope it could have been set
   with (host-only and each parent domain up to the registrable domain,
   at `/` and the URL's default path).

## Alternatives considered

- **Block cleartext entirely:** breaks HTTP sources and local servers.
- **Per-domain cleartext allow-list:** sources are user-defined at runtime;
  the list cannot be known at build time.
- **Silently upgrade to HTTPS:** breaks servers without TLS and hides the
  problem.

## Consequences

- A remote HTTP source that uses HTTP Basic/Bearer auth now fails with a
  clear error instead of leaking the password; the user must switch it to
  HTTPS or a local address.
- Cookies (including session cookies) over cleartext are not blocked —
  they cannot be told apart from harmless cookies reliably; the HTTP warning
  covers this.

## Risks

- A public server reached through a single-label hostname (unusual) is
  treated as local.
- Trusting only system CAs is unchanged behaviour (it is Android's default for
  targetSdk 24+); the config now states it explicitly so a future edit cannot
  widen it by accident.

## References

- Android Network Security Configuration.
- OWASP MASVS-NETWORK.
- `source-api/.../CleartextCredentialInterceptor.kt`,
  `source-api/.../AndroidCookieJar.kt`,
  `app/src/main/res/xml/network_security_config.xml`.
