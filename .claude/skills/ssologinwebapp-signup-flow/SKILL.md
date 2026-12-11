---
name: ssologinwebapp-signup-flow
description: Explains the new-user registration POST handled by NewUserController#signup (`/signup`), its field validation, and why SignupHelper.createCustomerFromParameters() and the `crmdata.label.*` properties it reads are NOT actually wired into this flow. Use when adding/changing signup form fields, debugging a signup that creates the login account but leaves CRM contact data wrong/missing, or touching `newuser.ftl`/`signup_result.ftl`.
---

# Signup flow in SSOLoginWebApp

Entry point: `net.whydah.sso.useradmin.NewUserController#signup`, `@RequestMapping("/signup")`,
handling both the GET (render empty form) and POST (process submission) on the same method —
there's no separate action path, dispatch is purely on which request parameters are present.

## What the POST actually does (and doesn't do)

1. Gate: `SessionDao.instance.isLoginTypeEnabled(ConstantValue.SIGNUPENABLED)` — if signup is
   disabled for this tenant, returns `"login"` immediately, before even reading params.
2. Reads five raw params: `username`, `useremail`, `firstname`, `lastname`, `cellphone`.
3. Validity check is **null-only, not empty-string-only**:
   ```java
   if (email != null && Email.isValid(email) && username != null && firstName != null && lastName != null) {
   ```
   It does *not* call `SignupHelper.isNotNullOrEmpty(...)` here (that helper exists on the
   same class and is used elsewhere in `SessionDao`, just not in this check). The HTML
   (`newuser.ftl`) has `required` on username/firstname/lastname/useremail, so an empty
   string normally can't reach the server — but anyone posting directly to `/signup`
   (curl, a retried form, a buggy client) can send `firstname=` and sail through this
   check with an empty string, since `"" != null`.
4. Builds a `UserIdentity` directly — **not** a CRM `Customer`:
   ```java
   UserIdentity signupUser = new UserIdentity(UUID.randomUUID().toString());
   signupUser.setUsername(username.trim());
   // firstName, lastName, cellPhone, email are each separately null-checked
   // and reassigned to their .trim()'d value before the matching setter call
   signupUser.setPersonRef(UUID.randomUUID().toString());
   ```
   Both the account id and `personRef` are fresh random UUIDs generated here, client-side
   of the call to UAS (UserAdminService) — UAS does not assign them.
5. **CSRF is validated only after the `UserIdentity` is already built**, and on failure it
   returns `"login"` directly (not a re-rendered `newuser` with the entered values and an
   error message, unlike the other failure branches below). If you're testing "what does a
   bad CSRF token look like on this form", expect a bounce to the login page, not an inline
   error on the signup page.
6. Posts the user via `CommandAddUser` (to UAS, at `uasServiceUri/<myAppTokenID>/signup`),
   with an inline anonymous override of `onFailed()` that special-cases
   `AppException` message `"ConflictException"` → `"Username is already taken. Try
   another name"`, anything else → the raw exception message surfaced verbatim into
   `model.addAttribute("error", ...)`.
7. On success (`userAddRoleResult != null && .length() > 4` — a length-based truthy check,
   not a parsed response), immediately calls `CommandResetUserPassword` for the same
   username (this is how the new user ends up able to set/receive a password — signup
   does not collect a password param at all), stashes the post-signup redirect via
   `SessionDao.instance.addRedirectURIForNewUser(username, redirectURI)` when a
   `redirectURI` longer than 10 chars was present, and returns `"signup_result"`
   (`signup_result.ftl` — just echoes the username and a "check your email" message, it
   does not itself redirect).
8. On any validation/CRM/exception failure, falls through to the bottom of the method,
   which re-adds every field to the model (`username`, `useremail`, `firstname`, `lastname`,
   `cellphone`, each `null`-guarded to `""`) and returns `"newuser"` again. Note the
   asymmetry: the success path trims `username`/`firstName`/`lastName`/`cellPhone`/`email`
   before use, but this failure re-render puts back the **raw, untrimmed** values the user
   originally submitted.

## `SignupHelper.createCustomerFromParameters()` is dead code in this repo

`net.whydah.sso.utils.SignupHelper` has a method that looks like the natural "build the CRM
record from signup params" step:

```java
public static Customer createCustomerFromParameters(String uid, String cellPhone,
    boolean phoneVerified, String firstName, String lastName, String email,
    String streetAddress, String zipcode, String city) { ... }
```

Grep the repo (`grep -rn "createCustomerFromParameters" src/`) and it has exactly one hit:
its own declaration. `NewUserController#signup` never calls it, and nothing else does
either — there's no `streetAddress`/`zipcode`/`city` param on the signup form to feed it
anyway (`newuser.ftl` only collects username/firstname/lastname/email/cellphone). Likewise
`SignupHelper.isANumber(String)` has zero callers anywhere in the repo. Don't assume either
method runs just because it exists next to other signup-sounding code — verify with grep
before relying on it or "fixing" it.

The CRM `Customer` record for a new user is actually created **lazily, later, by a
different code path**: `net.whydah.sso.dao.CRMHelper#getCrmdata(userTokenXml)` calls
`CommandGetCRMCustomer`; only on a 404 does it call
`CRMHelper.generateCustomerForUsertoken(UserToken)` to synthesize a `Customer` from
whatever's in the `UserToken` (not from the original signup form params — the street
address/zip/city fields `createCustomerFromParameters` accepts were never collected in the
first place) and then `CommandCreateCRMCustomer` to persist it. So a user who signs up and
never triggers a CRM-data lookup has no CRM `Customer` record at all yet.

## `crmdata.label.*` — read three times, defined nowhere in this repo

`createCustomerFromParameters`, `CRMHelper.generateCustomerForUsertoken`,
`INNCRMCustomerMapper.getTemplateCustomer`, and `INNCRMCustomerMapper.fixCustomerLabels`
each independently do:

```java
Properties properties = AppConfig.readProperties();
String cellPhoneLabel = properties.getProperty("crmdata.label.cellphone");
String emailLabel = properties.getProperty("crmdata.label.email");
String addressLabel = properties.getProperty("crmdata.label.address");
```

— four copies of the same three-line lookup, no shared constant. Check for yourself:
`grep -rn "crmdata.label" src/main/resources/*.properties` on any of the four bundled
`ssologinwebapp.{DEV,TEST,TEST_LOCALHOST,PROD}.properties` files returns nothing. These
keys aren't defined in this repo at all — they must come from an externally supplied
override file (the one `AppConfig.readProperties()` layers in from the
`IAM_CONFIG` system property, via `loadFromFile`), or every one of `cellPhoneLabel`
/`emailLabel`/`addressLabel` above is `null` at runtime. A `null` label becomes the literal
map key in `customer.getEmailaddresses()`/`getPhonenumbers()`/`getDeliveryaddresses()` and
the value of `setDefault*Label(null)`. `INNCRMCustomerMapper.fixCustomerLabels` even has the
comment, verbatim: *"the default labels (email/phone/address) must have their names
configured correctly; otherwise font-end pages fail to display"*. If a signup-adjacent bug
report says CRM contact fields are missing/mislabeled in the UI, check whether the deployed
`IAM_CONFIG` file actually sets `crmdata.label.cellphone`/`crmdata.label.email`
/`crmdata.label.address` before suspecting the Java logic — the Java side has no fallback
default for any of the three.

## Templates

- `newuser.ftl` is the live GET/POST-redisplay template (`return "newuser"`). It null-safes
  every field with FreeMarker's `!` operator and makes `useremail` `readonly` only when a
  non-empty value was already prefilled (`useremail?? && useremail?has_content`) — e.g. when
  arriving from an OIDC provider that already supplied an email. A sibling
  `newuser.old.ftl` also exists in the same directory but is not returned by any
  controller — don't edit it expecting it to affect the live form.
- `signup_result.ftl` is the success view: it only echoes `${username!}` and a static
  "check your email" message; it does not perform or display the stored `redirectURI`
  beyond a static back-link.
