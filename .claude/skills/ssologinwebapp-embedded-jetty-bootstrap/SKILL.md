---
name: ssologinwebapp-embedded-jetty-bootstrap
description: Explains how net.whydah.sso.ServerRunner embeds and wires Jetty — the dual HTTP+SSL connector that only exists in TEST_LOCALHOST mode, the hardcoded dev keystore password, the static PORT_NO/ROOT_URL fields, and how DispatcherServlet hands off to mvc-config.xml's component-scan. Use this when touching ServerRunner itself, adding/debugging a Jetty connector or SSL/keystore setup, seeing tests fail or hang because ApplicationMode/IAM_MODE isn't set, or wondering why a new @Controller "just works" without any XML registration.
---

# ServerRunner: embedded Jetty bootstrap

Everything here is `net.whydah.sso.ServerRunner` (`src/main/java/net/whydah/sso/ServerRunner.java`).
This is the server *wiring* concern — which connectors exist, how the servlet gets attached,
TLS setup. It is not about *what* gets loaded into `Properties` (that's `AppConfig.readProperties()`,
a separate concern already covered elsewhere).

## Connector count depends on `ApplicationMode`, decided in the constructor

```java
public ServerRunner(int port) throws IOException {
    PORT_NO = port;
    server = new Server();
    ServerConnector connector = new ServerConnector(server);
    connector.setPort(port);
    if (ApplicationMode.getApplicationMode().equals(ApplicationMode.TEST_L)) {
        server.setConnectors(new Connector[] {connector, getSSLConnector()});
    } else {
        server.setConnectors(new Connector[] {connector});
    }
    ...
```

Only `TEST_LOCALHOST` (`ApplicationMode.TEST_L`) gets a second, SSL connector. `PROD`, `TEST`
and `DEV` all get a single plain HTTP connector — there is no SSL connector in prod at this
layer (TLS termination for real deployments happens in front of this app, not here). If
you're debugging "why isn't port 8443 listening", check `IAM_MODE` first before assuming the
code is broken.

`ApplicationMode.getApplicationMode()` (`config/ApplicationMode.java`) reads `IAM_MODE` from
the environment, falls back to a system property, and **calls `System.exit(4)` or `System.exit(5)`**
if it's unset or not one of `PROD`/`TEST`/`TEST_LOCALHOST`/`DEV` — it does not throw. Since this
check runs inside `new ServerRunner(...)`, constructing a `ServerRunner` with no `IAM_MODE` set
kills the whole JVM (test runner included), not just the one test. Every test that touches
`ServerRunner` sets it first, e.g. `ServiceStarterTest.beforeClass()` and
`ServerRunnerStartupTest.testServerRunnerCanStart()` both do
`System.setProperty(ApplicationMode.IAM_MODE_KEY, ApplicationMode.DEV)` before calling `new ServerRunner(...)`.

## `getSSLConnector()` — hardcoded dev password, two keystore copies on disk

```java
private Connector getSSLConnector() {
    HttpConfiguration https = new HttpConfiguration();
    https.addCustomizer(new SecureRequestCustomizer());
    SslContextFactory.Server sslContextFactory = new SslContextFactory.Server();
    sslContextFactory.setKeyStorePath(ServerRunner.class.getResource("/keystore.jks").toExternalForm());
    sslContextFactory.setKeyStorePassword("123456");
    sslContextFactory.setKeyManagerPassword("123456");
    ...
    sslConnector.setPort(SSL_PORT_NO); // 8443
```

`"123456"` is hardcoded in source, not read from any properties file — this keystore/password
pair is for local TEST_LOCALHOST only, never meant to protect anything real. The jks file it
loads from classpath (`/keystore.jks`) is `src/main/resources/keystore.jks`; there is a second,
separate `keystore.jks` at the repo root used only for local tooling/scripts, not bundled into
the jar — don't confuse the two when regenerating one.

## Static fields make `ServerRunner` instances non-isolated in one JVM

`PORT_NO`, `ROOT_URL`, and `TESTURL` are **static**, and every constructor call overwrites
them (`PORT_NO = port; ROOT_URL = "http://localhost:" + PORT_NO + CONTEXT; ...`). `SSL_PORT_NO`
(8443) and `CONTEXT` (`/sso`) are fixed and never change per-instance. `ServiceStarterTest` picks
a random port (`10000 + r.nextInt(20000)`) specifically because of this, then reads the port back
via the static `ServerRunner.getHEALTHURL()` rather than an instance getter. If two `ServerRunner`
instances are ever live at once in the same JVM (e.g. a test class that doesn't fully `stop()`
before the next one starts, or parallel test execution), the second construction's static
assignment silently changes `ROOT_URL`/`TESTURL`/`PORT_NO` out from under the first instance —
any test or code relying on those statics after constructing a second instance is reading the
wrong port. Always `stop()` a `ServerRunner` in a `finally`/`@AfterClass` before another test
class constructs one.

## DispatcherServlet wiring: one servlet, `mvc-config.xml`, component-scan does the rest

```java
context = new ServletContextHandler(ServletContextHandler.SESSIONS);
context.setContextPath(CONTEXT); // "/sso"
server.setHandler(context);
context.setSessionHandler(new SessionHandler());
...
DispatcherServlet dispatcherServlet = new DispatcherServlet();
dispatcherServlet.setContextConfigLocation("classpath:webapp/sso/mvc-config.xml");
ServletHolder servletHolder = new ServletHolder(dispatcherServlet);
context.addServlet(servletHolder, "/*");
```

A single `DispatcherServlet` is mapped to `/*` under context path `/sso`. Its Spring context
is `src/main/resources/webapp/sso/mvc-config.xml`, whose only relevant line for "how do new
controllers get picked up" is:

```xml
<context:component-scan base-package="net.whydah"/>
```

This is why `HealthResource` (`net.whydah.admin.health.HealthResource`, annotated `@Controller`
with `@RequestMapping(value = "/health", ...)`) answers at `/sso/health` with zero bean
registration anywhere — it's enough to drop any `@Controller` under `net.whydah.**` with a
correctly annotated handler method. There is no explicit `<bean>` per controller; if a new
controller "isn't found", the usual cause is the class landing outside the `net.whydah` package,
not a missing XML entry.

The same `mvc-config.xml` also registers `freemarkerConfig`/`viewResolver` (templates loaded
from `classpath:webapp/sso/`, `.ftl` suffix) and a `csrfFilter` bean — those are a view-layer and
CSRF-token concern respectively, not part of this server-bootstrap skill.

`mvc:resources` mappings (`/images/**`, `/css/**`, `/js/**`) are also declared in this same file
and are served by Spring's default-servlet-handler path, bypassing `DispatcherServlet`'s
controller dispatch — if a static asset 404s, check these mappings before assuming a controller
problem.

## `main()` has dead code — don't resurrect it by accident

Lines ~48-73 of `ServerRunner.main()` are a large commented-out `if/else` chain that would set
up `ApplicationProperties` per mode (`ApplicationMode.PROD`/`TEST`/`TEST_LOCALHOST`/`DEV`), with
a `//TODO: too difficult to integrate now` note above it. Actual property loading happens later,
inside `AppConfig.readProperties()` (called from `main()` only for logging via
`printConfiguration(...)`, and separately by whatever code needs config, e.g. `HealthResource`'s
constructor). Don't treat the commented block as a spec to "finish implementing" — it's
superseded, dead code sitting next to the real mechanism.
