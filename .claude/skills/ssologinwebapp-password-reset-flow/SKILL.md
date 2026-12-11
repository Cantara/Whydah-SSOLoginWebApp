---
name: ssologinwebapp-password-reset-flow
description: Covers the self-service password-reset journey in SSOLoginWebApp — PasswordChangeController's three endpoints (/resetpassword, /changepassword/*, /dochangepassword/*) and the unsigned PasswordChangeToken that carries the username and expiry through the URL path. Use this when touching password-reset email links, the changepassword/resetpassword FreeMarker templates, PasswordChangeToken parsing, or when reasoning about why a reset link's username is attacker-controlled until UAS re-validates it.
---

# Password-reset flow (PasswordChangeController)

Three-step journey, all in `src/main/java/net/whydah/sso/useradmin/PasswordChangeController.java`,
backed by `PasswordChangeToken.java` in the same package:

1. `POST /resetpassword` (line 54) — user types a username, app asks UAS to mint a reset
   token and email it.
2. `GET /changepassword/*` (line 95) — user follows the emailed link; controller decodes
   the token *locally* and renders the "set new password" form.
3. `POST /dochangepassword/*` (line 120) — user submits the new password; this is the only
   step that checks CSRF and the only step that actually asks UAS to apply the change.

## `PasswordChangeToken` has no signature — step 2 trusts it blindly

`PasswordChangeToken(String token)` (lines 10-16) does exactly this and nothing more:

```java
String decoded = Base64.base64Decode(token);
String[] elements = decoded.split(":");
user = elements[0];
timeout = Long.parseLong(elements[1]);
```

`isValid()` only checks `timeout > System.currentTimeMillis()`. There is no HMAC, no
server-side lookup, no shared secret — `base64("anyUsername:9999999999999")` decodes to a
token this class calls valid for any username you like. `getTokenFromPath` (line
207-211) builds one straight from the URL path segment with zero network calls.

**Consequence:** `changePasswordFromLink` (line 95) renders the `changepassword` view
with `model.addAttribute("username", passwordChangeToken.getUser())` (line 111) *before*
anything is checked against UAS. The username shown and later submitted on this page is
attacker-controlled input, not a verified identity — the real authority boundary is one
step later, inside `doChangePasswordFromLink`, where the UAS call at line 166
(`.../auth/password/reset/username/<user>/newpassword/<token>`) is where UAS does its own
check of the token it actually issued in step 1. Don't assume anything printed on the
`changepassword` page has been validated — it hasn't, by this app.

## `${username}` is rendered unescaped — and FreeMarker here does not auto-escape

`changepassword.ftl` interpolates the token-derived username directly:

```
<h4><label for="user_session_password">New password for <em>${username}</em></label></h4>
```

`FreeMarkerHelper` (`src/main/java/net/whydah/sso/utils/FreeMarkerHelper.java`, line 46)
constructs `new Configuration(Configuration.VERSION_2_3_0)` and never calls
`setOutputFormat`/`setAutoEscapingPolicy` — so `${username}` is not HTML-escaped. Combined
with the unsigned token above, a crafted `/changepassword/<base64(payload:futureTs)>`
link reflects `payload` straight into the page. If you ever add escaping here, check
`resetpassword.ftl` and `resetpassworddone.ftl` too (`${error!}`, `${redirectURI}`) — same
config, same gap, not just this one template.

## `sanitize()` / `sanitizeUsername()` are dead code — don't rely on them, and don't assume they run

`PasswordChangeController` defines two regex-blocklist filters (lines 213-226 and
229-243) — `.replaceAll` chains stripping things like `<script>...</script>`,
`on*="..."` attribute pairs, and the literal strings `alert`/`prompt`/`confirm`. Neither
method is called anywhere in this class, and `sanitizeUsername` is not called anywhere in
the whole repo (`grep -rn "sanitizeUsername(" src/` only hits the definition). `sanitize`
has exactly one other reference, and it's commented out
(`SessionDao.java` line 336: `//hashContent = sanitize(escapeHtml(...))`). Whatever
protection these were meant to provide is not currently wired into the reset flow at all —
treat their presence as a historical artifact, not a control you can point to when asked
"is this XSS-filtered." If you're asked to actually fix the reflected-username issue
above, wiring in `sanitizeUsername` is not sufficient on its own (it's a blocklist, not an
encoder — e.g. it only strips `on...="...">...</...>` *pairs*, not a bare
`<img src=x onerror=...>` with no matching close tag), but proper HTML-escaping at the
template layer is the real fix.

## Username validation is asymmetric between the two entry points

- Step 1 (`/resetpassword`, line 65-73) validates the submitted username with
  `UserName.isValid(request.getParameter("username"))` before doing anything with it.
- Step 2/3 (`/changepassword/*`, `/dochangepassword/*`) never run the token-derived
  username through `UserName.isValid` — it goes straight from
  `passwordChangeToken.getUser()` into the model and into the UAS request path. The only
  gate on it is whatever UAS itself enforces when the real change request lands (line
  166). Don't add new logic on the changepassword side that assumes the username has
  already passed `UserName.isValid()` — it hasn't.

## Password validation IS enforced client-side, via `Password.isValid`

Unlike the username, the new password *is* checked before any UAS call:
`doChangePasswordFromLink` (line 152) calls `Password.isValid(newpassword)` and, on
failure, calls `Password.getInValidCharacters(newpassword)` to build a specific error
message, returning to the `changepassword` view with the error and the same token
re-attached (line 160) — the token itself isn't reissued or re-validated on this retry
path, it's just carried forward as a request parameter from the original link.

## CSRF: only the final POST checks it — see the dedicated skill for the mechanism

`doChangePasswordFromLink` is one of only three endpoints in the whole app that calls
`validCSRFToken` (line 130). `/resetpassword` and `/changepassword/*` only *mint* a token
(`addModel_CSRFtoken`) for the form that follows; they don't validate one, because they
don't accept a credential-bearing POST. For how `getCSRFtoken`/`validCSRFToken` actually
behave (hand-rolled 3-minute TTL, non-single-use, Hazelcast-backed) see
`ssologinwebapp-csrf-token-lifecycle` — this skill is about the reset journey's shape, not
the token mechanism, which is identical to every other form in the app.

## On a UAS rejection, the error path still carries the token forward

Both failure branches in `doChangePasswordFromLink` — weak password (line 174-176) and
any other UAS error (line 177) — re-add `"token"` to the model (line 160, 179) and return
`"changepassword"`, so the user can retry without re-clicking the email link. If you
change what `doChangePasswordFromLink` returns on failure, keep this re-attachment or the
retry form will post to `../dochangepassword/${token}` with an empty token.
