# A new PR is assigned to one owner: its author, or GitHub's selected code reviewer

- **Status:** Accepted
- **Revisions:** v1 2026-11-04 (initial) · v2 2026-11-12 (team owners resolve through GitHub teams listed in `team-config.yml`) · v3 2026-12-23 (follow GitHub's selected reviewer)
- **Deciders:** Chirag Madlani
- **Guard:** reviewer
- **Related:** #37048, #37131, ADR:2026-10-14-pr-code-never-runs-on-pull-request-target

## Context

PRs sat unmerged because nobody owned driving them through review and CI. Assigning one person per
PR makes the owner visible. GitHub can only assign users with access to the repository, never a
team or an outside contributor.

## Decision

`.github/workflows/pr-auto-assign.yml` runs on `pull_request_target: opened` and
`review_requested`.

- Author has `write` or `admin` permission → the author.
- An external PR is left unassigned on `opened` until GitHub selects an individual reviewer from
  a requested CODEOWNER team. The selected reviewer from the `review_requested` event (or the
  requested-reviewers API when the event has no user) becomes the sole assignee.
- A team-only review request contributes no assignee; the workflow waits for GitHub's individual
  auto-assignment event rather than duplicating GitHub's round-robin algorithm.

## Consequences

The assignee now follows the reviewer GitHub actually selected, so the workflow does not need a
second team roster, a local rotation algorithm, or a `members:read` App token. If GitHub has not
selected an individual reviewer, the external PR remains unassigned until it does.

## Amendment — v2: team owners resolve through GitHub teams

`.github/teams.yml` is removed; it had drifted from the GitHub team rosters. That also ends the
`teams.yml` retention noted in ADR:2026-10-14-pr-code-never-runs-on-pull-request-target v3.

- A team owner `@open-metadata/<slug>` contributes candidates only if `<slug>` is listed under
  `assign.teams` in `.github/team-config.yml`. It then expands to the members of that GitHub team
  (child teams included), read with a `members:read` token from a dedicated GitHub App
  (`GH_MEMBER_READ_ID` / `GH_MEMBER_READ_SECRET`, secrets of the `test` environment, used with
  `deployment: false`). Logins under `assign.exclude` are dropped.
- Any other CODEOWNERS team contributes no candidates. `mergers`, which gates approval of CI
  changes, is deliberately not listed, so external PRs touching workflows go to the individual
  owners on those rules. An allow list keeps a future approval-only team out by default.
- Rotation by PR number, the write-access check, and the heaviest-owner-set rule are unchanged.
  Without the token, a team owner contributes no candidates and the PR can stay unassigned.

## Amendment — v3: use GitHub's selected reviewer

The previous local CODEOWNERS/team-member rotation could disagree with GitHub's team auto-
assignment: GitHub may select one member while the workflow independently rotated to another.
The workflow now treats GitHub's individual `review_requested` event as the source of truth for
external PRs and uses `setAssignees` so the selected reviewer is the only assignee. Internal PRs
continue to assign their write-capable author on `opened`, including PRs with no code-owner
review request.

This contract assumes each GitHub team is configured to select exactly one reviewer. Changing
that setting requires a new assignment policy; the workflow deliberately does not implement
last-event-wins behavior for multiple selected reviewers.

The local `.github/team-config.yml` roster and the members:read App credentials are no longer
needed and are removed.
