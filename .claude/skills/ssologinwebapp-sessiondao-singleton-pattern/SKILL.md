---
name: ssologinwebapp-sessiondao-singleton-pattern
description: Explains the SessionDao enum-singleton in SSOLoginWebApp — its composition-root constructor that swallows IOException on boot, the 5-minute scheduled app-list refresh thread, and the admin-user-token caching/renewal lazily done by ensureUserAdminToken(). Use this when debugging a boot-time config failure that doesn't surface as an error, a method NPEing on adminUserToken, the background app-list-refresh thread, or when adding a new field/service to SessionDao and deciding whether it needs the same ensure-before-use treatment.
---

# SessionDao: composition root, not just a data holder

`src/main/java/net/whydah/sso/dao/SessionDao.java` is a single-element enum singleton
(`public enum SessionDao { instance; ... }`), accessed everywhere in this codebase as
`SessionDao.instance` (370+ call sites). It isn't a DAO in the usual sense — it's the
app's composition root: it builds `WhydahServiceClient`, `CRMHelper`,
`ReportServiceHelper`, `PersonaServiceHelper`, `WhydahOauthIntegrationConfig`, reads every
`AppConfig` property, owns three Hazelcast-backed maps, and caches the admin user's
token. Almost every controller in the app reaches into it directly instead of through DI.
This skill is about *that* god-object/composition-root shape and its specific failure
modes — not about any one piece of data it happens to serve (OIDC login state, cookies,
NetIQ/AzureAD config, etc. each have their own skill already).

## 1. The constructor swallows `IOException` and leaves a half-built singleton

```java
private SessionDao() {
    try {
        properties = AppConfig.readProperties();
        this.SSOLWA_STS_SHARED_SECRECT = properties.getProperty("ssolwa_sts_shared_secrect");
        ...
        initializeUpdateAppListScheduler();
    } catch (IOException e) {
        e.printStackTrace();
        log.error("Exception in Sessiondao setup", e);
    }
}
```

If `AppConfig.readProperties()` throws (missing/unreadable properties file), **every**
field assigned after that line — `serviceClient`, `tokenServiceUri`, `uasServiceUri`,
`adminUserCredential`, `crmHelper`, `whydahOauthConfig`, `MY_APP_URI`, etc. — stays at its
default (`null`, or the field initializer's value for primitives/`DEFAULT_REDIRECT`). The
scheduler never starts either, since `initializeUpdateAppListScheduler()` is the last line
in the try block. There is no rethrow, no process exit, no health-check flag flipped — the
enum singleton still constructs successfully (enum constants are initialized once, on
class load, and that can't be retried). The app comes up and serves requests with a
`SessionDao.instance` that NPEs lazily, one call site at a time, the first time something
touches a field that was never set (e.g. `serviceClient.getApplicationList()`).

**When debugging:** a boot that looks clean (no exception bubbles past `Sessiondao setup`)
but every downstream call NPEs on `serviceClient` or `uasServiceUri` → check for this
exact log line in the startup log, not a later stack trace, because the later stack trace
only tells you a *symptom* field is null.

Note also that the three Hazelcast `IMap` fields —
`csrftokens` / `username_redirectURI` / `username_redirectURI_timeout_map` — are instance
field initializers (`= HazelcastMapHelper.register(...)`), which in Java run *before* the
constructor body. So those three always get wired even when the constructor's try block
fails; CSRF-token and redirect-URI tracking keep working even in a half-built singleton
that can't talk to Whydah at all. That asymmetry (some fields always init, most don't) is
easy to miss when triaging "is the config broken" vs "is Whydah down".

## 2. Direct field access vs. `ensureUserAdminToken()` — an inconsistent lazy-init

`adminUserToken` is lazily fetched and cached:

```java
public void ensureUserAdminToken() throws Exception {
    if (adminUserToken == null || !adminUserToken.isValid()) {
        adminUserTokenXML = serviceClient.getUserToken(adminUserCredential, UUID.randomUUID().toString());
        if (adminUserTokenXML != null) {
            adminUserToken = UserTokenMapper.fromUserTokenXml(adminUserTokenXML);
        }
    }
    if (adminUserToken == null) {
        throw new RuntimeException("Failed to get a token for the admin user");
    }
}
```

`getUserAdminToken()` and `getUserAdminTokenXml()` call `ensureUserAdminToken()` first, so
they're safe. But several other methods read `adminUserToken` **directly**, with no ensure
call at all:

- `checkIfUserExists(String)` — `adminUserToken.getUserTokenId()`
- `getUserRoleList(String)` — same
- `updateUserToken(UserToken)` — same
- `saveWhydahRole(String)`, `deleteWhydahRole(String,String)`, `findWhydahRole(...)` — same

If any of these fire before `ensureUserAdminToken()`/`getUserAdminToken()` has ever been
called successfully on this singleton (e.g. early in app lifetime, or right after a period
where token refresh kept failing and `adminUserToken` was never non-null to begin with),
`adminUserToken` is still the field's initial `null` → straight NPE, not the
`RuntimeException("Failed to get a token for the admin user")` that `ensureUserAdminToken`
would have thrown. If you add a new method that needs the admin token, go through
`getUserAdminToken()`/`getUserAdminTokenXml()`, not the raw field — that's the only path
that re-fetches on expiry (`!adminUserToken.isValid()`) as well as on first use.

## 3. The 5-minute scheduled app-list refresh is tied to the constructor, not restartable

```java
private void initializeUpdateAppListScheduler() {
    appUpdateScheduledExecutorService = Executors.newScheduledThreadPool(1);
    appUpdateScheduledExecutorService.scheduleAtFixedRate(() -> {
        try {
            if (getServiceClient().getWAS().hasActiveSession()) {
                serviceClient.getWAS().updateApplinks(true);
            }
        } catch (Exception e) {
            log.error("Error in scheduled operation: {}", e.getMessage(), e);
        }
    }, 1, 5, TimeUnit.MINUTES); // Run every 5 minutes
}
```

- `hasActiveSession()` / `updateApplinks()` come from the Whydah-SDK base class
  (`WhydahServiceClient extends BaseDevelopmentWhydahServiceClient`), not from this repo —
  don't go looking for their implementation here.
- First run is at 1 minute after construction, then every 5 minutes, for the lifetime of
  the JVM. There's no shutdown hook that calls `appUpdateScheduledExecutorService.shutdown()`
  anywhere in this file — the thread pool just lives until the process dies.
- The task guards itself with a broad `catch (Exception e)`, so a transient failure (STS
  down, network blip) just logs and retries 5 minutes later — it will never crash the app,
  but also never raises visibility beyond a log line. If applinks look stale in production,
  check for repeated `"Error in scheduled operation"` entries before assuming the data
  itself is wrong.
- Because this runs inside the enum constructor path, if `AppConfig.readProperties()`
  throws (see §1) the scheduler **never starts at all** — no refresh, no error log for that
  specific failure, since the `IOException` catch happens one level up and
  `initializeUpdateAppListScheduler()` is simply never reached.

## Why this matters when changing `SessionDao`

Because it's an enum singleton built once at class-load time, you cannot "just restart" it
to pick up new config — the whole JVM has to restart. And because so much of the app reads
`SessionDao.instance.<field>` directly (not through a getter), adding a new property means
deciding up front whether it needs the same `ensureXxx()`-before-use discipline as
`adminUserToken`, or whether it's safe to read from the constructor's try block the way the
URI fields are (safe only because every caller already tolerates a `null` `URI` the way
`checkIfUserExists` does *not* tolerate a `null` `adminUserToken`).
