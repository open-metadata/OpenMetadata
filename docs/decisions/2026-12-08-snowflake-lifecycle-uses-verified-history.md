# Snowflake source modification observations require verified history

- **Status:** Accepted
- **Revisions:** v1 2026-12-08 (initial) · v2 2026-12-08 (make modification history an explicit opt-in)
- **Deciders:** PR author, following the requested history-based approach
- **Guard:** `test_snowflake_lifecycle_history.py`, `test_snowflake_life_cycle.py`, `test_metadata_usage.py`
- **Related:** open-metadata/openmetadata-collate#8137; ADR:2026-11-03-source-lifecycle-merges-earliest-creation-and-latest-activity

## Context

The requested source modification time describes writes to data or changes to table structure.
The user explicitly selected committed row writes, including updates that retain the same value;
no claim of a net content difference is made. Snowflake
`LAST_ALTERED` also includes maintenance and zero-row statements. `LAST_DDL` misses data changes
and includes configuration changes. Live investigation demonstrated a rolled-back update in
Query History with success status and a positive affected-row count, and in Access History's
modified objects. Statement success alone cannot establish a committed source change.

## Decision

Keep source creation from the configured Account Usage `TABLES.CREATED`. Read modification
observations during metadata ingestion by joining Query History and Access History to the
current, non-dropped table's physical `TABLE_ID`. Also require its creation time to match
live `INFORMATION_SCHEMA.TABLES`, because Account Usage can temporarily expose a replaced
incarnation as alive. Reject events that predate the matched creation time. Do not infer a target from the query's current
schema or reuse observations from a dropped physical table with the same name.

Accept supported single-target INSERT, UPDATE, DELETE and MERGE statements with positive row
effects only after `DESCRIBE TRANSACTION` confirms the matching transaction committed. Use its
`ended_on` as the observation time. It may precede Query History's statement end because query
finalization continues after commit. Successful structural DDL with explicit column ADD/DROP
evidence uses the statement's end time; a successful DDL statement commits independently.
Require available DDL text and omit statements containing an IF keyword, including conditional
ADD/DROP statements that may be no-ops. Metadata-only properties and unverified operation shapes
supply no update observation.

Read the last seven days, with at most 10,000 candidate rows per schema. Fetch one extra row to
detect truncation; an overflowing schema supplies no modification observations. Bound transaction
descriptions to 500 per schema and cache their outcomes locally (maximum 512 entries, including
misses). These fixed limits bound returned candidates, transaction descriptions and cached
outcomes; they do not set a warehouse-time or credit ceiling. History activation follows the
v2 amendment below.
Budget exhaustion and unavailable transaction evidence supply no guessed timestamp.

Use timezone-aware observations and the existing millisecond conversion, deferred sink, missing
aspect preservation and minimum-creation/maximum-activity merge. History is delayed and bounded:
this is the latest verified observation available in that window, not a completeness claim for
all Snowflake operations. Missing privileges, edition support or history preserve creation and
leave new modification observations absent, with a warning.

The usage workflow selects a connector-provided lifecycle policy from the actual service
connection's ServiceSpec, including query-log usage. Snowflake retains access observations but
stops inferring creation/modification from staged SQL and daily query buckets. If the optional
service specification is unavailable, preserve access/usage but suppress mutation inference.
Other available connector specifications retain the existing default policy.

## Consequences

Profiling remains independent and retains its historical operation meaning. Its SQL parsing and
profile execution times are not substituted for lifecycle observations. Creation still works
without access to the additional history views. Access History requires Enterprise Edition or
higher, suitable view permissions and visibility to describe the relevant transactions.

The first implementation intentionally omits unsupported writes, ambiguous multi-target
statements, unavailable/zero transaction IDs, and structural operations without explicit supported
evidence. A missing observation does not erase a previously stored lifecycle value. Existing
values inferred by older usage runs are not retrospectively repaired by the maximum merge; such
repair requires separate evidence and an explicit reset policy. Expanding supported cases or
changing the observation meaning requires evidence, regressions and an amendment to this record.

## Amendment — v2 2026-12-08: modification history is off by default

Per-schema history scans and up to 500 transaction descriptions can add work to every ordinary
metadata run; result limits do not bound the underlying join/sort cost. Add the Snowflake
connection flag `includeTableUpdateHistory`, defaulting to `false`, so this extra lifecycle
history work requires an explicit choice.

When omitted or false, metadata lifecycle enrichment continues to read `TABLES.CREATED` but
does not call the modification history reader, issue its `ACCESS_HISTORY`/`QUERY_HISTORY`
queries, describe transactions or probe history availability. It emits no new modification
observation; the server still preserves any stored valid update. When true, it runs the verified
history reader described above, with the same bounds, evidence rules and failure behavior.

Keep this flag independent of `useAccessHistory` and `accessHistoryChunkSize` for lineage and
`systemMetricsBatchSize` for profiling. Their workflows retain their own history behavior.
Snowflake usage continues suppressing unverified mutation inference even when the new flag is
off; there is no fallback to `LAST_ALTERED`, daily buckets or merely successful SQL statements.

The opt-in changes activation, not query efficiency or failure handling once enabled. Prior
native history investigations predate this flag; their results describe the enabled reader.
Regressions must prove omitted/false configuration skips lifecycle history at the SQL boundary
while retaining creation, and explicit true configuration still emits verified updates.
