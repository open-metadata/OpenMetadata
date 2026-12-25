# GCS schema sampling retries one listing batch when the initial samples yield no columns

- **Status:** Accepted
- **Revisions:** v1 2026-12-13 (initial) · v2 2026-12-23 (file selection and deletion safety) · v3 2026-12-24 (custom extensions)
- **Deciders:** Contributor proposal for #40463
- **Guard:** Recovery, request-count and exhaustion cases in `ingestion/tests/unit/topology/storage/test_gcs_schema_sampling.py`
- **Related:** #40463, ADR:2026-12-02-a-storage-run-with-an-incomplete-listing-deletes-no-containers

## Context

The GCS SDK caps the initial schema-sampling list at 1,000 objects across its HTTP pages.
A date-partitioned prefix can have only empty exports within that window and still contain
usable records in later partitions. Empty gzip files have nonzero object sizes.

## Decision

Keep the initial 1,000-object window. If its samples yield no data columns and the SDK exposes
a continuation token, sample one additional window of up to 1,000 objects from that token.
Reuse the three-file sampling limit per window. A successful initial sample performs no
follow-up listing. If sampling exhausts both windows with objects still unlisted, record a
warning and apply the existing incomplete-listing guard.

## Consequences

One additional window covers the next 1,000 objects without raising the listing cost of
healthy prefixes. A window can span several HTTP pages. Data beyond the second window can
still be missed. The guard protects live containers from deletion on those incomplete runs.

## Amendment

Until a filename matches the declared format, retain the existing fallback to eligible
files. Even a zero-byte match establishes the format for this and later batches. After
that, GCS and S3 share three slots per batch across these groups in order.

1. Files with the declared extension.
2. Compatible files, including compressed JSON and newline-delimited JSON for a JSON manifest.
3. Extensionless export parts such as `part-00000` or `part-00000.gz`.
4. Files with an unknown extension (including `export.data` and `export.data.gz`) or no
   extension, using only slots left in their batch. Defer these until the bounded scan
   has tried stronger candidates because they can be sidecars. Exclude logs and files
   with another recognised format.

Stop reading as soon as a file supplies data columns. An empty compressed export can
leave room for a usable part in the same batch. The fallback excludes a `.log`
extension even when rotated or compressed, as in `debug.log.1.gz` or `debug.LOG.zip`.

When sampling reaches its cap with more objects available, keep the warning. A manifest
can still supply a partition column such as `year`. Before recursive cleanup, require
registration of both the bucket and child for every capped sample or exhausted set of
file reads. Even a complete listing can contain an unreadable custom export. Any missing
registration in these cases blocks cleanup for the service.

Discovery by depth or unstructured file can miss entire siblings at the existing
1,000-object limit. If GCS returns a continuation token there, warn and skip cleanup,
even if every known container was registered. A failed listing also blocks cleanup.
