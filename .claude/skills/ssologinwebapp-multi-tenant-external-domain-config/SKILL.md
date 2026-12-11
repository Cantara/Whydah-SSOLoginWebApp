---
name: ssologinwebapp-multi-tenant-external-domain-config
description: Covers `ExternalIAMSSOSuppliers` (`net.whydah.sso.authentication.iamproviders`), the mechanism that stores per-customer-domain AzureAD/Google OAuth client secrets in plaintext `.properties` files under `./externaldomainconfig/` and loads them by domain at login time. Use this when adding, debugging, or auditing per-tenant AzureAD/Google credentials, when a domain's login silently falls back to the shared/common app credentials, or when reasoning about how tenant secrets are stored on disk.
---

# Per-domain external IAM config (`ExternalIAMSSOSuppliers`)

Lets each customer domain (e.g. `customer.com`) have its own AzureAD and/or Google OAuth
client id/secret, instead of every tenant sharing the app-wide `aad.secretKey`/`aad.clientId`
from `AppConfig`. Everything lives in one class:
`src/main/java/net/whydah/sso/authentication/iamproviders/ExternalIAMSSOSuppliers.java`.

## Storage: plaintext files, one per domain

`template = "./externaldomainconfig/configured_domain-config.properties"` — `configured_domain`
is replaced with the domain name, so a tenant's file is literally
`./externaldomainconfig/<domain>-config.properties`, relative to the JVM's working
directory at runtime (not a classpath resource, not anywhere under `src/`). The directory
isn't checked into the repo and isn't created by the app — it must exist on disk already
or the static initializer's `folder.listFiles()` call fails and is swallowed (see below).

Secrets are written via `java.util.Properties.store()` (`storeProperties`) — **plaintext,
world-readable-by-default file permissions, no encryption at rest.** Keys written:
`aad.secretKey` / `aad.clientId` for Azure, `google.secretKey` / `google.clientId` for Google.

## Known domains are loaded ONCE, at class-load time

A static block scans `./externaldomainconfig/` on class init and populates
`iAMSupplierDomains` (a plain `HashSet<String>`, lower-cased) by stripping
`-config.properties` off each filename:

```java
static {
    try {
        File folder = new File("./externaldomainconfig");
        File[] listOfFiles = folder.listFiles();   // null if folder missing/not readable
        for (File file : listOfFiles) { ... }        // NPE here is caught by the catch below,
    } catch (Exception e) {
        log.warn("Unable to scan filesystem for AzureAD config files, reverting to hardcoded fallback ");
    }
}
```

If the folder doesn't exist, `listFiles()` returns `null`, the for-loop throws NPE, the
catch swallows it and logs a warning — `iAMSupplierDomains` is just empty, not an error.
**Dropping a new `<domain>-config.properties` file into the folder after the app has
started does NOT make that domain known** — the set isn't rescanned; only a JVM restart
re-runs the static block. The one way to add a domain without restarting is calling
`saveValidAzureAdConfig`/`saveValidGoogleConfig` directly, which also do `iAMSupplierDomains.add(domain)`.

## `saveValidAzureAdConfig` / `saveValidGoogleConfig` are dead code — no caller exists

Both public write methods (`saveValidAzureAdConfig(InputStream, String domain)`,
`saveValidGoogleConfig(InputStream, String domain)`) merge an uploaded `.properties`
blob into the existing per-domain file via `getProperties()`/`storeProperties()`, but
**nothing in this repo calls either of them** — no controller, no resource, no test.
Whatever provisions a new tenant's secrets today does it out-of-band (ops dropping a
file onto the box pre-restart), not through any in-app upload endpoint. If you're asked
to "add an endpoint to configure a new domain," there is no existing wiring to extend —
you're building the write path from scratch, and you'll need to decide whether to also
add the file-locking/validation these methods currently lack (no size/line-count limits
on the uploaded properties, no check that `domain` is a sane value before it's spliced
into a filesystem path — see path-handling note below).

## Google's write path is wired but the READ path never uses it

`saveValidGoogleConfig` happily writes `<domain>-config.properties` with
`google.secretKey`/`google.clientId`. But `GoogleAuthHelper`/`GoogleConnectionProperties`
(`src/main/java/net/whydah/sso/authentication/iamproviders/google/`) **never calls
`ExternalIAMSSOSuppliers.configurationForDomain(...)` at all** — `GoogleConnectionProperties`
only reads the global `google.clientid`/`google.secretkey` (note: different casing) from
`AppConfig`, and falls back to a **hardcoded test client id/secret in source** if those are
missing. So per-domain Google config is a write-only dead end today: if you write one
expecting it to take effect, it won't, silently. Azure AD is the only provider where the
full round trip (`saveValidAzureAdConfig` → file → `configurationForDomain` →
`AzureADConnectionProperties`) is actually exercised, and only the read half of that
(`configurationForDomain`) has a real caller.

## Read path: `configurationForDomain`, used 3x in `AzureADAuthHelper`

```java
AzureADConnectionProperties azureADConnectionProperties =
    new AzureADConnectionProperties(ExternalIAMSSOSuppliers.configurationForDomain(domain));
```

Called from `getAuthorizationCodeUrl`, `createClientApplication`, and
`createClientApplicationSilentFlow` in
`src/main/java/net/whydah/sso/authentication/iamproviders/azuread/AzureADAuthHelper.java`.
`configurationForDomain` does a case-insensitive linear scan of `iAMSupplierDomains` and,
on match, re-reads the properties file from disk fresh each call (no caching) — returns
`null` if the domain isn't in the set. `AzureADConnectionProperties`'s constructor treats
`null` (or a `Properties` missing `aad.secretKey`/`aad.clientId`) as "no domain-specific
config" and **silently falls back to the shared `aad.secretKey`/`aad.clientId` from
`AppConfig`** — a misconfigured or unrecognized domain doesn't fail, it quietly
authenticates against the shared/common Azure app registration instead of the tenant's own.

## Case-sensitivity inconsistency between write and load paths

The static-block scan lower-cases every domain before adding it
(`iAMSupplierDomains.add(domainName.toLowerCase())`), but `saveValidAzureAdConfig`/
`saveValidGoogleConfig` add the caller-supplied `domain` **as-is**, un-lowercased. Mixed
casing can end up coexisting in the same `HashSet` for what's logically one domain.
`configurationForDomain` compares with `equalsIgnoreCase` so lookups still succeed either
way, but anything that iterates `getIAMSupplierDomainMatchers()` expecting normalized
casing (there are no current callers of that getter, so this hasn't bitten anyone yet —
but it will for the next one) will see duplicates/mixed case.

## Not thread-safe

`iAMSupplierDomains` is a plain `HashSet<String>`, mutated via `.add()` in the save
methods and iterated in `configurationForDomain`, with no synchronization. Today this is
latent (the save methods have no caller, so nothing mutates the set after startup in
practice), but wiring up an admin endpoint that calls `saveValidAzureAdConfig`/
`saveValidGoogleConfig` concurrently with live logins reading `configurationForDomain`
reintroduces a real `ConcurrentModificationException`/race risk — reach for a
`ConcurrentHashMap`-backed set or synchronize both sides before exposing a write endpoint.

## If you're asked to add a write endpoint for this

There's no existing controller to model it on inside this mechanism. Check
`ssologinwebapp-whydah-oauth-provider-config` for a different (JSON-in-a-property,
no-filesystem-write) multi-provider pattern in this same codebase, and `AppConfig` for how
the shared/fallback properties are loaded — but don't assume either one's validation or
threading story carries over, since both are structurally different from this
file-per-domain mechanism.
