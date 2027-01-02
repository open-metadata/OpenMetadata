# Databricks usage is counted from table lineage, never from query text

- **Status:** Accepted
- **Revisions:** v1 2026-12-21 (initial)
- **Deciders:** OpenMetadata ingestion maintainers
- **Guard:** `ingestion/tests/unit/source/database/databricks/test_no_query_history.py`, `test_table_usage.py`, `TestNoQueryText` in `test_unity_catalog_lineage.py`
- **Related:** #41182, #41184, #40665

## Context
SQL statement text, masked or not, must not leave the customer's Databricks workspace. The Databricks
and Unity Catalog connectors used to read `statement_text` from `system.query.history` (or a query
log file) for query lineage and usage, and joined it into Unity Catalog native lineage edges.

## Decision
- The Databricks and Unity Catalog connectors never read SQL statement text: not from
  `system.query.history` and not from `queryLogFilePath`. `get_table_query` yields nothing, and
  native lineage edges carry no `sqlQuery`. `filterCondition` and `queryLogFilePath` are ignored.
- Table usage is `COUNT(DISTINCT event_id)` per table and `event_date` over both the source and
  target sides of `system.access.table_lineage`, excluding events whose `created_by` is the
  ingestion principal (`current_user()`). Only those counts leave the workspace. Each day is read
  and published separately.

## Consequences
Usage counts, popularity and percentiles keep working. Query lineage, the Queries tab, join
analysis and query cost are no longer produced for these connectors, and view lineage plus
native table lineage are unaffected. Counts reflect read/write events, not statements, so they are
not comparable with counts from earlier releases. Revisit only if statement text may be read
again; that needs a new record superseding this one.
