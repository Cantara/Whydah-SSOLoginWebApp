---
name: ssologinwebapp-session-cookie-mechanics
description: Explains how CookieManager and SessionCookieHelper derive cookie names from the "myuri" property at class-load time, why the domain-inference logic is dead code, and the static-initializer failure modes (NPE, System.exit(3)) that can silently break or crash cookie handling. Use this when debugging a missing/wrong-named auth cookie, a cookie that isn't scoped to the expected domain, a cookie that won't clear, or a CookieManager/SessionCookieHelper class that fails to load.
---

# SSOLoginWebApp session cookie mechanics

Two classes own cookie I/O: `src/main/java/net/whydah/sso/authentication/CookieManager.java`
(the main `whydahusertoken_sso` cookie) and
`src/main/java/net/whydah/sso/authentication/iamproviders/SessionCookieHelper.java`
(per-IAM-provider `auth_sessionid` cookie, e.g. for the Google/Azure/OIDC/Whydah-OAuth
flows while the multi-step login dance is in progress). Both share the same construction
pattern and the same footguns — read together.

## Cookie name is computed once, at class-load, from `myuri`

Both classes have a `static { ... }` block that calls `AppConfig.readProperties()`
(`src/main/java/net/whydah/sso/config/AppConfig.java`) and reads `myuri` and
`cookiedomain` from `ssologinwebapp.<MODE>.properties`. From `myuri` they build the
actual cookie name by stripping `https://`, `http://`, `:`, `?`, `&`, `/`:

```java
// CookieManager
USER_TOKEN_REFERENCE_NAME = "whydahusertoken_sso_" + MY_APP_URI
        .replace("https://", "").replace("http://", "")
        .replace(":", "").replace("?", "").replace("&", "").replace("/", "_");
```

```java
// SessionCookieHelper — same pattern, different prefix, plus a per-provider suffix
REFERENCE_NAME = "auth_sessionid_" + MY_APP_URI...;
// and callers always go through:
getCookieReferenceNameForAuthProvider(iam_provider) // -> iam_provider + "_" + REFERENCE_NAME
```

Since real `myuri` values have a trailing slash (`http://localhost:9997/sso/` in DEV,
`https://whydahdev.cantara.no/sso/` in PROD/TEST — see
`src/main/resources/ssologinwebapp.{DEV,PROD,TEST,TEST_LOCALHOST}.properties`), the
resulting names have a trailing underscore, e.g. `whydahusertoken_sso_localhost9997_sso_`.
**The cookie name is keyed to this app instance's own URL, not just to "the app" as a
concept** — two deployments with different `myuri` get different cookie names even on
the same host, and the name can't be known without reading the live `myuri` value for
that environment.

`SessionCookieHelper.REFERENCE_NAME` is further namespaced per login provider by
callers passing a literal like `"google"`, `"azuread"`, `"whydah"` (see
`GoogleSessionManagementHelper`, `AzureSessionManagementHelper`,
`WhydahOAuthSessionManagementHelper`) — so there is one session cookie per provider,
not one shared cookie across providers. (The comment in `SessionCookieHelper` above
`addSessionCookie` floats the idea of a *shared* cookie across SSOLWA instances behind
a load balancer, to explain double-confirm bugs — that sharing was never built; the
cookie is still per-provider only.)

## Static-initializer fragility — three distinct failure modes

The `try` block in both static initializers only catches `IOException`:

1. **Missing `myuri` → `NullPointerException`, not caught.** If the `myuri` property
   is absent from the active `ssologinwebapp.<MODE>.properties`, `MY_APP_URI` is `null`,
   and the `.replace(...)` chain on it throws an uncaught NPE *inside the static
   initializer*. That becomes `ExceptionInInitializerError` on first touch, and the JVM
   then throws `NoClassDefFoundError` on **every subsequent reference** to
   `CookieManager`/`SessionCookieHelper` for the life of that classloader — there is no
   recovering without a restart.
2. **Classpath properties file missing → `System.exit(3)`, not an exception at all.**
   `AppConfig.loadFromClasspath()` calls `System.exit(3)` directly if
   `ssologinwebapp.<MODE>.properties` isn't on the classpath. This happens transitively
   underneath the static initializer, so a packaging/classpath mistake kills the whole
   process the first time anything touches either cookie class — not a graceful
   degradation.
3. **Caught `IOException` → silent fallback to the hardcoded default name.** If
   `readProperties()` throws (and only throws) `IOException`, the catch block just logs
   a warning and the per-app suffix is never appended — `USER_TOKEN_REFERENCE_NAME`
   stays `"whydahusertoken_sso"` (its field-declaration default) and
   `SessionCookieHelper.REFERENCE_NAME` stays `"auth_sessionid"`. Cookies still get
   set/read correctly in-process (name lookup is consistent within one broken JVM), but
   silently lose their app-specific namespacing — a much quieter failure than #1 or #2.

## `cookiedomain` inference is dead code — do not expect Domain scoping

Both classes compute `cookiedomain` from the `myuri` host (stripping a leading `www.`)
if the `cookiedomain` property is blank — and in every properties file in this repo it
*is* blank (`cookiedomain=`), except the root-level `ssologinwebapp.TEST.properties`
(`cookiedomain=.whydah.net`, used by `CookieTest`'s standalone server, not the
`src/main/resources` ones actually bundled into the webapp). But the inferred value is
never applied to a real cookie on the active code path:

- `CookieManager.addCookie(...)` (the method `createAndSetUserTokenCookie` /
  `updateUserTokenCookie` actually call) never calls `cookie.setDomain(...)`. The only
  `setDomain` calls in the file are inside the commented-out `updateCookie2` method and
  a commented-out block inside `addCookie`'s own else-branch.
- `SessionCookieHelper.addSessionCookie(...)` builds its `Set-Cookie` header by hand
  (`StringBuilder`) and never appends a `Domain=` attribute either.

So in practice every cookie this app sets is a **host-only cookie** — scoped to
whatever host served the response — regardless of the `cookiedomain` property. If you
need actual cross-subdomain cookie sharing, the domain-inference code looks like it
should do that but does not; `cookie.setDomain(cookiedomain)` needs to be added to the
live `addCookie()` path, not just the commented-out one.

## Clearing a cookie: use the dedicated clear method, not `addCookie` with a bad token

`CookieManager.addCookie(userTokenId, ...)` branches on `UserTokenId.isValid(userTokenId)`.
The valid branch uses the real `Cookie` API (works correctly: `setPath("/")`,
`setMaxAge(...)`, `setSecure(...)`, `response.addCookie(cookie)`). The **invalid**
branch builds a raw `Set-Cookie` header by hand and is broken: the `sb.append("=")`
line between the cookie name and value is commented out, so the header has no `=`
separator (`whydahusertoken_sso_...<badvalue>;expires=;path=/;HttpOnly`) and an empty
`expires`. Browsers are likely to drop or ignore a malformed header like this, so
passing an invalid token to `addCookie` does **not** reliably clear anything.

Always clear the user-token cookie via `CookieManager.clearUserTokenCookies(request,
response)` instead — it uses `cookie.setMaxAge(0)` + `setPath("/")` +
`response.addCookie(...)`, which is the correct/working expiry mechanism. This is also
what every real caller does (`SSOLoginController` calls `clearUserTokenCookies` on
logout/error paths, never the invalid-token branch of `addCookie`).

`SessionCookieHelper.clearSessionCookie(iam_provider, request, response)` has its own,
separate bug: it creates `sessionCookie` and `sessionCookie2` (both named `JSESSIONID`,
one for path `/sso`) but then calls `.setMaxAge(0)`/`.setPath(...)` on the **wrong
variable** — the original `cookie` (the provider's own session cookie) instead of
`sessionCookie`/`sessionCookie2`:

```java
Cookie sessionCookie = new Cookie("JSESSIONID", "");
cookie.setMaxAge(0);      // <- mutates `cookie`, not `sessionCookie`
cookie.setPath("/");      // <- same
response.addCookie(sessionCookie);   // added with default maxAge (-1) and default path
```

So the two `JSESSIONID` cookies are added as ordinary session cookies (no
`maxAge=0`), not actually expired — `clearSessionCookie` only reliably clears the
provider's own `<provider>_auth_sessionid_...` cookie (the first `cookie` object, which
*does* get `maxAge(0)`/`path("/")` set on itself before being added), not the
`JSESSIONID` cookies it appears to be trying to also clear.

## Read-precedence: request parameter beats cookie

`CookieManager.getUserTokenId(request)` checks `request.getParameter(USER_TOKEN_REFERENCE_NAME)`
**first**, and only falls back to the cookie (`getUserTokenIdFromCookie`) if no such
parameter is present. If a caller or form happens to post a field with the same name as
the cookie, it silently overrides whatever the cookie says — worth checking first if a
token value seems to come from an unexpected source.

## Secure flag: substring check, not scheme parsing

`IS_MY_URI_SECURED = MY_APP_URI.indexOf("https") >= 0` — a plain substring search on
the whole `myuri` string, not a parsed-scheme comparison. In this codebase it's fine
given the real `myuri` values, but it means `IS_MY_URI_SECURED` would also go `true` if
`https` appeared anywhere else in the URL (e.g. a query string), not only as the
scheme. This flag is the one piece of the static-init state that *is* actually wired
through on the live path (`cookie.setSecure(IS_MY_URI_SECURED)` in `CookieManager`,
`sb.append(";secure")` in `SessionCookieHelper`).
