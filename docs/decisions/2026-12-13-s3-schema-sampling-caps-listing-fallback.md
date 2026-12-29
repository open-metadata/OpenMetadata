# S3 schema sampling checks at most three listing pages

- **Status:** Proposed (pending maintainer review)
- **Revisions:** v1 2026-12-13 (initial) · v2 2026-12-23 (shared sampling and deletion safety) · v3 2026-12-24 (custom extensions) · v4 2026-12-25 (scoped cleanup) · v5 2026-12-29 (filtered files)
- **Deciders:** Storage ingestion maintainers (pending review)
- **Guard:** Sampling, stale candidate and registration tests in `ingestion/tests/unit/topology/storage/test_s3_methods.py`
- **Related:** #40463, ADR:2026-12-02-a-storage-run-with-an-incomplete-listing-deletes-no-containers

## Context

The earliest S3 listing page can contain only empty compressed files. A nonzero object size does
not establish that the decompressed file has a schema. Scanning every key would add unbounded work.

## Decision

Keep sampling at most three files per page, and list up to three pages only while no sample yields
columns. Three pages cover the common case of a single empty historical page while capping additional
work at two listing requests and six sample reads relative to the prior maximum. Hitting the cap
while S3 still reports a continuation token triggers a warning and requires bucket and child registration.

## Consequences

Successful first-page inference still uses one listing. More deeply buried schema-bearing files
can still be missed; no data-driven ordering of object keys is assumed.

## Sample selection and cleanup

Follow ADR:2026-12-13-gcs-schema-sampling-retries-one-listing-batch. After a format
match, try exact and compatible files, then extensionless `part-*` files. Defer
unknown suffixes to unused slots in their page. Exclude logs, `.ndjson` and recognised
formats from that fallback. JSON manifests treat `.ndjson` as compatible.

When a complete listing finds a file but sampling yields no data columns, protect
the exact child FQN and require the bucket to be registered. This includes files
filtered by suffix, but excludes directory markers, excluded artifacts and known
zero-byte files. A stale child with the same name in another bucket remains
eligible for cleanup. For a capped sample, require both real registrations. If
either is missing, skip service-wide cleanup even if a separate complete listing
protected the same child.

If a truncated S3 response lacks a continuation token, use the returned objects but
warn and block cleanup. The connector cannot establish that it saw the whole listing.
