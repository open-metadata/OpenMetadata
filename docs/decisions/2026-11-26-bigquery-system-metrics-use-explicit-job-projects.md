# BigQuery system metrics use explicit job projects and one UTC window

- **Status:** Accepted
- **Revisions:** v1 2026-11-26 (initial) · v2 2026-12-18 (profiler settings and project count) · v3 2026-12-23 (batched SQL aggregation)
- **Deciders:** OpenMetadata contributors
- **Guard:** BigQuery profiler SQL and system profile unit tests, `test_system_metrics_window.py`, `IngestionWorkflowForm.test.tsx`, and the two-project BigQuery CLI profile test
- **Related:** [#37983](https://github.com/open-metadata/OpenMetadata/issues/37983), ADR:2026-11-03-bigquery-daily-shards-use-stable-logical-tables, ADR:2026-10-15-snowflake-system-metrics-scan-query-history-per-table-batch

## Context

BigQuery records DML history in the project and region that executed the job. The profile store replaces rows with the same table, millisecond, and operation. Scanning one project can miss legitimate activity, and writing each job separately can overwrite another job's effect.

## Decision

Read the billing project's regional jobs view, or the destination project's view when no billing project is set. Append up to 10 explicitly configured projects and scan each unique view once per table in `usageLocation`. Keep the destination table, the history projects, and the execution project independent.

Capture one UTC calendar window at the start of the run. Allow 1–30 dates, with the run's date and the preceding date as the default. Select eligible jobs by start time and prune creation-time partitions with two extra dates for BigQuery's maximum configured queue wait. Read successful DML for the exact destination. Deduplicate by region, jobs project, and job ID, then sum the row effects by millisecond and operation. Cap each table scan at 50,000 job records and 10,000 output buckets. A failed, conflicting, or over-limit scan omits the whole table's system profile for that run.

## Consequences

Each authorized additional project adds a view scan. The caps bound client memory and write size. Evaluate billed bytes and duration before enabling the wider scope. If per-table scans exceed the staging budget, use the existing profiler table batch window to share scans while keeping exact table filters and complete buckets.

A replay with the same scope can replace a bucket with newly visible jobs. Writers on the same table must use the same scope. A rollback to a narrower scope must avoid writing buckets that overlap the larger scope. The counts describe completed DML statements and can include statements from rolled-back transactions.

## Amendment — 2026-12-18

`systemMetricsJobProjectIds` and `systemMetricsLookbackDays` live on `DatabaseServiceProfilerPipeline` (`sourceConfig.config`), not on `BigQueryConnection` (which sets `additionalProperties: false`). Because #38936 only existed on `main` and never shipped in a release, there is no automatic migration; installations that stored those fields on `BigQueryConnection` must manually remove them and move them to the profiler pipeline before upgrading, or the stored BigQuery service will fail to load. The form lets users edit and save them before selecting `system`, since Scope & Behaviour appears before the metric selector. Only `system` uses these settings.

Every system-metrics computer (BigQuery, Databricks, UnityCatalog, Exasol, Redshift and Snowflake) reads activity in the half-open UTC calendar-day interval `[start, end)` from `SystemMetricsWindow.for_run(run_started_at, days)`, ending at the next UTC midnight after the run starts. Pipelines can request 1–30 calendar days with a default of 2 (today and yesterday in UTC), subject to source retention.

The BigQuery project list has no application-level count limit. A pipeline can cover more than ten execution projects without splitting writes to the same table across pipelines. Each additional distinct project increases query size and scan cost. BigQuery query limits and the collector's row and output limits still apply.

## Amendment — 2026-12-23

For [#41600](https://github.com/open-metadata/OpenMetadata/issues/41600), the profiler uses its existing table batch window to share a regional query across up to 50 destinations in one project. The query binds exact dataset and table pairs and reads each configured jobs view once per batch. Standalone tables and physical names that do not match the registered batch use a single-table scan.

Group copies of each destination's job by execution project and job ID before expanding DML operations. Compare timestamps at their original precision and distinguish null counts from zero. Keep a conflict marker even for jobs with no positive effects. Validate each non-null count against the signed 32-bit range before ignoring zero and negative counts. Sum positive effects per destination, millisecond and operation.

The worker reads aggregate pages without the previous 50,000-job input cap. It packs each result into 13 bytes and caches at most two batches. Each batch holds at most 6,500,000 bytes of row payload, plus buffer overhead. The worker sorts and builds profile objects for one requested table at a time. A conflict, an out-of-range count or total, or more than 10,000 output bins discards only that table's history. A page failure invalidates the whole batch because any table's results could be incomplete.
