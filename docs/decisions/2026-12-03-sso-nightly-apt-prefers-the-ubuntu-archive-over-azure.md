# SSO nightly apt prefers the Ubuntu archive over Azure and installs Playwright deps from cache

- **Status:** Accepted
- **Revisions:** v1 2026-12-03 (initial)
- **Deciders:** Rohit0301
- **Guard:** reviewer
- **Related:** #39616; run 47024555735; `populate-playwright-caches.yml` header (cache-writer rationale)

## Context
GitHub-hosted Ubuntu runners resolve apt through `mirror+file:/etc/apt/apt-mirrors.txt`, which lists
Azure's mirror first. On 2026-12-03 the Azure mirror throttled to ~60 KB/s without failing, and the
`keycloak-oidc-confidential` SSO leg spent its remaining budget inside
`playwright install --with-deps` and hit the 45-min job timeout. apt only moves to the next mirror on
an error, so a slow-but-alive mirror is never abandoned.

## Decision
In `playwright-sso-login-nightly.yml`:

1. `/etc/apt/apt-mirrors.txt` is rewritten to `archive.ubuntu.com` (priority 1), Azure (2),
   `security.ubuntu.com` (3). The reordering is what avoids a slow Azure mirror.
2. apt gets `Acquire::Retries "3"` and `Acquire::http(s)::Timeout "20"`. The timeout only fires on a
   connection that goes fully idle; it turns a hung mirror into an error so the list fails over. It
   does **not** catch a mirror that is slow but still sending data.
3. Chromium and its apt deps are restored from the main-scoped caches written by
   `populate-playwright-caches.yml`; `install-deps` runs only on an apt cache miss, under
   `timeout 8m` with one retry.

Scope is the SSO nightly only. `reusable-playwright-e2e.yml` already relies on the same caches and
keeps the runner's default mirror order; adopting (1)–(2) there is a separate decision.

## Consequences
On a cache hit the job never touches an apt mirror for Playwright. On a miss, a bad mirror costs at
most ~16 min instead of the whole job. The cache keys and apt package list must stay identical across
`populate-playwright-caches.yml`, `reusable-playwright-e2e.yml` and this workflow. Revisit if the
official archive proves slower than Azure from runners, or if GitHub changes the runner's mirror
mechanism (the step no-ops when `/etc/apt/apt-mirrors.txt` is absent).
