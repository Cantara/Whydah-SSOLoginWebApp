---
name: ssologinwebapp-facebook-login-legacy
description: Covers the legacy Facebook login path in SSOLoginWebApp built on the restfb SDK (FacebookHelper, FacebookLoginController, FacebookUserCredential) — a separate credential model and OAuth flow from the OIDC/OAuth providers (Google, Microsoft, Vipps, WhydahOAuth) and from NetIQ. Use when touching /fblogin or /fbauth, FACEBOOK_APP_ID/FACEBOOK_APP_SECRET config, the manual access-token exchange, or the facebookLoginEnabled feature flag.
---

# Facebook login (legacy, restfb-based)

Separate island of code from the OIDC providers under `net.whydah.sso.authentication.oidc` and
`net.whydah.sso.authentication.iamproviders.*` (Google, Microsoft/Azure, Vipps, WhydahOAuth). This
path pre-dates that framework, uses the `com.restfb` SDK directly, and does its own manual OAuth2
access-token exchange instead of going through any shared `*AuthHelper`/`*SessionManagementHelper`
abstraction. All three files live in `src/main/java/net/whydah/sso/authentication/facebook/`:

- `FacebookHelper.java` — static helper, builds the FB login URL, does the manual code→token
  exchange, and renders the FB user as XML.
- `FacebookLoginController.java` — the two `@RequestMapping` endpoints, `/fblogin` and `/fbauth`.
- `FacebookUserCredential.java` — `@Deprecated` `UserCredential` implementation for this provider
  (comment says "Use UserCredential in Typelib" — nobody has done that migration here).

## Flow

1. `GET/POST /fblogin` (`FacebookLoginController.facebookLogin`) — gated by
   `SessionDao.instance.isLoginTypeEnabled(ConstantValue.FACEBOOKLOGIN_ENABLED)`
   (`ConstantValue.FACEBOOKLOGIN_ENABLED = "facebookLoginEnabled"`, `SessionDao.java:230`). If
   disabled it returns straight to `"login"` view. Otherwise it builds the redirect via
   `FacebookHelper.getFacebookLoginUrl(clientRedirectURI.getInput(), fbauthURI)` and returns
   `"action"` (the generic "redirect to this URL" view also used by other providers).
2. Facebook redirects back to `/fbauth` with `code` + `state` query params.
3. `FacebookLoginController.facebookAuth` re-checks the same `facebookLoginEnabled` flag, then:
   - `FacebookHelper.loginAndCreateFacebookUser(code, fbauthURI)` — exchanges `code` for an access
     token via a **hand-rolled HTTP GET + manual `&`/`=` string-splitting** of the response (no
     JSON parsing, no library) in `FacebookHelper.getAccessToken`/`getAuthURL`. If `kv.length != 2`
     for any pair it throws a bare `RuntimeException("Unexpected auth response")` — Facebook has
     changed this response format in the wild before; a format drift here is a hard failure, not a
     graceful fallback.
   - fetches the `restfb` `User` object with `facebookClient.fetchObject("me", User.class)`.
   - returns an `AbstractMap.SimpleImmutableEntry<String, User>` (token, user) or `null` if the
     exchange failed (empty/missing `code` short-circuits to `null` in `getAccessToken`). The
     controller treats `null` as "could not fetch Facebook user" and goes back to `"login"`.
4. Builds `username`: prefers `fbUser.getId()`; validates with `UserName.isValid(username)`; if
   invalid, falls back to `fbUser.getEmail()` **only if email length >= 6**, else falls back to
   `fbUser.getId()` again (the else-branch is effectively dead code, since the preceding check
   already used `getId()` as the preferred value — see `FacebookLoginController.java:90-103`).
5. Constructs `new FacebookUserCredential(fbUser.getId(), username)` — throws
   `IllegalArgumentException` if either arg is `null`, caught in the controller and routed back to
   `"login"` with the redirect URI re-attached to the model.
6. Token exchange with the Whydah backend takes a **different code path than every other
   provider**: `WhydahServiceClient.getUserToken(UserCredential, ticket)` first (cache check); on
   `null` it calls the Facebook-specific overload
   `WhydahServiceClient.createAndLogonUser(User fbUser, String fbAccessToken, String userticket)`
   (`WhydahServiceClient.java:92`) — **not** the generic
   `createAndLogonUser(String provider, String accessToken, ...)` overload used elsewhere. This
   overload re-serializes the user via `FacebookHelper.getFacebookUserAsXml(fbUser, fbAccessToken)`
   and POSTs it as form field `fbuser` to `.../create_user`.
7. On success, cookie + redirect handling is the shared path: `UserTokenXpathHelper.getUserTokenId`,
   `CookieManager.createAndSetUserTokenCookie`, `tokenServiceClient.appendTicketToRedirectURI`.

## Credential model (why this is its own skill)

- SDK: `com.restfb` (`DefaultFacebookClient`, `Version.LATEST`), not any OIDC/OAuth2 client library
  used by the other providers.
- Config keys are FB-specific and loaded once in a **static initializer** in `FacebookHelper`:
  `FACEBOOK_APP_ID`, `FACEBOOK_APP_SECRET`, `FACEBOOK_FALLBACKEMAIL`, read via
  `AppConfig.readProperties()`. If that throws `IOException`, the class silently keeps the
  hardcoded placeholder defaults (`"YOUHAVEFORGOTTENTOCONFIGURE_FACEBOOK_APP_ID"` etc.) and only
  logs `log.error` — it does not fail startup. Because it's a static initializer, these values are
  fixed for the JVM's lifetime; a properties reload won't pick up changes without a restart.
- The real `FACEBOOK_APP_ID`/`FACEBOOK_APP_SECRET`/`FACEBOOK_FALLBACKEMAIL` triplet is checked into
  `src/main/resources/ssologinwebapp.{DEV,TEST,TEST_LOCALHOST,PROD}.properties` with **the same
  values across all four files**, including the one named `PROD.properties` — i.e. there is no
  separate, non-committed production Facebook app secret; what's in git is what's live, and the
  app secret is stored in plaintext there. Treat this as a secret the properties-handling skills
  should flag, not a one-off.
- `FacebookUserCredential implements UserCredential` is marked `@Deprecated` with a comment
  pointing at a "UserCredential in Typelib" that this module does not use — don't model new
  provider credential classes on this one; it's legacy debt, not the pattern to copy.
- Permission scopes requested are broad and stale by design — `FacebookHelper.FACEBOOK_PERMISSIONS`
  combines `FACEBOOK_PERMISSIONS_USER` (`user_about_me,user_birthday,user_hometown,user_location,
  email`) and `FACEBOOK_PERMISSIONS_FRIENDS` (`friends_about_me,friends_birthday,friends_hometown,
  friends_location`) — the `friends_*` permissions were deprecated/removed by Facebook's Graph API
  years ago. There's a `//TODO Remember to remove permissions we don't use` comment directly above
  it that has never been acted on.

## Feature flag and templates

- `ConstantValue.FACEBOOKLOGIN_ENABLED = "facebookLoginEnabled"`, checked via
  `SessionDao.instance.isLoginTypeEnabled(...)` in both controller methods.
- Rendered only in the **`.old.ftl` templates**: `login.old.ftl`, `login_old.ftl`,
  `newuser.old.ftl` (all under `src/main/resources/webapp/sso/`) gate a `<form action="fblogin" ...>`
  block on `facebookLoginEnabled == true` (and in `newuser.old.ftl` also on
  `signuppageFacebookOn == true`). If you're hunting for why a Facebook button isn't rendering,
  check which login template is actually active — the non-`.old` templates in the same directory
  do not reference Facebook at all, so this login method may already be effectively retired from
  the current UI even though the controller/helper code is still live and reachable by URL.

## Known rough edges to keep in mind

- `getAccessToken` builds the token-exchange URL with `FACEBOOK_APP_SECRET` as a literal query
  parameter (`FacebookHelper.getAuthURL`) and fetches it with plain `URL.openStream()` — no
  explicit TLS/cert handling beyond whatever the JVM default provides, no timeout set.
- `FacebookHelperTest` (`src/test/java/.../facebook/FacebookHelperTest.java`) has two `@Ignore`d
  "manual" tests that hit the real Facebook Graph API with a hardcoded placeholder access-token
  string and assert on a specific real person's profile data (name, hometown, location, birthday)
  — these are not meant to run in CI; only `testGetFacebookUserAsXml` (mocked `User`) runs for real.
