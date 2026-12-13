# S3 schema sampling checks at most three listing pages

- **Status:** Proposed (pending maintainer review)
- **Revisions:** v1 2026-12-13 (initial)
- **Deciders:** Storage ingestion maintainers (pending review)
- **Guard:** `TestGetColumnsFromSamples` in `ingestion/tests/unit/topology/storage/test_s3_methods.py`
- **Related:** #40463, ADR:2026-12-02-a-storage-run-with-an-incomplete-listing-deletes-no-containers

## Context

The earliest S3 listing page can contain only empty compressed files. A nonzero object size does
not establish that the decompressed file has a schema. Scanning every key would add unbounded work.

## Decision

Keep sampling at most three files per page, and list up to three pages only while no sample yields
columns. Three pages cover the common case of a single empty historical page while capping additional
work at two listing requests and six sample reads relative to the prior maximum. Hitting the cap
while S3 still reports a continuation token marks the listing incomplete and records a warning.

## Consequences

Successful first-page inference still uses one listing. More deeply buried schema-bearing files
can still be missed; no data-driven ordering of object keys is assumed.
