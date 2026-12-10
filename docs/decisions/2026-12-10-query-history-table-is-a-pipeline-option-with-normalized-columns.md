# A query history table is a lineage and usage pipeline option that reads normalized columns

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial)
- **Deciders:** ingestion maintainers
- **Guard:** `ingestion/tests/unit/topology/database/test_query_history_table.py`
- **Related:** #40260

## Context

Lineage and usage read query history from each connector's built-in source: system tables,
plan-cache DMVs, Query Store and so on. On large instances that read can be too slow or too broad
for the DBAs who own the database, and they want to hand us a tuned or pre-filtered history
instead. A few connectors (MySQL, Trino, Databricks, ClickZetta) already take a connection-level
`queryHistoryTable`, but there it names the database's own log and the connector maps its native
columns, so each new connector would need the same field and its own mapping again. Accepting
free-form SQL was also considered and rejected: every row still has to reach the same parsing
code, and a view gives DBAs the same freedom.

## Decision

- `queryHistoryTable` lives on the database lineage and usage pipeline configs
  (`databaseServiceQueryLineagePipeline.json`, `databaseServiceQueryUsagePipeline.json`). When set,
  `QueryParserSource` reads that table or view through the service connection instead of the
  connector's built-in query history. `queryLogFilePath` still takes precedence over it.
- The table carries normalized columns, matched case-insensitively. `query_text` and
  `start_time` are required. `database_name`, `schema_name`, `user_name`, `end_time`, `duration`,
  `query_type`, `aborted` and `cost` are optional. These are the names the built-in queries already
  alias to.
- The read is built with SQLAlchemy (`select * ... where start_time >= :start and start_time <
  :end order by start_time desc limit resultLimit`), so every dialect renders its own LIMIT or TOP
  and binds the window. `filterCondition` is ANDed in parenthesised, so it cannot widen the window.
- A table that cannot be read is recorded as a failure of the run, not as a warning: the name is
  typed by a user, so a typo must not pass as a run that found no queries.
- Connectors that iterate databases for their built-in log (Postgres, Vertica) read the table
  once. Snowflake lineage skips ACCESS_HISTORY when the option is set. A pipeline-level table wins
  over a connection-level `queryHistoryTable`.

## Consequences

One option covers every SQL connector, and DBAs own the expensive part as a view. A user who
points it at a native log (for example `mysql.general_log`) gets a failed run, because that log
does not carry the normalized columns. The connection-level option is the right place for that.
Sources that build lineage without a query log (Unity Catalog system lineage, Dremio without a SQL
engine) ignore it. Renaming or dropping one of the column names breaks every user's view, so
treat them as append-only.
