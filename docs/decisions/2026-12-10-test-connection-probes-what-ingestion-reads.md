# Test connection probes what ingestion reads, through one shared scope

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial)
- **Deciders:** Ingestion team
- **Guard:** `ingestion/tests/unit/core/connections/test_connection/test_scope.py`
  (`test_the_startup_test_connection_reads_only_what_the_pipeline_keeps`,
  `test_probe_first_fails_on_a_kept_target_it_cannot_read_by_default`,
  `test_probe_first_moves_past_a_refusal_the_connector_lists`),
  `ingestion/tests/unit/source/database/glue/test_connection.py`
- **Related:** ADR:2026-10-27-glue-test-connection-probes-what-ingestion-reads,
  open-metadata/openmetadata-collate#8016, open-metadata/OpenMetadata#32453,
  open-metadata/OpenMetadata#28142

## Context
Each connector chose its test-connection targets on its own: the first database listed, the first
workspace, or the connection's patterns while the run used the pipeline's. A probe that reads a
target the filters exclude can fail on something ingestion never touches, and the startup test then
stops a run that would have succeeded (open-metadata/OpenMetadata#28142). Glue solved this for itself
(ADR:2026-10-27-glue-test-connection-probes-what-ingestion-reads); the rule belongs to every
connector.

## Decision
- A probe picks its targets through `ProbeScope` and `probe_first`
  (`core/connections/test_connection/scope.py`). `ProbeScope` matches with the same `filter_by_*`
  helpers ingestion uses (case-insensitive `re.match`, exclude wins), against fully qualified names
  when `useFqnForFiltering` is set, and never makes a search request to build one.
- Which patterns: during an ingestion run, the pipeline's (`sourceConfig`). `DatabaseServiceSource`
  and `DashboardServiceSource` hand them over through `BaseConnection.scope_to` before the startup
  test. A standalone test, which has no pipeline, uses the connection's own patterns
  (`BaseConnection.probe_scope`).
  This replaces the Glue-only handover through `GlueConnection.scope_to` that
  ADR:2026-10-27-glue-test-connection-probes-what-ingestion-reads described; that record carries
  an amendment saying so.
- `probe_first` probes kept candidates lazily in source order and stops at the first that answers,
  within a scan limit and a probe limit the connector sets. A kept target that cannot be read fails
  the step, unless the connector lists that refusal in `skip_on`, which moves on to the next
  target; when every probed target is refused, the connector reports the failure.
- When no target is pinned and the filters keep none of the visible candidates, the steps that need
  a target pass with a "filters keep nothing" caveat and send no request for one: ingestion would
  read nothing, which is a configuration finding, not a connection failure (Snowflake's
  schema, table, view and stream steps; MongoDB's `GetCollections`).
- Connector-specific mapping stays with the connector (Glue: the catalog ID is the database, table
  names are cut to 128 characters, `databaseName` skips the database filter).

## Consequences
A connector moving onto the scope changes only which targets it probes, never what ingestion reads.
A pinned target (a configured database or schema) keeps each connector's existing behaviour. The
check proves one kept target is readable, not all of them; ingestion still reports a later refused
target per item. Glue's budgets and its "a kept but unreadable database fails" rule are unchanged.
