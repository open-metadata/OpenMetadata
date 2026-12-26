# Omni SQL tiles link a warehouse table only when every eligible db service prefix agrees on it

- **Status:** Accepted
- **Revisions:** v1 2026-12-07 (initial)
- **Deciders:** Omni connector contributors, ingestion reviewers
- **Guard:** `ingestion/tests/unit/topology/dashboard/test_omni.py` (`test_sql_tile_tables_*`, `test_sql_tile_lineage_*`, `test_lineage_reports_an_incomplete_sql_resolution_and_keeps_existing_edges_on_override`, `test_lineage_ignores_blank_and_wildcard_only_db_service_prefixes`)
- **Related:** #38498, #38500

## Context
Omni tiles written in raw SQL name warehouse tables directly, with no connection binding that says which
database service they read. The same `schema.table` often exists in several services (prod, staging, a
replica), and the dashboard topology calls `yield_dashboard_lineage_details` once per `dbServicePrefixes`
entry, so a per-call lookup either guesses or draws one edge per service. Catalog searches can also be
truncated or fail, and an `overrideLineage` run deletes the stored edges of every dashboard it writes.

## Decision
- Only `dbServicePrefixes` entries whose every part is non-blank and free of search wildcards (`*`, `?`) are
  used for SQL-tile table lineage. A table reference carrying a search wildcard is never searched.
  With none left, SQL tiles get lineage from the Omni views they reference only.
- Omni dashboard lineage is computed once per document, on the first configured prefix's call, across every
  usable prefix.
- A prefix is eligible for a table reference when its database, schema and table filters admit it. A
  reference is linked only when every eligible prefix was checked (its service found and read, its dialect's parse
  produced the reference, its search answered completely) and together they hold exactly one table.
  Several matches skip the reference, even when another eligible prefix could not answer: more results cannot
  make an ambiguous name unique.
- Each prefix's table search asks for at most 11 candidates (`OMNI_SQL_TABLE_CANDIDATES` + 1). Two or more
  candidates settle the reference as ambiguous. Zero or one candidate counts as a complete answer only when
  the search reports an exact total equal to the hits returned. The dialect of at most 100 database services
  is cached per run (`OMNI_SQL_DIALECT_CACHE_SIZE`); a missing service is cached as missing and warned about
  once, a lookup that raises is not cached.
- A reference that an eligible prefix could not check is unresolved. The document then yields a
  `StackTraceError`; with `overrideLineage` on it yields no lineage at all, so its stored edges stay.
- Tile SQL reaches the lineage parser as written, with only `${...}` references replaced by a placeholder
  name, so table references keep their exact spelling. The parser logs no query text
  (ADR:2026-12-21-lineage-parser-diagnostics-carry-the-query-hash-not-its-text). Omni's own messages name the
  document, the tile, the query hash, the dialect and a failure category.
- Every name part placed in a table search is escaped, so a configured or parsed name matches only itself; a
  database the prefix and the SQL leave unspecified stays a `*` wildcard.
- `${...}` references are read after stripping comments by the tile's dialect, the first usable prefix's
  service dialect. Strings and quoted identifiers are kept whole, so a comment marker inside one is not a
  comment: `'...'` everywhere, `"..."` as a string in MySQL, MariaDB, BigQuery, Databricks, Hive, Spark SQL and
  StarRocks, backticks where the dialect quotes with them, `$$`/`$tag$` bodies in PostgreSQL, Redshift and
  Snowflake, `E'...'` escape strings and nested `/* */` in PostgreSQL, and `'''...'''`/`"""..."""` in BigQuery.
  `//` is a comment in Snowflake and `#` in MySQL, MariaDB, BigQuery and StarRocks. When the dialect is unknown,
  `--`, `/* */` and `//` are comments, backticks quote, and `#` is kept as SQL, since it is valid SQL in other
  dialects (temporary tables, the PostgreSQL XOR operator) while `//` outside a string is not.

## Consequences
A table that also exists in an unchecked or failing service gets no edge until that service answers, and a
tile that keeps failing to resolve keeps its dashboard's previous lineage on override runs. Revisit when Omni
exposes a verified connection-to-service binding, which would replace prefix-wide uniqueness.
