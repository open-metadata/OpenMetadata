# The QuickSight E2E suite owns one cli-e2e-v2-quicksight run per test

- **Status:** Accepted
- **Revisions:** v1 2026-12-17 (initial)
- **Deciders:** Ingestion (OpenMetadata)
- **Guard:** `meta/test_quicksight_cases.py`, `meta/test_ci_workflow.py`
- **Related:** open-metadata/openmetadata-collate#5973, ADR:2026-12-15-athena-e2e-owns-one-glue-database-per-test

## Context
QuickSight has no local stand-in, so the suite runs in a real AWS account that also holds
dashboards, datasets and data sources it does not own, and the connector lists every dashboard in
the account. The CI role is scoped by name: it can only create and delete Glue databases and
tables, S3 objects and QuickSight resources whose names start with `cli-e2e-v2-`.

## Decision
1. Each test owns one run named `cli-e2e-v2-quicksight-<uuid hex>`: a Glue database with two
   tables over an empty owned S3 prefix, one Athena data source, one dataset per table and two
   dashboards. Every ID starts with the run, and dashboard display names start with it too.
2. Every workflow carries a `dashboardFilterPattern` anchored to the run; an include outside the
   run, an alternation branch that escapes it, or another account ID is refused.
3. Cleanup is registered before each create and deletes exactly what was created, newest first,
   on success and on failure, and refuses any name outside the run.
4. The suite reuses the Athena staging directory and workgroup (`E2E_ATHENA_S3STAGINGDIR`,
   `E2E_ATHENA_WORKGROUP`) and keeps its table data in that bucket, so it must stay a
   `cli-e2e-v2-*` bucket.

## Consequences
`deletion.charts` stays unsupported: removing one sheet needs `UpdateDashboard`, which the role
does not grant. Renaming the run prefix or moving the staging bucket outside `cli-e2e-v2-*` breaks
the run at the first create, until the role's policy changes with it.
