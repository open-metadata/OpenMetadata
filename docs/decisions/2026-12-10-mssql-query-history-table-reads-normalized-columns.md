# The MSSQL query history table is a connection field that reads normalized query-log columns

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial)
- **Deciders:** ingestion maintainers
- **Guard:** `ingestion/tests/unit/topology/database/test_mssql.py` (`test_query_history_table_*`)
- **Related:** #40260, #40262

## Context

MSSQL lineage and usage read query history from Query Store or the plan-cache DMVs. On large
instances that read can be too slow or too broad, and DBAs want to hand us a tuned or pre-filtered
history instead. MySQL, Trino, Databricks and ClickZetta already take a connection-level
`queryHistoryTable`, but each one names the database's own log and maps its native columns. SQL
Server has no single native log table, so there are no native columns to map. A pipeline-level
option for every connector was tried in #40262 and reverted. The request was MSSQL only, and one
contract shared by every connector would have to stay append-only.

## Decision

- `queryHistoryTable` is an optional field on `mssqlConnection.json`, with no default. It names a
  table or view that exposes the columns the built-in MSSQL query aliases to: `database_name`,
  `query_text`, `start_time`, `end_time`, `duration`, `schema_name`, `query_type`, `user_name` and
  `aborted`. A view supplies NULL for any column it does not have.
- When it is set, it replaces Query Store and the DMVs for the lineage and usage query log only.
  It is read once through the service connection, even on ingest-all-databases runs, and Query
  Store is not probed.
- Stored-procedure lineage keeps its own per-database Query Store or DMV read. The table never
  replaces it.
- Test Connection's GetQueries step selects the same nine columns, so a view that is missing a
  column fails there rather than in the run.

## Consequences

DBAs own the expensive part as a view, and the existing lineage and usage filters still apply.
Unlike the other connectors' `queryHistoryTable`, this one does not take a native log, so their
UI help and this field's help differ on purpose. Renaming or dropping a column breaks every
user's view, so treat the column list as append-only. Extending the option to another connector
with no native log table should reuse this column list.
