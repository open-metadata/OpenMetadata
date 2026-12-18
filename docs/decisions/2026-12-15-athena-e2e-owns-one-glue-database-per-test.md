# The Athena E2E suite owns one cli-e2e-v2-athena Glue database per test

- **Status:** Accepted
- **Revisions:** v1 2026-12-15 (initial)
- **Deciders:** Ingestion (OpenMetadata)
- **Guard:** `meta/test_athena_cases.py`, `meta/test_ci_workflow.py`
- **Related:** open-metadata/openmetadata-collate#5962, ADR:2026-12-09-datalake-s3-e2e-owns-a-prefix-in-one-configured-bucket

## Context
Athena has no local stand-in, so the suite runs in a real AWS account whose Glue catalog also holds
databases it does not own. The CI role is scoped by name: it can only create and delete Glue
databases and tables, and write S3 objects, whose names start with `cli-e2e-v2-`.

## Decision
1. Each test creates one Glue database named `cli-e2e-v2-athena-<uuid hex>` with parameter
   `owner=cli-e2e-v2`, and keeps its table data under `<data root>/<database>/`. The data root
   defaults to `s3://<staging bucket>/cli-e2e-v2/`, so the staging bucket must also be a
   `cli-e2e-v2-*` bucket.
2. Cleanup deletes that database's tables, the database and the objects under its prefix, on
   success and on failure, and refuses any database or prefix that does not match that shape.
3. Every workflow carries an anchored `schemaFilterPattern` for the owned databases; a schema
   filter naming anything else is refused.

## Consequences
Database names contain hyphens, so DDL quotes them with backticks and queries with double quotes,
and schema filter patterns are regex-escaped. Renaming the prefix or moving the staging bucket
outside `cli-e2e-v2-*` breaks the run at the first Glue or S3 call, until the role's policy changes
with it.
