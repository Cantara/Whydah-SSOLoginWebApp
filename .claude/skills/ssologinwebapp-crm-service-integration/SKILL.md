---
name: ssologinwebapp-crm-service-integration
description: Covers the CRM backend integration in Whydah-SSOLoginWebApp — CRMHelper's CommandXxxCRMCustomer calls, the 404-tolerant create-customer-if-missing flow, personRef as the CRM lookup key, email/phone verification PIN flows, and the backtick-for-quote JSON template hack in INNCRMCustomerMapper. Use this when touching CRMHelper.java, CRMCustomerController.java, INNCRMCustomerMapper.java, or anything under /crmdata, /profile, /profilemock or /verify/* endpoints.
---

# SSOLoginWebApp — CRM service integration

This is a *second* backend integration, separate from Whydah UAS/STS. It talks to a
standalone CRM service (`crmservice` property, e.g.
`https://sso.whydah.net/crmservice/` in `ssologinwebapp.DEV.properties`) using its own
customer data model, keyed by `personRef` rather than `userTokenId`/UID. Core files:

- `src/main/java/net/whydah/sso/dao/CRMHelper.java` — all CRM service calls
- `src/main/java/net/whydah/sso/extensions/crmcustomer/CRMCustomerController.java` — the
  `/crmdata`, `/profile`, `/profilemock`, `/verify/*` Spring `@Controller` endpoints
- `src/main/java/net/whydah/sso/extensions/crmcustomer/INNCRMCustomerMapper.java` — maps
  between the "old" flat `Customer` JSON and the "new" nested INN delivery-address JSON

## The commands and types live in external SDK jars, not in this repo

`CommandCreateCRMCustomer`, `CommandGetCRMCustomer`, `CommandUpdateCRMCustomer`,
`CommandSendPhoneVerificationPin`, `CommandVerifyPhoneByPin`,
`CommandSendEmailVerificationToken`, `CommandVerifyEmailByToken` (package
`net.whydah.sso.commands.extensions.crmapi`) are **not** in this repo's source tree —
don't go looking for their `.java` files here. They ship in **Whydah-Java-SDK**, pulled
in transitively through the repo's one direct dependency, **Whydah-Admin-SDK**
(`pom.xml` pins `whydah.admin.sdk.version=3.1.1`, which in turn pins
`whydah.sdk.version=3.1.1`). All of them extend `BaseHttpGetHystrixCommand<R>` /
`BaseHttpPostHystrixCommand<R>` / `BaseHttpPutHystrixCommand<R>` (Netflix Hystrix), are
constructed as `new CommandXxx(uri, appTokenId, userTokenId, personRef, ...).execute()`,
and expose `getStatusCode()` from the base class after `execute()` runs — that's what
`CRMHelper` checks for the 404 case below.

The `Customer`/`EmailAddress`/`PhoneNumber`/`DeliveryAddress` types and `CustomerMapper`
(package `net.whydah.sso.extensions.crmcustomer.{types,mappers}`) live in a *third* jar,
**Whydah-TypeLib**, resolved transitively the same way. `Customer`'s real backing fields
are typed value objects (`CustomerId`, `FirstName`, `MiddleName`, `LastName`, `Gender`,
`EmailLabel`, `PhoneLabel`, `AddressLabel`...) but the getters/setters you call from this
repo are plain `String`/`Date`/`Map<String,...>` — you never touch the typed wrappers
directly from SSOLoginWebApp code.

## personRef is the CRM key, and it is NOT always set

Every CRM call goes through `UserToken.getPersonRef()`. Three call sites each guard
differently and inconsistently:
- `userHasManyAddresses()` / `SendPhoneVerificationPin()` / `verifyEmailByToken()` require
  `personRef.length() > 2`
- `getCrmdata()` / `createCrmData()` / `updateCrmData()` require only `> 0`

A personRef of length 1–2 silently takes a different code path depending on which
method you're calling. If you're debugging "CRM record not found" for a specific user,
check `UserTokenXpathHelper.getPersonref(userTokenXml)` first, not the CRM service.

## 404-tolerant create-if-missing (`CRMHelper.getCrmdata`)

`getCrmdata(String userTokenXml)` is the one place with real branching on HTTP status:

```java
CommandGetCRMCustomer cmd = new CommandGetCRMCustomer(crmServiceUri, serviceClient.getMyAppTokenID(), userToken.getUserTokenId(), userToken.getPersonRef());
String crmCustomerJson = cmd.execute();
if (crmCustomerJson != null) {
    customer = INNCRMCustomerMapper.fromJson(crmCustomerJson);
} else if (cmd.getStatusCode() == 404) {
    customer = generateCustomerForUsertoken(userToken);   // synthesize from UserToken fields
    createNew = true;
}
if (customer != null) {
    String innCrmCustomerJson = INNCRMCustomerMapper.toJson(customer).replace('`', '"').replace('\t', ' ');
    if (createNew) {
        new CommandCreateCRMCustomer(crmServiceUri, ..., innCrmCustomerJson).execute();   // POST, fire-and-forget return value ignored here
    }
    return innCrmCustomerJson;
}
```

So a user who has never touched the CRM record gets one synthesized from
`UserToken` (first/last name, email, cell phone — see `generateCustomerForUsertoken`)
and POSTed on first read. Any other non-200/404 failure from `CommandGetCRMCustomer`
(5xx, timeout) falls through to the `else` branch and throws
`AppExceptionCode.USER_CRMSERVICE_FAILURE_4006` — it does **not** retry or fall back to
a synthesized customer. Only a clean 404 gets the "generate and create" treatment.

`updateCrmData()` has the mirror-image tolerance: a 404 on PUT is treated as fine
(`if (cmd.getStatusCode() != 404) throw ...`), everything else (including a null result
that isn't a 404) throws `USER_CRMSERVICE_FAILURE_4006`.

`generateCustomerForUsertoken()` reads `crmdata.label.cellphone`, `crmdata.label.email`,
`crmdata.label.address` from `AppConfig.readProperties()` to pick the map keys for the
default email/phone/address entries. **These three properties are not set in any of the
`ssologinwebapp.{DEV,TEST,TEST_LOCALHOST,PROD}.properties` files in this repo** — the
same three keys are read again in `INNCRMCustomerMapper.getTemplateCustomer()` and
`fixCustomerLabels()`, and in `SignupHelper.java`. If they resolve to `null` at runtime,
customer records get created with a `null` map key for the default
email/phone/address — look for an externally-injected properties overlay before
assuming this is dead code.

## The backtick-for-quote JSON hack

`INNCRMCustomerMapper.getDeliveryAddressJsonFormat()` builds its delivery-address JSON
template using backticks instead of double quotes:

```java
String deliveryAddressJson = "{`deliveryaddress`: {" + "      `name`: `#name`," + ... ;
return deliveryAddressJson.replace('`', '\"').replaceAll("\t", "");
```

...and then does placeholder substitution (`#name`, `#addressLine1`, etc.) via
`String.replaceAll` **before** the backtick→quote conversion in some call paths and
**after** in others — check the call site. This exists because the template itself
contains literal double quotes that would otherwise need escaping inside a Java string
literal, and because `#placeholder` values are substituted with raw, unescaped strings
(no JSON-escaping of the substituted value), so **a name, email, or address line
containing a `"`, backtick, or `#` breaks the generated JSON silently** — there is no
validation after the replace chain. `CRMHelper.getCrmdata_AddToModel`,
`createCrmData_AaddToModel`, and `CRMCustomerController.createCrmdata`/`updateCrmdata`
all independently re-apply `.replace('`', '"').replace('\t', ' ')` and then
`Pattern.compile("\\\\").matcher(...).replaceAll("")` (strip backslashes) before putting
the string in the Spring `Model` — if you add a new code path that returns CRM JSON to a
view, you need to repeat this same cleanup or the template will render raw backtick/JSON
artifacts.

`toInnJson()` only rewrites a delivery address if
`!da.getAddressLine1().contains("deliveryaddress")` — i.e. it treats "old flat format"
vs. "new INN format" by **sniffing a substring inside addressLine1**, not a schema
version field. `convertToInnDeliveryAddress()` does the equivalent check the other
direction by testing for the presence of all of `name`, `company`, `addressLine1`,
`addressLine2`, `postalcode`, `postalcity`, `reference`, `tags`, `contact`,
`deliveryinformation` keys. If a future CRM service response is missing even one of
those keys, it falls through silently to the "old format, reconstruct from fields" branch
instead of erroring.

## Email/phone verification is a two-step PIN/token flow, and session-ticket-based for email

Phone: `CommandSendPhoneVerificationPin` (GET, sends PIN) then
`CommandVerifyPhoneByPin` (GET, same method name overload
`CRMHelper.SendPhoneVerificationPin(userTokenXml, phoneNo, pin)` — note it's **misnamed**,
despite verifying rather than sending, it reuses the "send" method name with an extra
`pin` argument to pick the overload).

Email verification doesn't just call `CommandSendEmailVerificationToken` — it first mints
a one-time ticket via `SessionDao.instance.getServiceClient().createTicketForUserTokenID(ticket, userTokenId)`
and only sends the verification email if that succeeds, passing the ticket into
`CommandSendEmailVerificationToken(..., emailVerificationLink, ticket, 30000)` (last arg
is a timeout in ms). The verification-complete endpoint
(`/verify/email_by_token`, GET) reverses this: it resolves the `UserToken` from a
`userticket` request param via `getServiceClient().getUserTokenByUserTicket(userticket)`
(not from a cookie), calls `CRMHelper.verifyEmailByToken()`, then **mints a brand new
ticket** and redirects to `email.verification.redirect.link` with `?userticket=<newTicket>`
appended — so the redirect target needs to expect a *second*, fresh ticket, not the one
from the original link's query string.

`sendEmailVerificiationToken` (method name typo — "Verificiation", not "Verification" —
is baked into `CRMHelper`'s public API) silently returns `false` for
`email == null || email.length() < 5` before touching the token service at all.

## Dead/stale code pattern

Both `CRMHelper.java` and `CRMCustomerController.java` are full of large commented-out
"HUY - refactor" / "HUY - migrate from INN" / "HUY - adjustment from OID" blocks directly
above their live replacements (e.g. `getCrmdata_AddToModel`, `getCrmdata`, `updateCrmData`,
`createCrmdata`). When changing one of these methods, the commented block usually shows
the *previous* behavior and is useful for understanding why a defensive check (null
customer, 404 tolerance, personRef length check) was added — but don't resurrect it.

## syncFromCRMServiceToUAS / syncFromUAStoCRMService (in the controller, not CRMHelper)

`CRMCustomerController` keeps CRM data and the Whydah `UserToken` in sync in **both**
directions, in two private methods that are easy to confuse:
- `syncFromCRMServiceToUAS` (used by `createCrmdata`, `setJsonCrmdata`): CRM form data →
  pushes firstname/lastname/default-email/default-phone into `UserToken` and calls
  `SessionDao.instance.updateUserToken(ut)` if anything differs.
- `syncFromUAStoCRMService` (used by `getCrmdata`, `getJsonCrmdata`): `UserToken` →
  overwrites the customer's default email/phone/name if they differ, then PUTs back to
  CRM via `INNCRMCustomerMapper.toInnJson(customer)` + `updateCrmData`.

Both compare with case-sensitive-except-email equality (email compared via
`.toLowerCase().equals(...)`, everything else case-sensitive) and both silently no-op if
`shouldUpdate` stays `false` — there's no logging of *which* field changed, only a
blanket "User info has been updated" or "Changes detected" log line.
