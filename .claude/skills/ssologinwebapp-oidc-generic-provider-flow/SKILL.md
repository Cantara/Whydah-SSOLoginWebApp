---
name: ssologinwebapp-oidc-generic-provider-flow
description: Explains the generic OIDC LoginController state machine in SSOLoginWebApp — the login/authenticate/resolve request sequence, the silent-flow (refresh token) branch, and why a resolved user lands on confirm_basicinfo vs confirm_credential. Use this when debugging or extending the shared OIDC login path used by Google/Vipps/AzureAD/the generic Whydah dispatcher (not Facebook or NetIQ, which have their own controllers), e.g. a user stuck on the wrong confirm page, a silent-flow/session-expiry bug, or wiring up a new OIDC provider.
---

# SSOLoginWebApp generic OIDC login state machine

Covers `net.whydah.sso.authentication.oidc.LoginController` (and its two helpers,
`AuthHelper` and `SessionManagementHelper`, same package) — the shared controller behind
every OIDC-style provider in this app: `Google`, `Vipps`, `Whydah` (the `/{provider}/...`
dispatcher for trusted-client Whydah providers), and (nominally) `Microsoft`/azuread.
`Facebook` and `NetIQ` have their own, separate controllers and are **not** this flow.

`LoginController` is **not a `@Controller`** — it has no `@RequestMapping` of its own.
Each provider's thin Spring controller (e.g.
`src/main/java/net/whydah/sso/authentication/oidc/providers/Google.java`) owns the four
routes (`/{provider}/login`, `/{provider}/auth`, `/{provider}/basicinfo_confirm`,
`/{provider}/credential_confirm`) and just delegates to a `LoginController` instance's
`login`, `authenticate`, `confirmBasicInfo`, `confirmExist`. `Whydah.java` is the
multi-tenant variant: it keeps a `Map<String, LoginController>` keyed by provider name
and dispatches on the `@PathVariable("provider")`.

## The four entry points and what they do

### 1. `login(...)` — `GET /{provider}/login`
State checks, in order:
1. `!loginEnabled` → redirect to the SSOLWA login page (`SessionDao.instance.LOGIN_URI`).
2. `!authHelper.isAuthenticated(httpRequest)` → build the OIDC authorization-code URL via
   `authHelper.getAuthRedirect(ssolwaReDirectURI)` and redirect there. `isAuthenticated`
   is just `sessionManagementHelper.hasSession(request) && getAccessToken(request) != null`.
3. `authHelper.isAccessTokenExpired(httpRequest)` → **silent flow**: try
   `authHelper.updateAuthDataUsingSilentFlow(...)` (refresh-token grant). On *any*
   exception (including "no refresh token stored", which is silently swallowed inside
   `AuthHelper.updateAuthDataUsingSilentFlow` as a no-op return) it falls through to a
   fresh `getAuthRedirect` — there is no distinction in `login()` between "refresh token
   expired/revoked" and "there never was one".
4. Otherwise → `resolve(...)`.

### 2. `authenticate(...)` — `GET /{provider}/auth` (the OIDC redirect URI)
This is the callback the IdP redirects back to. It calls
`authHelper.processAuthenticationCodeRedirectAndReturnTheClientRedirectUrl(httpRequest)`,
which parses the `AuthenticationResponse` off the full request URL, validates `state`
against `SessionManagementHelper`'s Hazelcast-backed `states` map (`validateState` →
`removeStateFromStates`, TTL `STATE_TTL = 86400` seconds), exchanges the code for tokens,
calls `commitDataState(...)` to fetch `/userinfo` and populate the Hazelcast `sessions`
map, and returns the **original** `redirectURI` that was stashed in `StateData` at
`getAuthRedirect` time.
- Any exception from that call (bad/expired state, token exchange failure) → straight to
  `toAction(model, SessionDao.instance.LOGIN_URI)` — back to the SSOLWA login page, losing
  the caller's original `redirectURI`.
- If the IdP response is an error (`AuthenticationErrorResponse`, e.g. user cancelled
  consent) `processAuthenticationCodeRedirectAndReturnTheClientRedirectUrl` itself catches
  that and returns `stateData.getRedirectURI()` — so `authenticate()`'s own
  `!authHelper.isAuthenticated(...)` check after the call is what detects "no tokens were
  actually committed" and redirects back to that original URI instead of resolving.
- Otherwise → `resolve(...)`.

### 3. `resolve(...)` (private) — the branch point
Pulls `firstName`/`lastName`/`email`/`phoneNumber`/`subject` out of the Hazelcast session
via `SessionManagementHelper` getters, plus a configurable `username` claim
(`jwtClaimAsUserName`, default `"sub"`; e.g. Vipps config sets it to `phone_number`).
Phone numbers go through `formatPhoneNumber` (strips spaces, strips a leading `+47`/`47`,
strips any remaining `+`) — applied both to `phoneNumber` and to `username` when
`jwtClaimAsUserName` is `phone_number`.

If `username == null` → straight back to `redirectURI` (bail, no confirm page).

Otherwise, by existing-user state:
- **No `userTokenXml` AND user doesn't exist yet** (`!SessionDao.instance.checkIfUserExists(username)`)
  → `registerAuthCookie(...)` (cross-instance session cookie via `SessionCookieHelper`,
  see the block comment above `registerAuthCookie` about SSOLWA-1/SSOLWA-2 cross-node
  handoff) then **`confirm_basicinfo`** — this is the new-user / consent path.
- **No `userTokenXml` BUT user already exists** → try
  `tokenServiceClient.logOnBySharedSecrect(username, userticket)`. If that succeeds →
  resolved (sets Whydah cookie, appends ticket, redirects). If it returns `null` (no
  trusted shared-secret session) → **`confirm_credential`**, i.e. fall back to asking for
  a password even though the user already exists in Whydah.
- **`userTokenXml` already non-null** (an existing Whydah user-token lookup by
  `UserCredential(username, subject)` succeeded outright) → resolved directly.

So: `confirm_basicinfo` = "we don't know this person yet, collect profile + consent";
`confirm_credential` = "we know this person but can't silently log them on, ask for a
credential". They are mutually exclusive outcomes of the same `resolve()` call, not
alternate UI skins of the same state.

### 4. `confirmBasicInfo(...)` — `POST /{provider}/basicinfo_confirm`
Re-validates the OIDC session (same `isAuthenticated`/`isAccessTokenExpired`+silent-flow
dance as `login()`, but redirecting to `authHelper.getAuthRedirect(httpRequest.getParameter("redirectURI"))`
on failure instead of to SSOLWA). Then cross-checks the posted `username` against the
*stored* claim (`sessionManagementHelper.getClaim(httpRequest, jwtClaimAsUserName)`,
same phone-number formatting as in `resolve()`) — mismatch, missing `email`, or missing
`cellPhone` all bail out to `redirectURI` with a `// misuse` comment, no error page.
On success: `tokenServiceClient.getUserToken(...)`; if still `null`, provisions via
`tokenServiceClient.createAndLogonUser(provider, stored_accessToken, null,
stored_userinfo_jsson, stored_sub, userName, firstName, lastName, email, cellPhone,
personRef, userticket, httpRequest)`, then `saveRoleDatatoWhydah(uid, "PersonId", personRef)`
and `syncWhydahUserInfoWithThirdPartyUserInfo(...)`.

### 5. `confirmExist(...)` — `POST /{provider}/credential_confirm`
Same session re-validation as `confirmBasicInfo`. Takes posted `username`/`password` and
calls `tokenServiceClient.getUserToken(new UserCredential(userName, pwd), userticket)`
directly (ordinary credential check, no OIDC claims involved here). `null` → back to
`toCredentialConfirm(model, redirectURI, clientId, userName, "password")` (note
`loginErrorType = "password"` drives the template's error message). Success → same
`confirmUserInfoCheckAndReturn` tail as everything else (sets Whydah cookie, appends
`userticket` to the redirect, updates session lifespan).

**Naming trap:** `toCredentialConfirm`'s 3rd parameter is named `clientId` and is read
from `httpRequest.getParameter("clientId")` in `confirmExist`'s call site — but in
`resolve()`, the *same* parameter slot is passed the OIDC `subject` value
(`toCredentialConfirm(model, redirectURI, subject, username, null)`). The model attribute
ends up called `clientId` either way; don't assume it's actually a client id when tracing
a `confirm_credential` render that came from the `resolve()` path.

## Known gotchas found while reading this code (not just inferred)

- **`providers/Microsoft.java` is dead on arrival.** Its `@Autowired` constructor sets
  `this.controller = null;// new LoginController(provider);` unconditionally (there's even
  a `//TODO: check again` above it). Every one of its four `@RequestMapping` methods calls
  `controller.login(...)` etc. on that `null`, i.e. hitting `/azuread/login` through this
  controller NPEs regardless of `azuread.enabled`. If azuread is meant to work, it has to
  go through the generic `providers/Whydah.java` `/{provider}/...` dispatcher instead (and
  only if azuread is modeled as a `WhydahProvider` there, not via the
  `LoginController(String provider)` constructor that reads `azuread.*` properties
  directly).
- **`azuread.tenantId` is read, validated as required, and then never used.**
  `LoginController(String provider)` builds the issuer as
  `issuerUrl.replaceFirst("/$", "") + "/" + "common/v2.0"` — the tenant-specific
  replacement is a dead comment (`//.replace("common", tenantId)`), so every AzureAD
  tenant resolves against the literal `common` endpoint today, not the configured tenant.
- **Silent-flow failures are logged but not surfaced distinctly.** Both `login()` and
  `confirmBasicInfo()` catch *any* `Exception` from `updateAuthDataUsingSilentFlow` the
  same way (full re-auth redirect); `AuthHelper.updateAuthDataUsingSilentFlow` itself
  swallows the "no refresh token" case as a silent no-op `return` rather than throwing —
  so a caller can't tell "never had a refresh token" from "refresh token revoked" from
  "IdP token endpoint failed" by catching the exception at the `LoginController` level.
- **`jwtClaimAsUserName` changes phone formatting behavior app-wide for that provider.**
  Setting it to `phone_number` (as Vipps's config does) routes the *username* itself
  through `formatPhoneNumber`, in addition to the separate `phoneNumber` field — check
  both call sites in `resolve()` and `confirmBasicInfo()` if you touch that method.

## Where routing lives (for wiring a new provider into this flow)

Single-tenant providers (`Google`, `Vipps`) each construct one
`new LoginController(provider)` in their own `@Controller` and expose the four routes
directly under `/{provider}/...`. The multi-tenant `Whydah` controller instead builds one
`LoginController` per enabled entry in `WhydahOauthIntegrationConfig(properties).getProviderMap()`
(via the `LoginController(WhydahProvider)` constructor, which reads `issuerUrl`/`clientId`
off the `WhydahProvider` object instead of `AppConfig` properties) and dispatches on
`@PathVariable("provider")` through a `Map<String, LoginController>`; providers that fail
to construct there (`ex.printStackTrace()`) are just skipped, not surfaced.
