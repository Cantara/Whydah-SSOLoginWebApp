---
name: ssologinwebapp-security-headers-csp
description: Explains the two divergent CSP-setting methods on SessionDao (setCSP, called from 8 sites across 3 controllers, vs. setCSP2, which is dead code called nowhere), the separate CookieManager.addSecurityHTTPHeaders set of headers and which endpoints get neither, and the in-code comment admitting the CSP does not actually clear a known Detectify finding. Use this when a security scan (Detectify or similar) flags missing/weak CSP, X-Frame-Options, HSTS or clickjacking headers on an SSOLoginWebApp endpoint, when adding a new controller/endpoint and deciding which header-setting call(s) to copy, or when reconciling why header output differs between /login, /welcome, /resetpassword and the OAuth/NetIQ provider endpoints.
---

# SSOLoginWebApp security headers & CSP

Two independent call sites set security-related headers, and neither is applied
uniformly across endpoints. Read `SessionDao.setCSP`/`setCSP2`
(`src/main/java/net/whydah/sso/dao/SessionDao.java:444-458`) and
`CookieManager.addSecurityHTTPHeaders`
(`src/main/java/net/whydah/sso/authentication/CookieManager.java:62-72`) together
before touching either — they are not variants of the same thing, they are two
unrelated header sets that happen to get called from overlapping but not identical
places.

## `setCSP` vs `setCSP2` — one is live, one is dead code

```java
// SessionDao.java:444
///  Block side-channel attacks - looks correct bud does not clear the detectify "alert"
public void setCSP(HttpServletResponse response) { ... }      // line 445
public void setCSP2(HttpServletResponse response) { ... }     // line 455
```

- **`setCSP` is called from 8 sites** across 3 controllers:
  `SSOLoginController` (`/login` line 52, `/welcome` line 250, `/action` line 289),
  `PasswordChangeController` (`/resetpassword` line 60, `/changepassword/*` line 104,
  and the CSRF-failure branch of `/dochangepassword/*` line 136 — the happy path of
  `/dochangepassword/*` never sets it), and `NewUserController` (`/signup` line 60;
  a second call at line 188 is inside the fully commented-out `/createnewuser`
  handler, so it never runs).
- **`setCSP2` has zero callers anywhere in the codebase.** It's a near-duplicate of
  `setCSP` with the enforcing headers (`X-Content-Type-Options`,
  `X-Permitted-Cross-Domain-Policies`, `X-XSS-Protection`, `X-Frame-Options`) stripped
  out, keeping only `Content-Security-Policy: frame-ancestors 'none'` and a
  `Content-Security-Policy-Report-Only` whose `img-src` differs by one trailing slash
  (`https://raw.githubusercontent.com/` vs `setCSP`'s
  `https://raw.githubusercontent.com`). If you're asked to "fix the CSP", check
  whether the fix landed in `setCSP2` by mistake — it's inert.
- Both bodies hand-build the same long `Content-Security-Policy-Report-Only` string
  independently (not shared via a constant), so a future policy change has to be made
  in both places (or `setCSP2` deleted) to avoid re-diverging.

## The CSP is enforced only for framing — everything else is report-only

Only `Content-Security-Policy: frame-ancestors 'none'` is an *enforced* directive.
The much broader policy (`default-src 'self'; script-src 'self' 'unsafe-inline'; ...`)
is sent as `Content-Security-Policy-Report-Only`, which the browser evaluates and
reports on (to the `report-uri`) but does **not** block. So on every endpoint that
calls `setCSP`, the only CSP protection actually enforced is anti-framing; XSS/inline
sources/object-src etc. are observed, not stopped. The `///` comment directly above
`setCSP` (line 444) is the author's own admission of this: *"Block side-channel
attacks - looks correct bud [but] does not clear the detectify 'alert'"* — i.e. a
Detectify (external security scanner) finding about this gap was known and
acknowledged in-code, not fixed. If you're closing out a Detectify/scanner finding
about CSP here, moving the policy from Report-Only to enforced `Content-Security-
Policy` is the actual fix the comment flags as still open — don't assume the
existing `setCSP` call already satisfies it.

## `CookieManager.addSecurityHTTPHeaders` is a different header set, called from only 2 places

```java
// CookieManager.java:62
public static void addSecurityHTTPHeaders(HttpServletResponse response) {
    //TODO Vi trenger en plan her.   ("We need a plan here" — Norwegian TODO, left as-is)
    //response.setHeader("X-Frame-Options", "sameorigin");   // commented out
    response.setHeader("Strict-Transport-Security", "max-age=31536000; includeSubDomains");
    response.setHeader("X-Content-Type-Options", "nosniff");
    response.setHeader("X-XSS-Protection", "1; mode=block");
    response.setHeader("Cache-Control", "no-cache, no-store, must-revalidate");
    response.setHeader("Pragma", "no-cache");
    response.setHeader("Expires", "-1");
    response.setHeader("X-Permitted-Cross-Domain-Policies", "master-only");
}
```

This is the only place HSTS and the no-cache headers get set anywhere in the app, and
it sets **no CSP at all** — it's orthogonal to `setCSP`/`setCSP2`. It's called from
only two places: `SessionDao.findUserTokenXMLFromSession` (line 598 — so anything
that calls this helper, currently `/welcome` via `SSOLoginController`, gets it as a
side effect) and directly in `SSOLoginController./login` (line 58). Note `/login`
calls `setCSP` (line 52) and then separately `addSecurityHTTPHeaders` (line 58, via
`findUserTokenXMLFromSession`'s sibling call) — both header sets stack there, but
that's the *only* endpoint where both are guaranteed. `/action`, `/resetpassword`,
`/changepassword/*` and `/signup` get `setCSP` but never HSTS/no-cache; `/welcome`
gets both only because it happens to call `findUserTokenXMLFromSession`.

Its own `X-Frame-Options: sameorigin` line is commented out with a TODO ("Vi trenger
en plan her") — clickjacking protection here is left entirely to whichever caller
also happens to invoke `setCSP`'s `X-Frame-Options: deny` / `frame-ancestors 'none'`.
A caller that invokes only `addSecurityHTTPHeaders` and not `setCSP` gets **no**
frame protection from either header.

## Endpoints that call neither

No header-setting call of any kind in: `FacebookLoginController`,
`AzureSSOLoginController`, `GoogleSSOLoginController`,
`WhydahOAuthSSOLoginController`, `NetIQLoginController`,
`net.whydah.sso.authentication.oidc.LoginController`, `SSORootController`,
`SSOLogoutController`, `CRMCustomerController`, `IntegrationController`. These
render responses (OAuth/OIDC/NetIQ login redirects, logout, root dispatch, CRM/admin
integration) with none of the headers above — no CSP, no HSTS, no X-Frame-Options,
no cache-control. If a scanner flags one of these paths, there's no existing call to
point it at; it needs a new call to `SessionDao.instance.setCSP(response)` (and
probably `CookieManager.addSecurityHTTPHeaders(response)`) added, following the
`/login` pattern — don't assume a shared filter/interceptor is applying headers
globally, because there isn't one; every call site in this app is explicit and
per-method.

## Quick reference: what to copy for a new endpoint

For full coverage matching `/login`'s pattern, call both, in the same method:

```java
SessionDao.instance.setCSP(response);
CookieManager.addSecurityHTTPHeaders(response);
```

Never call `setCSP2` — it's unreferenced and strictly weaker than `setCSP` (no
`X-Frame-Options`, no `X-XSS-Protection`, no `X-Content-Type-Options`, no
`X-Permitted-Cross-Domain-Policies`).
