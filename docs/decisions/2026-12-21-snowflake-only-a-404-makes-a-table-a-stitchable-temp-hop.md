# Snowflake ACCESS_HISTORY treats a table as a stitchable temp hop only on a 404

- **Status:** Accepted
- **Revisions:** v1 2026-12-21 (initial)
- **Deciders:** ulixius9
- **Guard:** `test_temp_lineage_skips_rows_whose_table_lookup_failed` and
  `test_temp_lineage_skips_rows_whose_table_name_does_not_parse` in
  `ingestion/tests/unit/ingestion/source/database/snowflake/test_snowflake_access_history_lineage.py`
- **Related:** open-metadata/OpenMetadata#41183, ADR:2026-12-21-snowflake-temp-views-are-not-stitched-from-base-objects-accessed

## Context
With `enableTempTableLineage`, the ACCESS_HISTORY path keeps an edge whose end is not in
OpenMetadata in the temp-table lineage graph, and `get_lineage_by_graph` joins `A -> X -> B` into
`A -> B` through every such end. ACCESS_HISTORY does not mark which tables are temporary, so
"not in OpenMetadata" is the only signal. The table lookup used to swallow every failure (a 5xx, a
timeout) as a miss and cache it for the run. Under stitching, a real table that failed to resolve
would become a pass-through and invent an `A -> B` edge that skips it.

## Decision
On the ACCESS_HISTORY path a table counts as absent from OpenMetadata, and so as a stitchable hop,
only when `get_by_name` returns None (a 404). Any other lookup failure raises, fails that row, and
is never cached as a miss. A name that does not parse as `DB.SCHEMA.TABLE` was never looked up and
never enters the graph. COPY_HISTORY and semantic-view lookups keep skipping on failure, but do not
cache it as a miss either.

## Consequences
A flaky OpenMetadata server costs lineage rows (counted as failed in the run summary) rather than
producing wrong edges. Revisit if ACCESS_HISTORY ever exposes whether an object is temporary, which
would make the lookup result irrelevant to stitching.
