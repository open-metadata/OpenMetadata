# A Looker run that could not clone every repository deletes no data models

- **Status:** Accepted
- **Revisions:** v1 2026-12-07 (initial)
- **Deciders:** ulixius9
- **Guard:** `ingestion/tests/unit/ingestion/source/dashboard/looker/test_looker.py` (`test_a_repository_that_fails_to_clone_deletes_no_data_model`)
- **Related:** ADR:2026-10-30-an-empty-seen-set-deletes-the-scope-only-when-the-connector-confirms-its-listing, ADR:2026-11-25-an-ssrs-run-that-could-not-read-every-report-deletes-nothing-stale

## Context
Looker LookML views reach the seen-set only through the repositories in `gitCredentials`: a view
is parsed from a cloned repository or not at all. `_clone_repo` logs a failed clone (a renamed
repository, a token without access, an expired token) and the run carries on, so every view of
that repository goes unseen while the explores, read from the Looker API, are still seen. The
seen-set is therefore non-empty, and `deleteStale` soft-deleted every view of the missing
repository. `markDeletedDataModels` defaults to true.

## Decision
- A configured repository that fails to clone marks the data model listing failed and records a
  failure in the run's status. That run deletes no stale data model, explores included.
- A repository that is already on disk counts as cloned, and a `localRepositoryPath` is never
  cloned, so neither blocks deletion.

## Consequences
A data model removed from Looker stays in the catalog until the next run whose clones all
succeed. A repository that keeps failing to clone blocks data model deletion for the whole
service until its name or access is fixed; each run reports that repository as a failure. Dashboards
and charts are unaffected: they come from the Looker API, not from the repositories. A manifest
`remote_dependency` is not covered: `lkml` parses it as `remote_dependencies`, which
`LookMLManifest` does not read, so it is never cloned today.
