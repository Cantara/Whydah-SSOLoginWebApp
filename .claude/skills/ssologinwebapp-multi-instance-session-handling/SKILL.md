---
name: ssologinwebapp-multi-instance-session-handling
description: Explains the SSOLWA-1/SSOLWA-2 cross-instance session race in SSOLoginWebApp (a login redirect is handled by one app instance, the follow-up POST confirm lands on another) and how SessionCookieHelper's manual Set-Cookie trick papers over it. Use when debugging "user has to click confirm twice", "session not found" / re-login loops on the confirm pages, or when touching any of the four parallel *SSOLoginController/*SessionManagementHelper pairs (google, aad, whydah-oauth, generic oidc) that each re-implement this same workaround.
---

# Cross-instance session recovery in SSOLoginWebApp

## The race, in the app's own words

Every IAM provider path in this app documents the same scenario verbatim (e.g.
`SessionCookieHelper.java:56-68`, `GoogleSSOLoginController.java:174-180`,
`AzureSSOLoginController.java:450-458`, `LoginController.java:253-259`):

1. Instance A handles the provider redirect (`/googlelogin`, `/aadlogin`, …),
   creates session data, and renders a `confirm_*` page.
2. The browser POSTs that confirm form back to a relative URL
   (e.g. `confirm_basicinfo.ftl:31-32` → `action="/sso/${provider}/basicinfo_confirm"`),
   which the load balancer can route to **instance B**.
3. Instance B has no knowledge of the session instance A built.

The underlying reason this is possible at all: Hazelcast here is used only to
distribute *data* (`HazelcastMapHelper.register(...)`, each instance runs its own
embedded `Hazelcast.newHazelcastInstance()` that joins a cluster). It does **not**
cluster the servlet container's `HttpSession`/`JSESSIONID`. Each instance's
`httpRequest.getSession().getId()` is purely local. The Hazelcast `IMap` that holds
the actual session payload (`GoogleSessionData`, etc.) is keyed by that local id, so
if instance B generates a different session id than the one instance A used as the
map key, `sessions.containsKey(sessionid)` simply misses — even though the `IMap`
itself is fully replicated.

## The workaround: SessionCookieHelper

`SessionCookieHelper.addSessionCookie(iam_provider, sessionid, response)`
(`SessionCookieHelper.java:69-86`) hand-writes a `Set-Cookie` header carrying
instance A's own session id as its value, under a provider-scoped name:
`getCookieReferenceNameForAuthProvider` → `"<provider>_auth_sessionid_<sanitized myuri>"`
(`SessionCookieHelper.java:43-49, 127-129`). Because this cookie's *value* is the
Hazelcast map key (not a container session id), any instance can use it to look the
real session data up directly in the shared `IMap`, bypassing its own local
`HttpSession` entirely.

The lookup is a 3-tier fallback, duplicated per provider — see
`GoogleSessionManagementHelper.getSessionData()` (`google/GoogleSessionManagementHelper.java:50-70`,
same shape in `AzureSessionManagementHelper` and `WhydahOAuthSessionManagementHelper`):

```java
String sessionid = httpRequest.getSession().getId();   // 1. try local session id first
if (sessions.containsKey(sessionid)) { return sessions.get(sessionid); }
sessionid = SessionCookieHelper.getSessionCookie("google", httpRequest); // 2. cross-instance cookie
if (sessionid != null && sessions.containsKey(sessionid)) { return sessions.get(sessionid); }
// 3. fall through to creating a brand-new session (user appears logged out / loops on confirm)
```

If step 2 also misses — cookie never arrived, wrong path/domain, provider-name
mismatch — the code silently falls into step 3 and the user lands back at a blank
confirm/login state. That's the literal mechanism behind the "has to click confirm
twice" symptom these comments describe.

## Where this is wired in — and where it ISN'T

`registerAuthCookie(...)` is only called from the **new-user / first-confirm**
branch of each provider's login controller, not on every login:

- `GoogleSSOLoginController.java:139` (call) / `:181-184` (impl) — inside the
  `userTokenXml == null` branch of `resolve(...)`.
- `AzureSSOLoginController.java:414` (call) / `:460-463` (impl) — same branch shape.
- `WhydahOAuthSSOLoginController.java:129` (call) / `:150-153` (impl).
- `LoginController.java:225` (call) / `:261-264` (impl) — the generic OIDC provider path.

So: a returning user whose Whydah `userTokenXml` already resolves on the first pass
never goes through `registerAuthCookie` at all — the cross-instance cookie is only
relevant for the register/consent detour (`confirm_basicinfo` / `confirm_credential`).
If you're chasing a session-not-found bug for an *existing* user, this cookie isn't
in play; look at `setWhydahCookie`/`CookieManager` instead.

**This logic is copy-pasted four times** (google, aad, whydah-oauth, generic oidc),
not shared. A fix or bug in one provider's `registerAuthCookie`/`getSessionData`
pair almost certainly needs the same fix applied to the other three — check all of:
`google/GoogleSessionManagementHelper.java`, `azuread/AzureSessionManagementHelper.java`,
`whydah/WhydahOAuthSessionManagementHelper.java`, `oidc/SessionManagementHelper.java`.

## Two concrete bugs living in this cookie trick

**1. `cookiedomain` is computed but never applied.** `SessionCookieHelper`'s static
initializer resolves `cookiedomain` from `AppConfig` / the `myuri` host
(`SessionCookieHelper.java:22,29-41` — mirrors `CookieManager.java:26,35-46`), but
`addSessionCookie` never writes a `Domain=` attribute into the header it builds
(`SessionCookieHelper.java:69-86`). Contrast with `CookieManager.createAndSetUserTokenCookie`,
which does call `cookie.setDomain(cookiedomain)` (`CookieManager.java:215-216`). In
practice the cross-instance cookie ends up host-only — it will only round-trip to
instances that share the exact hostname the browser hit, which is usually fine
behind a single VIP/LB hostname but will silently break if the deployment ever
fronts instances under different hostnames.

**2. `clearSessionCookie` doesn't clear the `JSESSIONID` cookies it creates.**
(`SessionCookieHelper.java:88-105`) — it builds three `Cookie` objects but the
`setMaxAge(0)`/`setPath(...)` calls after the first one are called on the wrong
variable (`cookie` instead of `sessionCookie`/`sessionCookie2`):

```java
Cookie sessionCookie = new Cookie("JSESSIONID", "");
cookie.setMaxAge(0);      // <- mutates the ALREADY-ADDED first cookie, not sessionCookie
cookie.setPath("/");
response.addCookie(sessionCookie);   // added with default maxAge (-1) and no path set
```

Net effect: logout correctly clears the provider-scoped cross-instance cookie, but
the two `JSESSIONID`-clearing attempts are no-ops. If you're debugging why a
container session seems to survive logout, this is why — it's not a cookie-flag or
browser issue, it's this variable mix-up.

## Practical debugging checklist

When a confirm page loops or a user reports "had to click confirm twice":
1. Confirm which provider's controller/helper pair is in play (google / aad /
   whydah-oauth / generic oidc) — the bug may only be fixed in one of the four.
2. Check whether `registerAuthCookie` even ran for this user (it only runs on the
   new-user branch — see above).
3. Look for the `SessionCookieHelper` debug log line
   `"getUserTokenCookie: cookie with name={}, value={}"` (`SessionCookieHelper.java:116`)
   to see whether the cross-instance cookie actually arrived on the POST.
4. If it arrived but lookup still misses, suspect the `IMap` TTL/expiry path
   (`removeExpiredSessions()`) having already evicted the entry, not the cookie
   mechanism itself.
