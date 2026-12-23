# A storage run with an incomplete listing deletes no containers

- **Status:** Accepted
- **Revisions:** v1 2026-12-02 (initial)
- **Deciders:** ulixius9
- **Guard:** the `*_marks_listing_incomplete` and `test_failed_glob_listing_skips_container_deletion`
  tests in `ingestion/tests/unit/ingestion/source/storage/gcs/test_gcs_storage.py`,
  `ingestion/tests/unit/ingestion/source/storage/s3/test_s3_methods.py` and
  `ingestion/tests/unit/ingestion/source/storage/test_manifest_wildcards.py`
- **Related:** #39505, ADR:2026-12-02-gcs-container-filter-selects-buckets-only

## Context
`markDeletedContainers` (default on) soft-deletes every container of the service that this run did
not yield. A listing that fails or stops early leaves live containers out of the run, so the
deletion step would remove them. GCS now follows `defaultManifest` and glob `dataPath`s, which adds
listing paths that can fail per bucket.

## Decision
`StorageServiceSource._listing_incomplete` is set when, on S3 or GCS, the bucket list fails, a
bucket's processing aborts, a glob listing fails, a glob scan reaches `MAX_KEYS_PER_GLOB`, a by-depth
listing fails, a sample-file listing fails, or a bucket's `openmetadata.json` exists but cannot be
read, parsed or validated. A manifest that is absent (`FileMissingException`) is not a failure. While it is set, `mark_containers_as_deleted` deletes nothing for the
whole run. Any new listing path must set the flag when it fails or truncates.

## Consequences
A transient listing error can no longer soft-delete live containers. A failure that repeats on every
run (a manifest that fails validation, a glob over the scan cap) disables deletion on every run; both
are reported to the workflow status so the cause is visible. Deletion is all-or-nothing per run;
skipping only the affected bucket would need per-bucket source state.
