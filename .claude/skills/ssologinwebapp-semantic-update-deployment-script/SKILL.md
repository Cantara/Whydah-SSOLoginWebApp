---
name: ssologinwebapp-semantic-update-deployment-script
description: Covers scripts/semantic_update_service.sh, scripts/download_and_restart_if_new.sh and scripts/CRON — the production deployment mechanism that polls Nexus maven-metadata.xml for a semantic-version match and swaps a symlink to the new jar. Use this skill when touching, debugging, or explaining how a running SSOLoginWebApp instance gets updated in production, when a deploy "didn't pick up" a new build, or when changing version-pattern/delay semantics for the auto-updater.
---

# Semantic update deployment script

Production deploy of this app is pull-based: a cron job on the server, not CI/CD push, decides
when a new jar goes live. Three files implement it, all in `scripts/`:

- `semantic_update_service.sh` — resolves a version pattern against Nexus `maven-metadata.xml`,
  downloads the matching jar, symlinks it in.
- `download_and_restart_if_new.sh` — thin wrapper: runs the updater, restarts the service if it
  returned 0.
- `CRON` — the one crontab line that drives it.

## Version pattern resolution (`semantic_update_service.sh`)

`VERSION_PATTERN` (default `SNAPSHOT`) is matched against Nexus using these rules (see the
header comment, lines 7–15, for the authoritative list):

| Pattern | Meaning |
|---|---|
| `1.2.2` | exact release |
| `1.2.*` | latest release patch |
| `1.*` | latest release minor+patch |
| `*` | latest release, any version |
| `1.2.2-SNAPSHOT` | latest snapshot build of that exact version |
| `1.2.*-SNAPSHOT` / `1.*-SNAPSHOT` | latest snapshot matching that prefix |
| `SNAPSHOT` | latest snapshot, any version |

Dispatch happens in `find_artifact()` (line ~251), which routes to one of four fetchers:
`fetch_latest_release`, `fetch_specific_release`, `fetch_latest_snapshot`,
`fetch_snapshot_of_specific_version`. All four do the same two-step Nexus query: first hit
`$path/maven-metadata.xml` to resolve the `<version>` (or `<release>`), then hit
`$path/$version/maven-metadata.xml` to resolve the `<value>` build timestamp/number used in the
snapshot jar's filename.

Fixed coordinates baked into the script (lines 34–35): `GROUP_ID=net/whydah/sso`,
`ARTIFACT_ID=SSOLoginWebApp`, against `RELEASE_REPO`/`SNAPSHOT_REPO` at
`mvnrepo.cantara.no/content/repositories/{releases,snapshots}`. These can be overridden via
`--group-id=`, `--artifact-id=`, `--release-repo=`, `--snapshot-repo=` flags, or edited directly
in the script (it's meant to be customized per-deployment, not just parameterized at call time).

**Gotcha — wildcard matching is a raw string match, not semver-aware.** `pad_input_to_match_specific_version()`
(line 166) appends a literal `<` to the stripped version unless it already ends in `.`, specifically
to stop `1.2` from also matching `1.2.11`. If you pass a pattern that doesn't end in `.` or already
have the `<` guard in mind, you can get surprising multi-version matches from `grep` against the
raw metadata XML.

**Gotcha — snapshot build resolution takes the *first* `<value>` in the second metadata fetch**
(`head -1` on line 185/205), not explicitly the newest. This relies on Nexus's own ordering of
`<snapshotVersions>` entries; it has historically been reliable but isn't validated by the script.

**Delay window (`--delay=`):** `check_expired_delay()` (line 64) compares the artifact's
`Last-Modified` HTTP header plus the delay (`90m` or `24h` syntax) against `date +%s`. If the
delay hasn't passed, the script exits 1 (treated as "no update" by the caller) without downloading.
This is the mechanism for staggered/canary rollouts across a fleet — stagger `--delay=` values per
box rather than staggering the cron schedule itself.

**Symlink swap (`create_or_replace_symlink`, line 113):** the live file is always
`${ARTIFACT_ID}.jar` (e.g. `SSOLoginWebApp.jar`), a symlink repointed at the newly downloaded
`${ARTIFACT_ID}-${version}.jar`. `download_artifact()` (line 124) compares the remote `.sha1`
against a local `sha1sum` before deciding whether to re-download — if the hashes match but the
symlink points elsewhere, it just repoints the symlink without re-downloading. Old jars are
pruned to the 4 newest + the symlink (`ls ... -A1t | tail -n +6 | xargs rm`, lines 156–161) —
if you need more rollback history on a box, that retention count is hardcoded, not a flag.

**Exit codes are the integration contract**, not just error reporting (see header comment,
lines 19–24): 0 means "downloaded + symlink updated", 1 means either an error *or* "already
running latest" — callers cannot distinguish the two from the exit code alone, only from stdout/stderr.

## The restart wrapper has a real bug — don't copy its pattern

`download_and_restart_if_new.sh` is only 19 lines and references two scripts that **do not exist
anywhere in this repo**: `./kill-service.sh` and `./start-quadim.sh` (line 7 and line 18). Only
`start-service.sh`, `create-service.sh`, and `update-service.sh` actually exist in `scripts/`.
`start-quadim.sh` in particular looks like a copy-paste leftover from an unrelated project (Quadim).
If you're asked to fix "the auto-restart isn't working" on a production box, check whether that box
has local, undocumented copies of `kill-service.sh`/`start-quadim.sh` that were hand-created outside
git — don't assume they exist just because the wrapper calls them. Also note the `$?` check on
line 5 captures the exit code of the *previous command*, but line 3 (`SERVICE="java"`) sits between
the `./semantic_update_service.sh` call and the `if [ $? -eq 0 ]`, which is harmless here (plain
assignment doesn't reset `$?`) but is a fragile pattern — any future edit that inserts a real command
between them will break the update-detection logic silently.

## Cron wiring

`scripts/CRON` is one line: `* 2 * * * ./download_and_restart_if_new.sh` — i.e. every minute
*during the 2am hour*, not once a night (the `*` in the minute field, not a fixed minute). This
file is meant to be `crontab`'d directly (`download_autoupdate_scripts.sh` even prints
`"Use crontab CRON" to use cron...`), and both the updater and wrapper assume `cwd` is the
directory they live in (relative `./` calls, relative jar paths) — the cron entry must `cd` there
first or use absolute paths, which the checked-in line does not do.

## How a server actually gets these scripts

There's no deploy pipeline pushing these — `download_autoupdate_scripts.sh` (in the same
`scripts/` dir) `wget`s `semantic_update_service.sh`, `download_and_restart_if_new.sh`, and `CRON`
directly from `raw.githubusercontent.com/Cantara/Whydah-SSOLoginWebApp/master/scripts/...` onto
the box. That means: a fix merged to `master` takes effect on a server only after someone re-runs
`download_autoupdate_scripts.sh` there (or manually re-pulls the files) — pushing to `master` does
not itself update any running instance. Also note line 5 of `download_autoupdate_scripts.sh` has a
copy-paste bug: it `chmod`s `semantic_update_service.sh` twice and never chmods
`download_and_restart_if_new.sh`.

This whole mechanism is distinct from: the Maven build/release-tagging process that produces the
jars this script downloads, and from `sync_upstream.sh` (merges from the `altran` fork upstream —
unrelated to how a running instance gets updated).
