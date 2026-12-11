---
name: ssologinwebapp-whydah-oauth-provider-config
description: Covers the `whydah.integration.providers` JSON-in-a-properties-value config mechanism, its two parallel (and behaviorally different) `WhydahOauthIntegrationConfig`/`WhydahProvider` implementations, and how a configured provider flows into `Whydah.java`'s controller map and the login template. Use this when adding/debugging a dynamic OAuth2/OIDC provider (e.g. the "rebel"/EntraSSO provider) via that property, when a provider silently doesn't show up on the login page, or when touching either `WhydahOauthIntegrationConfig` class.
---

# Whydah dynamic OAuth provider config (`whydah.integration.providers`)

This is the **dynamic, JSON-configured** multi-provider mechanism — distinct from the
hardcoded per-provider boolean flags in `net.whydah.sso.config.LoginTypes`
(`logintype.rebel`, `logintype.google`, `logintype.microsoft`, …, each with its own
dedicated property and dedicated field). Don't confuse the two: `LoginTypes` toggles
fixed, code-known providers; this mechanism lets ops add/remove arbitrary OAuth2/OIDC
providers at runtime by editing one property, with zero code changes.

## The property

A single properties value holding a JSON array of provider objects, e.g.
(`src/main/resources/ssologinwebapp.TEST_LOCALHOST.properties:101`):

```properties
whydah.integration.providers=[{"displayText":"Disabled", "provider": "none", "enabled": false, "oauthUrl": "http://localhost", "oauthClientId":"none"}]
```

Commented-out examples in every `ssologinwebapp.{DEV,TEST,TEST_LOCALHOST,PROD}.properties`
show the real shape, including an optional `logo`:

```properties
## whydah.integration.providers=[{"displayText":"Rebel (EntraSSO)", "provider": "rebel", "logo":"rebel_logo.png", "enabled": true, "oauthUrl": "https://entrasso-devtest.entraos.io/oauth2", "oauthClientId":"uQqHg7jHoc5iWoFV2G3x3w--"}]
```

A separate, unrelated flag `signuppage.whydah.integration.providers=on` only controls
whether the sign-up page shows these providers (`LoginTypes.signuppageWhydahIntegrationproviderOn`)
— it does not gate the login page or the controller map at all.

## Two parallel implementations — pick the right one

There are **two separate classes both named `WhydahOauthIntegrationConfig`**, in different
packages, parsing the same property differently:

| | `net.whydah.sso.authentication.iamproviders.WhydahOauthIntegrationConfig` | `net.whydah.sso.authentication.iamproviders.whydah.WhydahOauthIntegrationConfig` |
|---|---|---|
| Model used | `net.whydah.sso.authentication.iamproviders.WhydahProvider` | `net.whydah.sso.model.WhydahProvider` |
| On bad JSON | Catches `JsonProcessingException`, logs to `System.err`, leaves `PROVIDERS` as an **empty** `HashMap` — app keeps starting | Does **not** catch; `JsonMappingException`/`JsonProcessingException` propagates out of the constructor |
| Null `provider` field | Filtered out (`.filter(p -> p.getProvider() != null)`) before building the map | Not filtered — a provider entry with no `"provider"` key throws `NullPointerException` from `Collectors.toMap` |
| Used by | `authentication/oidc/providers/Whydah.java`, `authentication/oidc/LoginController.java` | `dao/SessionDao.java` (field `whydahOauthConfig`), `authentication/iamproviders/whydah/WhydahOAuthHelper.java` |

Both `WhydahProvider` model classes are structurally identical (`displayText`, `provider`,
`enabled`, `oauthClientId`, `oauthUrl`, `logo`; Lombok `@Data`; `equals()` overridden to
compare on `provider` only) — they are copy-pasted twins, not polymorphic, so they are
**not interchangeable types** even though every field matches.

If you're wiring up a *new* call site: match the package of whichever `WhydahProvider`
you already have in scope, and know that going through `SessionDao`/`WhydahOAuthHelper`
means a malformed JSON string will throw during startup/`@PostConstruct`, while going
through `Whydah.java`'s path will just silently yield zero dynamic providers.

## How a configured provider actually reaches the login page

1. `SessionDao`'s private constructor builds `whydahOauthConfig` from properties
   (`src/main/java/net/whydah/sso/dao/SessionDao.java:135`) and later does
   `model.addAttribute(ConstantValue.WHYDAH_LOGININTEGRATION_PROVIDERS, whydahOauthConfig.getProviderMap().values())`
   (line 191) — the model attribute name is `"whydahLoginIntegrationProviders"`
   (`ConstantValue.java:63`).
2. `src/main/resources/webapp/sso/login.ftl` (~line 120) iterates that collection:
   `<#list whydahLoginIntegrationProviders><#items as provider><#if provider.enabled == true>` —
   so a provider with `"enabled": false` (like the `"none"` placeholder shipped in every
   properties file) is parsed and present in the map but never rendered. The form action
   is literally `${provider.provider}/login`.
3. Independently, `Whydah.java`'s `@Autowired` constructor builds its **own**
   `WhydahOauthIntegrationConfig` (the `iamproviders` one, not `iamproviders.whydah`) from
   `AppConfig.readProperties()` and, for each enabled provider, tries
   `new LoginController(p)`, catching and swallowing any exception per-provider
   (`ex.printStackTrace(); //do not block the app`) so one bad provider config doesn't take
   down the others. That populates `controller_map`, which backs the actual
   `/{provider}/login`, `/{provider}/auth`, `/{provider}/basicinfo_confirm`,
   `/{provider}/credential_confirm` routes. If a provider isn't in `controller_map`, those
   routes fall through to `toSSOLWALogin(...)` (redirect back to the standard SSOLWA login)
   instead of 404ing.

So the same JSON property is parsed **independently, twice, by two different config
objects**, feeding two different things: the login-page button list (via `SessionDao`)
and the actual per-provider OAuth controller routing (via `Whydah.java`). It is possible
for a provider to render as a login button but 404/fall-through on click (or vice versa)
if the two parses disagree — which they can, given the differing null/error handling above.

## Debugging checklist

- Button missing on login page → check `"enabled": true` in the JSON, and that the JSON
  parsed at all (check logs/stderr for "Error parsing whydah.integration.providers" from
  the `iamproviders` variant — the `iamproviders.whydah` variant would instead have thrown
  during `SessionDao`'s construction or `WhydahOAuthHelper.init()`, which is far noisier).
- Button renders but clicking falls through to the generic SSOLWA login → the provider
  entry didn't make it into `Whydah.java`'s `controller_map` (either not `enabled`, or
  `LoginController(p)` construction threw and was swallowed — check stderr for the
  printed stack trace).
- `oauthUrl`/`oauthClientId` lookups in `WhydahOAuthHelper` (e.g. `getAuthRedirect`,
  `updateAuthDataUsingSilentFlow`, `getUserInfoAndCommitData`) all do
  `PROVIDERS.get(provider).getOauthUrl()` with **no null-check on the map lookup itself**
  — an unconfigured/unknown `provider` key throws `NullPointerException` before the
  `oauthUrl==null` guard ever runs.
