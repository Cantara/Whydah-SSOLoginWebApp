---
name: ssologinwebapp-test-suite-and-mocking
description: Explains the SSOLoginWebApp JUnit test suite's real hazards — the ApplicationMode/AppConfig System.exit() landmine, FacebookHelper's static initializer, ServerRunner's shared static port state, the JUnit4-vintage-on-JUnit5-platform setup, and why SessionDao can't be mocked. Use this when writing a new test in src/test/java/net/whydah/sso, when a test fails or hangs with no stack trace (likely a silent System.exit), or when deciding how to isolate a test from SessionDao/AppConfig/ServerRunner.
---

# SSOLoginWebApp test suite and mocking

Twelve existing test classes under `src/test/java/net/whydah/sso/`:
`ConfigHelperTest.java`, `ConfigurationTest.java`, `CookieTest.java`,
`HazelcastTest.java`, `ServerRunnerStartupTest.java`, `ServiceStarterTest.java`,
`authentication/ModelHelperTest.java`,
`authentication/UserNameAndPasswordCredentialTest.java`,
`authentication/whydah/clients/RedirectURITest.java`,
`authentication/facebook/FacebookHelperTest.java`,
`authentication/netiq/NetIQAuthTest.java`,
`authentication/netiq/NetIQHelperTest.java`. They're all plain JUnit4
(`org.junit.Test` / `@Before` / `@BeforeClass`) — none use JUnit 5 Jupiter
(`org.junit.jupiter.*` does not appear anywhere under `src/test`). The rest of
this skill focuses on the handful of these (`ConfigurationTest`, `CookieTest`,
`ServerRunnerStartupTest`, `ServiceStarterTest`, `FacebookHelperTest`,
`NetIQHelperTest`) that actually touch `AppConfig`/`ApplicationMode`/
`SessionDao`/`ServerRunner` — the others (`ConfigHelperTest`, `ModelHelperTest`,
`UserNameAndPasswordCredentialTest`, `RedirectURITest`, `NetIQAuthTest`) are
plain-object tests or `@Ignore`d and don't hit the landmines below.

## The System.exit() landmine: IAM_MODE must be set before anything touches config

`ApplicationMode.getApplicationMode()` (`src/main/java/net/whydah/sso/config/ApplicationMode.java`)
calls `System.exit(4)` if the `IAM_MODE` system property/env var isn't set, and
`System.exit(5)` if it's set to something other than `PROD`/`TEST`/`TEST_LOCALHOST`/`DEV`.
`AppConfig.readProperties()` calls `getApplicationMode()` first thing, then
`System.exit(3)` if `ssologinwebapp.<MODE>.properties` isn't on the classpath.

Any test that transitively touches `AppConfig` or `ApplicationMode` **without**
first doing `System.setProperty(ApplicationMode.IAM_MODE_KEY, ApplicationMode.DEV)`
will silently kill the whole JVM (the Surefire fork) — not throw, not fail the
test, just exit. There's no stack trace to debug; the symptom is the build
aborting mid-run with no obvious cause. Every existing test class that needs
config sets this property, but each does it slightly differently:

- `ConfigurationTest` / `ServerRunnerStartupTest`: inside `@BeforeClass`/the test
  method itself, once.
- `ServiceStarterTest`: in `@BeforeClass`, before constructing `ServerRunner`.
- `FacebookHelperTest`: in an instance-level `@Before` (`initialize()`), i.e.
  re-set before *every* test method, not just once per class.
- `NetIQHelperTest`: never sets it at all — and that's correct, because
  `NetIQHelper`'s instance methods used in `testHTTPHeaders()` (`getFirstName`,
  `getExpectedHeaders`, etc. in `src/main/java/net/whydah/sso/authentication/netiq/NetIQHelper.java`)
  never call `AppConfig`. Only the untested static `verifyNetIQHeader()` does.

When adding a new test, check whether the production code you're calling reaches
`AppConfig`/`ApplicationMode` (directly, or via `SessionDao`/`ServerRunner`, both
of which do). If it does, set `IAM_MODE=DEV` before the first call — don't copy
whichever pattern is nearest, since `@Before`-per-method vs. `@BeforeClass`-once
matters once a class's property survives across JVM-shared statics (see below).

## FacebookHelper's static initializer races the @Before

`FacebookHelper` (`src/main/java/net/whydah/sso/authentication/facebook/FacebookHelper.java`,
lines 40-51) has a `static { AppConfig.readProperties(); ... }` block that runs
the very first time the class is loaded — not when a method is called. In
`FacebookHelperTest`, `IAM_MODE` only gets set in `@Before` on the test instance,
so this works *only* because nothing else forces `FacebookHelper` to class-load
before that `@Before` runs (e.g. via static analysis, another test class
referencing it first in the same fork, or Surefire test-class ordering).
If you add a test elsewhere that references `FacebookHelper` statically before
`IAM_MODE` is set, you'll trip the `System.exit` above, and it'll look like an
unrelated test caused it.

## ServerRunner mutates its own static fields — tests share that state

`ServerRunner.PORT_NO`, `ROOT_URL`, and `TESTURL` are `public static` fields
that the **constructor** overwrites (`src/main/java/net/whydah/sso/ServerRunner.java`,
lines 106-118: `PORT_NO = port; ... ROOT_URL = ...`). `getHEALTHURL()` reads the
static `PORT_NO` at call time, not an instance field.

`ServerRunnerStartupTest` constructs `new ServerRunner(0)` (ephemeral port),
`ServiceStarterTest` constructs `new ServerRunner(10000 + random.nextInt(20000))`
in `@BeforeClass`, and **`CookieTest`** does the same
(`new ServerRunner(10000 + r.nextInt(20000))`, also in `@BeforeClass`) — three
classes, not two, independently spin up a real `ServerRunner` and then read
back `ServerRunner.TESTURL`/`getHEALTHURL()`. Because `PORT_NO`/`ROOT_URL`/
`TESTURL` are shared statics, if any of these three test classes' instances
ever overlap in the same JVM (parallel Surefire execution, or one class's
`@AfterClass` shutdown racing another's `@BeforeClass` construction), whichever
constructor ran last wins, and the next read can return the wrong port/URL for
whichever server you meant to hit. Don't assume any of these classes are
independent just because each builds its own `ServerRunner` instance — the
*routing* info they read back is process-global.

## SessionDao: a private-constructor enum singleton, not mockable

`SessionDao` (`src/main/java/net/whydah/sso/dao/SessionDao.java`) is
`public enum SessionDao { instance; ... }` with a `private SessionDao()`
constructor that eagerly calls `AppConfig.readProperties()`, builds a
`WhydahServiceClient`, registers three Hazelcast `IMap`s via
`HazelcastMapHelper.register(...)` (lines 105-107), and starts a
5-minute-interval `ScheduledExecutorService` that pings a remote app-list
endpoint (`initializeUpdateAppListScheduler()`, lines 148-166) — all of this
runs the instant any code anywhere references `SessionDao.instance`.

There is no test in the suite that exercises `SessionDao` directly, and that's
not an oversight you should "fix" with a quick unit test: being an enum, it
can't be subclassed or constructed with alternate args, and Mockito can't mock
an `enum` singleton's static `instance` field without `mockito-inline`/static
mocking (not currently a dependency — only plain `mockito-core:5.8.0` is in
`pom.xml`). Testing anything that touches `SessionDao.instance` means either:
- going through `ServiceStarterTest`/`ServerRunnerStartupTest`'s pattern —
  spin up a real `ServerRunner` on a random port and hit it over HTTP (what the
  existing suite does), or
- extracting the logic you actually want to test into a method that takes its
  collaborators (properties, `WhydahServiceClient`, the Hazelcast maps) as
  parameters instead of reaching through the singleton, so it can be unit
  tested without touching `SessionDao` at all.

Mocking `HttpServletRequest`/`HttpServletResponse` (as `NetIQHelperTest` and
`FacebookHelperTest` do with plain `Mockito.mock(...)`) is fine and cheap —
that's not the hard part. The hard part is anything downstream of
`SessionDao.instance` or a bare `AppConfig.readProperties()` call.

## `@Ignore`d tests are real external-API probes, not dead code

`NetIQHelperTest.testCreateUserFromNetIQRedirect()` and
`FacebookHelperTest.testCreateUserFromFacebookAttributes()` /
`testGetFacebookFriends()` are all `@Ignore`d with "Manual test. Update access
clients and run." comments — they hit real NetIQ/Facebook Graph API tokens and
hardcoded personal data (e.g. `"745925301"`, `erik.drolshammer@gmail.com`) that
are not secrets to rotate, just stale fixtures from whoever last ran them
manually. Don't delete them as "dead tests" and don't un-`@Ignore` them in CI —
they need a live, hand-obtained access token to mean anything.

## HazelcastTest is not a JUnit test despite the name and location

`HazelcastTest.java` sits in `src/test/java/net/whydah/sso/` and matches
Surefire's default `**/*Test.java` inclusion pattern, but it has no `@Test`
method, no JUnit import at all — just a `public static void main(String[])`
that stands up a throwaway local Hazelcast instance and shuts it down, for
manually checking Hazelcast cluster formation. If `mvn test` appears to "run"
it, it contributes zero assertions; don't count it as coverage for
`HazelcastMapHelper` or the `IMap`s `SessionDao` registers.

## Practical checklist for a new test in this module

1. Does the code under test reach `AppConfig`/`ApplicationMode` (directly, or
   via `SessionDao`/`ServerRunner`)? If yes, `System.setProperty(ApplicationMode.IAM_MODE_KEY, ApplicationMode.DEV)`
   before the first such call, in `@BeforeClass` if the whole class needs it.
2. Never call `new SessionDao()` — it's a private-constructor enum; go through
   `SessionDao.instance` only if you intend a real integration-style test, and
   expect it to spin up a scheduled executor and real Hazelcast maps as a side
   effect.
3. If you need a running server, follow `ServiceStarterTest`'s pattern (random
   high port in `@BeforeClass`, `stop()` in `@AfterClass`) rather than the
   fixed `PORT_NO=0` of `ServerRunnerStartupTest`, and don't assume
   `ServerRunner.PORT_NO`/`ROOT_URL` are still what *your* constructor set by
   the time your test body runs.
4. Mock `HttpServletRequest`/`HttpServletResponse` with plain Mockito — that
   part of the codebase is genuinely test-friendly.
5. Use `org.junit.Test`/`org.junit.Assert` (JUnit4 via the vintage engine), not
   `org.junit.jupiter.*` — mixing engines in one file isn't done anywhere in
   this module today, and the `junit-bom` import in `pom.xml` exists only to
   align `junit-platform-*` versions for the vintage engine, not to enable
   Jupiter-style tests.
