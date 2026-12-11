---
name: ssologinwebapp-phone-number-normalization
description: Documents the inconsistent, duplicated Norwegian phone-number (+47/47) normalization logic scattered across SSOLoginWebApp's OAuth/OIDC controllers and signup flow. Use this when touching cellPhone/phone_number handling in any login or signup controller, adding a new IAM provider, debugging a login/account-matching mismatch caused by phone format, or deciding where (if anywhere) to put new phone-normalization code.
---

# Phone number normalization in SSOLoginWebApp

There is **no shared phone-normalization utility** in this repo (confirmed: no `PhoneUtil`/`PhoneNormalizer`/similar class exists). Three different, inconsistent behaviors for the same `cellPhone`/`phone_number` data coexist today. If you touch phone handling, know which of these three worlds you're in — mixing them up causes silent login/account-matching mismatches, not just cosmetic formatting issues.

## The three behaviors

**1. Strip country code → bare 8-digit local number**
`net.whydah.sso.authentication.oidc.LoginController.formatPhoneNumber(String)` (private method, ~line 176):
```java
private String formatPhoneNumber(String phonenumber) {
    phonenumber = phonenumber.replace(" ", "");
    if(phonenumber.length()>=11 && phonenumber.startsWith("+47")) {
        phonenumber = phonenumber.replaceFirst("\\+47", "");
    }
    if(phonenumber.length()>=10 && phonenumber.startsWith("47")) {
        phonenumber = phonenumber.replaceFirst("47", "");
    }
    phonenumber = phonenumber.replace("+","");
    return phonenumber;
}
```
Used for the OIDC `phone_number` claim and for the `cellPhone` request param in `confirmBasicInfo` (line ~371, comment `//use same as 1881`). The sequential (not `else if`) checks work correctly in practice: the first `if` consumes the `+47` prefix before the second `if` runs, so a local number that itself starts with `47` (e.g. a real NO mobile `47123456`) is not double-stripped.

**2. Prepend `+47` → 8-digit local number becomes international**
The *opposite* transform, duplicated verbatim in **5 places across 3 files**:
- `authentication/iamproviders/whydah/WhydahOAuthSSOLoginController.java` (~line 251-256)
- `authentication/iamproviders/google/GoogleSSOLoginController.java` (~line 296-301)
- `authentication/iamproviders/azuread/AzureSSOLoginController.java` (~lines 182-187, 249-254, 378-383 — three separate copies in the *same* file)

Every copy is the identical block:
```java
if (cellPhone != null) {
    cellPhone = cellPhone.replaceAll(" ", "").trim();
    if (cellPhone.length() == 8) {
        cellPhone = "+47" + cellPhone;
    }
}
```
This is the inline pattern `LoginController` used to have too — it's still present there, commented out at lines ~373-378, directly above the `formatPhoneNumber(cellPhone)` call that replaced it. That commented-out block is the smoking gun: one provider's flow was deliberately switched to the "strip" direction, but the other three provider controllers were never updated to match, and now silently disagree with it.

**3. No normalization at all**
`useradmin/NewUserController.java` (~line 86-89): the `cellphone` signup param is only `.trim()`'d, nothing else:
```java
if (cellPhone != null) {
    cellPhone = cellPhone.trim();
}
signupUser.setCellPhone(cellPhone);
```
Same for the CRM layer — `dao/CRMHelper.SendPhoneVerificationPin(...)` and the phone-PIN endpoints in `extensions/crmcustomer/CRMCustomerController.java` (`/verify/phone_send_pin`, `/verify/phone_by_pin`) pass `phoneNo`/`phone` straight through to `CommandSendPhoneVerificationPin`/`CommandVerifyPhoneByPin` with no formatting.

## Why this matters: it's a login-matching bug, not just style

When `jwtClaimAsUserName` is configured as `phone_number`, the OIDC flow (`LoginController`) normalizes to the **stripped** 8-digit form before comparing/using it as username (see the `userName.equalsIgnoreCase(stored_username)` check right after both are passed through `formatPhoneNumber`). Meanwhile Azure/Google/Whydah-OAuth confirm flows store/forward `cellPhone` in the **+47-prefixed** form. If any code path ever compares or keys on these two values across providers (e.g. matching an existing user by phone across IAM providers), a Norwegian number entered as `92345678` in one flow and arriving as `+4792345678` from another will not match. Any new provider controller you add should pick one of these two conventions on purpose, not copy whichever block is nearest.

## Concrete gotcha: unguarded null in `formatPhoneNumber`

`formatPhoneNumber` itself has no null check (`phonenumber.replace(" ", "")` on a null `phonenumber` throws `NullPointerException`). Three of its four call sites guard it (`if (phoneNumber != null) { ... }` / `if (username != null) { ... }` / `if (stored_username != null) { ... }`), but the fourth does not:
```java
String cellPhone = httpRequest.getParameter("cellPhone");
//use same as 1881
cellPhone = formatPhoneNumber(cellPhone);   // <-- no null guard, unlike the other 3 call sites
```
(`confirmBasicInfo`, ~line 368-371). If the `cellPhone` request parameter is ever absent for that flow, this throws before the later `if (cellPhone == null || cellPhone.isEmpty())` check at ~line 413 even gets a chance to handle it gracefully. If you're touching this method, add the same null guard here as the other three call sites use, or make the check internal to `formatPhoneNumber` itself (then the other three callers' guards become redundant but harmless).

## If you're adding a new IAM provider controller

Don't copy the `+47`-prepend block from Azure/Google/WhydahOAuth by reflex — that's propagating inconsistency #2, not fixing it. Decide which format the rest of the matching logic in your flow actually expects (check what `jwtClaimAsUserName` / username-matching code around your new controller does), and prefer extracting a single shared helper over adding a 6th inline copy if you're touching this area anyway.
