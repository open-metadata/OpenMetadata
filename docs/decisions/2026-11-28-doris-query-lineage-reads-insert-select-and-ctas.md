# Doris query lineage reads the `INSERT ... SELECT` and `CREATE TABLE ... AS SELECT` statements of `__internal_schema.audit_log`

- **Status:** Accepted
- **Revisions:** v1 2026-11-28 (initial)
- **Deciders:** Ingestion maintainers
- **Guard:** `test_lineage_reads_insert_select_and_ctas`, `test_ddl_without_query_lineage_is_not_read`, `test_clauses_the_parser_cannot_read_are_rewritten`, `test_doris_write_statements_parse_into_table_lineage` and `test_view_lineage_alone_does_not_probe_the_query_log` in `ingestion/tests/unit/source/database/doris/test_doris_query_lineage.py`; `test_query_lineage_resolves_the_internal_catalog_of_the_query_log` in `ingestion/tests/unit/source/database/doris/test_doris_view_lineage.py`
- **Related:** issue #37546, issue #37537, ADR:2026-11-20-doris-usage-reads-the-audit-log-in-doris-time, ADR:2026-11-13-doris-internal-catalog-names-the-service-database

## Context

Query lineage parses the statements of a query log. Doris records every statement in
`__internal_schema.audit_log`, which the usage source already reads with the time window, the state
and the exclusions of the record above. `stmt_type` is `INSERT` for `INSERT INTO` and
`INSERT OVERWRITE`, and `CREATE` for `CREATE TABLE ... AS SELECT`, `CREATE VIEW` and
`CREATE MATERIALIZED VIEW`. The DDL of a view or materialized view matches the text of a
`CREATE TABLE ... AS SELECT` when its name, a property or a comment holds `table`.
`is_internal` does not tell the statements of users apart: Doris marks a session internal for good
once it runs `SHOW TABLE STATUS`. Statistics collection writes its results with `INSERT`, from an
internal session whose database is `__internal_schema`; partition statistics are an
`INSERT ... SELECT`. The refresh of a materialized view is logged as an `INSERT` whose statement
describes the task. Between its table and its query an `INSERT` can name a branch of the table, name
its load and carry hints in brackets, `INSERT INTO t@branch(b) WITH LABEL l (a) [shuffle] SELECT ...`,
and write partitions as `TEMPORARY PARTITION (tp1)`, `PARTITIONS (p1, p2)` or `PARTITION p1`: SqlGlot
fails on these under the MySQL dialect Doris maps to, and SqlFluff then reads no source or no target
table. `PARTITION (p1)`, `PARTITION (*)` and a static `PARTITION (dt = '...')` parse. A CTE can lead the
`INSERT`, `WITH c AS (...) INSERT INTO t ...`, and a `CREATE TABLE ... SELECT` can leave out `AS`.

## Decision

- Query lineage reads the statement of the usage source with its own filters: `stmt_type` `INSERT` or
  `CREATE`, and the text of an `INSERT ... SELECT`, an `INSERT OVERWRITE ... SELECT` or a
  `CREATE TABLE ... [AS] SELECT`. It does not filter on `is_internal`; it leaves out the internal
  statements run in `__internal_schema`, which are statistics collection.
- The DDL of views and materialized views is not read: view lineage takes their lineage from their
  current definitions. Nor is `CREATE TABLE ... LIKE`, which copies no rows; it matches the text of a
  `CREATE TABLE ... SELECT` when a name holds `select`. The source drops a statement that starts,
  after any comments, with `CREATE [OR REPLACE] VIEW`, `CREATE MATERIALIZED VIEW` or
  `CREATE TABLE <name> LIKE`. It steps over the comments, nested block comments included, with the
  query-header code's `executable_start`, in one pass.
- `CREATE JOB ... DO INSERT INTO ... SELECT` is read: Doris does not audit the runs of a scheduled
  insert job, so its definition is the only trace of the flow it runs.
- Before parsing, the clauses of the `INSERT` that the parser cannot read are rewritten, and the
  lineage stores the statement as rewritten. The label of the load and the hints are dropped; the branch
  and `TEMPORARY` stay as comments; the partitions are written as `PARTITION (...)`, so that the stored
  statement still reads as a write to them and not to the whole table. The clauses are looked for only
  in the `INSERT` itself, after any comments and after a CTE that leads it. That CTE moves in front of
  the query, `INSERT INTO t WITH c AS (...) SELECT ...`, where SqlGlot follows the columns through it;
  the query and a `CREATE TABLE ... AS SELECT` are left as written.
- View lineage alone does not probe the query log in `prepare()` or record a warning about it; the
  connection test still runs its `GetQueries` step.

## Consequences

Query lineage needs the grant usage needs, `SELECT_PRIV` on the table. An `INSERT` without a column
list links only the selected columns named like the columns of the target. A table function such as
`s3()` reads as a table of that name, and Doris masks its properties in the audit log: for an
`INSERT ... SELECT` already, for a `CREATE TABLE ... AS SELECT` and a function in a CTE or a subquery
from apache/doris#71116 on. Loads that differ only by label are stored as one query. `UPDATE ... FROM` and `MERGE INTO`, which also write a table from a query, are not
read: this change covers the statements issue #37546 names. Revisit if Doris records the table a
statement writes, or stops keeping a session internal.
