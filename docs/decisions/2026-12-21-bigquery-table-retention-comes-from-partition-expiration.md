# BigQuery table retention comes from partition expiration

- **Status:** Accepted
- **Revisions:** v1 2026-12-21 (initial)
- **Deciders:** dhkim1920
- **Guard:** `pytest -k retention` in `ingestion/tests/unit/topology/database/test_bigquery.py`
- **Related:** [Issue #22833](https://github.com/open-metadata/OpenMetadata/issues/22833), [PR #41247](https://github.com/open-metadata/OpenMetadata/pull/41247)

## Context

BigQuery exposes two different expiration settings. `timePartitioning.expirationMs` gives each
partition a fixed lifetime. `expirationTime` gives the instant when the entire table expires.
Subtracting the ingestion time from that timestamp would yield a different duration on every run.

## Decision

For both column-based and ingestion-time partitions, the BigQuery connector sets
`Table.retentionPeriod` only from a positive `timePartitioning.expirationMs`. It encodes the
milliseconds as a fixed ISO 8601 duration. For example, 31,536,000,000 ms becomes `P365D`
because a calendar year can span 366 days. The connector never uses `expirationTime`.

Range partitions, missing or invalid lifetimes, and non-positive values leave the field unset.
If the optional lookup fails, ingestion still emits the table with its partition details.

## Consequences

The server currently keeps a stored value when a bot PUT omits `retentionPeriod`, even with
`overrideMetadata=true`. Removing partition expiration in BigQuery therefore leaves the stored
value in place. When the connector supplies a duration, `TableRepository` delegates to
`EntityRepository.updateUserOnlyField`, which can replace a manually entered value even with
`overrideMetadata=false`. The connector mapping leaves that server policy unchanged.
