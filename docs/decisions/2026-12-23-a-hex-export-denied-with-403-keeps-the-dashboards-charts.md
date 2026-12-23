# A Hex export denied with 403 keeps the dashboard's charts; only a 404 means no components

- **Status:** Accepted
- **Revisions:** v1 2026-12-23 (initial)
- **Deciders:** Hex connector maintainers (review of #41550)
- **Guard:** `ingestion/tests/unit/topology/dashboard/test_hex_unread_is_not_gone.py`
  (`test_a_denied_export_keeps_the_stored_charts_and_fails_the_run_once`, `test_a_project_without_an_export_has_no_charts`),
  `test_hex_components_runs_usage.py` (`test_a_token_that_may_not_export_is_denied_not_empty`)
- **Related:** #41548, ADR:2026-10-30-an-empty-seen-set-deletes-the-scope-only-when-the-connector-confirms-its-listing

## Context
Only the project export names the components a Hex project imports, which become the dashboard's
charts. The client read a 403 and a 404 on the export alike as "the project imports no
components", so a token without export permission sent every dashboard with no charts: the
server unlinked them and the stale-chart pass soft-deleted them, and the run reported success.

## Decision
- A **403** on the export means the components are unread, not absent. `get_component_ids` raises
  `HexAccessDeniedError`, and the chart stage takes the path of a failed export: the dashboard keeps
  the charts it already has, or is left as stored when those can't be read. Nothing is deleted or
  unlinked.
- The run records **one** `Hex project export` failure saying the token lacks export permission;
  later denied projects in the same run are logged at DEBUG.
- A **404** still means the project has no export and imports no components.
- The export is still requested for each project: Hex may grant export per project, so one denial
  doesn't prove the next.

## Consequences
A token without export permission makes every run Partial Success or Failed until the permission
is granted, and new components are not added as charts meanwhile; stored charts stay linked. A
project that loses its export for good (404) drops its charts, as before. Revisit if Hex starts
answering 404 for a permission problem, which would make a 404 ambiguous too.
