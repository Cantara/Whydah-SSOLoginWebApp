---
name: ssologinwebapp-applicationmode-config-loading
description: Explains how SSOLoginWebApp picks its config file (ApplicationMode reading IAM_MODE, AppConfig building ssologinwebapp.<MODE>.properties off the classpath and optionally layering a file named by -DIAM_CONFIG) and why a missing file kills the JVM via System.exit(3/4/5) instead of throwing — so none of the 40+ try/catch(IOException) call sites around AppConfig.readProperties() ever fire for this. Use this when debugging why the app died at boot with no stack trace, decoding an exit code 3/4/5 from a supervisor/container, adding a new deployment mode, or chasing down which properties file is actually in effect (classpath vs -DIAM_CONFIG override vs a same-named decoy file sitting elsewhere in the repo).
---

# ApplicationMode / AppConfig: config loading is fail-fast by `System.exit`, not by exception

Two small classes, both in `src/main/java/net/whydah/sso/config/`:
`ApplicationMode.java` (picks the mode string) and `AppConfig.java` (loads the properties
for that mode). Together they're the single entry point almost every controller and helper
in this app goes through for config — `AppConfig.readProperties()` has 40+ call sites
(`SessionDao`, `ServerRunner`, `HealthResource`, every OAuth/OIDC provider helper, `CookieManager`,
`SignupHelper`, etc.). This skill is about *how that loading decides success/failure and
kills the process* — not about what SessionDao does with the resulting `Properties`
(that's `ssologinwebapp-sessiondao-singleton-pattern`) and not about any individual
provider's keys (those have their own skills).

## 1. Mode resolution: env var, then system property, else hard exit

```java
// ApplicationMode.getApplicationMode()
String appMode = System.getenv(IAM_MODE_KEY);        // IAM_MODE_KEY = "IAM_MODE"
if (appMode == null) appMode = System.getProperty(IAM_MODE_KEY);
if (appMode == null) { System.err.println(...); System.exit(4); }
if (!Arrays.asList(PROD, TEST, TEST_L, DEV).contains(appMode)) { System.err.println(...); System.exit(5); }
```

- Valid values are exactly `"PROD"`, `"TEST"`, `"TEST_LOCALHOST"` (constant name `TEST_L`,
  but the *value* is `TEST_LOCALHOST` — don't search the properties filenames for `TEST_L`),
  `"DEV"`. Anything else, including case variants like `"prod"`, hits the `exit(5)` branch —
  comparison is exact-string, no `equalsIgnoreCase`.
- Env var wins over `-D` system property if both are set.
- There's no caching: every call re-reads `System.getenv`/`System.getProperty`. It's called
  independently from several places beyond `AppConfig` itself — e.g.
  `SessionDao.addModel_IAM_MODE()` (puts it in the page model as `iammode`),
  `ServerRunner`'s startup log line, and `WhydahServiceClient`'s constructor
  (`ApplicationMode.DEV.equals(ApplicationMode.getApplicationMode())`) to decide dev-only
  behavior.

## 2. Classpath file, named by convention from the mode string

```java
// AppConfig.loadFromClasspath
String propertyfile = "ssologinwebapp.%s.properties".formatted(appMode);
InputStream is = AppConfig.class.getClassLoader().getResourceAsStream(propertyfile);
if (is == null) { log.error(...); System.exit(3); }
properties.load(is);
```

The four real files are `src/main/resources/ssologinwebapp.{DEV,TEST,TEST_LOCALHOST,PROD}.properties`
(84–131 lines each) — these are what actually end up on the runtime classpath/in the jar.

**Decoy file, don't edit by mistake:** there's also a `ssologinwebapp.TEST.properties` at the
*repo root* (not under `src/main/resources`). It is a different, older set of keys (e.g.
`applicationname=SSOLoginWebApplication` vs the real file's `Whydah-SSOLoginWebApp`,
different `applicationsecret`, no `logintype.facebook`/Facebook keys at all) and is **not**
on the classpath — `getResourceAsStream` only sees `src/main/resources/**`. If you're
editing TEST config and nothing you change takes effect, check you're not editing the root
copy.

## 3. Optional override file via `-DIAM_CONFIG`, layered on top

```java
// AppConfig.readProperties / loadFromFile
String configfilename = System.getProperty(IAM_CONFIG_KEY);   // IAM_CONFIG_KEY = "IAM_CONFIG"
if (configfilename != null) loadFromFile(properties, configfilename);
...
if (file.exists()) properties.load(new FileInputStream(file));
else { log.error(...); System.exit(3); }
```

- `-DIAM_CONFIG=<path>` is a **system property only** — there's no env-var fallback here
  (unlike `IAM_MODE`).
- It's a *merge onto* the classpath properties already loaded, not a replacement: the same
  `Properties` object gets `load()`'d a second time, so the file only needs to contain the
  keys it's overriding.
- If you set `-DIAM_CONFIG` but the path doesn't exist, you get the **same exit code (3)**
  as a missing classpath resource — to tell which one failed, you have to read the log
  message (`"Error reading {} from classpath"` vs `"Config file {} ... not found"`), the
  exit code alone is ambiguous.
- `pom.xml`'s `appassembler-maven-plugin` JSW daemon config bakes in
  `-DIAM_MODE=PROD -DIAM_CONFIG=config_override/ssologinservice.PROD.properties` — note the
  filename says **`ssologinservice`**, not `ssologinwebapp`. That daemon-generation block
  looks like a leftover from an earlier module name; if this JSW packaging path is ever
  revived, that override path needs fixing first or it will exit(3) on startup looking for
  a file that was never named to match this app's classpath properties.

## 4. The fail-fast exit codes can't be caught — plan around that, not around `IOException`

`readProperties()` declares `throws IOException`, and most of its 40+ callers wrap it in
`try { ... } catch (IOException e) { log.warn/error(...) }` expecting graceful degradation.
But the missing-file paths above never throw — they call `System.exit(3/4/5)` directly,
which terminates the JVM before any exception is constructed. So:

- A missing/misnamed properties file, a bad `IAM_MODE`, or a dangling `-DIAM_CONFIG` kills
  the whole process at whatever point in startup first touches config — there is no
  stack trace to grep for, just an exit code and (if the log framework got that far) one
  `log.error` line.
- Those surrounding `catch (IOException e)` blocks only ever fire for a genuinely malformed
  properties file (bad encoding, truncated content) that fails inside `Properties.load()`
  itself after the stream was successfully opened — not for the "file doesn't exist" case,
  which is by far the more common deployment mistake.
- When triage says "the app exited with no error" in a container/systemd unit that doesn't
  surface stderr, check the exit code first: **4** → `IAM_MODE` isn't set in the
  environment reaching the JVM at all; **5** → it's set to something other than the four
  valid values (case-sensitive); **3** → `IAM_MODE` is fine but either the
  `ssologinwebapp.<MODE>.properties` resource isn't on the classpath, or `-DIAM_CONFIG`
  points at a file that isn't there.
- `AppConfig.readProperties()` itself has no caching — every call re-reads the classpath
  resource and re-stats/re-reads the override file from scratch. Cheap call sites
  (`CookieManager`, `SessionCookieHelper`) call it on every request rather than caching the
  `Properties` they get back; that's intentional-looking (picks up override-file edits
  without a restart) but means a transient read error on the override file surfaces as a
  fresh `System.exit(3)` on whatever request happens to trigger it, not just at boot.
