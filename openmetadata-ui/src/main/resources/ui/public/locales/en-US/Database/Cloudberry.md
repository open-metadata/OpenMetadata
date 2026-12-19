# Cloudberry

Ingest Apache Cloudberry tables, partitions, views, and materialized views. Run a lineage workflow after metadata ingestion to build lineage from view definitions.

Metadata ingestion also collects distribution key columns as `DIST_KEY` table constraints, preserving the order of composite keys. Random and replicated distribution have no key columns.

For heap and append-optimized tables, ingestion updates the standard table compression fields. Append-optimized table defaults provide the codec and manual compression strategy. Compression levels are included only when they fit OpenMetadata's range of 1-9; Cloudberry ZSTD levels 10-19 are omitted. Per-column encoding overrides, storage orientation, and distribution policy are not collected.

Run the Profiler Agent after metadata ingestion to collect table and column statistics. Query usage and lineage from database query logs are not supported.

## Requirements

Use a login role with `CONNECT` on each target database, `USAGE` on the schemas, and `SELECT` on the relations to catalog or profile. Superuser privileges are not required.

For an existing role named `om_reader`, run the following as the database owner or an administrator, then connect to `analytics` before applying the schema grants:

```sql
GRANT CONNECT ON DATABASE analytics TO om_reader;
```

```sql
GRANT USAGE ON SCHEMA warehouse TO om_reader;
GRANT SELECT ON ALL TABLES IN SCHEMA warehouse TO om_reader;
```

Repeat the grants for each database and schema in scope. Grant access to future tables using the object owner's default privileges. Profiling reads table data; external and foreign tables also require their backing data source to be available.

## Connection Details

$$section
### Host and Port $(id="hostPort")

Apache Cloudberry coordinator address and port, for example `cloudberry.example.com:5432`. This address must be reachable from the ingestion runtime. In Docker, use a hostname and port reachable from the ingestion container.
$$

$$section
### Database $(id="database")

Required initial database to connect to, for example `analytics`. By default, only this database is scanned. Enable Ingest All Databases to discover other databases the ingestion role can connect to; database filters then narrow that set.
$$

$$section
### Username $(id="username")

Login role used for metadata ingestion and profiling, for example `om_reader`. Give this role access to the databases, schemas, and tables in scope.
$$

$$section
### Password $(id="password")

Password for the ingestion role. Cloudberry uses password authentication; IAM authentication is not exposed by this connector.
$$

$$section
### SSL Mode $(id="sslMode")

Select the TLS mode: `disable`, `allow`, `prefer`, `require`, `verify-ca`, or `verify-full`. `require` requires encryption. `verify-ca` also validates the server certificate; `verify-full` additionally verifies its hostname. Provide the CA certificate in SSL Config when certificate validation is required.
$$

$$section
### SSL Config $(id="sslConfig")

Provide the PEM-encoded CA certificate in CA Certificate for server certificate validation. Use certificate contents, not a path on your workstation. With `verify-full`, Host and Port must use a hostname matching the server certificate.
$$

$$section
### CA Certificate $(id="caCertificate")

Upload or paste the PEM-encoded certificate of the authority that signed the Cloudberry server certificate. The ingestion runtime uses it to validate the server with `verify-ca` or `verify-full`.
$$

$$section
### Ingest All Databases $(id="ingestAllDatabases")

Disabled by default. When enabled, discover and ingest databases the role can connect to, subject to the database filter. The initial Database remains required. A database filter alone does not enable discovery of other databases.
$$

$$section
### Connection Scheme $(id="scheme")

The connector uses the PostgreSQL-compatible `postgresql+psycopg2` SQLAlchemy driver.
$$

$$section
### Connection Options $(id="connectionOptions")

Optional key-value parameters added to the SQLAlchemy connection URL. Leave empty unless the driver requires additional options.
$$

$$section
### Connection Arguments $(id="connectionArguments")

Optional key-value arguments passed to the driver, for example `connect_timeout: 10`. These settings apply to the ingestion runtime.
$$

$$section
### Database Filter Pattern $(id="databaseFilterPattern")

Include or exclude database names with regular expressions when **Ingest All Databases** is enabled. Template databases are excluded by default. In single-database mode, the connector always scans the configured database.
$$

$$section
### Schema Filter Pattern $(id="schemaFilterPattern")

Include or exclude schema names with regular expressions. `information_schema`, `gp_toolkit`, and all `pg_*` schemas are excluded by default. New agents created through the UI inherit these filters from the service connection. Existing agents keep their configured filters; set filters explicitly in external YAML workflows. Metadata ingestion also skips internal schemas independently of these filters.
$$

$$section
### Table Filter Pattern $(id="tableFilterPattern")

Include or exclude table and view names with regular expressions, for example `^sales_.*`. Exclusion takes precedence over inclusion. Partition children are omitted; their parent table contains partition metadata.
$$
