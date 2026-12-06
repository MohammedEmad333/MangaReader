# ADR 0005: Keep cleartext for sources, but never send credentials over it

- **Date:** 2026-12-06
- **Status:** Proposed (PR: fix/network-cookie-removal-and-cleartext-guard)

## Context

The manifest set `usesCleartextTraffic="true"` because some sources and
self-hosted servers (Komga, Kavita and similar on a home network) only speak
HTTP. With cleartext allowed globally, a source configured with a username
and password over `http://` sent them readable by anyone on the path, session
cookies travelled in clear too, and nothing warned the user.

A related bug: clearing Cloudflare clearance removed only host-only cookies,
while Cloudflare sets `cf_clearance` with a `Domain=` attribute, so "clear"
did not clear.

## Decision

1. Replace `usesCleartextTraffic` with an explicit
   `network_security_config.xml`: cleartext still permitted (sources need
   it), trust anchors stated explicitly as **system** CAs (the existing
   default for targetSdk 24+, now written down).
2. An OkHttp **network** interceptor (`CleartextCredentialInterceptor`)
   applies to every plain-HTTP hop to a **non-local** host, including a hop
   reached through an https→http redirect:
   - `Authorization` and `Proxy-Authorization` **fail the request**
     (`CleartextCredentialException`). The user configured them on purpose;
     a silent drop would look like a broken login.
   - `Cookie` and `Cookie2` are **removed** and the request continues.
     A cookie can carry a session identifier whether or not it is marked
     `Secure`. Failing instead would break every HTTP site that has ever set
     any cookie, because OkHttp attaches jar cookies automatically.
   - Header values never appear in exception messages or logs.
3. **Local hosts are exempt** and keep working over HTTP: loopback, RFC 1918,
   link-local, CGNAT/Tailscale, IPv6 ULA and link-local, `.local`, `.lan`,
   `.home.arpa`, `.internal`, single-label names. HTTPS is unchanged.
4. **WebView sessions:** the Cloudflare challenge WebView never opens a
   remote `http://` page (including the initial load) and never syncs a
   session from one; the hidden solver does not run for remote `http://`
   requests and refuses remote `http://` navigations. Local hosts are
   unaffected.
5. Source settings warn about **remote** HTTP sources, stating what is and is
   not protected.
6. Cookie removal expires a cookie under every scope it could have been set
   with (host-only and each parent domain up to the registrable domain, at
   `/` and the URL's default path).

## Alternatives considered

- **Block cleartext entirely:** breaks HTTP sources and local servers.
- **Fail requests that carry cookies:** breaks every HTTP site that sets any
  cookie; removing them protects the session without that cost.
- **Per-domain cleartext allow-list:** sources are user-defined at runtime;
  the list cannot be known at build time.
- **Silently upgrade to HTTPS:** breaks servers without TLS and hides the
  problem.

## Consequences

- A remote HTTP source that uses HTTP Basic/Bearer auth fails with a clear
  error instead of leaking the password; the user must switch it to HTTPS or
  a local address.
- A remote HTTP source that relies on a cookie session (including a
  Cloudflare clearance on an `http://` site) no longer keeps that session.
- Local servers and HTTPS sources behave exactly as before.

## Risks and remaining limitations

- **Not covered:** credentials an extension sends in a form body, a query
  string or a custom header. They cannot be told apart from ordinary data,
  and the settings warning says so.
- An extension that adds its own network interceptor runs after this one,
  closer to the socket, and could add headers it is not checked against.
- A public server reached through a single-label hostname (unusual) is
  treated as local.

## References

- Android Network Security Configuration; RFC 6265 (cookies).
- OWASP MASVS-NETWORK.
- `source-api/.../CleartextCredentialInterceptor.kt`,
  `source-api/.../CloudflareInterceptor.kt`,
  `source-api/.../AndroidCookieJar.kt`, `app/.../ChallengeNavigationPolicy.kt`,
  `app/src/main/res/xml/network_security_config.xml`.
