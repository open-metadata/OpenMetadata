# Test connection probes the first target the run's filters keep

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial)
- **Deciders:** Ingestion team
- **Guard:** `ingestion/tests/unit/core/connections/test_connection/test_scope.py`
  (`test_the_startup_test_connection_reads_only_what_the_pipeline_keeps`),
  `ingestion/tests/unit/core/connections/test_connection/test_database_checks.py`
  (`test_auto_select_picks_the_first_schema_the_filters_keep`,
  `test_a_filter_that_keeps_no_schema_is_a_caveat_and_reads_no_schema`,
  `test_the_legacy_schema_helper_reads_the_first_schema_the_connection_keeps`),
  `ingestion/tests/unit/source/database/glue/test_connection.py`
- **Related:** ADR:2026-10-27-glue-test-connection-probes-what-ingestion-reads,
  open-metadata/openmetadata-collate#8016, open-metadata/OpenMetadata#32453,
  open-metadata/OpenMetadata#28142

## Context
Test connection steps read whatever target the server lists first: the first non-system schema,
the first database, the first workspace. A target the filters exclude can refuse access, and the
startup test then stops a run that would never have read it (open-metadata/OpenMetadata#28142).
Glue fixed this for itself (ADR:2026-10-27-glue-test-connection-probes-what-ingestion-reads). This is
a bug fix in the existing steps, not a new probing framework; a shared filtering model is separate
work.

## Decision
- A step keeps its existing shape and changes only how it picks a target: a configured target
  (`databaseSchema`, `database`, …) wins and bypasses the filter as it does in ingestion; otherwise
  the first candidate, in the order the connector lists them, that the filters keep.
- Which filters: during an ingestion run, the pipeline's (`sourceConfig`), handed to the connection
  through `BaseConnection.scope_to` by `DatabaseServiceSource` and `DashboardServiceSource` before the
  startup test. A standalone test, and the legacy `test_connection_db_schema_sources` path (which only
  has the connection), use the connection's own patterns.
- `ProbeScope` (`core/connections/test_connection/scope.py`) is the one shared matcher: the same
  `filter_by_*` helpers ingestion uses, against the fully qualified name when `useFqnForFiltering`
  is set, without a search request.
- When the filters keep no candidate, the step reads nothing and passes with a "filters keep
  nothing" caveat: ingestion would read nothing, which is a configuration finding, not a connection
  failure.
- The chosen target is read once. If it refuses access the step fails: the filters say ingestion
  would read it. There is no retry over further candidates.

## Consequences
The check proves one kept target is readable, not all of them; ingestion still reports a later
refused target per item. Connectors on the legacy path see the pipeline's filters only once they move
onto `checks()`. Glue keeps its own paging and budgets.
