# GCS schema sampling retries one listing batch when the initial samples yield no columns

- **Status:** Accepted
- **Revisions:** v1 2026-12-13 (initial)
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
