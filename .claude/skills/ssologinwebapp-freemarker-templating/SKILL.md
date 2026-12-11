---
name: ssologinwebapp-freemarker-templating
description: Explains how SSOLoginWebApp wires FreeMarker (the real Spring MVC FreeMarkerViewResolver in mvc-config.xml, plus a separate, unused FreeMarkerHelper class) and catalogues which .ftl files under src/main/resources/webapp/sso/ are actually live versus dead/duplicate "old" copies. Use this when adding or renaming a view, when editing a controller's `return "someViewName"` string, when a .ftl edit "doesn't seem to do anything", or when deciding whether a template file (especially one with old/duplicate in its name) is safe to delete.
---

# SSOLoginWebApp FreeMarker templating

## Two FreeMarker wiring paths exist — only one is live

**Live path**: `src/main/resources/webapp/sso/mvc-config.xml` defines the real rendering pipeline:

```xml
<bean id="freemarkerConfig" class="org.springframework.web.servlet.view.freemarker.FreeMarkerConfigurer">
    <property name="templateLoaderPath" value="classpath:webapp/sso/" />
    <property name="defaultEncoding" value="UTF-8"/>
</bean>

<bean id="viewResolver" class="org.springframework.web.servlet.view.freemarker.FreeMarkerViewResolver">
    <property name="cache" value="false" />
    <property name="suffix" value=".ftl" />
</bean>
```

Every `@Controller` method just returns a bare view name string (`return "login";`, `return "action";`, `return "welcome";`, `return "error";`, ...). Spring's `FreeMarkerViewResolver` appends `.ftl` and resolves it against `classpath:webapp/sso/`. `cache="false"` means templates are re-read on every request — no restart needed when iterating on a `.ftl` in dev.

**Dead path**: `src/main/java/net/whydah/sso/utils/FreeMarkerHelper.java` builds its own, completely separate `freemarker.template.Configuration` (its own `ClassTemplateLoader` on `/webapp/sso`, plus an optional `FileTemplateLoader` on `./templates` if that directory exists — override-without-rebuild support that `mvc-config.xml`'s resolver doesn't have), with `setTemplateUpdateDelayMilliseconds(6000)` instead of Spring's `cache=false`. Its `createBody(templateName, model)` method is **only referenced in two commented-out lines**, in `SSOLoginController.java` (lines 129 and 144) — and `FreeMarkerHelper` isn't even imported there. It is unreachable dead code today. If you ever un-comment that call path, remember its loader/caching semantics differ from the Spring resolver's (different update-delay model, and it would silently prefer a `./templates/<name>` file over the classpath one).

## Live view-name → template mapping

Confirmed by grepping every `@Controller`'s `return "...";` across the module (there is no `ModelAndView`/`setViewName` usage anywhere — all view selection is via the returned string):

| View name | Returned from | Template |
|---|---|---|
| `login` | `SSOLoginController`, `NewUserController`, `PasswordChangeController` (action-CSRF failure), every IAM-provider controller (`FacebookLoginController`, `AzureSSOLoginController`, `GoogleSSOLoginController`, `WhydahOAuthSSOLoginController`, `NetIQLoginController`) | `login.ftl` |
| `action` | same controllers, post-credential-check redirect hop | `action.ftl` |
| `welcome` | `SSOLoginController.welcome()`, `CRMCustomerController` | `welcome.ftl` |
| `error` | `SSOLoginController.returnError()` | `error.ftl` |
| `logout` | `SSOLoginController` | `logout.ftl` |
| `editdata` | `CRMCustomerController` | `editdata.ftl` |
| `json` | `CRMCustomerController`, `IntegrationController` | `json.ftl` |
| `newuser` | `NewUserController` | `newuser.ftl` |
| `signup_result` | `NewUserController` | `signup_result.ftl` |
| `confirm_basicinfo` / `confirm_credential` | `GoogleSSOLoginController`, `WhydahOAuthSSOLoginController`, `oidc/LoginController` | `confirm_basicinfo.ftl` / `confirm_credential.ftl` |
| `confirm_basicinfo_azuread` / `confirm_credential_azuread` | `AzureSSOLoginController` | `confirm_basicinfo_azuread.ftl` / `confirm_credential_azuread.ftl` |
| `login_with_microsoft` | `AzureSSOLoginController` | `login_with_microsoft.ftl` |
| `changepassword` / `changepasswordtokentimedout` / `resetpassword` / `resetpassworddone` | `PasswordChangeController` | matching `.ftl` |

`health.ftl` (`${health!{}}`) looks orphaned too: `HealthResource` (`/health`, `@RequestMapping(..., produces = MediaType.APPLICATION_JSON)`) returns a `ResponseEntity` built from hand-assembled JSON strings directly — it never returns a view name, so FreeMarker never renders `health.ftl`. No other controller returns `"health"` either. Lower confidence than the others below since it's an absence-of-evidence check, but worth a second look before assuming it's used.

## The dead/duplicate `.ftl` trap

`src/main/resources/webapp/sso/` contains several templates that no controller's `return "...";` ever names — they render only if you copy their content into a live name or hand-call them, never in the running app:

- **`login_old.ftl`** and **`login.old.ftl`** — two *different* earlier snapshots of today's `login.ftl` (not identical to each other either: `login.old.ftl` is the newer of the two stale copies, closer to current `login.ftl` but still missing the Vipps/Google/Microsoft OIDC-provider button blocks that `login.ftl` has today under `oidcProviderVippsEnabled` / `oidcProviderGoogleEnabled` / `oidcProviderAzureadEnabled`; `login_old.ftl` is older still, from before the whole OIDC-provider-flag scheme and using the `googleLoginEnabled`/`microsoftLoginEnabled`/`facebookLoginEnabled` flags instead).
- **`changedpassword.ftl`** vs **`changepassword.ftl`** — easy to grab the wrong one by name alone. `changepassword.ftl` is the live one (the actual new-password form, posting to `../dochangepassword/${token}`). `changedpassword.ftl` is a stale "Password changed" confirmation-style page that nothing returns.
- **`newuser.old.ftl`** — stale copy of `newuser.ftl` (same registration form, older markup/head section).

None of these three pairs are referenced from any `@Controller`. Before editing a login/password/signup page, grep first to make sure you're editing the file Spring will actually render:

```bash
grep -rn 'return "login"' src/main/java   # confirms login.ftl is the live one, not login_old.ftl / login.old.ftl
```

Do not delete these purely on the strength of this skill — re-verify with a fresh grep, since a new controller could start returning one of these names later.

## A real near-miss in the wiring itself

`PasswordChangeController.doChangePasswordFromLink()` (handling `/dochangepassword/*`), on CSRF-token failure, does:

```java
return "/sso/login";
```

(line 141), instead of the bare `"login"` every other controller uses. Because `templateLoaderPath` is already `classpath:webapp/sso/`, this resolves to `classpath:webapp/sso//sso/login.ftl` — a path that doesn't exist. This branch (user follows a password-reset-from-email link with a missing/bad CSRF token) is a real, triggerable Spring view-resolution failure, not a hypothetical — worth fixing to `return "login";` the same way every other controller does it, or at least worth knowing about before you go hunting for why that specific error path 500s instead of showing the login page.
