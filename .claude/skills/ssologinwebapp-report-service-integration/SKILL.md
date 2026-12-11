---
name: ssologinwebapp-report-service-integration
description: Explains ReportServiceHelper (src/main/java/net/whydah/sso/dao/ReportServiceHelper.java) — the thin, currently-dead-code wrapper around the separate reportservice/reporter backend, its Hystrix-backed call chain into Whydah-Java-SDK's CommandGetUserSessionStats, and the double layer of silent failure (Hystrix fallback, then a 30s swallow-and-return-"" in UserActivityHelper) that means a down report service never surfaces as an exception. Use this when wiring up user-activity/session-stats reporting in SSOLoginWebApp, re-enabling the commented-out addUserActivities call sites in SSOLoginController, debugging why access-log data silently comes back empty, or deciding whether reportservice config/health plumbing is still load-bearing.
---

# ReportServiceHelper: the dormant reporting backend integration

`src/main/java/net/whydah/sso/dao/ReportServiceHelper.java` is a package-private-constructed
helper around a *fourth* backend service (distinct from STS/`securitytokenservice`,
UAS/`useradminservice`, and CRM/`crmservice`): the **reportservice**, configured as
`reportservice=https://whydahdev.cantara.no/reporter/` (TEST/PROD) or
`https://sso.whydah.net/reporter/` (DEV) in `src/main/resources/ssologinwebapp.*.properties`.

## Wiring: constructed once, exposed, but never called

`SessionDao`'s enum-singleton constructor builds it exactly like `CRMHelper`:

```java
this.reportservice = UriBuilder.fromUri(properties.getProperty("reportservice")).build();
this.reportServiceHelper = new ReportServiceHelper(serviceClient, reportservice);
```

exposed via `SessionDao.instance.getReportServiceHelper()`. Unlike `CRMHelper` — which
`CRMCustomerController` and `SSOLoginController` call 15+ times — **every production call
site for `ReportServiceHelper` is commented out**: both occurrences in
`SSOLoginController.java` (lines ~266 and ~342) are
`//SessionDao.instance.getReportServiceHelper().addUserActivities(model, userTokenXml);`,
and `addUserActivities(Model, String)` itself only exists as a commented-out block at the
bottom of `ReportServiceHelper.java` (lines 36-53) — it is not a real method on the class
today. The only live, callable method is:

```java
public String getUserAccessLog(String userTokenId, Instant from, Instant to)
```

which has **zero callers anywhere in this repo** (not even a test). If you're asked to
"wire up" or "re-enable" reporting, there is no working `addUserActivities` to uncomment —
you'd be writing it from scratch against `getUserAccessLog`, not restoring dead code.

`HealthResource.getHealthTextJson()` (`src/main/java/net/whydah/admin/health/HealthResource.java`)
does read `reportservice` independently of `ReportServiceHelper`, just to print
`properties.getProperty("reportservice") + "health"` under the
`ConstantValue.STATISTICSSERVICEHEALTH` (`"statisticsservice_health"`) key — that's a static
string in the health JSON, not an actual HTTP health check, and has no dependency on
`ReportServiceHelper` compiling or working.

## What `getUserAccessLog` actually does

```java
String userTokenXml = serviceClient.getUserTokenByUserTokenID(userTokenId);
String userid = UserTokenXpathHelper.getUserID(userTokenXml);
String userActivitiesJson = new CommandGetUserSessionStats(reportservice, userid, from, to).execute();
return UserActivityHelper.getTimedUserSessionsJsonFromUserActivityJson(userActivitiesJson, userid);
```

Both helper types come from the Whydah SDK, **not this repo** — don't go looking for their
source here:

- `net.whydah.sso.commands.extensions.statistics.CommandGetUserSessionStats` —
  Whydah-Java-SDK (pulled in transitively via the `Whydah-Admin-SDK` dependency, pinned by
  `whydah.admin.sdk.version=3.1.1` in `pom.xml`). It's a Hystrix command
  (`extends CommandGetActivityStats extends BaseHttpGetHystrixCommand<String>`) with the
  4-arg constructor `(URI, String userId, Instant from, Instant to)` matching the call above.
- `net.whydah.sso.extensions.useractivity.helpers.UserActivityHelper` — Whydah-TypeLib.
  `getTimedUserSessionsJsonFromUserActivityJson(String json, String userId)` is the 2-arg
  overload used here (there's also a 3-arg one taking an explicit activity name).

## The gotcha: this never throws, it just goes quiet

There are **two** independent silent-failure layers stacked here, so a report-service
outage shows up as empty data, not an exception bubbling up to the controller:

1. **Hystrix fallback.** `BaseHttpGetHystrixCommand.getFallback()` logs a single `warn`
   (`whydahServiceUri` + target path) and returns `null` — no exception thrown out of
   `.execute()`. `DEFAULT_TIMEOUT` on `CommandGetActivityStats` is `6000`ms.
2. **Swallow-and-default in `UserActivityHelper`.** `getTimedUserSessionsJsonFromUserActivityJson`
   initializes its result to `""`, runs the actual JSON-crunching in a `Callable` via
   `TimeLimitedCodeBlock.runWithTimeout(callable, 30, TimeUnit.SECONDS)`, and on either a
   `TimeoutException` or any other `Exception` (e.g. parsing a `null` input from step 1)
   just logs `"got timeout!"` / `"got exception!"` and returns whatever the result variable
   currently holds — `""` if the callable never got to set it.

Net effect: if `reportservice` is unreachable, misconfigured, or slow, `getUserAccessLog`
returns `""` (or a near-empty JSON shape), not an error. If you add a real caller, don't
assume a non-throwing return means the data is good — check for an empty/blank result
explicitly, because that's indistinguishable from "user genuinely has no activity" at this
API boundary.

## If you do wire this up for real

- You need a `userTokenId` (not a raw `userid`) as input — the method does its own
  `serviceClient.getUserTokenByUserTokenID(...)` → `UserTokenXpathHelper.getUserID(...)`
  lookup internally to get the `userid` that `CommandGetUserSessionStats` actually wants.
- `from`/`to` are `java.time.Instant`, not epoch millis or `Date`.
- Since the method is a plain instance method (not Hystrix itself), any exception from
  `serviceClient.getUserTokenByUserTokenID` or `UserTokenXpathHelper.getUserID` (e.g. a bad
  `userTokenId`) will propagate normally — only the reportservice HTTP call itself is
  shielded by the two layers above.
