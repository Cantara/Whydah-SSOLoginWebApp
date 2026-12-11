---
name: ssologinwebapp-azuread-integration
description: Covers the live, msal4j-based Azure AD / Entra login flow in `net.whydah.sso.authentication.iamproviders.azuread` — per-domain tenant/credential resolution, required `aad.*` properties vs. the unrelated dead `azuread.*` namespace, and why the silent (refresh-token) flow never actually works. Use this when touching `AzureADAuthHelper`, `AzureADConnectionProperties`, `AzureSessionManagementHelper`, or `AzureSSOLoginController`, when AzureAD login config looks wrong/missing, or when debugging a user stuck re-authenticating instead of getting a silent refresh.
---

# SSOLoginWebApp Azure AD (Entra) integration

This is the **only AzureAD flow that actually runs**. It lives entirely in
`net.whydah.sso.authentication.iamproviders.azuread` (`AzureADAuthHelper`,
`AzureADConnectionProperties`, `AzureSessionManagementHelper`, `AzureSessionData`,
`AzureADUserCredential`, `AzureSSOLoginController`) and talks to Microsoft directly via
**msal4j**, under `/aadprelogin`, `/aadlogin`, `/aadauth`, `/aad_credential_confirm`,
`/aad_basicinfo_confirm`.

It is a **separate implementation** from the shared `net.whydah.sso.authentication.oidc`
`LoginController` state machine that Google/Vipps/Whydah use. `providers/Microsoft.java`
(the `/azuread/...` routes) wires into *that* shared machinery but its constructor sets
`this.controller = null;// new LoginController(provider)` — those routes NPE unconditionally
and are dead. See the `ssologinwebapp-oidc-generic-provider-flow` skill for that dead path
and its `azuread.tenantId`-is-read-but-ignored bug; none of that applies to the real flow
below, which never reads the `azuread.*` properties at all.

## Config: `aad.*` is live, `azuread.*` is not

Every `ssologinwebapp.{DEV,TEST,TEST_LOCALHOST,PROD}.properties` ships **two** AzureAD
property blocks. Only the first is read by any code that actually runs:

```properties
aad.clientId=<to-be-set>
aad.authority=https://login.microsoftonline.com/
aad.secretKey=<to-be-set>
aad.msGraphEndpointHost=https://graph.microsoft.com/
aad.domains=devhouse.no,devhouseno.onmicrosoft.com,...   # PROD only; documentation-only, no .java reads it

azuread.enabled=false        # dead — only read by the unused LoginController(String) ctor
azuread.issuerUrl=...        # dead
azuread.clientId=<to-be-set> # dead
azuread.clientSecret=...     # dead
azuread.tenantId=<to-be-set> # dead
azuread.jwtClaimAsUserName=email  # dead
```

`AzureADAuthHelper.init()` (`@PostConstruct`) reads `myuri`, `aad.authority` (→
`AAD_AUTHORITY_URL`) and `aad.msGraphEndpointHost` (→ `AAD_GRAPH_URL`) once. The callback
URL is **not separately configurable** — it's always derived as
`MY_APP_URI.replaceFirst("/$", "") + "/aadauth"`.

The actual on/off switch for this whole flow is a third, unrelated property:
`logintype.microsoft=enabled` (`LoginTypes.java:46`, gates
`ConstantValue.MICROSOFTLOGIN_ENABLED`). `AzureSSOLoginController` checks
`SessionDao.instance.isLoginTypeEnabled(ConstantValue.MICROSOFTLOGIN_ENABLED)` at the top
of every one of its five `@RequestMapping` methods — not `aad.*` presence, not
`azuread.enabled`. Of the shipped properties files, only `ssologinwebapp.PROD.properties`
sets it (`logintype.microsoft=enabled`); `TEST_LOCALHOST` explicitly sets
`logintype.microsoft=off`, and `DEV`/`TEST` don't set the key at all (so it defaults to
disabled there, via `LoginTypes`'s `ENABLED.equalsIgnoreCase(...)` check on a null property).

## Tenant resolution is per-request, from the username's email domain — not a fixed tenantId

Unlike the dead `azuread.*` path (fixed `common/v2.0`), the live flow resolves the
authority per call in `AzureADAuthHelper.getAuthorityURL(domain)`:

```java
private String getAuthorityURL(String domain) {
    if (domain == null || domain.isEmpty()) domain = "common";
    return AAD_AUTHORITY_URL.replaceFirst("/*$", "") + "/" + domain;
}
```

`domain` comes from `extractDomain(username)` — everything after `@` in the login hint /
username passed to `getAuthRedirect(...)`. If no domain can be extracted (no `@`, or no
login hint given yet), it falls back to the `common` tenant endpoint, same as the dead path
— but here that's an intentional fallback, not a bug.

## Per-domain client credentials override the global `aad.*` pair

`AzureADConnectionProperties(Properties)` is constructed fresh on every auth call (in
`getAuthorizationCodeUrl`, `createClientApplication`, `createClientApplicationSilentFlow`)
with `ExternalIAMSSOSuppliers.configurationForDomain(domain)` as input:

- If that domain has a file under `./externaldomainconfig/<domain>-config.properties`
  (seeded from a static scan of that directory at class-load time, or added at runtime via
  `ExternalIAMSSOSuppliers.saveValidAzureAdConfig(...)`) containing `aad.secretKey`/
  `aad.clientId`, those win.
- Otherwise it falls back to the global `aad.secretKey`/`aad.clientId` from
  `AppConfig.readProperties()`.

So two different Entra tenants/app registrations can be live simultaneously, keyed by the
user's email domain — but only if someone has dropped a per-domain properties file on disk;
there's no admin UI for it in this module, and a typo'd domain silently falls back to the
shared global credentials rather than failing.

## msal4j usage: two different client types, and the token cache is write-only

- **Building the authorization URL** (`getAuthorizationCodeUrl`) uses
  `PublicClientApplication` — no client secret needed, matches the authorization-code-URL
  step.
- **Redeeming the code** (`createClientApplication`, called from
  `getAuthResultByAuthCode`) and the **silent/refresh flow**
  (`createClientApplicationSilentFlow`) both use `ConfidentialClientApplication` built with
  `ClientCredentialFactory.createFromSecret(azureADConnectionProperties.getClientSecret())`.
- Both `ConfidentialClientApplication` instances are **built fresh per call**, with no
  `.tokenCache(...)` ever supplied to either builder.
- After a successful code exchange, `getAuthResultByAuthCode` does persist the cache:
  `AzureSessionManagementHelper.setTokenCache(httpServletRequest, app.tokenCache().serialize())`.
  But nothing ever calls the matching getter back into a new app instance —
  `getAuthResultBySilentFlow` even has the read commented out
  (`//String tokencache = AzureSessionManagementHelper.getTokenCache(httpRequest);`) right
  above where it builds a brand-new, cacheless `ConfidentialClientApplication` and calls
  `app.acquireTokenSilently(...)`.
- Net effect: `acquireTokenSilently` is always working against an empty cache and will
  essentially always throw. This matches the `// TODO: check the silent flow later. It is a
  bug here from the microsoft client lib 1.15.0...` comment in
  `AzureSSOLoginController.login()` (line ~89), where the silent-flow call is commented out
  entirely at the controller level — so in practice an expired access token just forces a
  full browser redirect back to Microsoft, it never refreshes silently. If you're asked to
  "fix silent refresh for AzureAD", the token-cache plumbing above is where it actually
  breaks, not `isAccessTokenExpired`'s date check.

## Microsoft Graph calls are hardcoded to the `/beta` endpoint

`getUserInfoFromGraph` and `getAppRoleAssignments` both build their URL as
`AAD_GRAPH_URL.replaceFirst("/$", "") + "/beta/me"` /
`".../beta/me/appRoleAssignments"` — the beta Graph API, not `/v1.0`. Both just print the
`IOException` to stderr and return `null` on a non-200 response rather than throwing, so a
Graph outage or permission problem (e.g. missing `User.Read`/app-role-assignment consent)
degrades silently into `userInfo == null` / `approles == null` downstream, not a visible
error.

`resolveAppRoles(String approles)` (`AzureSSOLoginController.java`) does **not** parse the
Graph JSON into actual role names — it only substitutes the literal string `"User"` when
`approles == null`, otherwise it passes the raw `appRoleAssignments` JSON straight through
as the "role" value stored via `syncWhydahUserInfoWithThirdPartyUserInfo(...)`. The
`appRoleId` → role-name mapping described in the code comment above it is aspirational, not
implemented.

## Username matching tries twice, with a `aad-` prefix fallback

In `AzureSSOLoginController.resolve(...)`, an existing Whydah user is looked up first by
`new AzureADUserCredential(oid, account.username(), oid)` (username = raw AAD
`account.username()`, typically a UPN/email); if that returns no `userTokenXml`, it retries
with `adusername = "aad-" + adusername` and looks up again before falling through to the
"new user" / `confirm_basicinfo` branch. `confirmBasicInfo` later accepts either
`userName.equalsIgnoreCase(account.username())` or `("aad-" + account.username())` as valid.
So a Whydah account for the same person can legitimately be stored under either the bare
AAD username or an `aad-`-prefixed variant depending on which path provisioned it
historically — don't assume one canonical form when searching for a user created via
AzureAD login.
