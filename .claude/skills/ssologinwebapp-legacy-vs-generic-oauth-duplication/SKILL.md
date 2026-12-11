---
name: ssologinwebapp-legacy-vs-generic-oauth-duplication
description: Explains the two parallel, independently-wired OAuth/OIDC login paths in SSOLoginWebApp (per-provider classes under `authentication.iamproviders.*` vs the generic, config-driven `authentication.oidc.*`/`oidc.providers.*` path) — which one each provider actually uses at runtime, a known-broken wiring (Azure AD's generic path NPEs), and which package to extend for a new or changed provider. Use this when touching login/auth code for Google, Microsoft/Azure AD, Vipps, or "Whydah-as-OIDC-provider" integrations, when a login button doesn't do what you expect, or when deciding whether a new provider belongs in `iamproviders` or `oidc.providers`.
---

# Legacy iamproviders vs generic oidc login paths

SSOLoginWebApp has **two separate, independently-configured Spring MVC code paths** that both do "log in via an external OAuth/OIDC provider." They are not a clean old→new migration with the old path turned off — both are live in `src/main/resources/webapp/sso/login.ftl` today, gated by different feature flags, and for Azure AD they render **two different login buttons on the same page**.

## The two packages

| | `net.whydah.sso.authentication.iamproviders.*` | `net.whydah.sso.authentication.oidc.*` / `oidc.providers.*` |
|---|---|---|
| Style | One bespoke `@Controller` class per provider, hand-rolled against each vendor's own SDK | One generic `LoginController` (`oidc/LoginController.java`) driven by a small `Provider implements oidc.providers.Provider` wrapper per provider |
| Libraries | Azure: `com.microsoft.aad.msal4j.*`. Google: `com.google.api.client.googleapis.auth.oauth2.*`. | Only the Nimbus OAuth2/OIDC SDK (`com.nimbusds.oauth2.sdk.*`, `com.nimbusds.openid.connect.sdk.*`), used generically via `issuerUrl`/`clientId`/`clientSecret` |
| Config namespace | `logintype.<name>` (e.g. `logintype.microsoft`, `logintype.google`) — see `net.whydah.sso.config.LoginTypes` | `<provider>.enabled` / `<provider>.issuerUrl` / `<provider>.clientId` / `<provider>.clientSecret` (+ `<provider>.tenantId` for azuread) — read in `oidc/LoginController`'s constructors |
| Model flag set | `ConstantValue.MICROSOFTLOGIN_ENABLED` ("microsoftLoginEnabled"), set unconditionally in `SessionDao.addModel_LoginTypes` | `"oidcProvider" + Capitalized(provider) + "Enabled"` (e.g. `oidcProviderGoogleEnabled`), set dynamically in the same method from whichever `oidc.AuthHelper`s successfully registered via `SessionDao.addOIDCProvider(...)` |

Concretely, per provider, in `src/main/java/net/whydah/sso/authentication/`:

- **Azure AD** — legacy: `iamproviders/azuread/AzureSSOLoginController.java` (`@RequestMapping` on `/aadprelogin` L50, `/aadlogin` L67, `/aadauth` L98, `/aad_credential_confirm` L113, `/aad_basicinfo_confirm` L211). Generic: `oidc/providers/Microsoft.java` (`provider = "azuread"`, routes `/azuread/login`, `/azuread/auth`, `/azuread/basicinfo_confirm`, `/azuread/credential_confirm`).
- **Google** — legacy: `iamproviders/google/GoogleSSOLoginController.java` (`/googlelogin` L43, `/googleauth` L80, `/google_basicinfo_confirm` L264, `/google_credential_confirm` L390). Generic: `oidc/providers/Google.java` (`provider = "google"`, routes `/google/login`, `/google/auth`, …).
- **Vipps** — generic only: `oidc/providers/Vipps.java` (`provider = "vipps"`, routes `/vipps/login`, …). There is no `iamproviders` class for Vipps — it was added after the generic path existed.
- **"Whydah" external OIDC providers** — generic, dynamic: `oidc/providers/Whydah.java`. This is a *third, distinct* thing from both of the above: it's a catch-all `@RequestMapping("/{provider}/login")` that looks up externally-configured Whydah-protocol OAuth providers (`WhydahOauthIntegrationConfig` / `iamproviders.WhydahProvider`, read from properties into `LoginTypes.WHYDAH_LOGININTEGRATION_PROVIDERS`) and, for each enabled one, delegates to its own `oidc.LoginController` instance held in `controller_map`. Do not confuse this with `iamproviders/whydah/WhydahOAuthSSOLoginController.java` (`/whydahlogin/{oauth2_provider}`, L45), which is the *legacy* Whydah-to-Whydah login flow — a different, older mechanism for the same "log in via another Whydah instance" idea.

## Which path is actually live (checked against `login.ftl`, not just routes existing)

A route existing doesn't mean the UI uses it. The active template is `src/main/resources/webapp/sso/login.ftl` (there's also `login.old.ftl` / `newuser.old.ftl` still in the repo, no longer linked from the live flow):

- `login.ftl` posts to `aadlogin` (legacy, gated by `microsoftLoginEnabled`) **and** to `azuread/login` (generic, gated by `oidcProviderAzureadEnabled`) — both buttons can render at once (L90–118 of `login.ftl`). The commented-out `<!--<form action="aadprelogin" ...-->` right above the legacy button (L92–93) shows someone already started down the path of consolidating these and stopped.
- `login.ftl` posts to `google/login` (generic only, L78–89) and to `vipps/login` (generic only, L75–77). The legacy `googlelogin` form only exists in `login.old.ftl` / `newuser.old.ftl` — i.e. legacy Google is effectively dead code from the UI's perspective today.
- `login.ftl` posts to `${provider.provider}/login` for each entry in `whydahLoginIntegrationProviders` (L120–145) — that's the generic `oidc/providers/Whydah.java` catch-all. The legacy `whydahlogin/${provider.provider}` form is, again, only in the `.old` templates.

**So: Google and "Whydah-as-provider" have effectively migrated to the generic path already (legacy classes are orphaned but not deleted). Azure AD has not — both paths are wired into the live page.**

## Known-broken wiring: the generic Azure AD path NPEs

`oidc/providers/Microsoft.java` (L23–28):

```java
@Autowired
public Microsoft() throws IOException, GeneralException, URISyntaxException {
    //TODO: check again
    //Properties properties = AppConfig.readProperties();
    this.controller = null;// new LoginController(provider);
}
```

`controller` is hardcoded `null`. Every one of its four `@RequestMapping` methods (`login`, `authenticate`, `confirmBasicInfo`, `confirmExist`) immediately calls `controller.login(...)` etc. and will throw `NullPointerException`. If `login.ftl`'s `oidcProviderAzureadEnabled` flag is ever true and that button is clicked, `/azuread/login` NPEs. (In practice that flag is only set by `SessionDao.addOIDCProvider`, which only fires from `oidc/LoginController`'s constructor — and `Microsoft.java` never constructs one, so today the flag should stay false and the button hidden. But if someone "fixes" the TODO by uncommenting the `new LoginController(provider)` line without also removing the legacy `AzureSSOLoginController`, Azure AD goes from one live path to two simultaneously-live, independently-configured paths on the same page.)

**If you're asked to fix or finish Azure AD's generic OIDC path:** decide explicitly whether the legacy `/aadlogin` path (`AzureSSOLoginController`, driven by `logintype.microsoft` + MSAL4J) should be retired at the same time — don't just uncomment the `LoginController` construction and leave both live.

## Practical guidance for future changes

- **Fixing a bug in an existing Azure AD or Google login flow:** check which button the user actually clicked / which URL actually failed (`/aadlogin` vs `/azuread/login`, `/googlelogin` vs `/google/login`) before touching code — the two implementations do not share logic, so fixing one doesn't fix the other. Given the `login.ftl` wiring above, assume `/aadlogin` (legacy) and `/google/login` + `/vipps/login` + `/{provider}/login` (generic) are the ones real traffic hits.
- **Adding a brand-new OAuth/OIDC provider:** use the generic path. Add a `Provider`-implementing `@Controller` class in `oidc/providers/` modeled on `Vipps.java` (the cleanest example — no legacy baggage, no provider-specific quirks like azuread's tenant handling), and the three properties (`<name>.enabled`, `.issuerUrl`, `.clientId`, optionally `.clientSecret`/`.jwtClaimAsUserName`). Do not add a new `iamproviders` class — that package is legacy, vendor-SDK-specific, and (per the evidence above) being phased out.
- **Package-name collision to watch for:** there are two unrelated types named `Provider` plus a third-looking name — `net.whydah.sso.authentication.oidc.Provider` (an interface with `provider()`/`logout(...)`, implemented by `oidc/AuthHelper.java` so a configured helper can be passed to `SessionDao.addOIDCProvider`), `net.whydah.sso.authentication.oidc.providers.Provider` (the interface `Google`/`Microsoft`/`Vipps` implement), and `net.whydah.sso.authentication.iamproviders.WhydahProvider` (a config bean for one external Whydah-protocol integration, unrelated to either). Get the import wrong and you'll get confusing compile errors that look like a missing method.
