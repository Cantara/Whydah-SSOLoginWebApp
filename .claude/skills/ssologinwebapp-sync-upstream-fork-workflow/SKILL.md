---
name: ssologinwebapp-sync-upstream-fork-workflow
description: Explains what scripts/sync_upstream.sh actually does — it merges the historical altran/Whydah-SSOLoginWebApp fork straight into whatever branch is checked out and then runs a bare `git push`, with no error handling, no conflict check, and no review step. Use this before running, modifying, or even suggesting that script, or before advising anyone to "sync with upstream" on this repo.
---

# sync_upstream.sh: what it really does before you run it

`scripts/sync_upstream.sh` is a 4-line, unmodified-since-creation script (added in
`afaff8a`, moved into `scripts/` in `53c323b`, ~9 years ago, never touched since). Full
contents:

```sh
#!/bin/bash
git remote add upstream https://github.com/altran/Whydah-SSOLoginWebApp.git
git fetch upstream
git merge upstream/master
git push
```

It is executable (`chmod +x`), takes no arguments, has no `set -e`, no `&&` chaining, no
dry-run mode, and is not invoked anywhere else in the repo — not from `scripts/CRON`
(which only wires up `download_and_restart_if_new.sh`), not from any `.github/workflows/*`
job (the only workflow in this repo is `sign-kcp.yml`, triggered on `knowledge.yaml`
changes), not from `create-service.sh` or `semantic_update_service.sh`. It only runs if a
human or agent executes it directly.

## The actual push target is `origin`, not `upstream`

The last line is `git push` with no remote/refspec. That pushes the **currently checked
out branch** to its configured tracking remote — which in this repo is `origin`
(`git@github.com:Cantara/Whydah-SSOLoginWebApp.git`), the real Cantara repo — not the
`upstream` remote the script just added. So "sync from upstream" is misleading: the net
effect is "merge altran's `master` into whatever branch I have checked out, then push that
branch straight to Cantara's `origin`." There is no PR, no CI gate consulted before the
push, no code review of what just got merged in.

Consequences that follow directly from that:

- **Branch-sensitive.** If you run this while a feature branch is checked out (easy to do
  by accident — see the org-wide git-worktree discipline: never assume the main worktree is
  on the branch you think it is), you merge an unrelated fork's `master` into your feature
  branch and push *that* branch, polluting a PR with altran history instead of touching
  Cantara's `master`.
- **No conflict handling.** Without `set -e` or `&&`, a failed `git merge` (conflicts) does
  not stop the script. It falls through to `git push` with the tree left mid-merge. The
  push will usually fail too (no new commit was created), but you're left with a dirty,
  conflicted working tree and no indication from the script that anything went wrong — just
  whatever git printed.
- **`git remote add upstream` is not idempotent.** If `upstream` already exists (e.g. a
  previous partial run), this line errors ("remote upstream already exists") and, again
  because there's no `set -e`, the script just continues to `fetch`/`merge`/`push` anyway
  against whatever `upstream` already pointed at.
- **No cleanup.** The `upstream` remote is left configured on whatever local clone ran this,
  permanently, for every future `git fetch --all` / `git pull --all` to touch.

## The upstream URL itself is stale

`https://github.com/altran/Whydah-SSOLoginWebApp.git` currently 301-redirects (verified
with `curl -sIL`) to `https://github.com/altran/_Whydah-SSOLoginWebApp` — the leading
underscore is GitHub's convention for a repo that was renamed/archived out of its original
slot. `git fetch` over HTTPS generally follows redirects, so the fetch itself likely still
works, but the hardcoded URL in the script no longer points at the fork's live location,
and nothing was checked here on whether that fork still has any commits ahead of what was
already merged nine years ago — treat it as probably dead, not as an active upstream.

## If someone actually needs to pull from the altran fork

Don't run this script as-is. Instead:

1. Fetch into a disposable local ref, don't merge onto whatever's checked out:
   `git fetch https://github.com/altran/_Whydah-SSOLoginWebApp.git master:refs/upstream-sync/altran-master`
2. Diff/log what's actually new before merging anything:
   `git log HEAD..refs/upstream-sync/altran-master`
3. If there's real content to bring in, merge it into a throwaway branch/worktree per the
   org's git-worktree policy, open a PR against Cantara's `master`, and let it go through
   normal review/CI — never a direct `git push` from a merge nobody looked at.
4. Remove the temp ref/remote afterward; don't leave `upstream` configured in the shared
   clone.

## Related skills in this repo

For everyday frontend/STS/SDK/backend/UIB development on this codebase, see
`whydah-frontend-development`, `whydah-sts-development`, `whydah-sdk-development`,
`whydah-core-backend`, `whydah-uib-development`, `whydah-support-services`, and
`cantara-whydah` for org-wide conventions. None of those cover this script — this skill is
specifically about the one risky operational script and its exact failure modes.
