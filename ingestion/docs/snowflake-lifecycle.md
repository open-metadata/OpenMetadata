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

Source modification history is **off by default**. Set
`source.serviceConnection.config.includeTableUpdateHistory` to `true` to enable
it for Snowflake metadata ingestion. This workflow fragment omits the existing
authentication and other connection fields:

```yaml
source:
  serviceConnection:
    config:
      type: Snowflake
      includeTableUpdateHistory: true
```

When the flag is omitted or `false`, lifecycle enrichment still reads
`TABLES.CREATED` but performs no lifecycle `ACCESS_HISTORY`/`QUERY_HISTORY`
queries, transaction descriptions or history-availability probes. It emits no
new modification observation and preserves any previously stored lifecycle update
through the existing server merge. A fresh catalog table can therefore have
creation populated and modification absent.

This setting is independent of the lineage settings `useAccessHistory` and
`accessHistoryChunkSize`, and the profiler setting `systemMetricsBatchSize`.
Separate lineage and profiler workflows retain their own history reads.

When explicitly enabled, metadata ingestion reads the configured Account Usage
`ACCESS_HISTORY` and `QUERY_HISTORY` views. It joins their write targets to current `TABLES.TABLE_ID`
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

Only Account Usage `BASE TABLE` records are eligible for modification observations.
This includes the transient tables used in live verification. Temporary, external,
event, materialized-view and other specialized table behavior is not established
by that verification. COPY, TRUNCATE, column type/rename changes and other
unsupported operations remain absent rather than borrowing a broader timestamp.

Enabled history reads cover the last seven days and at most 10,000 candidate rows per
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

Access History can lag by three hours and Query History by 45 minutes. When the
flag is enabled, missing or inaccessible history warns and leaves creation
ingestion operational. For each schema with creation observations, the enabled
reader performs one history query and up to 500 transaction descriptions, in
addition to the creation query. The candidate limit bounds returned rows, not
the underlying history scan/sort work, warehouse time or credit cost. The opt-in
avoids adding this work to default metadata runs; it does not make enabled reads
free. No credit-cost benchmark is claimed. See [Access History](https://docs.snowflake.com/en/sql-reference/account-usage/access_history),
[Query History](https://docs.snowflake.com/en/sql-reference/account-usage/query_history)
and [DESCRIBE TRANSACTION](https://docs.snowflake.com/en/sql-reference/sql/desc-transaction).

### Why these sources

Live tests on December 2 and 8, 2026 established the following distinctions:

The native investigations and ingestion/profiler comparisons recorded below
preceded the configuration flag. Their modification observations describe the
reader now enabled by `includeTableUpdateHistory: true`.

| Source                           | Evidence and choice                                                                                                                                                   |
| -------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `CREATED`                        | Stayed constant through reads, DML, column addition, comments and configuration; usable creation source.                                                              |
| `LAST_ALTERED`                   | Advanced for a zero-row update, comments and retention settings. Snowflake additionally documents maintenance updates; unsuitable for the requested strict meaning.   |
| `LAST_DDL`                       | Advanced for column addition and metadata/configuration changes; omitted tested data writes.                                                                          |
| Query/Access History             | Identified actual physical targets and operations, but recorded a rolled-back update as successful with one affected row. Requires separate transaction verification. |
| `DESCRIBE TRANSACTION`           | Distinguished committed and rolled-back autocommit/explicit writes, including transactions six days old. Supplies actual commit completion time.                      |
| `TABLE_DML_HISTORY`              | Hourly activity buckets cannot supply an exact last-change observation.                                                                                               |
| `SYSTEM$LAST_CHANGE_COMMIT_TIME` | A change token, not a supported timestamp mapping; missed tested structural changes.                                                                                  |

### Background and metadata-only activity

Snowflake explicitly includes background metadata maintenance in `LAST_ALTERED`.
That field is never selected by the lifecycle reader. A change to it alone cannot
advance `lifeCycle.updated`: the reader requires an allowed write with positive
row effects and a verified commit, or explicit supported column-change evidence.
This is an assessment of the selection rule, not a claim that every Snowflake
maintenance service was induced in a test.

Live checks separately exercised read-only SELECT, profiler-style reads, table
comments and retention configuration. Reads left the tested metadata unchanged;
comments and retention advanced `LAST_ALTERED`/`LAST_DDL` while `CREATED` stayed
constant. Reader regressions reject comment/retention properties, zero-row writes,
rolled-back writes and nonqualifying query types. An untouched control table
remained unchanged during observation. Automatic clustering and asynchronous
maintenance were not forced; their documented metadata side effects are why the
broad fields cannot serve as a fallback. See the
[TABLES usage notes](https://docs.snowflake.com/en/sql-reference/account-usage/tables#usage-notes).

### Shared ownership and profiling

Snowflake owns history selection, physical identity and transaction verification.
The existing shared lifecycle mixin owns optional aspects, worker-context caching
and epoch-millisecond conversion; the deferred REST sink patches after entity
creation. The server owns minimum creation/maximum activity merging. Redshift
keeps its created-only query; BigQuery keeps its own modification/sharding
extraction. No Snowflake mapping is imposed on other connectors.

The cross-connector assessment preceded the Snowflake mapping. It identified the
following ownership boundaries and regression requirements:

| Consumer                  | Existing extraction and decision                                                                                                           | Verification                                                                                                                                                                                                                         |
| ------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------ | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| Snowflake                 | Activate the existing created-only query; add verified history in its connector.                                                           | Native fresh/repeat metadata CLI ingestion, committed data and same-value writes, column ADD, zero-row/rollback exclusion and UTC/Asia-Kolkata conversion.                                                                           |
| Redshift                  | Keep `svv_table_info` creation extraction and the shared lifecycle mixin; do not infer a Snowflake-style update.                           | Existing connector and shared-mixin unit regressions. No live Redshift account was used.                                                                                                                                             |
| BigQuery                  | Keep native table modification/creation and custom shard-family handling; reuse shared timestamp conversion and persistence.               | Existing shard regressions and native fresh/repeat ingestion of a read-only table into Docker, exact Table API milliseconds and no profiles. Source mutation tests were denied by the supplied account's table-creation permissions. |
| Other lifecycle producers | dbt, Hex and Sigma produce observations independently of this query mixin. The shared sink/server shape and merge contract stay unchanged. | Shared lifecycle, usage/parser and service-policy regressions; real REST merge and ordinary PUT preservation checks.                                                                                                                 |

The demonstrated shared defect was cache ownership: a single source-wide entry
allowed concurrent schema workers to evict each other's results. The fix belongs
in the shared mixin's worker context. Source selection, transaction verification
and physical identity remain Snowflake-specific. Neither the shared converter nor
the deferred sink needed a new wire field or a Snowflake special case.

Collate's Snowflake ServiceSpec copies the upstream specification and replaces
only its connection class. A focused import check with the current extension and
PR ingestion source confirmed that the metadata source and usage lifecycle policy
are retained. No extension wire contract is introduced.

`TableProfile.createDateTime` can record the same source creation concept when
profiling runs. `TableProfile.timestamp` records profile execution time, and
Snowflake system profiles record historical operations. Their existing extraction
does not establish committed structural and data changes, so profile history is
not reused as lifecycle evidence and its behavior is unchanged.

Live native comparisons confirmed that stored INSERT/UPDATE system-profile times
and affected-row counts matched Query History's statement observations. Those
times can differ from the transaction completion time used by lifecycle. Metadata
ingestion populated lifecycle before any profiler ran, and a table-metrics
profiler repeat preserved the recorded lifecycle values.

A source-built Docker backend also passed two full Snowflake profiler
CLI runs, including system metrics. Both runs had zero source/sink errors or
warnings; stored INSERT/UPDATE times and affected-row counts matched native Query
History exactly, with no duplicated system events. Before Account Usage creation
became visible, lifecycle remained absent through those runs instead of adopting
profile execution time. Replaying the earlier native history against already
populated lifecycle records also preserved all values. A BigQuery metadata repeat
against that backend still matched the native Table API exactly.

A separate existing server date-format defect affects
`TableProfile.createDateTime`: Python's `.012000Z` was parsed as 12,000
milliseconds rather than 12 milliseconds. The source/Python value was correct;
the server's six-`S` `SimpleDateFormat` caused the discrepancy. Lifecycle integer
epoch milliseconds are unaffected. This PR does not change the global formatter
or reinterpret older stored dates; that requires a compatibility policy for
historical serialized values. Do not use the profile creation field to repair
source lifecycle or claim their observed precision is equivalent.

Snowflake usage/query-log workflows retain query counts, joins and access
observations. They no longer infer source creation/modification from staged SQL
query timestamps: those records do not establish commit outcome, and their dates
are daily buckets. The actual connection type selects this policy through the
connector ServiceSpec. Other connectors retain their existing available policies.
If an optional service specification cannot load, access/usage remain available
while unverified mutation inference is suppressed with a warning.

This mutation-inference policy remains in force when
`includeTableUpdateHistory` is `false`; disabling verified history does not
restore unverified SQL inference or introduce a `LAST_ALTERED` fallback.

The existing server merge preserves previously stored later updates even if an
older usage run inferred them incorrectly. This change prevents new unverified
writes; it does not silently reset existing values.

### Reproducing the supported checks

1. Use an authorized test schema and an ingestion role with the view and transaction
   visibility described above. Keep credentials in the connection's supported
   secret/environment mechanism; do not put keys in committed YAML.
2. With `includeTableUpdateHistory` omitted or `false`, verify that lifecycle
   enrichment collects available creation metadata without executing its history
   queries. Existing modification observations must remain preserved.
3. Enable `includeTableUpdateHistory` and restrict database, schema and table filters to uniquely named owned fixtures.
   Create separate tables for a committed UPDATE, a same-value UPDATE, a
   zero-row/rolled-back UPDATE and an unconditional column ADD. Record native
   creation, transaction completion and DDL end times independently.
4. Run metadata ingestion before history becomes visible: unavailable aspects must
   stay absent. After TABLES, Query History and Access History are available, run
   again, including under Asia/Kolkata, and compare catalog lifecycle values with
   native epoch milliseconds. The December 8 native run observed TABLES visibility
   after about 25 minutes; this is not a latency guarantee.
5. Ingest into a fresh catalog identity after native visibility and repeat against
   that identity. Verify exact timestamps, stable entity identity, preserved
   omitted aspects and no requirement for table/column profiles.
6. Run profiling and edit a catalog description independently. Check that neither
   advances the source lifecycle. Compare system-profile operation times with
   statement history, keeping their meaning separate from commit time.
7. Remove only the owned source fixtures and verify cleanup.

The live runs used an administrative Snowflake role; minimum-role/cross-user
verification and production credit benchmarking are not claimed. Additional
operations/table types, invalid historical-value repair and the global profile
date-format bug are separate follow-ups, not fabricated lifecycle fallbacks.
