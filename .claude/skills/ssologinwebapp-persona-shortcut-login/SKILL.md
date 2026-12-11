---
name: ssologinwebapp-persona-shortcut-login
description: Covers the "personas" shortcut login feature — `PersonaServiceHelper`, `PersonaCredential`, the `logintype.personasshortcut` flag, and the one-click demo-login buttons in `login.ftl` — which lets a configured list of canned username/password pairs log in with a single click, bypassing the normal credential form. Use this when touching `PersonaServiceHelper`, `PersonaCredential`, `ConstantValue.PERSONASSHOTCUT_ENABLED`, the `personascredentials` / `logintype.personasshortcut` properties, or the "Personas login shortcuts" block in `login.ftl`, or when debugging why demo/persona buttons don't show up or don't log in.
---

# Persona shortcut login

A dev/demo convenience: a configured list of canned credentials rendered as
one-click "login as X" buttons on the login page. It is **not** a real auth
provider — it just pre-fills the normal username/password form and submits it
through the same `/action` endpoint every other login uses.

## The moving parts

- `net.whydah.sso.config.LoginTypes` — reads `logintype.personasshortcut` (value
  must be exactly `true`, case-insensitive) into `enablePersonasShortcut`,
  exposed via `isPersonasShortcutEnabled()`.
- `net.whydah.sso.dao.ConstantValue.PERSONASSHOTCUT_ENABLED` — the model-attribute
  key, value `"personasshortcutEnabled"`. **Note the constant's own Java name is
  misspelled `PERSONASSHOTCUT_ENABLED` (missing the second "R" in SHORTCUT)** —
  the string value it holds is spelled correctly and is what actually has to
  match the FreeMarker template.
- `net.whydah.sso.dao.PersonaServiceHelper` — reads property `personascredentials`
  (note: no camelCase) and either parses it inline as a JSON array (if the value
  starts with `[`) or, otherwise, treats it as a URL and does a synchronous
  Jersey GET against it (`Client.create()...get(ClientResponse.class)`) for
  every single call. **There is no caching anywhere in this path** — every
  `/login` and `/action` page render that hits `addModel_LoginTypes` calls
  `personaService.getPersonasCredentials()` again, re-parsing the JSON (or
  re-fetching the URL) from scratch each time.
- `net.whydah.sso.model.PersonaCredential extends UserCredential` — plain bean
  with `displayText`, `description`, `firstName`, `lastName`, `email`, `phone`.

## Wiring: `SessionDao.addModel_LoginTypes`

```java
model.addAttribute(ConstantValue.PERSONASSHOTCUT_ENABLED, enabledLoginTypes.isPersonasShortcutEnabled());
...
if(enabledLoginTypes.isPersonasShortcutEnabled()) {
    model.addAttribute("personas", personaService.getPersonasCredentials());
}
```
`personaService` is constructed once in the `SessionDao` enum-singleton
constructor (`this.personaService = new PersonaServiceHelper(properties)`), so
`personascredentials` is read once at startup, but `getPersonasCredentials()`
itself (parse/fetch) still runs on every request as above.

## Template: `src/main/resources/webapp/sso/login.ftl` (~line 150)

```ftl
<#if personasshortcutEnabled == true>
    <#list personas>
        <#items as persona>
            <form action="action" class="new_user_session personaform" name="getusertoken" method="post">
                <input id="user_session_login" name="user" type="hidden" value="${persona.userName}">
                <input id="user_session_password" name="password" type="hidden" value="${persona.password}">
                <input name="CSRFtoken" type="hidden" value="${CSRFtoken!}">
                <input type="hidden" name="redirectURI" value="${redirectURI!"welcome"}">
                <input class="button button-login" name="commit" type="submit" value="${persona.displayText}"/>
            </form>
        </#items>
        <#else>
            <p>No personas</p>
    </#list>
</#if>
```
Each persona renders as its own tiny auto-submitting form. There is **no
dedicated persona login endpoint** — the form posts straight to
`SSOLoginController.action()` (`@RequestMapping("/action")`), the exact same
handler the real username/password form uses. It works purely because the
hidden `user`/`password` field names match what `SessionDao.getFromRequest_User`
/ `getFromRequest_Password` read (`ConstantValue.USER="user"`,
`ConstantValue.PASSWORD="password"`), and CSRF/validation (`UserName.isValid`,
`Password.isValid`) apply exactly as for a typed-in login.

`login_old.ftl` and `login.old.ftl` have near-identical persona blocks
(~line 114 and ~line 189 respectively) but are **dead files** — FreeMarker's
view resolver (`mvc-config.xml`) resolves the `"login"` view name to
`login.ftl` only; the `_old`/`.old` variants aren't referenced by any
controller and can be ignored when making changes.

## Config: disabled everywhere by default

All four shipped property files set it off:
```
ssologinwebapp.{DEV,TEST,TEST_LOCALHOST,PROD}.properties:  logintype.personasshortcut=false
```
`personascredentials` is present (mostly commented out except in TEST /
TEST_LOCALHOST) as an inline JSON array, e.g.:
```
personascredentials=[{"displayText": "John Prestby - the senior consultant with a young famliy ","userName": "john", "password": "john42"}, ...]
```
To actually see the buttons locally you need **both** `logintype.personasshortcut=true`
*and* a non-empty `personascredentials` value in the active properties file.

## Known bugs in `PersonaCredential` (real code, verified by reading it)

- `setPhoner(String phoneNumber)` is a typo for `setPhone` (the getter is
  `getPhone()`, matching the `phone` field). Because `PersonaServiceHelper`
  deserializes with plain Jackson bean conventions
  (`FAIL_ON_UNKNOWN_PROPERTIES=false`), a `"phone"` key in `personascredentials`
  JSON will **not** bind to the field — it's silently dropped, no error, no
  exception. If you need `phone` to actually populate, rename the setter to
  `setPhone`.
- The 4-arg constructor `PersonaCredential(userName, password, displayText, description)`
  is effectively dead and buggy if it's ever called from outside this file:
  it checks `this.displayText.length()==0` (always true, since field init runs
  before the body) and then builds `displayText` from `firstName`/`lastName`
  (also still at their `""` defaults) — so the `displayText` **parameter is
  silently discarded** and it falls back to `userName` instead. Grep confirms
  no call site exists; all real `PersonaCredential` instances come from Jackson
  deserialization via the no-arg constructor + setters, which does work
  correctly because `getDisplayText()` has its own, separate, working
  lazy-fallback-to-username logic.

## Why this is its own skill

This is a self-contained dev/demo convenience with its own enable flag
(`logintype.personasshortcut`), its own data source config
(`personascredentials`), and its own template block — it has nothing to do
with Facebook/Google/Microsoft/NetIQ/OIDC/Azure AD or any other real identity
provider covered by the adjacent login-flow skills in this repo. Its only
coupling to the rest of the login page is that it reuses the same `/action`
POST target as the plain username/password form.
