# Whydah-SSOLoginWebApp

## Purpose
The web frontend for Whydah SSO services. Provides the user-facing login page, session management, and SSO flow coordination. This is the entry point users interact with when logging into any Whydah-protected application.

## Tech Stack
- Language: Java 21
- Framework: Jersey 1.x, Spring 6.x, Spring Security 6.x, Jetty 12.x
- Build: Maven
- Key dependencies: Whydah-Admin-SDK, Spring Security, Jetty, Dropwizard Metrics

## Architecture
Standalone web application with embedded Jetty server (`net.whydah.sso.ServerRunner`). Handles username/password login, social/OAuth login (Facebook, Google, Azure AD, Vipps), and SSO session management. Communicates with SecurityTokenService for token generation and UserIdentityBackend for identity storage. Supports DEV mode for testing with pre-configured user tokens.

**Not implemented:** 2FA/OTP. `knowledge.yaml`'s "two-factor" unit asserts it; `src/` has zero `otp`/`2fa`/`mfa` matches — only three decorative, unlinked icons on `welcome.ftl`. Don't trust that unit or re-introduce the claim here without pointing at real code (see `ssologinwebapp-knowledge-yaml-reality-check`).

Two OAuth/OIDC code paths coexist, not an old→new migration: `authentication.iamproviders.*` (legacy, per-vendor-SDK) and `authentication.oidc.*`/`oidc.providers.*` (generic, Nimbus-driven) are **both live** — Azure AD renders both buttons on the same login page. Check which URL actually failed before fixing (`ssologinwebapp-legacy-vs-generic-oauth-duplication`).

## Key Entry Points & Constants
- `/sso/login` - Login page, context path `CONTEXT = "/sso"`
- `/sso/health` - Health check, default `PORT_NO = 9997`
- SSL connector `SSL_PORT_NO = 8443` exists **only** in `TEST_LOCALHOST` mode (dev keystore, not real TLS termination)
- `start_service.sh` / `update_service.sh` - Service startup/update scripts

## Config loading
Properties file is chosen by `ApplicationMode` (`IAM_MODE` env/`-D`, exact values `PROD`/`TEST`/`TEST_LOCALHOST`/`DEV`): `ssologinwebapp.<MODE>.properties`, optionally layered with `-DIAM_CONFIG=<path>`. A missing file is fail-fast — `System.exit(3)` (4/5 for a bad/missing `IAM_MODE`), not a catchable exception, so the 40+ surrounding `catch (IOException)` blocks never fire for it (`ssologinwebapp-applicationmode-config-loading`).

## Known gotchas
- CSRF token TTL is a hand-rolled 3 minutes in `SessionDao.validCSRFToken()`, not a Hazelcast setting.
- The session/user-token cookie name is derived from `myuri` at class-load time (static initializer) — a missing `myuri` breaks the class for the rest of that JVM's life.
- Hazelcast is an embedded instance per JVM (`Hazelcast.newHazelcastInstance()`), not a client to a shared cluster.
- `pom.xml` carries both Jersey 1 (`com.sun.jersey`, actually used) and Jersey 2 (`org.glassfish.jersey.core`, zero usages) side by side.
- `scripts/sync_upstream.sh` merges altran's old fork into whatever branch is checked out and does a bare `git push` — no conflict check, no review gate. Don't run it as-is.

## Development
```bash
# Build
mvn clean install

# Run
java -jar target/SSOLoginWebApp-*.jar

# Verify
curl http://localhost:9997/sso/health
```

## Domain Context
User authentication frontend for the Whydah IAM ecosystem. The primary user-facing component that handles login flows, session cookies, and SSO ticket management across all Whydah-protected applications.

## Skills
See `.claude/skills/` for 33 topic-specific skills (config loading, CSRF/cookie mechanics, the OAuth-path duplication above, Hazelcast, Jersey coexistence, `sync_upstream.sh`, build/packaging, and more), plus the pre-existing `whydah-frontend-development` skill. This file is the always-loaded orientation; the skills carry the depth — check there before assuming behavior from this file alone.
