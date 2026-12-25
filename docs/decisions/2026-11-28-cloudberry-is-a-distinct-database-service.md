# Cloudberry has a distinct database service type and catalog adapter

- **Status:** Accepted
- **Revisions:** v1 2026-11-28 (initial); v2 2026-12-07 (catalog existence, database selection, and TLS failures); v3 2026-12-08 (compression read isolation); v4 2026-12-10 (schema inventory completeness and TLS prevalidation)
- **Deciders:** gpby
- **Guard:** `ingestion/tests/unit/source/database/cloudberry/test_connection.py`, `ingestion/tests/integration/cloudberry/test_catalog.py`, `test_profiler.py`, and `test_data_quality.py` in the same integration directory; cross-language registration is guarded by reviewer
- **Related:** [#38743](https://github.com/open-metadata/OpenMetadata/issues/38743), [PR #38744](https://github.com/open-metadata/OpenMetadata/pull/38744)

## Context

Apache Cloudberry shares the PostgreSQL connection protocol and Greenplum's MPP architecture,
but neither existing connector describes its catalog correctly. The tested Cloudberry 2.1.0
deployment reports PostgreSQL 14.4. Cloudberry's stable 2.x branch uses PostgreSQL 14.x, as
documented in its [kernel version overview](https://cloudberry.apache.org/docs/introduction/cbdb-vs-gp-features/).

The existing Greenplum connector retains catalog assumptions from Greenplum 6, whose PostgreSQL
base is 9.4, alongside older-version compatibility handling. In particular:

| Area | Existing connector behavior | Cloudberry requirement |
| --- | --- | --- |
| Partition discovery | Greenplum's `GREENPLUM_GET_TABLE_NAMES` joins `pg_catalog.pg_partition_rule`; `GREENPLUM_PARTITION_DETAILS` reads `pg_catalog.pg_partition`. | Both catalogs are absent. Read `pg_partitioned_table.partattrs` and `partstrat`; use `pg_class.relispartition` to exclude child partitions. |
| External tables | PostgreSQL maps `pg_class.relkind = 'f'` to a foreign table. | Cloudberry also represents external tables through the `gp_exttable_fdw` foreign data wrapper. Inspect the FDW catalogs to distinguish external tables from other foreign tables. |
| Physical metadata | PostgreSQL has neither `gp_distribution_policy` nor the append-optimized storage catalog. | Read distribution columns from `gp_distribution_policy` and AO compression defaults from `pg_appendonly`; identify heap and AO access methods through `pg_am`. |
| System schemas | PostgreSQL connection checks exclude PostgreSQL system schemas. | Also exclude `gp_toolkit`, `pg_aoseg`, and `pg_bitmapindex`; the metadata scan skips internal `pg_*` schemas. |

The legacy partition queries live in
[`greenplum/queries.py`](../../ingestion/src/metadata/ingestion/source/database/greenplum/queries.py)
and are called by
[`GreenplumSource`](../../ingestion/src/metadata/ingestion/source/database/greenplum/metadata.py).
Cloudberry explicitly documents the removal of `pg_partition`, `pg_partition_rule`,
`pg_partitions`, and related catalogs in its
[migration incompatibilities](https://cloudberry.apache.org/docs/sys-admin/migration-and-upgrade/backward-incompatible-changes-from-greenplum-6/).
Selecting Greenplum for Cloudberry therefore fails during catalog discovery, rather than merely
losing optional partition details. Selecting PostgreSQL can read modern partitions, but misses
the Cloudberry external-table distinction and MPP physical metadata.

## Decision

Register `Cloudberry` as a distinct `DatabaseServiceType` with its own connection schema and
service specification. Java connection conversion, Python source discovery, and UI registration
must use the same service identity.

- Always use the `postgresql+psycopg2` connection scheme and password authentication exposed by
  the Cloudberry connection schema. Reuse the common SQLAlchemy builders, PostgreSQL TLS handling,
  and `PostgresChecks`, extended with the Cloudberry system schemas above. Build the URL with a
  literal database name and make the selected database authoritative over connection options and
  arguments. The connection owner configures TLS before exposing an engine; certificate or key
  setup failures propagate to metadata, profiler, sampler, and Data Quality callers.
- Keep Cloudberry catalog SQL in
  [`cloudberry/metadata.py`](../../ingestion/src/metadata/ingestion/source/database/cloudberry/metadata.py).
  Reuse `CommonDbSourceService` and the shared PostgreSQL relation mappings and materialized-view
  support. Do not route Cloudberry through the legacy Greenplum partition queries or add
  Cloudberry branches to the generic PostgreSQL connector.
- Determine database existence from the catalog independently of `CONNECT` permissions; only
  connectable databases are scanned. Register a discovered table before reading its physical
  metadata so a failed lookup cannot make cleanup treat an existing table as deleted. For
  partition keys containing expressions, preserve the partitioned table type and omit key details
  rather than publishing an incomplete column list.
- Use the `POSTGRES` lineage dialect and PostgreSQL-qualified view definitions. Reuse the shared
  SQLAlchemy profiler, sampler, and `SQATestSuiteInterface` for Data Quality. Resolve the database
  from each tested table, including when the connection ingests multiple databases. View lineage
  does not imply database query-log ingestion.
- Store distribution columns as one `DIST_KEY` table constraint, preserving composite-key order.
  Random and replicated tables have no distribution-key constraint. Store supported heap/AO
  compression metadata in the standard `compressionEnabled`, `compressionCodec`, and
  `compressionStrategy` fields. Flush pending table creation before applying compression PATCHes,
  because `CreateTableRequest` does not expose those fields. Run this step in
  `databaseSchema.post_process` on the main thread after all schema workers finish, and limit it
  to the schemas scanned in the current database so the barrier completes before reading tables
  to patch, including when `threads > 1`.
  Report compression failures per table or schema and continue with the remaining entities.

## Consequences

Users can select Cloudberry explicitly, while PostgreSQL connection, type-mapping, lineage, and
profiling code remains shared. The connector owns the catalog differences without changing
Greenplum's legacy behavior. Changes to Cloudberry catalog compatibility require real-database
tests, rather than assuming PostgreSQL wire compatibility implies catalog compatibility.

This connector adds no custom properties. Storage orientation and the distinction between random
and replicated distribution are not persisted. Compression describes table defaults, not
per-column encoding overrides. Cloudberry ZSTD levels above 9 are omitted from `compressionLevel`
because the standard OpenMetadata field permits only 1-9; they are not clamped or mislabeled.

## Amendment v3 — compression read isolation

Read compression rows for one schema using a scoped SQLAlchemy connection, materialize them,
and release the connection before making OpenMetadata HTTP requests. Closing the connection
rolls back a failed catalog query, so the next schema can still be read when the connection
uses a transaction rather than the default `AUTOCOMMIT`. The catalog integration test induces
a real SQL error and checks continuation under both `AUTOCOMMIT` and `READ COMMITTED`.

## Amendment v4 — schema inventory completeness and TLS prevalidation

Only schemas whose table, view, and materialized-view listings all completed in this run may
participate in stale-table cleanup. Track completion per source instance and schema FQN so
inventory from another schema or database cannot authorize deletion after a listing failure.
Because all these relation types share the `Table` deletion scope, disabling `includeTables`
or `includeViews` also disables stale-table cleanup. Propagate materialized-view listing errors
rather than treating a failed listing as empty.

If extraction emitted no table request, a missing table during compression is already explained
by the extraction failure. Preserve the missing-table diagnostic when a request was emitted.

Validate the requested Cloudberry SSL mode and required CA before materializing any certificate
or key. Perform this check in the Cloudberry SSL dispatch path, which is also used directly by
metadata-source initialization, before the connection owner is constructed.
