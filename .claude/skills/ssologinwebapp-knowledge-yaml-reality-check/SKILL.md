---
name: ssologinwebapp-knowledge-yaml-reality-check
description: Flags that knowledge.yaml's "two-factor" unit and top-level description claim 2FA/OTP support that does not exist anywhere in this repo's source — only a decorative, unlinked icon on welcome.ftl. Use this before citing, extending, or trusting knowledge.yaml's unit list as a map of real functionality, before adding/removing a unit (which requires re-signing), or when asked to implement/explain "2FA" in SSOLoginWebApp.
---

# knowledge.yaml reality check: the "two-factor" unit is fiction

`knowledge.yaml` at the repo root declares five units (lines 22-52) — the four
original ones (lines 22-39) plus a `claude-skills` unit (lines 40-52) added by this
same skills-authoring batch. Of the four original units, only one is grounded in
actual code:

```yaml
units:
  - id: login-flow
    ...
    path: src/main/java/net/whydah/sso        # <- real, verifiable
  - id: session-management
    ...                                        # <- no path field
  - id: two-factor
    name: Two-Factor Authentication
    type: component
    description: 2FA and OTP support for stepped-up authentication requirements.
                                                 # <- no path field
  - id: redirect-handling
    ...                                        # <- no path field
```

`session-management`, `two-factor`, and `redirect-handling` have no `path:` key at
all — unlike `login-flow`, they point nowhere in the tree. That absence is itself a
signal: a unit with no `path` in this manifest is asserted, not located.

## What's actually in the source (verified by grep, not inference)

```
grep -ri 'otp\|2fa\|two.factor\|multifactor\|mfa\b' src/main/java src/test/java
```
returns **zero matches**. There is no OTP class, no second-factor controller, no
`LoginTypes` flag for it (compare `net.whydah.sso.config.LoginTypes` — it enumerates
facebook/openid/omni/netiq/userpassword/google/rebel/microsoft login types; nothing
2FA-shaped). The only place the words "factor" and 2FA-adjacent imagery appear in the
whole repo is a static, unlinked `<img>` in
`src/main/resources/webapp/sso/welcome.ftl` (line 90):

```html
<h3>Elevate your session security</h3>
<div id="secureproviders">
   <img src="images/BankID.png" alt="BankID"/>
   <img src="images/MinID.png" alt="MinID"/>
   <img src="images/icon-multifactor-authentication.png" alt="Multi-factor Authentication"/>
</div>
```

No `<a href>`, no form, no JS handler — three marketing icons under a heading, nothing
wired up. The only *real* security-level behavior on that page is read-only display:
`SSOLoginController.java` (lines 264, 337, 339) pulls `SECURITY_LEVEL` and `DEFCON`
off the already-issued user token —
`UserTokenXpathHelper.getSecurityLevel(userTokenXml)` (from the external
`Whydah-Admin-SDK` dependency, not this repo) and
`SessionDao.instance.getServiceClient().getWAS().getDefcon()` — and just prints them.
That's a security-level readout, not a stepped-up-auth flow. `ConstantValue.java`
(lines 31, 33) defines the two model-attribute name constants `SECURITY_LEVEL` /
`DEFCON`; neither has anything to do with OTP.

**Conclusion:** if this repo ever had second-factor login, it isn't here now. If asked
to "fix the 2FA bug" or "explain how 2FA works" in SSOLoginWebApp, say so — don't
reverse-engineer a flow out of the icon, and don't assume it lives in a sibling repo
(STS/Admin-SDK) without checking there first; this unit's `description` makes no such
pointer, it just asserts the feature exists.

## CLAUDE.md already flags this — keep the two in sync

The root `CLAUDE.md`'s Architecture section now carries an explicit
"**Not implemented:** 2FA/OTP" line debunking the same `knowledge.yaml` claim and
pointing back at this skill. If you ever edit either file, check the other one
still agrees — don't let CLAUDE.md's debunk and this skill's debunk drift apart
(e.g. if `knowledge.yaml`'s `two-factor` unit is ever removed, update both places,
not just one).

## Editing knowledge.yaml requires re-signing — don't hand-edit and stop

`signing:` (lines 8-12) pins an ed25519 signature whose canonical copy lives at
`knowledge.yaml.sig`, fetched by verifiers from the **raw `master` branch URL**, not a
pinned commit. `.github/workflows/sign-kcp.yml` triggers on push to `main`/`master`
when `knowledge.yaml` changes and calls the org-shared
`Cantara/.github/.github/workflows/sign-kcp.yml@main` reusable workflow, which commits
a fresh `knowledge.yaml.sig` back as `github-actions[bot]` with a commit message
ending in `[skip-sign]` (see commit `c43240b`). Practical consequences:

- A PR branch that edits `units:` (e.g. to delete the bogus `two-factor` entry, or add
  a real `path:`) will **not** get a valid signature until it's merged to
  `master`/`main` and the workflow runs there — the trigger is `paths: [knowledge.yaml]`
  on push to those branches only, not on PR events.
- `[skip-sign]` in a commit message is the repo's convention for "this commit touches
  knowledge.yaml/.sig but don't re-run signing" — used by the bot's own re-sign commits
  and by at least one human edit (`2d56021`). Don't copy it onto a commit that actually
  changes manifest content, or the published `.sig` will go stale against the new
  `knowledge.yaml`.
- The `.sig` file's *format* has changed across workflow revisions: an older commit
  (`adfa59b`) wrote it as a JSON object (`key_id`/`algorithm`/`public_key`/`signature`
  fields); the current one (`c43240b` onward) is a bare base64 signature string with no
  wrapper. Don't assume either shape when writing a verifier — read the file that's
  actually there.
- `knowledge.yaml` was hand-repaired once already (`e357cd7`: "strip malformed empty
  content_hash blocks (broke YAML parsing)") — this file has a history of drifting out
  of valid YAML/KCP shape under manual edits, so validate it parses before pushing.
