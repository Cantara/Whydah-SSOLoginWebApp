---
name: ssologinwebapp-csrf-token-lifecycle
description: Explains the CSRFtoken contract in SSOLoginWebApp — SessionDao.getCSRFtoken()/validCSRFToken() backed by a Hazelcast map with a hand-rolled 3-minute TTL, and the addModel_CSRFtoken() + validCSRFToken() pairing every form-accepting controller must keep in sync. Use this when adding or touching any controller that renders a login/signup/password form, when a login POST starts failing with "CSRFtoken missing or incorrect", or when reasoning about csrftokens_map growth/expiry.
---

# CSRFtoken lifecycle in SSOLoginWebApp

All of this lives in `net.whydah.sso.dao.SessionDao` (the `SessionDao.instance` enum
singleton), lines ~105 and ~463-490, plus the `CSRFtoken` constant name in
`net.whydah.sso.dao.ConstantValue` (line 17: `public static final String CSRFtoken = "CSRFtoken"`).
That one string is reused as the Spring `Model` attribute name, the HTTP request
parameter name, and the hidden form field `name` — there is no separate "form field name"
to keep in sync.

## Storage: `csrftokens_map`, no TTL at the Hazelcast layer

```java
private IMap<String, String> csrftokens = HazelcastMapHelper.register("csrftokens_map");
```

Key = the token (a `UUID.randomUUID().toString()`), value = the issue time as
`String.valueOf(System.currentTimeMillis())`. Check `hazelcast.xml` — there is **no**
`<map>` block for `csrftokens_map` (or for anything else; it's just network/join config).
`HazelcastMapHelper.register()` just does `hazelcastInstance.getMap(tag + "_" + name)`
with no eviction/max-idle config. So the "3-minute TTL" is **not** a Hazelcast feature —
it's enforced entirely inside `validCSRFToken()`, and only at the moment someone calls it.
A token that is minted (every page render that calls `addModel_CSRFtoken`) but never
submitted — abandoned tab, crawler hitting `/login`, a provider page that never validates
CSRF at all (see below) — sits in `csrftokens_map` forever. There is no background sweep.

## `getCSRFtoken()` / `validCSRFToken()` — read the actual logic, it's not what the names suggest

```java
public String getCSRFtoken() {
    String csrftoken = UUID.randomUUID().toString();
    csrftokens.put(csrftoken, String.valueOf(System.currentTimeMillis()));
    return csrftoken;
}

public boolean validCSRFToken(String csrftoken) {
    boolean valid = false;
    if(csrftokens.containsKey(csrftoken)) {
        if(isValidUUID(csrftokens.get(csrftoken)) || (System.currentTimeMillis() - Long.valueOf(csrftokens.get(csrftoken)) >= 3*60*1000)) {
            csrftokens.remove(csrftoken);
            return false;
        }
        valid = true;
    }
    return valid;
}
```

Two things that look like bugs the first time you read them, but are the actual, shipped
behavior — do not "fix" them without checking with whoever owns this file:

- **`isValidUUID(csrftokens.get(csrftoken))` checks the stored *timestamp*, not the
  submitted token.** `csrftokens.get(csrftoken)` is the millis string (e.g.
  `"1765000000000"`), never a UUID, so `isValidUUID(...)` on it is always `false`. This
  branch is dead code as written — expiry is really decided only by the
  `>= 3*60*1000` clause. Don't assume this method is doing UUID-shape validation on the
  token itself; it isn't.
- **A valid token is not consumed on success.** `validCSRFToken()` only calls
  `csrftokens.remove(...)` on the *expired* branch. If the token is still within the
  3-minute window, it returns `true` and leaves the entry in the map. That means the same
  CSRF token can be replayed repeatedly until it ages out — it behaves as a short-lived
  shared secret per page-render, not a single-use nonce. If you're adding a new
  CSRF-protected action and assumed one-time-use semantics, they don't exist here.

## The pairing contract: every form controller needs both halves

`addModel_CSRFtoken(model)` mints a *new* token and stuffs it into the model every time
it's called — it does not reuse whatever token the page previously had. The templates
read it with FreeMarker's null-safe `!` operator:

```
<input name="CSRFtoken" type="hidden" value="${CSRFtoken!}">
```

(`login.ftl` x2, `changepassword.ftl`, `newuser.ftl`). **If a controller forgets to call
`addModel_CSRFtoken(model)` before returning a form view, FreeMarker does not error** —
`${CSRFtoken!}` silently renders `value=""`. The form still looks fine. It only breaks when
a real user submits it: `getfromRequest_CSRFtoken(request)` reads `""`,
`csrftokens.containsKey("")` is false, `validCSRFToken` returns `false`, and the user gets
bounced back with "CSRFtoken missing or incorrect" — a silent-until-submit failure mode,
easy to miss in a quick visual check or a test that only renders the GET page.

As of this reading, only three controllers actually call `validCSRFToken(...)` — i.e. only
three endpoints accept a credential-bearing POST and gate it on this token:

- `SSOLoginController` — `/action` (the password login POST)
- `PasswordChangeController` — the password-change POST
- `NewUserController` — the new-user signup POST

Every other controller that calls `addModel_CSRFtoken` (`GoogleSSOLoginController`,
`AzureSSOLoginController`, `FacebookLoginController`, `WhydahOAuthSSOLoginController`,
the generic OIDC `LoginController`/`Whydah` provider, `NetIQLoginController`) adds the
token to its landing-page model but never validates it anywhere, because those pages only
link out to redirect the browser to an external IdP — they don't accept a local credential
form post. That's expected, not a missed check. The two mistakes to watch for when
touching this area:

1. Adding a new **local-credential-accepting** POST handler (another password-style form)
   and copying one of the OAuth-provider controllers as a template — you'll get
   `addModel_CSRFtoken` but no `validCSRFToken` check, which is the actual vulnerability
   this whole mechanism exists to prevent.
2. Changing a provider controller's flow so it starts accepting a local form post (not just
   a redirect-trigger link) without adding the matching `validCSRFToken` call.

## Reissue-on-redisplay

`SSOLoginController#action` (lines ~274-307) shows the pattern any new handler needs to
copy exactly: it calls `addModel_CSRFtoken(model)` once near the top (line 288, before the
check — this token is never shown to the user if validation fails), then, inside the
`!validCSRFToken(...)` failure branch, calls `addModel_CSRFtoken(model)` **again** (line
300) before returning `"login"`. The retry form must get a freshly minted token baked into
it; if you drop that second call when writing a similar handler, the redisplayed form will
carry a stale/empty token and the user's next submit will fail the same way again.
