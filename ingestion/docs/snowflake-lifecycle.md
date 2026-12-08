# Snowflake source lifecycle timestamps

Snowflake metadata ingestion emits a table's source creation time as
`lifeCycle.created.timestamp`, in epoch milliseconds. It reads `CREATED` from the
configured `accountUsageSchema.TABLES` view and includes only records whose
`DELETED` value is null. Each worker context caches at most one schema's lifecycle
result for reuse across its tables. Concurrent workers do not evict each other's
results, and the cache is released when the context ends. A profiler run is not
required.

The ingestion role needs access to the configured Account Usage views. For the
standard `SNOWFLAKE.ACCOUNT_USAGE.TABLES` view, Snowflake documents the
`SNOWFLAKE.OBJECT_VIEWER` database role. Account Usage metadata can lag by up to
90 minutes: a new table may be discovered before its creation timestamp becomes
available. An unavailable timestamp remains absent; a later metadata run can
populate it. See [TABLES](https://docs.snowflake.com/en/sql-reference/account-usage/tables)
and [Snowflake database roles](https://docs.snowflake.com/en/sql-reference/snowflake-db-roles).

The server retains the earliest known creation timestamp and preserves valid
observations when later metadata runs omit them. Recreating a physical table
under the same catalog identity therefore retains that identity's earliest
known creation time, as described in
[the shared lifecycle merge decision](../../docs/decisions/2026-11-03-source-lifecycle-merges-earliest-creation-and-latest-activity.md).

## Source modification observations

Metadata ingestion also reads the configured Account Usage `ACCESS_HISTORY` and
`QUERY_HISTORY` views. It joins their write targets to current `TABLES.TABLE_ID`
values and checks their creation time against live `INFORMATION_SCHEMA.TABLES`.
A stale Account Usage row for a replaced table supplies no update observation.
Events before the current table was created are also excluded.
The result follows
ADR:2026-12-08-snowflake-lifecycle-uses-verified-history.

Supported observations are:

- INSERT, UPDATE, DELETE and MERGE with positive affected-row counts and exactly
  one modified table, after `DESCRIBE TRANSACTION` confirms that transaction
  committed. The timestamp is the transaction's `ended_on`, including for
  explicit transactions committed after their statements finish. A committed
  row write counts even if it writes the same value; the affected-row count
  must still be positive. This records writes, not a comparison of before/after
  table contents.
- Successful ALTER TABLE operations with explicit column ADD/DROP history
  properties and unconditional SQL. Conditional `IF EXISTS`/`IF NOT EXISTS`
  statements and unavailable SQL text supply no observation. The timestamp is the statement's end time. Snowflake executes
  successful DDL as its own committed transaction.

Unknown, failed, running or rolled-back transactions, zero-row writes, ambiguous
multi-target statements, and unsupported structural/property changes supply no
modification observation. There is no fallback to `LAST_ALTERED`, `LAST_DDL`,
profile execution time, a change token, or an hourly history bucket.

History reads cover the last seven days and at most 10,000 candidate rows per
schema. If the extra-row overflow check detects more, that schema supplies no
updates and logs a warning. Transaction verification has a 500-description
budget per schema and a local 512-entry cache that includes misses. Exhausting
the budget leaves additional transactions unverified. Results are cached with
creation observations in the existing worker context.

This value is the **latest supported, verified observation available to the
metadata run**. History latency, retention, visibility, budgets and unsupported
operations can leave the observation older than an actual source change or
absent. A fresh ingestion cannot reconstruct an update older than its history
window. Omitted observations preserve previously stored values; they do not
prove the table has never changed.

### Permissions, latency and cost

Creation requires access to the configured TABLES view. Modification additionally
requires Access History (Enterprise Edition or higher), Query History, and
visibility to describe the relevant transactions. For standard Account Usage,
Snowflake documents `GOVERNANCE_VIEWER` for Access History and `USAGE_VIEWER` for
Query History; grant only the access required for the selected views. Completed
transaction visibility must also be verified for the ingestion role. The live
checks used an administrative role, so they do not establish a minimum grant set.

Access History can lag by three hours and Query History by 45 minutes. Missing
or inaccessible history warns and leaves creation ingestion operational. Per
schema, the reader performs one bounded history query and up to 500 transaction
descriptions, in addition to the creation query. No credit-cost benchmark is
claimed. See [Access History](https://docs.snowflake.com/en/sql-reference/account-usage/access_history),
[Query History](https://docs.snowflake.com/en/sql-reference/account-usage/query_history)
and [DESCRIBE TRANSACTION](https://docs.snowflake.com/en/sql-reference/sql/desc-transaction).

### Why these sources

Live tests on December 2 and 8, 2026 established the following distinctions:

| Source | Evidence and choice |
| --- | --- |
| `CREATED` | Stayed constant through reads, DML, column addition, comments and configuration; usable creation source. |
| `LAST_ALTERED` | Advanced for a zero-row update, comments and retention settings. Snowflake additionally documents maintenance updates; unsuitable for the requested strict meaning. |
| `LAST_DDL` | Advanced for column addition and metadata/configuration changes; omitted tested data writes. |
| Query/Access History | Identified actual physical targets and operations, but recorded a rolled-back update as successful with one affected row. Requires separate transaction verification. |
| `DESCRIBE TRANSACTION` | Distinguished committed and rolled-back autocommit/explicit writes, including transactions six days old. Supplies actual commit completion time. |
| `TABLE_DML_HISTORY` | Hourly activity buckets cannot supply an exact last-change observation. |
| `SYSTEM$LAST_CHANGE_COMMIT_TIME` | A change token, not a supported timestamp mapping; missed tested structural changes. |

### Shared ownership and profiling

Snowflake owns history selection, physical identity and transaction verification.
The existing shared lifecycle mixin owns optional aspects, worker-context caching
and epoch-millisecond conversion; the deferred REST sink patches after entity
creation. The server owns minimum creation/maximum activity merging. Redshift
keeps its created-only query; BigQuery keeps its own modification/sharding
extraction. No Snowflake mapping is imposed on other connectors.

`TableProfile.createDateTime` can record the same source creation concept when
profiling runs. `TableProfile.timestamp` records profile execution time, and
Snowflake system profiles record historical operations. Their existing extraction
does not establish committed structural and data changes, so profile history is
not reused as lifecycle evidence and its behavior is unchanged.

Snowflake usage/query-log workflows retain query counts, joins and access
observations. They no longer infer source creation/modification from staged SQL
query timestamps: those records do not establish commit outcome, and their dates
are daily buckets. The actual connection type selects this policy through the
connector ServiceSpec. Other connectors retain their existing available policies.
If an optional service specification cannot load, access/usage remain available
while unverified mutation inference is suppressed with a warning.

The existing server merge preserves previously stored later updates even if an
older usage run inferred them incorrectly. This change prevents new unverified
writes; it does not silently reset existing values.

Full CLI-to-catalog persistence, minimum-role/cross-user verification, additional
Snowflake table/operation types, real profiler-history comparisons, and table
UI labels/empty states/E2E remain acceptance work for
[issue 8137](https://github.com/open-metadata/openmetadata-collate/issues/8137).
