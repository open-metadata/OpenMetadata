# Doris query lineage reads the statements of `__internal_schema.audit_log` that write a table from a query

- **Status:** Accepted
- **Revisions:** v1 2026-11-28 (initial)
- **Deciders:** Ingestion maintainers
- **Guard:** `test_lineage_reads_the_statements_that_write_a_table_from_a_query`, `test_ddl_of_views_and_materialized_views_is_not_read`, `test_load_label_is_removed_before_parsing`, `test_doris_write_statements_parse_into_table_lineage` and `test_view_lineage_alone_does_not_read_the_query_log` in `ingestion/tests/unit/source/database/doris/test_doris_query_lineage.py`; `test_query_lineage_resolves_the_internal_catalog_of_the_query_log` in `ingestion/tests/unit/source/database/doris/test_doris_view_lineage.py`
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
describes the task. A load can name its transaction,
`INSERT INTO t WITH LABEL l SELECT ...`: SqlGlot fails on the label under the MySQL dialect Doris maps
to, and SqlFluff then reads no source table.

## Decision

- Query lineage reads the statement of the usage source with its own filters: `stmt_type` `INSERT` or
  `CREATE`, and the text of an `INSERT ... SELECT`, an `INSERT OVERWRITE ... SELECT` or a
  `CREATE TABLE ... AS SELECT`. It does not filter on `is_internal`; it leaves out the internal
  statements run in `__internal_schema`, which are statistics collection.
- The DDL of views and materialized views is not read: view lineage takes their lineage from their
  current definitions. The source drops a statement that starts, after any comments, with
  `CREATE [OR REPLACE] VIEW` or `CREATE MATERIALIZED VIEW`.
- The label of a load is removed before parsing, so the lineage stores the statement without it.
- View lineage alone does not read the query log.

## Consequences

Query lineage needs the grant usage needs, `SELECT_PRIV` on the table. An `INSERT` without a column
list links only the selected columns named like the columns of the target. A table function such as
`s3()` reads as a table of that name. Revisit if Doris records the table a statement writes, or stops
keeping a session internal.
