# CLI E2E v2

Real source → `metadata` subprocess → real OpenMetadata sink/server → persisted SDK observations.
MySQL is the reference connector. Postgres has a native v2 suite, BigQuery is the first cloud-warehouse migration (see [BigQuery](#bigquery)), Oracle is the first source whose schemas are database users (see [Oracle](#oracle)), Snowflake reads its lagging ACCOUNT_USAGE views through an owned real-time shim (see [Snowflake](#snowflake)), MSSQL owns one database and a least-privilege login inside a disposable SQL Server (see [MSSQL](#mssql)), Redshift owns one schema per test in a shared cluster (see [Redshift](#redshift)), dbt on Redshift renders committed dbt artifacts for that owned schema (see [dbt on Redshift](#dbt-on-redshift)), and Metabase is the first dashboard connector: it owns a whole Metabase per worker and introduced the shared `features/dashboard/` module (see [Metabase](#metabase)). Redash reuses that module and adds dashboard tags to it (see [Redash](#redash)). dbt Cloud builds the same dbt project as dbt on Redshift in owned dbt Cloud jobs and reads the real artifacts back (see [dbt Cloud](#dbt-cloud)). Hive runs a disposable HiveServer2 with no authorization layer, so its owned databases are scoped by filter alone (see [Hive](#hive)). Datalake S3 owns one prefix per test in a real S3 bucket (see [Datalake S3](#datalake-s3)), and Athena owns one Glue database over one S3 prefix per test in the same AWS account (see [Athena](#athena)). QuickSight owns Glue tables and QuickSight content per test in a real AWS account (see [QuickSight](#quicksight)).

| Connector | Source ownership | v1 path it replaces |
|---|---|---|
| `mysql` | disposable testcontainers MySQL + restricted account, fresh schema per test | `cli_e2e/test_cli_mysql.py` |
| `postgres` | disposable testcontainers Postgres + restricted account, fresh schema per test | `cli_e2e/test_cli_postgres.py` |
| `bigquery` | fresh labelled dataset per test in two real GCP projects | `cli_e2e/test_cli_bigquery.py`, `cli_e2e/test_cli_bigquery_multiple_project.py` |
| `oracle` | disposable testcontainers Oracle + restricted account, fresh schema (an Oracle user) per test | `cli_e2e/test_cli_oracle.py` |
| `snowflake` | fresh schema per test in one real Snowflake database | `cli_e2e/test_cli_snowflake.py` |
| `mssql` | disposable testcontainers SQL Server + restricted login, one owned database, fresh schema per test | `cli_e2e/test_cli_mssql.py` |
| `redshift` | fresh schema per test in one database of a shared real cluster | `cli_e2e/test_cli_redshift.py` |
| `exasol` | disposable privileged Exasol container + restricted user, fresh schema per test | `cli_e2e/test_cli_exasol.py` |
| `metabase` | disposable Metabase + Postgres per worker, read-only Metabase user, fresh collection/questions/dashboards and Postgres schema per test | `cli_e2e/test_cli_metabase.py` |
| `redash` | disposable Redash + Redis + Postgres per worker, read-only Redash user, fresh queries/visualizations/dashboards and Postgres schema per test | `cli_e2e/test_cli_redash.py` |
| `powerbi` | one workspace per test in the shared tenant, filled by importing the reviewed fixture reports; one check-only tile dashboard | `cli_e2e/test_cli_powerbi.py` |
| `tableau` | shared Tableau site: a checked, read-only template workbook for catalog and lineage, plus a fresh project of published copies per test for mutations and filters | `cli_e2e/test_cli_tableau.py` |
| `dbt_redshift` | fresh Redshift schema per test, dbt artifacts rendered for it, owned users and tag classification | `cli_e2e/test_cli_dbt_redshift.py` |
| `dbt_cloud` | owned dbt Cloud project per session, owned jobs per test building into a fresh Redshift schema | none (new coverage) |
| `hive` | disposable HiveServer2 container (no authorization layer), fresh Hive database per test | `cli_e2e/test_cli_hive.py` |
| `datalake_s3` | one configured S3 bucket, fresh `cli-e2e-v2/<uuid>/` prefix of uploaded files per test | `cli_e2e/test_cli_datalake_s3.py` (always skipped) |
| `athena` | fresh `cli-e2e-v2-athena-<uuid>` Glue database and S3 prefix per test in one real AWS account | `cli_e2e/test_cli_athena.py` |
| `quicksight` | fresh `cli-e2e-v2-quicksight-<uuid>` Glue tables, Athena data source, datasets and dashboards per test in one real AWS account | `cli_e2e/test_cli_quicksight.py` |

## Run

From the repository root, activate a development virtual environment with the ingestion package, connector dependencies, and pytest installed. MySQL, Postgres, Oracle and MSSQL also require testcontainers and Docker for their disposable sources. Supply a running, compatible OpenMetadata server separately; the suite does not provision or stop that server.

```bash
source env/bin/activate
export PYTHONPATH=ingestion/src
export OM_SERVER_URL=http://localhost:8585/api
python -m pytest ingestion/tests/cli_e2e_v2/mysql --e2e-contract-check -v
python -m pytest ingestion/tests/cli_e2e_v2/postgres --e2e-contract-check -v
```

To use the same locked environment and command as CI, run from `ingestion/`:

```bash
nox --no-venv -s cli-e2e -- mysql --suite v2 --no-cov
```

The `cli-e2e` session defaults to legacy tests; `--suite v2` selects the replacement directory and
enforces its contracts. BigQuery uses six workers and Snowflake four. Both workflows use
`reusable-py-cli-e2e-tests.yml` for stack setup, reporting, failure diagnostics and teardown.
V2 is the connector suite in `ci-nightly` (01:00 UTC on `main`, and on manual dispatch), so it joins the
nightly gate, its Slack alert and connector coverage. V1 runs separately in `py-cli-e2e-tests-v1.yml`
at 02:00 UTC, outside the gate, until the connectors only it covers move to v2.

Use `OM_JWT_TOKEN` for an existing token. Without it, `server.py` authenticates with `OM_ADMIN_EMAIL` / `OM_ADMIN_PASSWORD` (defaults: `admin@open-metadata.org` / `admin`) and obtains the ingestion-bot token. Missing credentials, unreachable services, and failed provisioning are errors, not skips.

The MySQL and Postgres fixtures each own a disposable container, restricted ingestion account, and unique per-test schemas. Every Postgres workflow uses an anchored include filter for its owned schemas. Each test also owns a unique OM service. Cleanup runs after setup or call failures; cleanup failures remain teardown errors alongside the original failure. Never point these mutating fixtures at a shared source or reset somebody else's schema.

Focused runs do not require completeness checking:

```bash
python -m pytest ingestion/tests/cli_e2e_v2/mysql/test_metadata.py::test_mark_deleted_tables_on_reingest -v
```

Framework meta-tests require no Docker, server credentials, or network access:

```bash
env -u OM_JWT_TOKEN OM_SERVER_URL=http://127.0.0.1:1/api \
  python -m pytest ingestion/tests/cli_e2e_v2/meta -q
```

Nightly runs this offline suite once, in the unit-test environment on the highest supported Python
version. PR and merge-queue unit runs exclude it. The live connector workflow runs nightly and on manual dispatch.

## Boundaries

```text
cli_e2e_v2/
  runtime/             subprocess, typed status, polling
  features/database/   generated pipeline options, catalog/profile/sample/lineage checks
  features/dashboard/  dashboard invocations, complete dashboard/chart/data-model catalog, exact lineage
  features/dbt/        dbt artifact rendering, dbt invocation, data-model/test-case/lineage checks
  contracts/           coverage inventory, collection validation, required-result enforcement
  mysql/               owned source, context, expectations, checks, named feature tests
  postgres/            owned Postgres source, v1 migration inventory, named feature tests
  bigquery/            owned datasets in two GCP projects, same layout as mysql/ plus test_data_quality.py
  oracle/              owned container and one Oracle user per test, same layout as mysql/
  snowflake/           owned schemas in one Snowflake database, bigquery/ layout plus test_features.py
  mssql/               owned SQL Server database and one schema per test, same layout as postgres/
  redshift/            owned schemas in one database of a shared Redshift cluster, same layout as mssql/
  exasol/              owned Exasol container and one schema per test, same layout as mssql/; adds query-log usage
  metabase/            owned Metabase + Postgres per worker, owned content per test, dashboard layout
  powerbi/             owned workspace per test copied from a reviewed fixture, metabase/ layout
  tableau/             checked shared template, owned project of copies per test, Redshift lineage
  dbt_redshift/        owned Redshift schema plus a committed dbt project and its artifact templates
  dbt_cloud/           owned dbt Cloud project and jobs building dbt_redshift's project into an owned schema
  hive/                owned HiveServer2 container and one Hive database per test, same layout as exasol/
  datalake_s3/         one owned prefix of uploaded files per test in the configured S3 bucket
  athena/              owned Glue databases over owned S3 prefixes, same layout as postgres/
  quicksight/          owned Glue tables and QuickSight content per test, dashboard layout
  meta/                offline runtime and framework behavior tests
  server.py            explicit OM configuration and authentication
  conftest.py          shared fixtures and thin pytest hooks
```

MySQL tests explicitly call `cli.run(mysql.invocation(options))`, then `expect.poll(query).satisfies(check)`. The `mysql` context binds source identity, configuration, and fresh queries; it does not run ingestion, own cleanup, or cache observations. Fixtures provision the source and service, while named pytest tests show the actions and assertions in execution order.

`catalog_matches(expected)` always compares complete catalog inventory, including duplicate and parent-reference checks. Supplied table, column, and procedure descriptions match exactly; `ExpectedTable.table_type` checks table/view type when supplied. Optional fields set to `None` remain unchecked. Feature prerequisites use targeted entity queries instead of partial catalog matching.

Catalog checks traverse the fixed database tree through typed functions, without a node registry. Database pipeline command, source suffix, and processor selection share one specification. SQL baselines contain table metadata, seeds, and ordered DDL statements; persisted expectations remain independent of those statements.

Shared offline subprocess setup, network guards, and executable probes live in `meta/support.py`. Meta-tests import these helpers directly instead of importing infrastructure from other meta-test modules.

Only checker `AssertionError` mismatches retry. SDK, transport, parsing, and checker programming errors fail immediately. Every polling assertion gets a fresh budget; increasing that budget cannot cancel a blocking SDK read or repair an incorrect expectation.

`CliRunner(work_dir: Path, *, command=("metadata",))` writes an isolated temporary `config.yaml` and requires the CLI to produce `status.json` for each invocation. It returns `RunResult(exit_code, status)` only after validating the expected exit code, typed status success, exact total record-error count, and exact total warning count independently. Normal runs require zero errors and zero warnings, even when the workflow's success threshold accepts partial failures; a run known to warn passes the exact `expected_warnings`, and only a suite reading content it does not own may pass `None` (ADR:2026-12-19-cli-e2e-v2-runs-fail-on-any-warning). Negative cases must explicitly set `expected_errors` as well as the expected exit and success. Missing or malformed status is a failure, even with exit code zero. CLI timeouts fail the test; on POSIX, process-group cleanup also terminates child processes after completion or cancellation.

Read [CONNECTORS.md](CONNECTORS.md) for source ownership, complete SQL case wiring, custom scenarios, and dashboard connectors. New connectors do not need a runtime subclass, mutable fluent assertion object, or enforcer hierarchy.

The MySQL and Postgres scenarios are grouped into `test_metadata.py`, `test_profiles.py`, and `test_samples.py`. Each `test_fixture_safety.py` checks isolation, read-only ingestion privileges, and failure-path cleanup against the real source without an OpenMetadata server. These safeguards are distinct from feature assertions: successful ingestion cannot prove that teardown removed a container. Run them independently with:

```bash
python -m pytest ingestion/tests/cli_e2e_v2/mysql/test_fixture_safety.py -v
python -m pytest ingestion/tests/cli_e2e_v2/postgres/test_fixture_safety.py -v
```

## Coverage and known failures

`--e2e-contract-check` loads `INVENTORY` from each selected connector's `inventory.py`. There is no central connector registry or default database inventory; a missing, empty, or incorrectly identified inventory fails collection. Each supported required ID needs exactly one collected `e2e_contract` mark. Unknown, duplicate, missing, skipped, or xfailed cases fail collection. Runtime skips and xfails (including non-strict XPASS) also fail required contracts during setup, execution, or teardown. Unsupported capabilities require a reviewed reason and cannot contradict a declared generated support flag. A connector's inventory records scope; it is not a runtime plugin registry.

Completeness mode intentionally rejects node IDs, files, and selection options (`-k`, `-m`, `--deselect`, added `--ignore`, `--ignore-glob`, and `--lf`). Use it for full-suite runs, not local selection. Passing collection proves inventory completeness, not connector correctness.

The MySQL native sample checks deliberately retain strict YEAR/BIT/null expectations. Row-count and column-freshness scenarios remain independently executable while `useStatistics` behavior is investigated. These are genuine red assertions when observed values differ: do not add skips, xfails, allowlists, or exit-code rewriting to report a green framework run.

The separate `sample.values.replacement` scenario samples the same table before and after a source mutation,
checking integer and null values independently of the strict native-type scenarios.

### Postgres v1 migration inventory

The v2 Postgres suite replaces the observable assertions in `cli_e2e/test_cli_postgres.py` and its inherited `CliDBBase.TestSuite` methods. Each contract checks persisted OpenMetadata state rather than v1 status-count floors. The v1 path remains in place during the agreed CI stability window.

| v1 behavior | v2 contracts |
|---|---|
| Vanilla ingestion and 22 native Postgres types | `catalog.metadata`, `fk.relationships`, `ingest.repeat` |
| Profiler and auto-classification sample | `profile.metrics`, `profile.views` (Postgres), `sample.values.original`, `sample.values.updated`, `sample.values.replacement` |
| Delete and re-ingest | `deletion.tables` |
| Schema include/exclude filters | `filter.schema.include-one`, `filter.schema.exclude-wins` |
| Table include/exclude/mixed filters | `filter.table.include-one`, `filter.table.exclude-one`, `filter.table.regex-exclude-wins`, `filter.table.exclude-wins` |
| View and all 22 column lineages | `lineage.view` |
| Auto-classification | `classification.tags` |

The inherited v1 usage method has no assertions, and Postgres has no declared system-profile cases. Partition profiling skips without a Postgres-specific configuration, and data quality returns without a Postgres test table. These are not claimed as migrated coverage. The v2 workflow's connector list includes Postgres, while the v1 workflow keeps its Postgres entry until the stability window completes.

## Debugging and reporting

The CLI inherits stdout and stderr. Pytest's default file-descriptor capture includes subprocess output and displays it with setup, call, or teardown failures. CI uses that ordinary pytest output; there is no custom publisher, report sanitizer, or assertion ledger.

- Default capture keeps successful runs quiet and shows captured output for failures.
- Add `-rP` to show captured output from passing tests, or `-rA` for all summary categories, including passing output. Both increase CI log volume.
- Add `-s` for live stdout/stderr in a single-process run. This disables capture, so output is immediate and is not repeated in captured failure sections. With pytest-xdist, keep default file-descriptor capture so worker subprocess stdout is retained.

For a CLI failure, inspect the reported exit/status mismatch and captured subprocess output. For a persisted-state failure, the polling assertion reports the query label, attempts, elapsed time, and final mismatch. A successful CLI exit does not establish that the expected entities, values, or relationships were persisted.

Temporary `config.yaml` and `status.json` files are test input and status-validation data, not a publication contract. They may contain credentials or sensitive failure details; do not dump them or upload the whole pytest temporary directory. Keep credential-bearing fixture fields out of object representations with `repr=False`, and avoid logging workflow configs, connection strings, passwords, or tokens.

Use the CI provider's native secret masks for actual configured and generated credentials before any command can print them. Masking is not a detector for unknown secrets. Test product redaction with synthetic values in focused tests; this E2E harness does not scrub output to conceal a product redaction defect.

CI log masking does not sanitize JUnit files. Avoid `--showlocals` with real credentials, and review any report-upload policy separately.

## BigQuery

BigQuery cannot run in a container, so `bigquery/` owns one fresh dataset per test (`e2e_bq_<uuid>`,
label `owner=cli-e2e-v2`, 24h default table expiration as a leak safety net) and deletes it with its
contents on success and failure. Every workflow carries an anchored `schemaFilterPattern` for the
owned datasets, because the projects also hold unowned data; the invocation helper rejects a schema
filter without explicit includes. Missing credentials are errors, not skips.

```bash
export E2E_BQ_PROJECT_ID=...        # primary project: owned datasets, ingested as the OM database
export E2E_BQ_PROJECT_ID2=...       # second project: multi-project scenarios and billingProjectId
export E2E_BQ_PRIVATE_KEY_ID=... E2E_BQ_PRIVATE_KEY=... E2E_BQ_CLIENT_EMAIL=...
export E2E_BQ_LOCATION=US           # optional; dataset location and usageLocation
python -m pytest ingestion/tests/cli_e2e_v2/bigquery --e2e-contract-check -v
```

Locally, `E2E_BQ_AUTH=adc` uses Application Default Credentials (`gcloud auth application-default login`)
for both the fixtures and the CLI (`gcpConfig.type: gcp_adc`); the `E2E_BQ_PRIVATE_KEY*` / `E2E_BQ_CLIENT_EMAIL`
variables are then unused. The default, `service_account`, is what CI uses.

The service account needs BigQuery User (dataset create, jobs) and Data Editor on **both** projects.
There is no restricted ingestion account: the same identity seeds and ingests.
`E2E_BQ_PRIVATE_KEY` may use real or `\n`-escaped newlines; the session exports a single-line copy as
`E2E_BQ_CLI_PRIVATE_KEY` because the CLI expands `${VARS}` before parsing YAML.
Single-project runs set `billingProjectId` to the second project (as v1 did); the system-metrics
scenario therefore issues its DML through the billing project, whose `INFORMATION_SCHEMA.JOBS`
the connector reads, and waits until those jobs are visible before profiling.

v1 → v2 mapping:

| v1 behaviour | v2 contract |
|---|---|
| vanilla ingestion, no failures, ≥ N records | `catalog.metadata` (complete inventory, native types, keys, descriptions, view, procedure) |
| multi-project credentials (`projectId` list) | `catalog.multi-project`, `filter.database.include-one` |
| schema include/exclude filters | `filter.schema.include-one`, `filter.schema.exclude-wins` |
| table include/exclude/mix filters (filtered-count floors) | `filter.table.*` (always combined with the owned-schema filter) |
| create table + profiler | `profile.metrics` |
| system profile INSERT/UPDATE rows | `profile.system` (also rejects sibling-table DML) |
| profiler defaults to the latest partition | `profile.partition.default` |
| auto-classification, 50 sample rows | `sample.limit`, `classification.tags` |
| deleted table marked deleted | `deletion.tables` |
| view lineage, 2 column edges | `lineage.view` — every column of the view, exact |
| profiler over the view; multi-project profiler and sampler (`test_cli_bigquery_multiple_project`) | `profile.views`, `profile.multi-project` |
| `tableDiff` data-quality test | `dq.table-diff` |

The v2 partition contract now checks the inferred three-day window with rows clearly inside and outside it.

Added beyond v1: `procedure.code`, `fk.relationships`, `ingest.repeat`, `sample.values.native`,
`sample.values.replacement`. v1's lineage run enabled query-log lineage but asserted only view
lineage; query-log lineage and policy-tag taxonomies stay out of scope, as for MySQL.

Fixed while migrating, each found by a strict assertion here: `NUMERIC`/`BIGNUMERIC` → `NUMERIC` and `JSON` → `JSON`
types, per-table system metrics, foreign keys to the current database, `ARRAY`/`STRUCT` nullability constraints,
STRUCT-subfield sampling and unique counts, and a shared-session race between profiler metric threads.

Do not relax these expectations to report a green run. Running with ADC as a user without project-level
`bigquery.tables.list` on the second project also fails `catalog.multi-project` (403). That is a
permission difference in the environment, not a product defect.

Remove the v1 BigQuery tests and their `py-cli-e2e-tests-v1.yml` default connector entries only after this suite has
passed for the agreed stability window.
The v2 workflow runs BigQuery with six workers and passes the existing test
environment credentials only to its BigQuery matrix job.

## Oracle

`oracle/` boots a disposable Oracle via testcontainers (`gvenzl/oracle-free`, digest-pinned) and
owns one schema per test. In Oracle a schema **is** a user, so each test runs `CREATE USER` and
tears down with `DROP USER ... CASCADE`; a separate least-privilege account does the ingesting with
`CREATE SESSION`, `SELECT_CATALOG_ROLE` and per-object `SELECT`. No credentials or ports to manage,
so the `E2E_ORACLE_*` secrets v1 needed are gone.

```bash
docker compose -f docker/development/docker-compose.yml up -d
python -m pytest ingestion/tests/cli_e2e_v2/oracle --e2e-contract-check -v
```

Every workflow carries an anchored `schemaFilterPattern` for the owned schemas. The connector reads
the `DBA_` dictionary views, so an unscoped run would discover every schema in the instance, and
unlike MySQL there is no connection-level scope to fall back on: `oracleConnectionType` takes a
service name *or* a `databaseSchema`, never both.

**Identifier case.** `expected.py` encodes what OM actually stores, which is not uniform:

| Entity | Case |
|---|---|
| database | `default` — not the Oracle service name |
| schema | lowercase |
| tables, stored procedures | **UPPERCASE** — dictionary name, verbatim |
| views, columns | lowercase — normalised on their own paths |

That split is pre-existing and costs users nothing, so this suite encodes it rather than changing
it; normalising table names would rename every existing Oracle table's FQN. Two consequences when
writing tests here: hand-written DDL in `baseline.py` must leave the schema **unquoted** (quoting it
looks for a lowercase user `CREATE USER` never created), and auto-classification filter patterns
must match the stored case — the metadata pipeline matches `tableFilterPattern` case-insensitively
but the classification path does not, so a lowercase pattern silently selects nothing.

v1 → v2 mapping:

| v1 behaviour | v2 contract |
|---|---|
| vanilla ingestion, no failures, ≥ N records | `catalog.metadata` (complete inventory, native types, keys, descriptions, view, procedures) |
| schema include filter | `filter.schema.include-one` |
| table include / exclude / mix filters (filtered-count floors) | `filter.table.include-one`, `filter.table.exclude-one`, `filter.table.mix` |
| create table + profiler | `profile.metrics` |
| auto-classification sample data | `sample.values.original`, `sample.values.replacement`, `classification.tags` |
| deleted table marked deleted | `deletion.tables` |
| view lineage, 12 column edges on a `SELECT *` view | `lineage.view` — every column of the summary view and of a `SELECT *` view, exact |
| virtual column, `DEFAULT sysdate`, `EMPTY_BLOB()` | `catalog.metadata` (also table DDL), `sample.values.native` |

Added beyond v1: `procedure.code`, `fk.relationships`, `ingest.repeat`. v1 exercised none of them.

v1 tests with no v2 counterpart exercise nothing: `test_usage` has an empty body,
`test_schema_filter_excludes` is a bare `pass`, and `test_profiler_with_time_partition` and
`test_data_quality` guard themselves off because Oracle defines no hook for them.

`error.containment` is declared `unsupported` in the inventory with its reason: Oracle keeps
dictionary metadata for invalid views, so the reference induction produces no ingestion error.
Neither dropping a selected column nor dropping the base table makes a view fail reflection.

Fixed while migrating, found by a strict assertion here: foreign keys were silently dropped because
`get_foreign_keys` reported `referred_table` normalised while `get_table_names` returns the
dictionary name verbatim, so the exact-FQN lookup never matched.

Remove the v1 Oracle test and its `py-cli-e2e-tests-v1.yml` default connector entry only after this suite has
passed for the agreed stability window.

## Snowflake

Snowflake cannot run in a container, so `snowflake/` owns one fresh schema per test (`E2E_SF_<uuid>`,
comment `owner=cli-e2e-v2`, zero Time Travel retention) in the configured database and drops it with
`CASCADE` on success and failure. Every workflow sets the connection `database`. The metadata, profiler
and auto-classification workflows also carry an anchored `schemaFilterPattern` for the owned schemas,
because the database also holds unowned schemas, and the `tableDiff` test suite targets one owned table
by its fully qualified name. The invocation helper rejects a schema filter that includes anything beyond
the owned schemas' anchored patterns. Missing credentials are errors, not skips.

```bash
export E2E_SNOWFLAKE_ACCOUNT=... E2E_SNOWFLAKE_USERNAME=... E2E_SNOWFLAKE_WAREHOUSE=... E2E_SNOWFLAKE_DATABASE=...
export E2E_SNOWFLAKE_PRIVATE_KEY=...      # PEM, real or \n-escaped newlines
export E2E_SNOWFLAKE_PASSPHRASE=...       # optional, for an encrypted key
export E2E_SNOWFLAKE_ROLE=...             # optional
python -m pytest ingestion/tests/cli_e2e_v2/snowflake --e2e-contract-check -v
```

The default `E2E_SNOWFLAKE_AUTH=key_pair` is what CI uses. The session exports a single-line copy of the
key as `E2E_SNOWFLAKE_CLI_PRIVATE_KEY` because the CLI expands `${VARS}` before parsing YAML. For a test
account without MFA, `E2E_SNOWFLAKE_AUTH=password` reads `E2E_SNOWFLAKE_PASSWORD` instead. Every test logs
in several times, so never point this suite at a password account that prompts for MFA. The role needs
`CREATE SCHEMA` on the database, usage on the warehouse (dynamic tables refresh on it), and
`IMPORTED PRIVILEGES` on the `SNOWFLAKE` database. One identity seeds and ingests. The workflow connection
pins `GEOGRAPHY_OUTPUT_FORMAT=GeoJSON` through `connectionArguments.session_parameters`, so the sampled
values do not depend on the account's configured format.

### ACCOUNT_USAGE shim

The connector lists routines, tags and query history from `SNOWFLAKE.ACCOUNT_USAGE`, whose views lag by up
to two hours, so no freshly created object is visible there during a test. v1 therefore asserted nothing
about routines or tags and marked its system-metrics test as a flaky expected failure. Here,
`SnowflakeSource.account_usage_shim()` creates a sibling owned schema (`<schema>_AU`, outside the schema
filter) and the latency-bound scenarios point the real `accountUsageSchema` connection setting at it:

| View | Source |
|---|---|
| `PROCEDURES`, `FUNCTIONS` | the database's `INFORMATION_SCHEMA` views, plus a NULL `DELETED` |
| `TAG_REFERENCES` | `TAG_REFERENCES` and `TAG_REFERENCES_ALL_COLUMNS` for the owned schema and each of its tables, without the `INHERITED` rows that ACCOUNT_USAGE omits. The shared database's own tags are left out, so they cannot reach the exact tag assertions |
| `QUERY_HISTORY` | `INFORMATION_SCHEMA.QUERY_HISTORY()`, whose real `ROWS_INSERTED` is kept. It reports no update or delete counts (and `ROWS_PRODUCED` counts rewritten rows), so the test records each DML statement's own result row and the view joins it by `QUERY_ID` |
| `TABLES`, `ACCESS_HISTORY`, `DYNAMIC_TABLE_REFRESH_HISTORY`, `COPY_HISTORY` | pass-through to `SNOWFLAKE.ACCOUNT_USAGE` |

`test_fixture_safety.py` runs the connector's own ACCOUNT_USAGE queries against the shim, and an offline
meta-test fails when the connector starts reading a view the shim does not provide. Every other scenario
reads the real `SNOWFLAKE.ACCOUNT_USAGE` with `includeStoredProcedures=False`, so its catalog stays
deterministic.

v1 → v2 mapping:

| v1 behaviour | v2 contract |
|---|---|
| vanilla ingestion, no failures, ≥ N records | `catalog.metadata` (complete inventory, native types, keys, comments, view) |
| schema include/exclude filters | `filter.schema.include-one`, `filter.schema.exclude-wins` |
| table include/exclude/mix filters (filtered-count floors) | `filter.table.*` (always combined with the owned-schema filter) |
| create table + profiler (expected failure) | `profile.metrics` |
| system profile INSERT/MERGE/DELETE on same-named tables in two schemas (same expected failure) | `profile.system` (shim) |
| auto-classification, sample rows (expected failure) | `classification.tags`, `sample.limit`, `sample.values.native` |
| deleted table marked deleted | `deletion.tables` |
| view lineage, 2 column edges | `lineage.view` — every column of the view, exact |
| `tableDiff` data-quality test (expected failure) | `dq.table-diff` |
| profiler time partition (expected failure, only checked a profile exists) | `profile.partition.time-unit` (rows outside the window must not be profiled) |
| transient tables included / excluded | `table.transient.include`, `table.transient.exclude` |
| dynamic table, stream, foreign key, clustering key | `table.dynamic`, `table.stream`, `fk.relationships`, `partition.cluster-key` |
| stored procedures and tags ingested without failures | `procedure.code`, `tags.source` (shim) |

Added beyond v1: `ingest.repeat`, `sample.values.replacement`, `sample.values.query` (a table's profile
query samples the same native values). v1's usage config builder was never called,
so usage, query-log lineage and stored-procedure lineage stay out of scope.

Snowflake reports every integer and fixed-point column as `NUMBER(p, s)`, a synonym of `DECIMAL`, and
ingestion has always stored it as `DECIMAL`. `VARIANT` and `OBJECT` hold JSON documents, so they are `JSON`.
Ingestion keeps the time zone out of the data type for every source (Postgres `TIMESTAMP WITH TIME ZONE` is
`TIMESTAMP` too), so every Snowflake `TIMESTAMP` variant is `TIMESTAMP`. Table-level profile metrics come from
`INFORMATION_SCHEMA.TABLES` and describe the whole table, so a partitioned profile shows its window in
column metrics only. Snowflake tag classifications are not mutually exclusive, so a table that sets its own
value of a tag also inherits its schema's value, as for every source.

Fixed while migrating, each found by a strict assertion here: `VARIANT`, `OBJECT` and `ARRAY` samples
persist as JSON instead of the driver's JSON text, samples taken through a profile query convert through the
table column types (binary values were stored as their Python repr), and `tableDiff` resolves the table's
service from the workflow's connection instead of the server's copy, whose secrets a non-bot token reads
masked.

The v2 workflow runs Snowflake with four workers and passes the v1 job's existing
`TEST_SNOWFLAKE_*` secrets (key pair, database and warehouse) only to its Snowflake matrix job. The v1
test drops and recreates that database for every test, so the Snowflake jobs of both workflows share the
concurrency group `cli-e2e-snowflake-database`, which runs one at a time and never cancels a running job.
GitHub keeps one pending job per group, so a newer Snowflake run replaces a pending one, and a replaced
v1 nightly leg reports as cancelled. Remove the v1 Snowflake test, its `py-cli-e2e-tests-v1.yml` default connector entry
and the v1 Snowflake concurrency group in `reusable-py-cli-e2e-tests.yml` only after this suite has
passed for the agreed stability window.

## MSSQL

`mssql/` boots a disposable SQL Server via testcontainers (`mcr.microsoft.com/mssql/server:2022-latest`,
digest-pinned) and owns **one database** for the session plus **one schema per test** inside it. A
separate least-privilege login does the ingesting: it owns nothing and holds `SELECT` and
`VIEW DEFINITION` on exactly the owned schemas, which covers tables, view definitions and the
extended-property descriptions. No credentials or ports to manage, so the `E2E_MSSQL_*` secrets v1
needed are gone.

```bash
docker compose -f docker/development/docker-compose.yml up -d
python -m pytest ingestion/tests/cli_e2e_v2/mssql --e2e-contract-check -v
```

The image is published for amd64 only, so an arm64 machine runs it under emulation and the first boot
takes minutes; the fixture's readiness budget is sized for that. testcontainers 4.8 — the version
`ingestion[test]` pins — waits by exec'ing `/opt/mssql-tools/bin/sqlcmd` without `-C`, which the 2022
image (shipping `mssql-tools18`) can never satisfy, so the container subclass here replaces that probe
with a `mssql+pytds` connection loop over the driver the connector itself uses.

Every workflow carries an anchored `schemaFilterPattern` for the owned schemas, and the invocation
helper rejects a filter naming anything else: `sys.schemas` lists `dbo`, `guest`, `INFORMATION_SCHEMA`
and the `db_*` roles to the restricted login as well, so an unscoped run would reach beyond the fixture.
Owned names also stay clear of the connector's default filters — schemas `^db_.*`, `^guest$`, `^sys$`,
`^information_schema$`, databases `^msdb$`, `^model$`, `^tempdb$`, and stored procedures `^sp_`, `^xp_`,
`^ms_`, which is why the fixture procedure is `usp_active_customer_count`.

**Descriptions.** SQL Server keeps them in extended properties and no SQLAlchemy DDL emits them, so the
baseline strips the shared declarations' comments and adds `sp_addextendedproperty` statements for the
objects this suite asserts. The repeat-ingest scenario updates one with `sp_updateextendedproperty`.

v1 → v2 mapping:

| v1 behaviour | v2 contract |
|---|---|
| vanilla ingestion (int, varchar, date, bit), no failures, ≥ N records | `catalog.metadata` (complete inventory, native types, constraints, descriptions, view) |
| create table + profiler (no system-profile cases) | `profile.metrics` |
| auto-classification, exactly 6 sample rows | `sample.limit`, `sample.values.original`, `sample.values.updated`, `sample.values.replacement`, `classification.tags` |
| deleted table marked deleted | `deletion.tables` (the dependent view too) |
| schema include / exclude filters | `filter.schema.include-one`, `filter.schema.exclude-wins` |
| table include / exclude / mix filters (filtered-count floors) | `filter.table.include-one`, `filter.table.exclude-one`, `filter.table.mix`, `filter.table.regex-exclude-wins`, `filter.table.exclude-wins` |
| lineage run (`mssql-lineage`), 4 column edges `persons` → `view_persons` | `lineage.view` — the table edge and **every** native column, plus v1's `SELECT *` `view_persons` |
| profiler over views | `profile.views` |
| profiler time partition (TIME-UNIT, `birthdate`, 30 YEAR) | `profile.partition.time-unit` (exact count, sum, mean and median in the window) |

Added beyond v1: `procedure.code`, `fk.relationships`, `ingest.repeat`. v1 exercised none of them.

v1 tests with no v2 counterpart exercise nothing: `test_usage` has an empty body, `test_data_quality`
returns immediately because MSSQL declares no data-quality table, and `get_system_profile_cases`
returns `[]`, so the profiler test's system-metrics half asserts nothing. Query-log lineage,
stored-procedure lineage and synonyms stay out of scope, as for the other SQL suites.

**The partition seeds follow the run date.** v1 configured a 30-YEAR window over fixed birthdates, so
which rows it profiled depended on the year the test ran — `1997-12-03` leaves that window in December
2027 and v1's expected metrics would start failing. Here three birthdates are seeded inside the window
and three outside it, both resolved against the run date, and the contract checks that only the three
inside are profiled.

`error.containment` is declared `unsupported` in the inventory with its reason: SQL Server keeps a
non-schemabound view's column metadata after the base column is dropped, so `get_view_names` still
lists the view and `get_columns` still returns the dropped column from `sys.columns`; the reference
induction produces no ingestion error, exactly as on Oracle.

**Privileges.** `SELECT` and `VIEW DEFINITION` on the owned schemas cover metadata,
view definitions and descriptions, but the profiler also needs
`VIEW DATABASE PERFORMANCE STATE`: MSSQL table metrics read `sys.dm_db_partition_stats`
for every table, and the connector only falls back to `sys.partitions` on a
`ProgrammingError`, not on the permission error that DMV raises. That grant reads no data
and writes nothing, so the account stays read-only — `test_fixture_safety.py` proves it.

**Partitioned profiles.** Those same table metrics describe the whole table whatever the
partition configuration says, so a TIME-UNIT profile shows its window in the column
metrics only — exactly as Snowflake's INFORMATION_SCHEMA table metrics do. The contract
asserts the full row count at table level and the in-window count per column.

`rowversion` is stored as `TIMESTAMP`: SQL Server reflects the column through its ANSI synonym
`timestamp` and ingestion has always mapped it that way (`column_type_parser`'s `ROWVERSION` entry is
never reached for a reflected column). Renaming the type is a product decision beyond this migration,
so the suite encodes what OM stores and asserts the **value** instead — #34360's conversion turns the
raw 8 bytes into the unsigned counter they encode, which `test_samples.py` requires.

Fixed while migrating, found by a strict assertion here: an `XML` column had no entry in the
profiler's ORM type map, so it fell back to `CustomTypes.UNDETERMINED` and its sample data
persisted as the literal `OPENMETADATA_UNDETERMIND[<root/>]` instead of the document. `XML`
now maps to `TEXT`, like every other textual type, for every connector that has one.

**Wired into CI.** `mssql` is in `ci-nightly.yml`'s default connector list, which also defines the
allowed connector list. Selection is validated before image builds. It runs in the
generic `Run CLI E2E v2 tests` step, like Oracle and Postgres, because the suite owns its source
through testcontainers and needs no secrets. The nightly runs it, as does a manual dispatch, not every PR; the command above still runs it locally.

Remove the v1 MSSQL test and its `py-cli-e2e-tests-v1.yml` default connector entry only after this suite has passed
for the agreed stability window.

## Redshift

Redshift cannot run in a container, so `redshift/` owns one fresh schema per test (`e2e_rs_<uuid>`,
comment `owner=cli-e2e-v2`) in the configured database and drops it with `CASCADE` on success and
failure. The cluster is shared with the v1 Redshift and dbt suites, so the suite creates no database
users and touches nothing outside its own schemas: every workflow carries an anchored
`schemaFilterPattern` for the owned schemas, and the invocation helper rejects a filter naming any
other. One identity seeds and ingests, as in v1. Missing credentials are errors, not skips.

```bash
export E2E_REDSHIFT_HOST_PORT=... E2E_REDSHIFT_USERNAME=... E2E_REDSHIFT_PASSWORD=...
export E2E_REDSHIFT_DB=...          # database the identity may create schemas in
python -m pytest ingestion/tests/cli_e2e_v2/redshift --e2e-contract-check -n 4 -v
```

The identity needs `CREATE` on the database. CI logs in with the v1 identity, which has `CREATE` on
the cluster's `dev` database but not on v1's `e2e_cli_tests`, so the v2 step sets `E2E_REDSHIFT_DB: dev`
and v1 keeps its own database untouched. The system-metrics scenario runs its DML and the
profiler as the same identity, and every user sees its own rows in `STL_INSERT` and `STL_DELETE`, so
it waits for those statements to appear there before profiling and needs no wider log access.

v1 → v2 mapping:

| v1 behaviour | v2 contract |
|---|---|
| vanilla ingestion, no failures, no warnings, ≥ N records | `catalog.metadata` (complete inventory, native types, keys, descriptions, views, materialized view, procedure) |
| schema include / exclude filters | `filter.schema.include-one`, `filter.schema.exclude-wins` |
| table include / exclude / mix filters (filtered-count floors) | `filter.table.include-one`, `filter.table.exclude-one`, `filter.table.mix`, `filter.table.regex-exclude-wins`, `filter.table.exclude-wins` |
| create table + profiler | `profile.metrics` |
| profiler over the view; `bigint_col` near INT64 max | `profile.views`, `profile.sum.bigint-overflow` (exact sum past INT64) |
| system profile, one INSERT of 6 rows | `profile.system` — INSERT, UPDATE and DELETE, exact counts, against a same-named table in a second schema |
| auto-classification, 50 sample rows from a pre-existing table | `sample.limit`, `sample.values.original`, `sample.values.updated`, `sample.values.replacement`, `classification.tags` |
| deleted table marked deleted | `deletion.tables` (the dependent view too) |
| view lineage, 9 column edges on a pre-existing view | `lineage.view` — the table edge and every native column |
| profiler time partition (skipped: "Redshift instance issue") | `profile.partition.time-unit` |

Added beyond v1: `procedure.code`, `fk.relationships`, `ingest.repeat`, `table.dist-sort-keys` (DISTKEY
and SORTKEY land as table constraints) and `view.late-binding` (a `WITH NO SCHEMA BINDING` view keeps
its columns, loses the clause from its stored definition, and has column lineage). v1 relied on tables
someone had loaded into the cluster by hand (`listing`, `customer`); this suite creates everything it reads.

v1's `test_usage` has an empty body and Redshift declares no data-quality table, so neither is claimed.
Query-log and stored-procedure lineage read STL query history the shared cluster fills with every
other suite's queries, so they stay out of scope, as for the other SQL suites. The serverless
system-metrics query is not exercised: the E2E cluster is provisioned.

`error.containment` is declared `unsupported` in the inventory with its reason: Redshift refuses to
drop a plain view's dependencies without `CASCADE`, and a late-binding view that outlives its table
is ingested with zero columns, because `get_redshift_columns` logs that miss and returns no columns
on purpose, so no induction fails exactly one record.

Fixed while migrating, each found by a strict assertion here:

- An UPDATE's system metric was multiplied by the number of slices it deleted from: `stl_insert` and
  `stl_delete` hold one row per slice and were joined row by row. Both sides are now summed per query
  and table before the join.
- A materialized view was ingested as a plain `View`. Redshift stores both as relkind `v`, so the
  connector's `m` → `MaterializedView` mapping never fired; the view definition now tells them apart.
- `TIMETZ` (`time with time zone`) was stored as `TIMESTAMP`; it is a time of day, `TIME`, as for Postgres.
- Every table with a primary key but no unique key got an empty `UNIQUE` constraint, filtered with a
  warning. v1 asserted exactly 3 such filtering warnings and attributed them to materialized views.
- Sampling any table with a `VARBYTE` column failed the whole table: psycopg2 returns VARBYTE as hex
  text, which the bytes-only binary type rejected. Redshift binary columns now decode the hex first.

**Wired into CI.** `redshift` is in `ci-nightly.yml`'s default connector list and runs in its own
`Run Redshift CLI E2E v2 tests` step, which receives the v1 job's existing `E2E_REDSHIFT_*` secrets and
no others, with four workers. Remove the v1 Redshift test and its `py-cli-e2e-tests-v1.yml` default connector
entry only after this suite has passed for the agreed stability window.

## Exasol

`exasol/` boots a disposable Exasol via testcontainers (`exasol/docker-db:2025.1.8`, the version v1
and the Exasol integration tests pin; amd64 only, run privileged) and owns one schema per test,
dropped with `CASCADE` on success and failure. A separate ingestion user owns nothing: it holds
`CREATE SESSION`, `SELECT ANY DICTIONARY` — the usage and system-metric queries read
`EXA_STATISTICS.EXA_DBA_AUDIT_*` — and `SELECT` on exactly the owned schemas. The suite starts the
image directly rather than through ITDE, so v1's port forwards, environment name and `docker kill`
are gone and there are no `E2E_EXASOL_*` secrets.

```bash
docker compose -f docker/development/docker-compose.yml up -d
python -m pytest ingestion/tests/cli_e2e_v2/exasol --e2e-contract-check -v
```

A cold boot initialises the database inside the container; under emulation on an arm64 machine it
takes several minutes, and the fixture's readiness budget is sized for that. Every workflow carries
an anchored `schemaFilterPattern` for the owned schemas, because `EXA_SCHEMAS` lists every schema in
the instance to any session.

**Usage.** Exasol is the one suite whose v1 test asserted the query-log usage workflow, so
`exasol/connector.py` builds that workflow itself (`exasol-usage` source, `query-parser`,
`table-usage` stage, `metadata-usage` bulk sink); the shared database factory still rejects usage
pipelines. Its `filterCondition` restricts the audit log to statements naming the owned schema, so
another test's queries cannot reach the assertions. The scenario flushes Exasol's statistics buffer
and waits until the join is visible in `EXA_DBA_AUDIT_SQL` before running the workflow.

v1 → v2 mapping:

| v1 behaviour | v2 contract |
|---|---|
| vanilla ingestion, no failures, ≥ 1 record | `catalog.metadata` (complete inventory, types, keys, view) |
| table and column comments, column order (`test_table_metadata_contains_comments`) | `catalog.metadata` (exact descriptions, no description on an uncommented column, column order) |
| profiler over views | `profile.views` |
| create table + profiler, `rowCount == 2` | `profile.metrics` (row counts of every owned table; numeric, quartile, string-length and exact decimal-sum metrics), `profile.sample.rows` (a randomized ROWS sample profiles exactly that many rows) |
| auto-classification, exactly 2 sample rows | `sample.values.original`, `sample.values.updated`, `sample.values.replacement`, `sample.limit`, `classification.tags` |
| deleted table marked deleted | `deletion.tables` (the dependent view too) |
| schema include / exclude filters | `filter.schema.include-one`, `filter.schema.exclude-wins` |
| table include / exclude (`IGNORE_TABLE`) / mix filters (filtered-count floors) | `filter.table.include-one`, `filter.table.exclude-one`, `filter.table.mix`, `filter.table.regex-exclude-wins`, `filter.table.exclude-wins` |
| view lineage, 6 column edges | `lineage.view` — the table edge and every projected column |
| usage: usage summary counts, `lifeCycle.accessed`, SELECT query attached, `col_boolean` join | `usage.queries` |

Added beyond v1: `fk.relationships`, `ingest.repeat`. v1's `test_profiler_with_time_partition`
skips because Exasol configures no partition, and `test_data_quality` returns because Exasol declares
no data-quality table; neither exercises anything. Exasol has no stored procedures the connector
reads, so `procedure.code` does not apply.

The `exasol` matrix job runs in the generic `Run CLI E2E v2 tests` step and keeps the existing
`Reclaim unused disk for Exasol` step, which applies to both suites. Remove the v1 Exasol test and its
`py-cli-e2e-tests-v1.yml` default connector entry only after this suite has passed for the agreed stability
window.

## Metabase

`metabase/` boots a disposable Metabase (`metabase/metabase`, the v0.64 LTS line, digest-pinned,
multi-arch so it runs natively on arm64) and a disposable Postgres per xdist worker. The connector
lists every collection and question in the instance, so an exact inventory needs an instance that
holds nothing but the test's objects: each test creates one collection with four questions and two
dashboards on its own Postgres schema, checks before ingesting that the instance holds exactly
those, and hard-deletes them afterwards (the collection is archived; Metabase cannot delete one).
Leftovers from a failed cleanup fail the next setup instead of skewing its inventory. No secrets or
hosted Metabase, so the `TEST_METABASE_*` and Redshift secrets v1 needed are gone.

```bash
python -m pytest ingestion/tests/cli_e2e_v2/metabase --e2e-contract-check -n 2 -v
```

Metabase reaches Postgres container to container through the bridge network; the CLI uses the
published ports. Setup creates the admin, sets the root collection (and so every collection under
it) to read-only for "All Users", and ingests as a separate non-admin user, which
`test_fixture_safety.py` proves can read but not change any question or dashboard. That user cannot
read other users or database connection details, so `includeOwners` stays off and lineage matches
tables without a database name, which the `dbServicePrefixes` scope makes unambiguous.

Each Metabase holds about 1.3 GiB at `-Xmx768m`. CI runs four workers on a 16 GB runner beside the
OpenMetadata stack; a laptop Docker VM of 8 GB that also runs a server fits two.

**Lineage.** Dashboard lineage resolves tables through the search index, scoped by
`lineageInformation.dbServicePrefixes`. Each lineage test ingests the owned schema into a database
service it owns (`owned_service` in the root conftest), waits until search returns exactly those
tables, and names that service in the prefix. The checks compare the exact direct neighbours of
every dashboard and chart, tables and charts alike; `lineage.prefix-scope` ingests the same tables
into a second service and requires that only the prefixed one is linked.

v1 → v2 mapping (v1 asserted status-count floors only):

| v1 behaviour | v2 contract |
|---|---|
| ingestion without tags and data models, ≥ 6 dashboards and charts | `dashboard.metadata` (complete dashboard and chart inventory, names, display names, descriptions, projects, URLs, chart types, exact membership including the `default` dashboard of unfiled questions) |
| vanilla ingestion, ≥ 8 lineage records, 0 tags, 0 data models, nothing re-patched | `ingest.repeat` (complete catalog with no data models, an unchanged re-run keeps every id and version, changed descriptions updated), `lineage.dashboard`, `lineage.chart` |
| dashboard/chart include and exclude filters (`filter_mix`, filtered-count floors) | `filter.dashboard.include-one`, `filter.dashboard.exclude-one`, `filter.chart.include`, `filter.chart.exclude`, `filter.mix` |
| Redshift ingested first so lineage resolves | `lineage.prefix-scope` (owned Postgres service, decoy service ignored) |

Added beyond v1: `deletion.dashboards` and `deletion.charts` (a question whose only dashboard is
deleted moves to `default`). v1 had no tag or data-model assertions to migrate: Metabase has
neither.

**`default` dashboard.** The connector files questions that sit on no dashboard under a synthetic
`default` dashboard. It is created only when at least one such question passes the chart filter, so
a filter that drops them all leaves no empty `default` dashboard behind; the dashboard filter
matches it by its name, `default`.

Fixed while migrating, each found by a strict assertion here:

- A question on a dashboard the dashboard filter excluded was treated as unfiled and surfaced under
  `default`, and `default` was only built when the last dashboard Metabase listed passed the filter.
  The connector now reads every listed dashboard's questions before filtering.
- Writing a chart without naming its dashboards (every connector does) removed it from every
  dashboard, through both `PUT /v1/charts` and `/v1/charts/bulk`, and the dashboard was only relinked
  when its own source hash changed. A shared question vanished from one of its dashboards on
  re-ingestion. The server now keeps a chart's dashboard links unless the request names them.

**`features/dashboard/` for the next connectors.** Tableau, PowerBI, Redash and QuickSight reuse
it as is: `dashboard_invocation` builds the workflow, `ExpectedDashboardCatalog` /
`dashboard_catalog_matches` check the complete per-service inventory and exact chart and data-model
links, `entity_query` / `is_deleted` read single entities, and `lineage_query` /
`lineage_neighbors_are` compare exact lineage of any entity type. None of it talks to a source: the
checked service is always owned by the test, so a pre-provisioned SaaS tenant that is only read can
plug in a fixture that supplies anchored filters and declared expectations instead of creating
content. The database side is unaffected; no database helper changed.

**Wired into CI.** `metabase` is in `ci-nightly.yml`'s default connector list and runs in the
generic `Run CLI E2E v2 tests` step with no secrets. Remove the v1 Metabase test, its configs and its
`py-cli-e2e-tests-v1.yml` entry only after this suite has passed for the agreed stability window.

## Redash

`redash/` boots a disposable Redash per xdist worker (`redash/redash` 26.9.0 and `redis` 7.4,
both digest-pinned and multi-arch, so they run natively on arm64) beside the worker's disposable
Postgres, which holds both Redash's own metadata database and the source schemas. Only the web
server runs: the RQ worker and scheduler execute queries, refresh schemas and run schedules, and the
connector needs none of that. Each test creates three queries on its own Postgres schema, four
visualizations and two published dashboards (one opening with a text box), with tags named after
the test, checks before ingesting that the instance lists exactly those, and archives them
afterwards (Redash cannot hard-delete a dashboard or a query; an archived one is not listed).
Leftovers from a failed cleanup fail the next setup. No secrets or hosted Redash, so the
`E2E_REDASH_*` secrets v1 needed are gone.

```bash
python -m pytest ingestion/tests/cli_e2e_v2/redash --e2e-contract-check -n 2 -v
```

Setup creates the admin through the setup form, then an ingestion user whose only group may list
dashboards and read queries (`list_dashboards`, `view_query`, set in Redash's metadata database
since group permissions have no API) and whose data source access is view-only. Every new user
joins Redash's `default` group, which may create and edit, so the fixture takes the ingestion user
out of it. `test_fixture_safety.py` proves that user reads every widget's SQL but cannot change,
delete or create a dashboard, query or widget, nor run SQL.

**What is a chart.** A chart is a widget: one visualization placed on one dashboard, named by the
widget's ID, so the same query on two dashboards is two charts. Its display name and the chart
filter use the query's name, so one query's widgets pass or fail a filter together. A dashboard's
description is its text box. Dashboard tags land in the global `RedashTags` classification, which
the service's hard delete does not reach, so each test's tags carry its namespace and the fixture
hard-deletes them.

**Lineage.** The connector parses each widget's SQL and finds the tables through the search index,
scoped by `lineageInformation.dbServicePrefixes`. Each lineage test ingests the owned schema into a
database service it owns and waits until search returns exactly those tables. Redash links tables to
the dashboard only (it does not implement `includeDirectChartLineage`), so a dashboard's exact
neighbours are its tables upstream and its charts downstream, and a chart's only neighbour is its
dashboard. `lineage.prefix-scope` ingests the same tables into a decoy service and requires that only
the prefixed one is linked.

v1 → v2 mapping (v1 asserted status-count floors only, and skipped lineage):

| v1 behaviour | v2 contract |
|---|---|
| ingestion without tags and data models, ≥ 9 dashboards and charts | `dashboard.metadata` (complete dashboard and chart inventory, display names, descriptions, URLs, chart types, tags, exact membership), `tags.excluded` (no tag labels and no tags created) |
| vanilla ingestion, 1 tag, 0 data models, nothing re-patched | `tags.classification` (each dashboard tag is a `RedashTags` tag), `ingest.repeat` (an unchanged re-run keeps every id and version, renamed dashboard, removed tag and changed chart description updated) |
| dashboard/chart include and exclude filters (`filter_mix`, filtered-count floors) | `filter.dashboard.include-one`, `filter.dashboard.exclude-one`, `filter.chart.include`, `filter.chart.exclude`, `filter.mix` |
| `test_lineage` skipped | `lineage.dashboard`, `lineage.chart`, `lineage.prefix-scope` |

Added beyond v1: `deletion.dashboards` (an archived dashboard and its charts are marked deleted) and
`deletion.charts` (a removed widget's chart is marked deleted). Redash has no data models.

Fixed while migrating, each found by a strict assertion here:

- A dashboard's description was the text of its last widget, so any visualization after the text
  box erased it. It is now the text of the last text box.
- A text box was also ingested as a chart named by its widget ID, with an empty display name and
  type `Other`. Text boxes are no longer charts.
- Every CHART visualization became type `Other`, whatever it drew. Its type is now its series type
  (column → Bar, line → Line, pie → Pie, ...); an empty visualization description is no longer
  written as an empty one.

**`features/dashboard/` change.** `ExpectedDashboard.tags` (exact tag FQNs, `frozenset()` for none,
`None` unchecked, the default) and the catalog read now requests dashboard `tags`. Metabase declares
no tags and is unaffected; `meta/test_dashboard_checks.py` covers the new rejections. Tableau,
PowerBI and QuickSight can use it for their native tags.

**Wired into CI.** `redash` is in `ci-nightly.yml`'s default connector list and runs in the
generic `Run CLI E2E v2 tests` step with four workers and no secrets. Remove the v1 Redash test, its
config, its `py-cli-e2e-tests-v1.yml` entry and the `E2E_REDASH_*` secrets only after this suite has passed for
the agreed stability window.

## PowerBI

`powerbi/` owns one PowerBI workspace per test in the shared tenant. At session start it checks the
reviewed fixture in `Test_Workspace_2` by ID (`baseline.py`: three reports, their pages and datasets,
and one tile dashboard) and exports the three lineage reports as `.pbix` into memory. Each test then
creates `cli-e2e-v2-<uuid>`, imports the three reports (each brings its own dataset), adds one empty
dashboard, checks that the workspace holds exactly that, and deletes the whole workspace afterwards,
on success and on failure. Nothing in the tenant that the suite did not create is changed, and no
`.pbix` is committed.

```bash
export E2E_POWERBI_CLIENT_ID=... E2E_POWERBI_CLIENT_SECRET=... E2E_POWERBI_TENANT_ID=...
export E2E_REDSHIFT_HOST_PORT=... E2E_REDSHIFT_USERNAME=... E2E_REDSHIFT_PASSWORD=... E2E_REDSHIFT_DB=dev
python -m pytest ingestion/tests/cli_e2e_v2/powerbi --e2e-contract-check -n 2 -v
```

The service principal must be allowed to create workspaces and use the read-only admin APIs. Every
workflow carries an anchored `projectFilterPattern` for one workspace, which the connector sends as
an exact OData match, so the rest of the tenant never reaches an inventory.

**Admin API budget.** The admin listing is capped at 50 calls per hour per tenant and shared with v1
and with people. One `useAdminApis: true` run spends one `GetGroupsAsAdmin` and one
`GetDashboardsAsAdmin` (test connection) call. Only `datamodel.metadata`, `lineage.datamodel` and
`lineage.prefix-scope` read the scanner, one run each, because dataset tables, columns and M
expressions come from nowhere else; `meta/test_powerbi_cases.py` fails if another test asks for an
admin run. Each of those first scans its own workspace (`PostWorkspaceInfo`, 500 per hour) until the
declared schema is visible, which also guards against scanner lag. The suite runs on two workers.

**Tiles are check-only.** The service principal cannot create tiles (Clone Tile answers 401), so an
owned dashboard is always empty. `dashboard.tiles` and `lineage.report-dashboard` ingest the
fixture's `Lineage Test 1 Dashboard` and its `lineagetest` report from `Test_Workspace_2` through
anchored project and dashboard filters, without admin APIs. A changed fixture fails session setup as
drift; update `baseline.py` in a reviewed PR.

**Lineage.** The datasets read `dev.dbt_jaffle.customers`, `orders` and `customers_model` in Redshift.
Each lineage test ingests exactly those tables read-only into a database service it owns, waits until
search returns them and names that service in `dbServicePrefixes`. The checks compare the exact
neighbours of every data model and report, and the column lineage of every table edge.

v1 → v2 mapping:

| v1 behaviour | v2 contract |
|---|---|
| ingestion without data models, ≥ 79 dashboards and charts tenant-wide | `dashboard.metadata` (complete inventory of the owned workspace: reports and dashboard with their kind, pages as charts, names, URLs, projects) |
| vanilla ingestion, ≥ 20 data models, nothing re-patched | `datamodel.metadata` (type, URL and every table and column with its type), `ingest.repeat` (stable UUIDs and versions) |
| dashboard and chart include/exclude filters | `filter.dashboard.include-one`, `filter.dashboard.exclude-one`, `filter.chart.include`, `filter.chart.exclude`, `filter.mix`, `filter.datamodel.include-one` |
| `test_lineage` (skipped) | `lineage.datamodel`, `lineage.prefix-scope`, `lineage.report-dashboard` |
| personal-workspace dashboards and tiles | `dashboard.tiles` on the reviewed fixture instead |

Added beyond v1: `deletion.dashboards` (a deleted report and dashboard, and the report's pages),
`deletion.datamodels` (PowerBI deletes a dataset's reports with it) and `ingest.update` (a report whose
content is replaced keeps its UUID, a renamed page keeps its chart, a removed page is soft-deleted).
`error.containment` is declared `unsupported` in the inventory: no item can be made to fail on its own.

An imported dataset has no description (it lives in the service, not in the `.pbix`), and the server
lower-cases a top-level column's `dataTypeDisplay`; the expectations encode both.

Fixed while migrating, each found by a strict assertion here:

- Column lineage into a data model matched columns by name across all of its tables, so
  `orders.customer_id` linked to the model's `customers.customer_id`. Each warehouse column now
  links only within the table it loads.
- Only the last report or dashboard of each workspace got its Dashboard -> Chart lineage edges: the
  connector yields a whole workspace in one `yield_dashboard` call, and the shared stage reads the
  one dashboard the context names. The server now draws these edges itself for every dashboard
  (ADR:2026-12-04-the-server-owns-dashboard-to-chart-lineage).

**Wired into CI.** `powerbi` is in `ci-nightly.yml`'s default connector list and runs in its own
`Run PowerBI CLI E2E v2 tests` step, which alone receives the `E2E_POWERBI_*` secrets and the Redshift
secrets (with `E2E_REDSHIFT_DB: dev`). Remove the v1 PowerBI test, its configs and its `py-cli-e2e-tests-v1.yml`
entry only after this suite has passed for the agreed stability window.

## Tableau

Tableau is a shared site that v1 nightly and other teams also use, so `tableau/` never changes
content it did not create. It works in two halves, because the connector reads data models, fields,
upstream tables and custom SQL from Tableau's Metadata API, and that API did not index a freshly
published copy within 28 minutes in two live probes:

- **Catalog and lineage contracts read the template.** The template is the `Analytics Workbook` and
  its published `Sales Summary` datasource. Once per session, `verify_template()` checks it against
  `baseline.py`. Over REST it checks the views, tags and `updatedAt`. In the downloaded files it
  checks the sheets, dashboard zones and custom SQL. In the Metadata API it checks the datasources,
  the 14 fields with their types, the 5 upstream tables and the custom SQL. Any difference fails the
  session as `FixtureDriftError`. Review the template, then edit the baseline. Runs are anchored to
  `^Analytics$` and `^Analytics Workbook$`, so other workbooks in that project stay out.
- **Mutation and filter contracts use owned copies.** Each of those tests creates a project named
  `cli-e2e-v2-<uuid>`. It downloads the template, checks it the same way, and publishes a datasource
  copy plus two workbook copies repointed at that datasource. It then verifies the repoint from the
  stored copy and applies the template's tags. These runs set `includeDataModels=False`, since
  workbooks, views and tags come from REST and are visible at once. The test renames, retags or
  deletes its own copies. Cleanup is registered as soon as the project exists. It deletes every
  recorded LUID before the project and waits for each one to return 404, because Tableau's listings
  lag behind deletes.

```bash
export E2E_TABLEAU_PAT_NAME=... E2E_TABLEAU_PAT_SECRET=... E2E_TABLEAU_HOST_PORT=https://... E2E_TABLEAU_SITE=...
export E2E_REDSHIFT_HOST_PORT=... E2E_REDSHIFT_USERNAME=... E2E_REDSHIFT_PASSWORD=... E2E_REDSHIFT_DB=dev
python -m pytest ingestion/tests/cli_e2e_v2/tableau --e2e-contract-check -n 1 -v
```

A personal access token allows one session: a second sign-in ends the first. The suite therefore
runs serially, signs in and out around each fixture operation, and never holds a session across a
CLI run. In CI the v1 and v2 Tableau jobs share the concurrency group `cli-e2e-tableau-pat`,
because they use the same token.

**Lineage.** The template's datasource reads five tables in the Redshift `dev` database through
custom SQL. Each lineage test ingests exactly those tables, with anchored filters, into a database
service it owns. It names that service in `lineageInformation.dbServicePrefixes`. v1 used
`dbServiceNames`, a key the schema does not define, so its lookups were unscoped. The checks
compare the exact neighbours of the dashboard and of both datasources. `lineage.prefix-scope`
ingests the same tables into a decoy service as well.

v1 → v2 mapping (v1 asserted status-count floors, and most metadata checks sat behind guards):

| v1 behaviour | v2 contract |
|---|---|
| ingestion without tags and data models | `dashboard.metadata` (workbook and all five views by LUID, names, project, URLs, chart types, exact membership), `tags.exclude-flag` |
| vanilla ingestion, tags, data models | `tags.source` (dashboard and every chart), `datamodel.metadata` (embedded and published datasource, types, project, dashboard links) |
| data-model fields, field types, SQL | `datamodel.columns` (all 14 fields with OM type, display type and children), `datamodel.sql` |
| dashboard and data-model lineage (guarded) | `lineage.dashboard`, `lineage.datamodel` (tables → published → embedded → workbook, with the custom SQL on every table edge), `lineage.prefix-scope` |
| filter mix (patterns that matched nothing on this site) | `filter.dashboard.include-one`, `filter.dashboard.exclude-one`, `filter.chart.include`, `filter.chart.exclude` |
| data model include/exclude patterns | `filter.datamodel.exclude` (on the template: both `Sales Summary` datasources excluded, no dashboard links) |

Added beyond v1: `ingest.repeat` (an unchanged re-run keeps every id and version; renamed and retagged workbook, stable UUIDs), `deletion.dashboards`
and `deletion.charts` (a deleted workbook copy, with the other copy kept). `deletion.datamodels` is
declared `unsupported` with the indexing-lag reason.

A calculated field that does not mirror one same-named column is stored as a `RECORD` whose
children are the columns it reads. That is how the connector models every such field, so
`datamodel.columns` encodes it rather than treating it as a type-mapping defect.

Fixed while migrating, found by a strict assertion here: every table an embedded datasource read
*through* its published datasource was also linked directly to the embedded datasource. The
Metadata API lists those tables among the embedded datasource's own. The connector now reads the
published datasource's tables and links only the rest to the embedded datasource.

Remove the v1 Tableau test, its configs and its `py-cli-e2e-tests-v1.yml` entry only after this suite has
passed for the agreed stability window.

## dbt on Redshift

v1 ingested a hand-loaded `dbt_cli_e2e` schema and read the manifest, catalog and run results of a
dbt project someone had run against it from three HTTP URLs kept as CI secrets. `dbt_redshift/`
owns all of it instead. Each test creates an `e2e_rs_<uuid>` schema with the project's two raw
tables (through `redshift/`'s `fresh_redshift_source`, with its own baseline), two OpenMetadata
users and a tag classification, all removed afterwards. It renders the committed artifact
templates for those names and creates the four model relations from the rendered manifest's
compiled SQL, so the warehouse holds exactly what the artifacts describe. The dbt workflow reads
the rendered files through the `local` config source: no dbt secrets, no network fetch.

```bash
export E2E_REDSHIFT_HOST_PORT=... E2E_REDSHIFT_USERNAME=... E2E_REDSHIFT_PASSWORD=...
export E2E_REDSHIFT_DB=dev
python -m pytest ingestion/tests/cli_e2e_v2/dbt_redshift --e2e-contract-check -n 4 -v
```

**Why templates rather than running dbt.** The locked test environment has dbt-core (through
collate-data-diff) but no Redshift adapter, and adding dbt-redshift to the shipped ingestion lock
for a test is not worth its pins. Running dbt per test would also mean a `dbt build` and
`dbt docs generate` against the shared cluster in every test (minutes each, measured), and the
artifacts would change with whatever dbt version CI resolved. The templates are what one real
`dbt build` and `dbt docs generate` (dbt-core 1.12, dbt-redshift 1.11, manifest v12) produced from
`dbt_redshift/project/`, with the schema, database, owners and timestamps replaced by
placeholders and the machine-specific parts (macros, docs blocks, run arguments, environment,
absolute paths) dropped. After editing the
project, refresh them with a dbt that has the Redshift adapter, installed apart from `env/`:

```bash
python -m ingestion.tests.cli_e2e_v2.dbt_redshift.regenerate --dbt /path/to/dbt
```

The offline `meta/test_dbt_redshift_cases.py` parses the rendered templates with the product's
own loader and parser, and fails when a model's raw SQL no longer matches the project file.

`orders.status` has an `accepted_values` test that fails on purpose (the fixture loads one
returned order), so the run results carry a failure, not only passes.

v1 → v2 mapping:

| v1 behaviour | v2 contract |
|---|---|
| vanilla Redshift ingestion, status floors | prerequisite of every scenario; each must also leave the dbt step with zero warnings |
| dbt ingestion, ≤ 10 warnings, ≥ 72 sink records | every scenario: zero errors and zero warnings, then exact persisted state |
| data model has columns, `rawSql`, `sql`, upstream, description, owners, tags | `dbt.data-model` — all six relations: exact raw and compiled SQL, upstream FQNs, declared columns with type, position, description and tags, owners, tags, path, project |
| table description set | `dbt.descriptions` (dbt fills empty ones and keeps a source comment), `dbt.descriptions.override` (`dbtUpdateDescriptions` replaces model comments, never a source's, never with an undeclared one) |
| table owners set | `dbt.owners` — `meta.openmetadata.owner` on the marts, the catalog's relation owner everywhere else |
| table tags set | `dbt.tags` — exact table and column tags, and exactly the two tags created in the classification |
| six dbt `TestDefinition`s exist server-wide | `dbt.tests` — every test case on every relation: FQN, column link, definition, parameters, and the latest result (one `Failed`) |
| lineage (skipped for Redshift: "Lineage not configured") | `dbt.lineage` — exact upstream tables of every relation, recorded as `DbtLineage`, plus column lineage parsed from compiled SQL |

The v1 count of `TestDefinition`s is server-wide state other suites share, so it is replaced by the
per-test-case assertions, which name the definition of each case. Data-model columns are the
columns the project declares, not every catalog column, and carry `dataLength` 1 whatever the
type; both are how the dbt parser has always built them and are not asserted beyond the declared set.

Fixed while migrating, found by a strict assertion here: a column the project declares without a
description reached the data model as an empty description, and from there the table column as
`""` instead of no description. Empty dbt descriptions are now treated as none.

**Reuse across dbt sources.** `features/dbt/` holds what does not depend on the warehouse or on
where the artifacts come from: `artifacts.py` (render templates, create relations from compiled
SQL, turn a real run into templates), `config.py` (the dbt workflow invocation) and `checks.py`
(data model, descriptions, tags, owners, test cases and dbt lineage). Another warehouse needs
its own project, templates and owned-source fixture; the compiled SQL is adapter-specific. The
S3, GCS, Azure and HTTP config sources read the same files, so a suite for one of them uploads
the rendered files and passes its own `dbtConfigSource` to `dbt_invocation` as `config_source`.
dbt Cloud fetches real artifacts from the dbt Cloud API instead of rendering any; see [dbt Cloud](#dbt-cloud).

**Wired into CI.** `dbt_redshift` is in `ci-nightly.yml`'s default connector list and runs in its
own `Run dbt Redshift CLI E2E v2 tests` step with four workers. It receives the same three
`E2E_REDSHIFT_*` secrets as the Redshift v2 step and `E2E_REDSHIFT_DB: dev`; v1's
`E2E_REDSHIFT_DBT_*_HTTP_FILE_PATH` secrets reach no v2 step. Remove the v1 dbt Redshift test,
its configs and those three secrets only after this suite has passed for the agreed stability window.

## dbt Cloud

There is no v1 dbt Cloud suite, so `dbt_cloud/` is new coverage. It runs the `dbt_redshift`
project in dbt Cloud and checks that the dbt workflow, reading the dbt Cloud API, stores exactly
what `dbt_redshift`'s expectations say. The raw tables, users, classification and expected
values are that suite's, imported unchanged.

```bash
export E2E_DBT_CLOUD_URL=... E2E_DBT_CLOUD_ACCOUNT_ID=... E2E_DBT_CLOUD_TOKEN=...
export E2E_DBT_CLOUD_GITHUB_INSTALLATION_ID=...
export E2E_REDSHIFT_HOST_PORT=... E2E_REDSHIFT_USERNAME=... E2E_REDSHIFT_PASSWORD=...
export E2E_REDSHIFT_DB=dev
python -m pytest ingestion/tests/cli_e2e_v2/dbt_cloud --e2e-contract-check -n 4 -v
```

**What it owns.** The account is shared, so each pytest session creates its own `cli-e2e-v2-<id>`
project with its own Redshift connection, credentials, deployment environment and repository
link, and each test creates its own jobs; every one is deleted by id, and each delete is
registered as soon as its object exists. Each test also owns an `e2e_rs_<uuid>` schema with the
raw tables. The token is an account service token; the runs build with the Redshift v2 identity.
Every ingestion names the owned project and job ids (`dbtCloudProjectId`, `dbtCloudJobId`):
without them the workflow would read the account's latest run, which can be anyone's.

**Where the dbt project comes from.** dbt Cloud clones a git repository; it cannot read this
one, because the dbt Cloud GitHub app is not installed on it and a plain HTTPS URL is refused.
The project is a copy of `dbt_redshift/project/` on the `cli-e2e-v2` branch of
`open-metadata/dbt-redshift` (folder `cli-e2e-v2/e2e_shop`), which the app can reach. It differs
only in reading the owned schema and the owners from the environment variables
`DBT_E2E_SCHEMA`, `DBT_E2E_MODEL_OWNER` and `DBT_E2E_FALLBACK_OWNER`, which each job sets. They
are environment variables, not `--vars`, so dbt Cloud's docs generation, which takes no
arguments, sees them too. Change both projects together
(ADR:2026-12-08-dbt-cloud-e2e-builds-a-project-kept-on-a-dbt-redshift-branch).

**The job.** `dbt run`, `dbt test`, then dbt Cloud's "generate docs". The failing
`accepted_values` test fails the `dbt test` step, and dbt Cloud skips any step after a failed
one, but still generates docs. That keeps the last manifest compiled for every model, and the
catalog. Its run_results list every test as compiled only; the dbt workflow reads each step's
file and must keep the `dbt test` step's result. One run takes about 75 seconds; the account
runs at most five at once, hence four workers.

**Owners.** In a real run the catalog names the shared Redshift login as every relation's owner,
and no test can own that user. So the project gives every model and source a project-level
`meta.openmetadata.owner` and the marts override it; `dbt.owners` checks that the override wins.
`dbt_redshift` covers the catalog owner fallback.

**dbt version.** The environment runs dbt Cloud's `latest` track, which is what dbt Cloud users
get; the collate-dbt-artifacts-parser in the lock reads its manifest v12. A new manifest version
fails this suite the night dbt Cloud ships it, which is the signal it is for.

| Contract | What it checks |
|---|---|
| `dbt.data-model`, `dbt.descriptions`, `dbt.descriptions.override`, `dbt.tags`, `dbt.owners`, `dbt.tests`, `dbt.lineage` | as in [dbt on Redshift](#dbt-on-redshift), from one job's latest run |
| `dbt.cloud.multi-job` | two jobs of one environment, one building and generating docs, one only testing and run last: every model's SQL and columns come from the first, every test result from the second |

**Wired into CI.** `dbt_cloud` is in `ci-nightly.yml`'s default connector list and runs in its own
`Run dbt Cloud CLI E2E v2 tests` step with four workers. It receives the four `E2E_DBT_CLOUD_*`
secrets and the same three `E2E_REDSHIFT_*` secrets as the Redshift v2 step, with
`E2E_REDSHIFT_DB: dev`.

## Hive

`hive/` boots a disposable HiveServer2 via testcontainers (`apache/hive:4.2.1`, digest-pinned,
multi-arch, embedded metastore) and owns one Hive database per test, dropped with `CASCADE` on
success and failure. OpenMetadata files every Hive database as a schema under its `default`
database. The image has no authentication or authorization layer, so there is no restricted
ingestion user: every workflow carries an anchored `schemaFilterPattern` for the owned databases,
because `SHOW DATABASES` lists every database in the instance. No secrets, so the `E2E_HIVE_*`
secrets v1 read from a hosted server are gone.

```bash
python -m pytest ingestion/tests/cli_e2e_v2/hive --e2e-contract-check -v
```

Hive enforces no keys and its SQLAlchemy dialect cannot render constraint DDL, so `hive/baseline.py`
renders the declared tables as Hive DDL and seeds each table with one multi-row `INSERT`. Plain Hive
tables are not transactional, so the sample mutation rewrites the table with `INSERT OVERWRITE`
instead of `UPDATE`, and the description change uses `ALTER TABLE ... SET TBLPROPERTIES`.

v1 → v2 mapping:

| v1 behaviour | v2 contract |
|---|---|
| vanilla ingestion, no failures, 3 tables | `catalog.metadata` (complete inventory, types, comments, view) |
| create table + profiler | `profile.metrics` (row counts of every owned table, numeric column metrics) |
| TIME-UNIT partition profile on `birthdate`, 50-YEAR window over every row | `profile.partition.time-unit` (a 30-YEAR window that leaves half the rows out; exact sum, mean, median) |
| profiler over `view_persons` | `profile.views` |
| auto-classification, 6 sample rows | `sample.values.original`, `sample.values.updated`, `sample.values.replacement`, `sample.limit`, `classification.tags` |
| deleted view marked deleted | `deletion.tables` (the table and the view built on it) |
| schema include / exclude filters | `filter.schema.include-one`, `filter.schema.exclude-wins` |
| table include / exclude / mix filters (filtered counts) | `filter.table.include-one`, `filter.table.exclude-one`, `filter.table.mix`, `filter.table.regex-exclude-wins`, `filter.table.exclude-wins` |
| view lineage, 3 column edges | `lineage.view` — the table edge and every projected column |

Added beyond v1: `ingest.repeat`. Hive has no foreign keys, stored procedures or query log the
connector reads, so `fk.relationships`, `procedure.code` and `usage.queries` do not apply.

**Wired into CI.** `hive` is in `ci-nightly.yml`'s default connector list and runs in the generic
`Run CLI E2E v2 tests` step. v1's Hive test is not in `py-cli-e2e-tests-v1.yml`'s default connectors,
so there is no v1 entry to remove; remove the v1 test after this suite has passed for the agreed
stability window.

## Datalake S3

`datalake_s3/` runs against a real S3 bucket. Each test uploads small files under a fresh
`cli-e2e-v2/<uuid>/` prefix, one dataset per format the reader infers columns from (CSV, TSV,
JSON, JSON Lines, Parquet) plus a `.txt` that must not become a table, and deletes exactly the
objects under that prefix afterwards. The workflow sets the connection's `bucketName` and
`prefix`, so it never lists another bucket or another test's files
(ADR:2026-12-09-datalake-s3-e2e-owns-a-prefix-in-one-configured-bucket). OpenMetadata names each
table by its whole object key, prefix included.

```bash
export E2E_DATALAKE_S3_BUCKET=<bucket> E2E_DATALAKE_S3_REGION=<region>
python -m pytest ingestion/tests/cli_e2e_v2/datalake_s3 --e2e-contract-check -n 4 -v
```

AWS credentials come from the default chain, as the CLI's `securityConfig` resolves them. With an
MFA-protected profile, export the session first
(`eval "$(aws configure export-credentials --profile <profile> --format env)"`): the CLI runs as a
subprocess and cannot answer an MFA prompt. The identity needs Get, Put, List and Delete under
`cli-e2e-v2/` in the bucket.

v1 → v2 mapping (v1 was always skipped for lack of AWS credentials, so none of this ran before):

| v1 behaviour | v2 contract |
|---|---|
| vanilla ingestion, 7 tables in a fixed bucket | `catalog.metadata` (every owned table, its file format and inferred column types; the `.txt` is not a table) |
| create table + profiler, 5 profiled tables | `profile.metrics` (row count, min/max, distinct and null counts of one file) |
| 50 sample rows | `sample.values.original`, `sample.values.replacement`, `sample.limit` |
| schema include / exclude filters | `filter.schema.include-one` declared unsupported: one bucket is one schema |
| table include / exclude / mix filters (filtered counts) | `filter.table.include-one`, `filter.table.exclude-one`, `filter.table.mix`, `filter.table.exclude-wins` |

Added beyond v1: `deletion.tables` (a removed object marks only its table deleted) and
`ingest.repeat` (a re-ingest keeps table ids and picks up a column added to the file).

**Wired into CI.** `datalake_s3` is in `ci-nightly.yml`'s default connector list and runs in the
`Run Datalake S3 CLI E2E v2 tests` step, with credentials from the role the workflow's
`configure aws credentials` step assumes (`E2E_AWS_IAM_ROLE_ARN`). v1's skipped test stays in
`py-cli-e2e-tests-v1.yml` until this suite has passed for the agreed stability window.

## Athena

Athena cannot run in a container, so `athena/` owns one fresh Glue database per test
(`cli-e2e-v2-athena-<uuid>`, parameter `owner=cli-e2e-v2`) whose tables live under one fresh S3 prefix,
`<data root>/<database>/`. Cleanup deletes that database's Glue tables, the database and every object
under that prefix, on success and failure, and refuses any name or prefix it did not create. Every
workflow carries an anchored `schemaFilterPattern` for the owned databases, because the catalog also
holds unowned ones; the invocation helper rejects a schema filter naming anything else. Missing
configuration is an error, not a skip. Recorded in
ADR:2026-12-15-athena-e2e-owns-one-glue-database-per-test.

```bash
export E2E_ATHENA_REGION=... E2E_ATHENA_S3STAGINGDIR=s3://.../ E2E_ATHENA_WORKGROUP=...
export E2E_ATHENA_DATA_ROOT=s3://.../prefix/   # optional; default s3://<staging bucket>/cli-e2e-v2/
python -m pytest ingestion/tests/cli_e2e_v2/athena --e2e-contract-check -v
```

AWS credentials come from the default chain, for the fixtures and the CLI alike (`awsConfig` sets only
the region). In CI that is the role `configure-aws-credentials` assumes; locally, export temporary
credentials or select a profile with `AWS_PROFILE`. Athena tables are Glue entries over S3, so the
baseline writes Hive (`STORED AS PARQUET`) and Iceberg DDL rather than SQLAlchemy `create_all`.

**IAM.** One identity seeds and ingests. It needs, on the owned databases and prefix:

| Service | Actions |
|---|---|
| Athena (workgroup) | `StartQueryExecution`, `GetQueryExecution`, `GetQueryResults`, `StopQueryExecution`, `GetWorkGroup`, `ListTableMetadata`, `GetTableMetadata`, `ListDatabases`, `GetDataCatalog` |
| Glue | `CreateDatabase`, `DeleteDatabase`, `GetDatabase`, `GetDatabases`, `CreateTable`, `UpdateTable`, `DeleteTable`, `GetTable`, `GetTables`, `GetPartitions`, `BatchCreatePartition`, `CreatePartition` |
| S3 (data root) | `ListBucket`, `GetObject`, `PutObject`, `DeleteObject`, `GetBucketLocation` |
| S3 (staging dir) | `ListBucket`, `GetObject`, `PutObject`, `GetBucketLocation` |
| Lake Formation | `GetResourceLFTags` (optional: without it ingestion only warns that LF-tags were skipped) |

v1 → v2 mapping. v1 was skipped wholesale (`pytestmark = skip`, "AWS credentials not available"),
read a pre-existing, unowned `e2e_db` and asserted only status-count floors:

| v1 behaviour | v2 contract |
|---|---|
| vanilla ingestion, no failures, ≥ 7 records | `catalog.metadata` (complete inventory, native types, descriptions, External / Iceberg / Partitioned / View table types) |
| profiler on ≥ 2 tables (`profileSample: 5`) | `profile.metrics` (exact row counts on every table format, column metrics) |
| auto-classification, 50 sample rows | `sample.limit`, `classification.tags` |
| schema include filter | `filter.schema.include-one`, `filter.schema.exclude-wins` |
| table include `.*customers.*` / exclude `.*sales.*` / mix (filtered-count floors) | `filter.table.include-one`, `filter.table.exclude-one`, `filter.table.regex-exclude-wins`, `filter.table.exclude-wins` |
| deleted table (`delete_table_and_view` was a no-op) | `deletion.tables` |

Added beyond v1: `schema.description` (the Glue database description), `partition.columns` (Hive
partition keys become `tablePartition`), `lineage.view`, `ingest.repeat`, `sample.values.native`,
`sample.values.replacement` (on the Iceberg table, the only format Athena can `UPDATE`).
`fk.relationships` and `procedure.code` are declared `unsupported`: Glue tables have no keys and
Athena has no stored procedures. v1's lineage test skipped itself, its usage test has an empty body,
and it configured no time partition or data-quality case.

Ingestion maps `tinyint` and `smallint` to `INT` and `double` to `FLOAT` (`athena/utils.py`); the
suite encodes what OM stores rather than renaming types for existing tables.

**Wired into CI.** `athena` is in `ci-nightly.yml`'s default connector list and runs with four workers
in its own step, which receives only the `E2E_ATHENA_*` values; the AWS role comes from the job's
existing `configure-aws-credentials` step. The role only reaches `cli-e2e-v2-*` Glue databases and
buckets, so the owned database prefix and the staging bucket must keep that name.
Remove the v1 Athena test and its `ci-nightly.yml` default connector entry only after this suite has
passed for the agreed stability window.

## QuickSight

QuickSight cannot run in a container, so `quicksight/` owns one run per test,
`cli-e2e-v2-quicksight-<uuid>`: a Glue database with two tables over an empty owned S3 prefix, an
Athena data source, one `DIRECT_QUERY` dataset per table and two dashboards built from a
`Definition`. Every ID starts with the run, the dashboards' display names start with it too, and
every workflow carries a dashboard filter anchored to it, because the account holds dashboards the
suite does not own. Cleanup is registered before each create and deletes exactly what was created,
newest first, on success and failure; it refuses any name outside the run. Recorded in
ADR:2026-12-17-quicksight-e2e-owns-one-run-per-test.

```bash
export E2E_QUICKSIGHT_AWS_ACCOUNTID=... E2E_QUICKSIGHT_REGION=...
export E2E_QUICKSIGHT_ATHENA_S3STAGINGDIR=s3://cli-e2e-v2-.../ E2E_QUICKSIGHT_ATHENA_WORKGROUP=...
python -m pytest ingestion/tests/cli_e2e_v2/quicksight --e2e-contract-check -v
```

AWS credentials come from the default chain for the fixtures and the CLI alike. The staging
directory's bucket also holds the owned table locations, so it must be a `cli-e2e-v2-*` bucket.

**IAM.** The identity needs Glue create/get/delete on `cli-e2e-v2-*` databases and their tables
(`DeleteDatabase` is also checked against `userDefinedFunction/<database>/*`), Athena query access
on the workgroup, and QuickSight `CreateDataSource`, `CreateDataSet`, `CreateDashboard`, their
`Describe*`/`Delete*`, `PassDataSource`, `PassDataSet` on `cli-e2e-v2-*` IDs plus the account-wide
`List*` calls the connector makes. QuickSight itself must have its service role set up with Athena
and S3 access to the staging bucket, or every Athena data source fails to create.

v1 → v2 mapping. v1 read whatever dashboards the account held and asserted only count floors:

| v1 behaviour | v2 contract |
|---|---|
| vanilla ingestion, ≥ 6 dashboards and charts | `dashboard.metadata` (exact dashboards, sheets as charts, names, descriptions, URLs) |
| dashboard include `^test$` / exclude | `filter.dashboard.include-one`, `filter.dashboard.exclude-one` |
| chart include / exclude | `filter.chart.include`, `filter.chart.exclude`, `filter.mix` (a dashboard keeps its URL with every sheet filtered out) |
| re-ingest after patch (count floor) | `ingest.repeat` (IDs and versions kept, a new dashboard picked up) |
| lineage and data models skipped (0 expected) | `datamodel.metadata`, `datamodel.columns`, `lineage.datamodel` (Athena table → dataset → dashboard), `lineage.prefix-scope` (decoy Athena service ignored) |

Added beyond v1: `deletion.dashboards` (the dashboard and its sheets) and `deletion.datamodels`.
`deletion.charts` is declared unsupported: removing one sheet needs `UpdateDashboard`, which the E2E
role does not grant.

**Wired into CI.** `quicksight` is in `ci-nightly.yml`'s default connector list and runs with four
workers in its own step, which receives only the `E2E_QUICKSIGHT_*` values and the Athena staging
directory and workgroup; the AWS role comes from the job's existing `configure-aws-credentials`
step. Remove the v1 QuickSight test and its `py-cli-e2e-tests-v1.yml` entry only after this suite
has passed for the agreed stability window.
