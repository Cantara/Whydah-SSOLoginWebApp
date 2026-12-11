---
name: ssologinwebapp-slack-notification-service
description: Covers `net.whydah.sso.slack.SlackNotificationService` (backed by the `com.slack.api:slack-api-client:1.46.0` dependency) — which of its methods are actually wired up vs. dead, the `slack_alerting_enabled` kill switch that is `false` in every shipped properties file, and the three Azure AD validation-failure call sites that are the only things currently posting to Slack. Use this when touching this class, adding a new Slack notification call, debugging why a Slack message never arrived, or asked "what does this app post to Slack and when".
---

# SlackNotificationService: what actually posts, and what's dead

`src/main/java/net/whydah/sso/slack/SlackNotificationService.java` is a single static
utility class wrapping the `com.slack.api:slack-api-client:1.46.0` SDK (`pom.xml`, just
below the `msal4j` dependency). It exposes two unrelated feature sets, and **only one of
them is actually called from anywhere else in the codebase.**

## Only `notifySlackChannel(...)` is wired up — and from exactly 3 call sites

Grepping for `SlackNotificationService.` outside the class itself turns up exactly three
callers, all in the Azure AD / Entra OIDC flow (`net.whydah.sso.authentication.iamproviders.azuread`),
all immediately followed by `throw new Exception(...)` — this is a "notify-then-fail" guard
for auth validation, not a general event feed:

- `AzureSessionManagementHelper.validateState(HttpSession, String)` — the OAuth `state`
  param is missing or doesn't match what was stored (CSRF-state check failure).
- `AzureADAuthHelper.validateNonce(StateData, String)` — the OIDC `nonce` claim is empty or
  doesn't match (replay-protection failure).
- `AzureADAuthHelper.validateAuthRespMatchesAuthCodeFlow(AuthenticationSuccessResponse)` —
  the auth response contains an `id_token`/`access_token` *and*/or is missing the
  authorization code, i.e. the server sent back more/less than a pure auth-code flow
  should produce.

Both overloads (`notifySlackChannel(message, className, method, input)` and the
`...,Throwable t)` variant that appends a stack trace) post to `slackInfoChannel` with the
`:exclamation:` (`SLACK_ERROR_EMOJI`) prefix. If you're asked to add a new "ping Slack when
X happens" call elsewhere in the app, this is the method to reuse — don't reach for
`sendWarning`/`sendAlarm` below, they're unused infrastructure (see next section).

## `sendWarning` / `sendAlarm` / `clearService` have zero callers anywhere in this repo

These three `public static synchronized` methods, plus their private helpers
(`notifySlackWarning`/`notifySlackAlarm`/`clearSlackWarning`/`clearSlackAlarm`,
`appendWarningToFile`/`appendAlarmToFile`, `storeNotificationStateMaps`/
`restoreNotificationStateMaps`), implement a whole service-health subsystem: dedupe by
comparing against `warningMap`/`alarmMap` (`ConcurrentHashMap<String,String>` keyed by
`service`), append-only human logs at `./logs/service-notification-{warnings,alarms}.log`,
and JSON state snapshots at `./logs/service-notification-{warning,alarm}.json` (built by
`.replace("mapname", ...)` on `notificationStateFilename`). None of it is reachable — no
controller, helper, or health-check in this repo calls `sendWarning`, `sendAlarm`, or
`clearService`. Treat this half of the class as dead/aspirational unless you're the one
wiring a new health check into it; don't assume alarms are flowing just because the code
exists.

Minor correctness nit if you do touch it: `sendAlarm`'s guard uses a non-short-circuiting
bitwise `|` — `if (alarmMap.get(service) == null | !alarmMessage.equalsIgnoreCase(...))` —
instead of `||`. It happens not to NPE (`String.equalsIgnoreCase(null)` safely returns
`false`), but it's a latent trap if that line is ever refactored to call something that
*isn't* null-safe.

## The kill switch: `slack_alerting_enabled` is `false` everywhere it's set, and missing entirely in TEST/DEV

Config keys (`slack_alerting_enabled`, `slack_token`, `slack_alarm_channel`,
`slack_warning_channel`, `slack_info_channel`) are read once, in a `static { }` block, via
`AppConfig.readProperties()` (see `ssologinwebapp-applicationmode-config-loading` for how
that resolution works — this class is one of the few call sites that actually has a live
`catch (IOException)` around it, since most of `AppConfig`'s own failure modes already
`System.exit` before an exception would reach a caller).

- `ssologinwebapp.PROD.properties` and `ssologinwebapp.TEST_LOCALHOST.properties` both ship
  `slack_alerting_enabled=false` with every other `slack_*` value still at the
  `<to-be-set>` placeholder.
- `ssologinwebapp.TEST.properties` (root-level, used for `IAM_MODE=TEST`) and
  `ssologinwebapp.DEV.properties` have **no `slack_*` keys at all** — `getProperty(...)`
  returns `null`, `Boolean.valueOf(null)` is `false`, so `alertingIsEnabled` stays `false`
  with no crash.
- Every Slack-sending method (`notifySlackWarning`, `notifySlackAlarm`,
  `clearSlackWarning`, `clearSlackAlarm`, both `notifySlackChannel` overloads) starts with
  `if (alertingIsEnabled) { ... }` and is a silent no-op otherwise. `setupClient()` (also
  gated on `alertingIsEnabled`) is what actually builds `methodsClient = slack.methods(slackToken)`
  — when the flag is off, `methodsClient` stays `null`, so flipping the flag on later
  without restarting the JVM would NPE rather than start working.

If you need to verify a Slack notification actually reaches a channel, you cannot do it by
reading this repo's shipped properties — you need the deployment's real override file
(`-DIAM_CONFIG=<path>`, see the config-loading skill) to confirm `slack_alerting_enabled=true`
and a real `slack_token`/channel IDs are actually set.

## `notifySlackChannel` joins the channel before every post, and swallows failures at `trace` level

Both `notifySlackChannel` overloads call `methodsClient.conversationsJoin(...)` for
`slackInfoChannel` *before* `chatPostMessage`, on every single call (not just once). If the
join fails (`!conversationsJoinResponse.isOk()`), it only `logger.error`s and **keeps
going** — it does not return early, so a bot that's already a channel member still gets its
message posted even though the join technically failed (e.g. re-joining a channel the bot
is already in, or a scope issue that happens to not block posting).

Delivery failures are the opposite — easy to miss: the `catch (IOException)` and
`catch (SlackApiException)` blocks around every `chatPostMessage`/`conversationsJoin` call
across this whole class log at `logger.trace(...)`, not `warn`/`error`. With a typical
production log level, a dead Slack token, revoked scope, or network failure produces *no
visible log output at all* — the app just silently stops notifying. If "Slack alerts
stopped" is the bug report, check connectivity/token validity directly rather than trusting
the logs to show an error.
