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

This metadata query supplies creation time only. Source modification mapping is
tracked separately in [Collate issue 8137](https://github.com/open-metadata/openmetadata-collate/issues/8137):
`LAST_ALTERED` includes background maintenance and statements affecting no rows,
while `LAST_DDL` does not cover data changes. Existing lifecycle observations
from usage ingestion continue to follow the shared merge rules.

`TableProfile.createDateTime` can record the same source creation concept when
profiling runs. `TableProfile.timestamp` records the profile execution time, and
Snowflake system profiles record historical operations. None of these profile
timestamps is substituted for an unavailable source lifecycle timestamp.
