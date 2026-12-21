# CodeQL scans main nightly, not on every push

- **Status:** Accepted
- **Revisions:** v1 2026-12-21 (initial)
- **Deciders:** manerow
- **Guard:** reviewer; `.github/scripts/check_pr_workflow_security.py` for the PR permission
- **Related:** ADR:2026-11-11-pull-request-jobs-restore-caches-but-never-save-them,
  ADR:2026-11-24-ci-caches-live-in-ghcr-with-actions-cache-fallback

## Context

Code scanning ran through GitHub's default setup, which scans every push to main and every pull
request, with no way to change when it runs. On main, each scan stores an overlay base database per
language in the Actions cache: about 1.1 GB for JavaScript and TypeScript, 0.7 GB for Java and
0.2 GB for Python, so about 2 GB a push. With 17 to 28 pushes to main a day, that is 35 to 55 GB a
day through the repository's 10 GB cache. The cache evicts the entry read longest ago, so on
21 December any entry not read within 15 to 30 minutes was gone: CodeQL alone was 40 to 50% of the
stored bytes, and caches other workflows save on main (UI node modules, Playwright browsers,
fixtures) were evicted before the next run could read them.

## Decision

- `.github/workflows/codeql.yml` runs code scanning in advanced setup, with the languages and build
  mode default setup used: `actions`, `java-kotlin`, `javascript-typescript` and `python`, all
  `build-mode: none`, default queries, one category per language as before, so open alerts carry
  over.
- **Main is scanned once a night** (03:00 UTC) and on demand, not on push. One base database a
  day replaces one a push.
- **Every pull request into main is still scanned**, and a newer push to it cancels the older scan.
  Pull requests restore main's dependency cache and never save their own, as
  ADR:2026-11-11-pull-request-jobs-restore-caches-but-never-save-them requires.
- The CodeQL job is the only pull request job allowed `security-events: write`, which it needs to
  upload results and which also lets a token dismiss alerts. `check_pr_workflow_security.py`
  grants it only to a job that runs `github/codeql-action/analyze`.
- Default setup must be off: while it is on, code scanning rejects advanced setup uploads. A
  repository admin turns it off once this workflow is on main.

## Consequences

- An alert in merged code appears by the next morning instead of within the hour. A pull request
  still shows the alerts its own change adds before it merges.
- Pull request scans compare against the newest nightly scan of main, at most a day old.
- Release branches are no longer scanned: this workflow scans main and the pull requests into it,
  while default setup also scanned pushes to `2.0`. A release branch that needs scanning backports
  this workflow with its branch added.
- `github/codeql-action` is referenced by its major tag (`v4`), as that action asks, because some of
  its features are server-side flags an old pinned version loses.
- Revisit if the repository cache limit is raised enough to hold a base database per push, or if
  GitHub lets default setup choose when it scans.
