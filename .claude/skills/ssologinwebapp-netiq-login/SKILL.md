---
name: ssologinwebapp-netiq-login
description: Covers the NetIQHelper/NetIQLoginController reverse-proxy header-trust login path (net.whydah.sso.authentication.netiq) — how it decides a request is an authenticated NetIQ user purely from HTTP headers, why its "verification" step is a substring check that only looks at headers the caller happened to send, and the gap between the still-live /netiqlogin and /netiqauth endpoints and the fact the current login page no longer links to them. Use this skill when touching, reviewing, or reasoning about trust for anything under src/main/java/net/whydah/sso/authentication/netiq/, when asked whether NetIQ SSO is still "in use", or when changing logintype.netiq.* properties.
---

# NetIQ reverse-proxy header trust (SSOLoginWebApp)

This is a distinct trust pattern from the OIDC/OAuth providers in this app: there is no
token, no signature, no redirect-state check against the identity provider. The identity
provider (a NetIQ/NetIQ Access Manager "Access Gateway" reverse proxy) is trusted to sit
in front of this app and inject plain HTTP headers carrying the already-authenticated
user's identity. `NetIQLoginController` just reads those headers.

## The three files

- `src/main/java/net/whydah/sso/authentication/netiq/NetIQLoginController.java` — the
  `@Controller` with `/netiqlogin` and `/netiqauth` `@RequestMapping`s.
- `src/main/java/net/whydah/sso/authentication/netiq/NetIQHelper.java` — reads the
  identity headers off the request and does the (very weak) header verification.
- `src/main/java/net/whydah/sso/authentication/netiq/NetIQUserCredential.java` — is
  `@Deprecated` in source ("Use UserCredential in Typelib") — don't model new code on it,
  it's being phased out in favor of the SDK's shared `UserCredential`.

## Flow

1. `GET /netiqlogin?redirectURI=...` (`NetIQLoginController.netIQLogin`) — builds a
   redirect to `netIQauthURL` (from properties, e.g. `https://netiq.novel.com/`) with the
   client's `redirectURI` tacked on, and renders the `action` view to perform that
   redirect client-side. This is the leg that sends the browser to the NetIQ gateway.
2. The NetIQ Access Gateway authenticates the user out-of-band and reverse-proxies the
   browser back to `GET /netiqauth`, injecting identity as plain headers on that proxied
   request (see `scripts/netIQCurltest.sh` for the exact header set a trusted proxy is
   expected to send: `FNAME`, `LNAME`, `DEPARTMENT`, `USERNAME`, `EMAIL`, `Via`,
   `X-Forwarded-For`).
3. `NetIQLoginController.netiqAuth` runs `NetIQHelper.verifyNetIQHeader` over every header
   actually present on the request, then builds a `NetIQUserCredential` from
   `NetIQHelper.findNetIQUserFromRequest` (which just pairs the `VIA` header with the
   `USERNAME` header) and calls `tokenServiceClient.getUserToken(...)`, falling back to
   `tokenServiceClient.createAndLogonUser(...)` to JIT-provision the user if no existing
   token-service account matches.

Both endpoints are gated by `SessionDao.instance.isLoginTypeEnabled(ConstantValue.NETIQLOGIN_ENABLED)`,
which reads `logintype.netiq` from properties (`LoginTypes.newIQLoginEnabled`, note the
property value must be the literal string `enabled`, not `true`/`on`). Currently
`enabled` in `ssologinwebapp.DEV.properties` and `ssologinwebapp.TEST.properties`, `off`
in `ssologinwebapp.PROD.properties` and `ssologinwebapp.TEST_LOCALHOST.properties`.

## The verification is opt-in per header, not a required allowlist

`NetIQHelper.verifyNetIQHeader(headername, value)` is called from a loop in
`netiqAuth` that iterates `request.getHeaderNames()` — i.e. **the headers the caller
actually sent**, not a fixed list of headers that must be present:

```java
Enumeration headerNames = request.getHeaderNames();
while (headerNames.hasMoreElements()) {
    String headerName = (String) headerNames.nextElement();
    if (!NetIQHelper.verifyNetIQHeader(headerName, request.getHeader(headerName))) {
        model.addAttribute("loginError", "...");
        return "login";
    }
}
```

and inside `verifyNetIQHeader`:

```java
String expectedValue = properties.getProperty("logintype.netiq.header." + headername);
if (expectedValue != null && expectedValue.length() > 1) {
    if (value.indexOf(expectedValue, 0) < 0) { ... return false; }
}
return true; // no rule configured for this header name -> pass
```

Two consequences worth knowing before touching this code or reasoning about its safety:

- **A header with no `logintype.netiq.header.<HeaderName>` property configured always
  passes**, silently. Today, across `DEV`/`TEST`/`PROD`, the *only* configured rule is
  `logintype.netiq.header.X-Forwarded-For=127.0.0.1`. `FNAME`, `LNAME`, `DEPARTMENT`,
  `USERNAME`, `EMAIL`, `VIA` — the actual identity claims — have **no verification rule
  at all**. The only thing this code checks is one unrelated header.
- **A header the caller doesn't send is never checked, because it's never in
  `getHeaderNames()`.** If `X-Forwarded-For` is simply omitted from the request, the loop
  never calls `verifyNetIQHeader("X-Forwarded-For", ...)`, so the one rule that *is*
  configured is skipped entirely rather than failing closed. "Verification" here is
  best-effort on whatever arrived, not an allowlist of required headers.
- The check itself is `String.indexOf`, a substring match, not equality. The configured
  rule `127.0.0.1` passes for `X-Forwarded-For: 203.0.113.9, 127.0.0.1` or even
  `X-Forwarded-For: 127.0.0.1999` just as happily as for an exact match.

Net effect: whatever sits in front of this app (reverse proxy / load balancer / NetIQ
gateway) **must** be the thing stripping and re-setting `FNAME`/`LNAME`/`USERNAME`/`EMAIL`/`VIA`/
`X-Forwarded-For` before they reach this servlet — the app itself enforces essentially
none of that trust boundary. If you're asked to "harden" or "fix" this, the fix belongs
in the properties (configure rules for every identity header, not just one) and/or in
changing the loop to iterate the *configured* rule keys rather than the incoming headers,
not in tweaking `indexOf` to `equals` alone.

## `NetIQHelper.expectedHeaders` is test-only and uses a different header-naming scheme

The constructor populates `expectedHeaders` with `HTTP_`-prefixed keys (`HTTP_FNAME`,
`HTTP_USERNAME`, `HTTP_X_FORWARDED_FOR`, ...) and hardcoded sample values (literally
Totto Hetland's old Altran email). This map backs `getExpectedHeaders()` /
`getExpectedHeader()`, which exist only to drive the Mockito header stub in
`NetIQHelperTest` / `NetIQAuthTest` (both largely `@Ignore`d manual tests). The real
runtime accessors — `getFirstName`, `getLastName`, `getUserDetartment` (sic),
`getUserName`, `getEmail` — read unprefixed header names (`FNAME`, `LNAME`, `USERNAME`,
`EMAIL`) directly via `request.getHeader(...)`. Don't use the `HTTP_`-prefixed map as a
reference for what header names production actually reads — it's dead test scaffolding
with its own, unrelated naming convention.

## The UI entry point is gone; the endpoints are not

`src/main/resources/webapp/sso/login.ftl` (the live login template) has **no** reference
to NetIQ at all — no form, no button. The NetIQ login button only exists in
`login.old.ftl` and `login_old.ftl` (both superseded). But `NetIQLoginController` is still
an active `@Controller` wired into Spring, and `/netiqlogin` / `/netiqauth` are reachable
by direct request whenever `logintype.netiq=enabled` (true in `DEV`/`TEST` today) —
exactly as `scripts/netIQCurltest.sh` demonstrates by curling `/sso/netiqauth` straight
with hand-set headers, bypassing any page. If you're asked "is NetIQ login still live" the
honest answer is: no UI links to it, but the endpoint and the header-trust behavior above
are fully functional in any environment with `logintype.netiq=enabled`.

## Properties cheat sheet

| Property | Meaning |
|---|---|
| `logintype.netiq` | Must equal `enabled` (case-insensitive) to turn the controller's two endpoints on (`LoginTypes.newIQLoginEnabled`) |
| `netIQauthURL` | External NetIQ gateway URL `/netiqlogin` redirects to |
| `logintype.netiq.text`, `logintype.netiq.logo` | Button label/image used only by the retired `login.old.ftl` |
| `logintype.netiq.header.<HeaderName>` | Substring-match rule for that one incoming header; absence = no check for that header |
| `signuppage.netiq` | Separate `ON`/off flag (`LoginTypes.signuppageNetIQOn`), unused by anything read above — check before assuming it gates the same code path |

Properties are environment-specific (`ssologinwebapp.{DEV,TEST,TEST_LOCALHOST,PROD}.properties`,
selected by `ApplicationMode` and loaded via `AppConfig.readProperties()`), with an
optional override file via the `IAM_CONFIG` system property. `AppConfig.readProperties()`
re-parses the properties file on every call — `verifyNetIQHeader` calls it once per
incoming header on every `/netiqauth` request, so adding more header rules has a (small)
per-request cost, not just a one-time one.
