# The DuckDB connector ingests each attached catalog as a database named after its alias

- **Status:** Accepted
- **Revisions:** v1 2026-12-22 (initial)
- **Deciders:** Thierry Lobato
- **Guard:** `ingestion/tests/unit/source/database/duckdb/test_connection.py`, `ingestion/tests/unit/topology/database/test_duckdb.py`, `ingestion/tests/integration/duckdb/test_iceberg_catalog.py`
- **Related:** #41285, #38761, ADR:2026-11-23-duckdb-ingests-one-file-as-one-database-and-reads-query-history-only-from-its-query-log-table (point 2, which this supersedes)

## Context

The connector ingested one database file and left attached catalogs out. DuckDB is often run
with no file to point at: an in-memory database that ATTACHes an Iceberg REST catalog or other
DuckDB files, as dbt-duckdb does. Such a service ingested no tables.

Three facts about DuckDB shaped the design, measured on 1.5 and 2.0. Catalogs are attached to a
database, not to a connection, so every connection after the first finds them there. Only the
current database is reached by `schema.table`, which is how the profiler, the sampler and the data
quality tests name a table. And an Iceberg catalog lists a table before loading its schema:
`duckdb_columns()` holds one placeholder column of type `UNKNOWN` until the table is described,
and never lists the columns of an Iceberg view.

## Decision

1. `attachedCatalogs` lists the catalogs to attach, each with an `alias`, a `catalogType` (`DuckDB` or
   `Iceberg`) and a `path`. The fields are structured; the connection takes no SQL. Every catalog
   is attached `READ_ONLY`, with `ATTACH IF NOT EXISTS` on each new connection.
2. An attached catalog is one OpenMetadata database, named after its alias:
   `<service>.<alias>.<schema>.<table>`. The opened file stays a database as before, so a service
   without `attachedCatalogs` keeps its FQNs. An in-memory database beside attached catalogs is
   not ingested. An alias may not equal the name of the opened database.
3. `database` names the database a connection works on, and the connection declares
   `supportsDatabase`. When it is an alias, the connection makes that catalog current with
   `USE "<alias>".<schema>`: `main` for a DuckDB file, `information_schema` for Iceberg, since a
   bare `USE <alias>` can resolve to a schema of the current catalog. The reflection queries stay
   scoped to `current_database()`, and the profiler reaches the right table through the shared
   per-database connection copy.
4. Iceberg credentials are OAuth2 client credentials. They reach `CREATE SECRET` as bind
   parameters and are never part of a statement's text. Without a client ID the catalog is
   attached with `AUTHORIZATION_TYPE 'none'`.
5. Columns come from `duckdb_columns()`. When it has nothing but the placeholder, the relation is
   described first; a relation it still does not list takes its columns from DESCRIBE.
6. The connector neither installs nor loads extensions. DuckDB's own `autoinstall_known_extensions`
   and `autoload_known_extensions` settings decide, and `connectionOptions` can set them.

## Consequences

A service can catalog what DuckDB reads without a second engine in front of it, and DuckLake or
MotherDuck become further `catalogType` values. Usage and query lineage still read
`main.duckdb_query_log` from the opened database only.

Two same-named tables in different catalogs are told apart only by the connection's `database`:
code that opens a DuckDB connection for one table must set it, as the profiler source does.
Iceberg views and `NOT NULL` on Iceberg columns need DuckDB 2.x; DuckDB exposes no table comment
and no constraints for Iceberg. Reading the columns of an Iceberg table costs one request to the
catalog per table. Renaming an alias renames the database, which creates new entities.
