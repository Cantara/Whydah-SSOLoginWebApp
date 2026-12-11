---
name: ssologinwebapp-exception-handling-pattern
description: Explains the AppException/AppExceptionCode coded-exception taxonomy in net.whydah.sso.errorhandling, how SpringMVCGlocalExceptionHandler maps it (and everything else) to an HTTP response, and why AppExceptionMapper/GenericExceptionMapper are dead JAX-RS leftovers. Use this when adding a new error path, deciding whether to throw a new AppException or reuse an AppExceptionCode constant, debugging why an error response has the wrong HTTP status or an empty developerMessage, or wiring up a new controller's `throws AppException`.
---

# SSOLoginWebApp error handling: AppException taxonomy and its Spring MVC mapping

All app-level errors in this repo are supposed to flow through one class,
`net.whydah.sso.errorhandling.AppException`, into one global handler,
`SpringMVCGlocalExceptionHandler`. The pieces:

- `AppException.java` — a checked `Exception` subclass carrying `status` (Spring
  `HttpStatus`), `code` (an app-specific int), `message` (via `super(message)`), `link`,
  `developerMessage`.
- `AppExceptionCode.java` — a static table of **pre-built, shared `AppException`
  instances** (`USER_USERTOKEN_NOT_FOUND_4000`, `ADDRESS_NOT_FOUND_6002`, etc.), not a
  factory. Callers throw the constant itself.
- `ErrorMessage.java` — the JSON wire shape (`status`, `code`, `message`, `link`,
  `developerMessage`), built from an `AppException` via `BeanUtils.copyProperties`.
- `ExceptionConfig.java` — a static "how much do we redact" switch, read once from
  properties at class-load time.
- `SpringMVCGlocalExceptionHandler.java` — the only live `@ControllerAdvice` for all of
  this.
- `AppExceptionMapper.java` / `GenericExceptionMapper.java` — **fully commented out**,
  leftover JAX-RS `ExceptionMapper` providers from before the Spring MVC migration. Do not
  edit or "fix" these; the live path is `SpringMVCGlocalExceptionHandler`.

## 1. Two incompatible ways to get an `AppException`, and they mix in the same files

**Ad hoc, per-call-site** — controllers construct one directly:

```java
// IntegrationController.java
throw new AppException(HttpStatus.INTERNAL_SERVER_ERROR, 9999, "Failed connection to the backend server", "", "");
```

**Shared, reused singleton** — `CRMHelper.java` throws the *same object* every time that
error occurs anywhere in the app:

```java
// CRMHelper.java
throw AppExceptionCode.USER_CRMSERVICE_FAILURE_4006;
...
throw AppExceptionCode.USER_CRMSERVICE_FAILURE_4006.setDeveloperMessage(
    "Failed to fetch crm data for user %s, with usertokenxml=%s ...".formatted(...));
```

`AppExceptionCode.USER_CRMSERVICE_FAILURE_4006` is one static field, constructed once at
class load. `setDeveloperMessage(...)` **mutates that shared instance in place** (the
setters on `AppException` return `this`, which is what makes the fluent call read nicely,
but there is no `copy()` anywhere) — it is not building a per-request copy. Two concurrent
requests hitting this code path can race on `developerMessage`, and whatever the last
writer set stays on the constant for every *future* throw of `USER_CRMSERVICE_FAILURE_4006`
until the app restarts. If you're adding a new error that needs a per-request detail
message (a user ID, an input value, anything that varies per call), **do not** add it to an
`AppExceptionCode` constant the way `USER_CRMSERVICE_FAILURE_4006` does — construct a fresh
`new AppException(...)` instead, or you've just added another shared-mutable-state bug.

Also note the stack trace on a reused `AppExceptionCode` constant is frozen at wherever it
happened to be thrown *first* in the process's life — `fillInStackTrace()` isn't called
again on a re-thrown existing instance — so a stack trace attached to one of these in a log
or `developerMessage` dump can point at a misleading call site.

## 2. Controllers propagate via `throws AppException`; nobody catches it locally

`AppException` is a checked exception, and the convention is to let it bubble, not catch
it: `IntegrationController`, `CRMCustomerController`, and `SSOLoginController` all declare
`throws AppException` on the relevant `@RequestMapping` methods (e.g.
`SSOLoginController.action(...)`, `CRMCustomerController.getCrmdata(...)`) instead of
catching it and building a `ModelAndView` themselves. It is picked up by:

```java
// SpringMVCGlocalExceptionHandler.java
@ExceptionHandler(AppException.class)
public ResponseEntity handleAppException(AppException ex) {
    return new ResponseEntity<String>(ExceptionConfig.handleSecurity(new ErrorMessage(ex)).toString(), ex.getStatus());
}
```

If you add a new controller method that can throw `AppException`, declare it on the method
signature and let it propagate — do not wrap it in a try/catch that swallows it or builds
an ad hoc error view; that bypasses the one place security-redaction
(`ExceptionConfig.handleSecurity`) happens.

**Gotcha:** `AppException` has a no-arg constructor (`public AppException() {}`) with no
default `status`. If anything ever constructs one that way and lets it reach
`handleAppException`, `ex.getStatus()` is `null`, and `ResponseEntity`'s status argument is
`null` — a `NullPointerException` inside the exception handler itself, not the error
response you'd expect. Every current call site uses the 5-arg constructor, but the no-arg
one exists and isn't guarded against.

## 3. The catch-all handler's HTTP status doesn't match its own JSON body

```java
// SpringMVCGlocalExceptionHandler.java
@ExceptionHandler(Throwable.class)
public ResponseEntity handle(Throwable ex){ return toResponse(ex); }

private ResponseEntity toResponse(Throwable ex) {
    ErrorMessage errorMessage = new ErrorMessage();
    setHttpStatus(ex, errorMessage);     // sets errorMessage.status to 500 (or the WebApplicationException's code)
    errorMessage.setCode(9999);
    ...
    return new ResponseEntity<String>(errorMessage.toString(), HttpStatus.NOT_FOUND); // but the actual response is always 404
}
```

For any exception that isn't `AppException`, `NoHandlerFoundException`, or a JAX-RS
`WebApplicationException`, the JSON body reports `"status":500` (via `setHttpStatus`) while
the **real HTTP response code returned to the client is always 404** — the
`HttpStatus.NOT_FOUND` literal at the end of `toResponse`. Don't trust the body's `status`
field when triaging a generic 500-looking failure from this app; check the actual response
code, and expect it to be 404 even for a genuine internal error.

This also means `net.whydah.sso.authentication.UnauthorizedException` — a separate,
simpler pattern using `@ResponseStatus(value = HttpStatus.UNAUTHORIZED, reason="Not authorized")`
instead of `AppException` — is effectively dead: it's defined but never thrown anywhere in
`src/main/java`. If something did throw it, Spring resolves `@ControllerAdvice`
`@ExceptionHandler` methods (including this file's catch-all `Throwable.class` handler)
before it falls through to the `@ResponseStatus`-driven resolver, so it would very likely
still get mapped to the generic-`Throwable` path above (body says 500, actual response is
404) rather than the 401 the annotation promises. Don't reach for `@ResponseStatus` as the
pattern for a new exception in this codebase — it doesn't compose with the global handler
that's actually wired up; use `AppException` instead.

## 4. `developerMessage` redaction is config-driven, and the config key isn't set anywhere

```java
// ExceptionConfig.java
public static ErrorLevel level = ErrorLevel.SHOW_NO_DEVELOPER_MESSAGE_AND_EXCEPTION_STACKTRACE; // default
static {
    properties = AppConfig.readProperties();
    String error = properties.getProperty("errorlevel"); // "0" | "1" | "2"
    ...
}
```

`errorlevel` is not present in `ssologinwebapp.TEST.properties` (or any other properties
file in this repo), so in every environment that doesn't explicitly set it, `level` stays
at the hard-coded default: `SHOW_NO_DEVELOPER_MESSAGE_AND_EXCEPTION_STACKTRACE` — the
strictest setting, which blanks `developerMessage` on **every** error response, not just
the generic 9999 ones. If you're debugging "why is `developerMessage` always empty in the
JSON error body," this is why, and it's config you'd add (`errorlevel=0` or `1`) rather
than a code change. `ErrorLevel` is set process-wide via a static field assigned in a
static initializer block — it can't be changed at runtime without a restart, and a test
that wants a different level needs to set the `errorlevel` property before `ExceptionConfig`
is first loaded, not just before the assertion.

## When adding a new error case

1. Need a stable, reusable error code with a fixed message/status? Add a constant to
   `AppExceptionCode` following the existing `<DOMAIN>_<REASON>_<code>` naming — but only if
   the message truly never varies per call; otherwise use `new AppException(...)` at the
   call site so you're not mutating shared state (see §1).
2. Let it propagate — add `throws AppException` to the controller method signature, don't
   catch-and-render locally.
3. Don't touch `AppExceptionMapper`/`GenericExceptionMapper` — they're commented-out JAX-RS
   code, not an alternate live path.
