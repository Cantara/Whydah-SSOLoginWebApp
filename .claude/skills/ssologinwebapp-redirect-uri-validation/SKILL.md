---
name: ssologinwebapp-redirect-uri-validation
description: Explains how SSOLoginWebApp validates and sanitizes the `redirectURI`/`hashContent` request parameters in `SessionDao.getFromRequest_RedirectURI` — the `RedirectURI.isValid()`/`getInput()` contract from the Whydah-TypeLib `RedirectURI` value object, the `matchRedirectURLtoModel` toggle that switches between "any syntactically-safe http(s) URL" and "must match a registered application redirect", and the accent-stripping/alnum sanitization applied to `hashContent`. Use this when debugging an open-redirect/XSS report against the login, logout or password-change flows, when a legitimate redirect/hash fragment is unexpectedly falling back to `welcome`, or when deciding whether `matchRedirects` needs to be turned on for a deployment.
---

# Redirect URI validation in SSOLoginWebApp

Covers `SessionDao.getFromRequest_RedirectURI(HttpServletRequest)` in
`src/main/java/net/whydah/sso/dao/SessionDao.java` (around line 327) and the
`net.whydah.sso.ddd.model.application.RedirectURI` value object it delegates to. That
class lives in the **Whydah-TypeLib** jar (an external dependency, not in this repo) —
this app's `pom.xml` pins `whydah.admin.sdk.version=3.1.1`, which transitively pulls
`Whydah-Java-SDK 3.1.1`, which pins `whydah-typelib-version=3.0.9`. Decompiling that
exact jar (`Whydah-TypeLib-3.0.9.jar`, class `net.whydah.sso.ddd.model.application.RedirectURI`,
extending `net.whydah.sso.ddd.model.base.AbstractName` → `ValueObject` → `AssertionConcern`)
is the only way to see the real validation rules — don't guess them from the name.

This is distinct from the user-ticket handoff mechanism (`appendTicketToRedirectURI`,
`prependTicketToRedirectURI`, the `username_redirectURI` Hazelcast map) — that's about
*attaching* a ticket to an already-validated redirect, not validating it.

## Call sites

`getFromRequest_RedirectURI` is called from `PasswordChangeController`,
`NewUserController`, `SSOLoginController`, `SSOLogoutController`,
`WhydahOAuthHelper`, `AzureADAuthHelper`, and `FacebookLoginController` — it's the one
chokepoint every login/logout/password-change/OAuth flow uses to read the
client-supplied redirect target out of the request. If you're adding a new entry point
that needs a redirect target, call this method rather than reading
`ConstantValue.REDIRECT_URI` off the request directly.

## The two request parameters

### `redirectURI` (`ConstantValue.REDIRECT_URI`)

1. Read raw from the request.
2. Rejected (→ falls back to `DEFAULT_REDIRECT`) if `null`, `"null"` (case-insensitive),
   `""`, or `!RedirectURI.isValid(redirectURI)`.
3. If it survives, it's re-wrapped: `matchRedirectURLtoModel ? new RedirectURI(redirectURI, getServiceClient().getWAS().getApplicationList(), null) : new RedirectURI(redirectURI, null, null)`, then `.getInput()` is called on the result.
   **`getInput()` just returns the original string unchanged** (`ValueObject._input`) —
   construction either throws (caught, falls back to `DEFAULT_REDIRECT`) or succeeds and
   hands back the exact same string. There is no actual output-sanitizing/rewriting step
   here, only validate-or-reject.
4. `hashContent` (see below) is concatenated onto the end and the whole thing is
   round-tripped through `new URI(redirectURI + hashContent)` — a malformed URI throws
   and falls back to `DEFAULT_REDIRECT` too.

### `RedirectURI.validateInput` — what actually passes

In order, inside `Whydah-TypeLib`'s `RedirectURI.validateInput(String input)`:

1. `assertArgumentNotEmpty` — empty/blank throws.
2. `assertArgumentWithSafeInput(input, 3, 236, null, {"(", ")", "'", "[", "]", ",", "*"}, msg)`
   → `Validator.isValidTextInput`: length must be 3–236 after `trim()` (the exception
   message in the jar says "3 - 136", which is **stale/wrong** relative to the actual
   `236` bound — don't trust the message text when debugging a length rejection), must
   not contain any of `( ) ' [ ] , *`, and must survive `Jsoup.clean(text, Safelist.none())`
   unchanged in length — i.e. **any HTML tag anywhere in the value fails validation**
   (this is what blocks `<script>`-style XSS payloads in the redirect itself).
3. `input.startsWith("localhost")` or `startsWith("http://localhost")` → **passes
   immediately**, no further checks.
4. `input.length() < 25 && !input.contains("http")` → **passes immediately** (this is the
   path relative targets like `welcome` or `/useradmin` take).
5. `whiteListedLocalDomain != null && .length() > 5 && input.contains(whiteListedLocalDomain)`
   → passes (SSOLoginWebApp always calls the 2-arg/`null` constructors, so this branch is
   dead code in this app today — `whiteListedLocalDomain` is always `null`).
6. Only if `applicationList != null && .size() > 0` (i.e. only when
   **`matchRedirectURLtoModel` is `true`**) does it require
   `ApplicationMapper.toShortListJson(applicationList).contains(input)` — a plain
   substring check against the JSON dump of the app's registered redirect URLs, not an
   exact per-field match.

**The security-relevant consequence**: `matchRedirectURLtoModel` (`SessionDao` field,
set from `Boolean.getBoolean(properties.getProperty("matchRedirects"))` — note this is a
JVM **system property** read via `Boolean.getBoolean`, not the properties file value
itself, so setting `matchRedirects=true` in `ssologinwebapp.*.properties` does nothing
by itself; it needs `-DmatchRedirects=true` on the JVM) defaults to `false`. With it
`false`, step 6 above never runs, so **any `http(s)://...` URL of length ≥ 25 that passes
the char-blacklist/HTML checks is accepted as a redirect target with no check against
the application's registered redirect list** — i.e. the open-redirect protection this
class's name implies is opt-in, not default-on.

## `hashContent` sanitization

```java
String hashContent = request.getParameter("hashContent");
if (hashContent == null) {
    hashContent = "";
} else {
    int origSize = hashContent.length();
    String withoutAccent = Normalizer.normalize(hashContent, Normalizer.Form.NFD);
    hashContent = withoutAccent.replaceAll("[^a-zA-Z0-9 ]", "");
    if (origSize != hashContent.length()) {
        return DEFAULT_REDIRECT;
    }
}
```

This is a **fail-closed** sanitizer, not a cleaning one: it NFD-normalizes (splits
accented characters into base letter + combining mark) then strips everything that
isn't `[a-zA-Z0-9 ]` (letters, digits, space — no `#`, no punctuation). If stripping
changed the length at all — including just removing the combining-mark bytes an
accented character decomposed into — the whole request falls back to `DEFAULT_REDIRECT`
instead of silently using a stripped value. **An accented character in `hashContent`
(e.g. `é`) always triggers the `DEFAULT_REDIRECT` fallback**, because NFD decomposition
changes `origSize`. The dead comment left in the source
(`//hashContent = sanitize(escapeHtml(hashContent.replace("alert", "")...`) shows an
earlier HTML-escaping approach was replaced by this stricter alnum-only one.

## `DEFAULT_REDIRECT`

- Default value `"welcome"`, overridable via the `DEFAULT_REDIRECT` properties key
  (`SessionDao` field, set in the constructor from `AppConfig.readProperties()`).
- A separate constant `ConstantValue.DEFAULT_REDIRECT` is hardcoded to `"welcome"` and is
  **not** read from properties — code comparing against `ConstantValue.DEFAULT_REDIRECT`
  (e.g. `SSOLoginController` line ~89) will silently diverge from `SessionDao.instance.DEFAULT_REDIRECT`
  if a deployment overrides the properties key. Check which of the two a given
  comparison uses before assuming a redirect-equals-default check is deployment-safe.
- `SSOLoginController.isDefaultRedirect` only checks `redirectURI.startsWith(DEFAULT_REDIRECT)`
  — a crafted value like `welcome.evil.example.com` would satisfy this `startsWith` check
  while being a different host, though it would still have to pass `RedirectURI.isValid`
  first (which, per the `length < 25` rule above, requires it be ≥25 chars or contain
  `http` to even reach the host-checking logic).
- `SSOLoginController.appendHttpSchemeIfNotFound` forces an `https://` prefix onto any
  non-default redirect that doesn't already start with `http` — so a bare-host value
  that passed the `RedirectURI` checks (e.g. via the `whiteListedLocalDomain` path, if
  that were ever wired up) gets upgraded to a full URL without any additional host
  validation at that point.

## Where to look when debugging

- Redirect unexpectedly becomes `welcome`: check the exception thrown by
  `RedirectURI`'s constructor (logged via `AssertionConcern.throwException` →
  `log.error`) — length, blacklisted char, or HTML-safelist rejection are the usual
  causes, in that order of likelihood. Also check for an accent character in
  `hashContent`, which fails closed with no specific log line distinguishing it from
  other causes.
- Suspected open redirect: confirm whether `matchRedirects` is set as a `-D` system
  property for the deployment in question; if not, the registered-application check
  (step 6 above) is not running and any syntactically-safe `http(s)` URL ≥25 chars is
  accepted.
- `jarextract`/decompiling: `Whydah-TypeLib` jars are plain classes (no sources jar
  published); CFR (`cfr-*.jar`, invoke as
  `java -jar cfr.jar <path-to-jar> --outputdir <dir>`) decompiles them cleanly enough to
  read the real logic — confirm the exact version pulled in via `mvn dependency:tree` or
  by reading the chain of `pom.xml` → `Whydah-Admin-SDK` pom → `Whydah-Java-SDK` pom
  `whydah-typelib-version` property, since different `Whydah-TypeLib` versions can (and
  do) differ.
