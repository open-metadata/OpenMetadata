# GCS schema sampling retries one listing batch when the initial samples yield no columns

- **Status:** Accepted
- **Revisions:** v1 2026-12-13 (initial) · v2 2026-12-23 (file selection and deletion safety) · v3 2026-12-24 (custom extensions) · v4 2026-12-25 (scoped cleanup) · v5 2026-12-29 (filtered files)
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
warning and require registration of both the bucket and the sampled child before cleanup.

## Consequences

One additional window covers the next 1,000 objects without raising the listing cost of
healthy prefixes. A window can span several HTTP pages. Data beyond the second window can
still be missed. The guard protects live containers from deletion on those incomplete runs.

## Shared GCS and S3 sample selection

Until a filename matches the declared format, retain the existing fallback to eligible
files. Even a zero-byte match establishes the format for this and later batches. After
that, GCS and S3 share three slots per batch across these groups in order.

1. Files with the declared extension.
2. Compatible files, including `.json.gz`, `.jsonl`, `.ndjson` and `.ndjson.gz` for a JSON manifest.
3. Extensionless export parts such as `part-00000` or `part-00000.gz`.
4. Files with an unknown extension (including `export.data` and `export.data.gz`) or no
   extension, using only slots left in their batch. Defer these until the bounded scan
   has tried stronger candidates because they can be sidecars. Exclude logs and files
   with another recognised format.

Stop reading as soon as a file supplies data columns. An empty compressed export can
leave room for a usable part in the same batch. The fallback excludes a `.log`
extension even when rotated or compressed, as in `debug.log.1.gz` or `debug.LOG.zip`.
An `.ndjson` extension cannot enter through the unknown-extension fallback.

## Shared cleanup rules

A successful read stops sampling before the exhaustion check. When sampling
yields no data columns, the listing determines what is safe to reconcile.

- **Complete listing.** A listed file establishes that the prefix exists even when
  the suffix filter rejects it for sampling. For example, a zero-byte `empty.json`
  can exclude `export.csv` from JSON inference. Preserve the exact child FQN in
  the cleanup request without opening the CSV or emitting a schema from it.
  This lets an unrelated stale container be removed. The bucket must be registered
  because deleting a parent can recursively delete a protected child.
- **Sampling cap with a continuation token.** Warn and require both bucket and child
  registration. A partition-only container with a declared column such as `year`
  qualifies. Protection from a complete listing never counts as registration.

If any required registration is missing, skip cleanup for the service. A prefix
with only directory markers, excluded artifacts or known zero-byte files gains
no protection from a complete listing.

Discovery by depth or unstructured file can miss entire siblings at the existing
1,000-object limit. If GCS returns a continuation token there, warn and skip cleanup,
even if every known container was registered. A failed listing also blocks cleanup.
