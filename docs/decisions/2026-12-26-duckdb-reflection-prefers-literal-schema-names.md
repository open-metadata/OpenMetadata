# DuckDB reflection matches literal schemas before removing a database qualifier

- **Status:** Accepted
- **Revisions:** v1 2026-12-26 (initial)
- **Deciders:** DuckDB connector contributors
- **Guard:** `test_reflection_accepts_configured_database_alias` in `ingestion/tests/unit/source/database/duckdb/test_connection.py` and `test_dotted_schema_reflects_its_own_tables_and_columns` in `ingestion/tests/unit/topology/database/test_duckdb.py`
- **Related:** #41765, #41766, ADR:2026-11-23-duckdb-ingests-one-file-as-one-database-and-reads-query-history-only-from-its-query-log-table

## Context

DuckDB allows dots in schema names. A lookup of `raw.events` can therefore refer to a literal schema or a qualified name. OpenMetadata also supports `databaseName`, an alias that can differ from the DuckDB catalog name. Splitting on the last dot loses part of a literal schema name. Accepting only the physical catalog as a qualifier loses lookups such as `reporting.main` when `reporting` is the configured alias.

## Decision

1. For a name containing dots, prefer an exact schema match in the current DuckDB catalog.
2. Otherwise, remove a leading qualifier only when it matches the current catalog or the connection's configured `databaseName`. If both match, remove the longer one. Preserve the entire schema name after that qualifier, including any dots.
3. Resolve relations, columns, and constraints in the current catalog. A qualifier never switches catalogs. Leave a name with no recognized qualifier intact.

## Consequences

A literal `raw.events` stays distinct from `events`. A qualifier can use either the physical catalog or the OpenMetadata alias, including an alias that contains a dot. The alias belongs to the connection's engine, so different connections can use different names for the same file. Resolving a dotted name adds one lookup. Plain schema names keep their existing path.
