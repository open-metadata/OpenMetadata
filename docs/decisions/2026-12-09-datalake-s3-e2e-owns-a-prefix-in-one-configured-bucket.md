# The Datalake S3 E2E suite owns one prefix per test in one configured bucket

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial)
- **Deciders:** Ingestion (OpenMetadata)
- **Guard:** `meta/test_datalake_s3_cases.py`, `meta/test_ci_workflow.py`
- **Related:** open-metadata/openmetadata-collate#5964

## Context
S3 has no disposable local stand-in that exercises the real client, so the suite runs against a
real bucket. The bucket's account is shared, bucket names are global, and creating or deleting a
bucket per test needs account-wide permissions and is slow to settle.

## Decision
1. The suite reads one bucket from `E2E_DATALAKE_S3_BUCKET` (CI: secret
   `E2E_DATALAKE_S3_BUCKET_NAME`) and never creates or deletes a bucket.
2. Each test uploads its files under a fresh `cli-e2e-v2/<uuid>/` prefix and deletes exactly the
   objects listed under it, on success and on failure. A prefix that does not match that shape is
   refused before any write or delete.
3. The workflow sets the connection's `bucketName` and `prefix`, so the run never calls
   ListBuckets and never lists another test's objects. Table filters are allowed; schema and
   database filters are refused, because one bucket is one schema.

## Consequences
The identity needs only Get, Put, List and Delete under `cli-e2e-v2/` in that bucket. Table names
carry the owned prefix, so expectations are built from it rather than written out. The schema
filter contracts have nothing to choose between and are declared unsupported.
