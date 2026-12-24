# BurstIQ filters partitions before applying static percentage samples

- **Status:** Accepted
- **Revisions:** v1 2026-12-23 (initial)
- **Deciders:** ingestion
- **Guard:** `ingestion/tests/unit/topology/database/test_burstiq_sampler.py`
- **Related:** [OpenMetadata #41636](https://github.com/open-metadata/OpenMetadata/issues/41636)

## Context

BurstIQ paginates TQL into cached frames and uses the pandas sampler for partition filters. A TQL
limit based on the whole chain can exclude rows before the partition filter runs.

## Decision

For partitioned static percentages, read the chain up to the existing one-million-row cache
bound. At the bound, probe for one more row and fail the scan if the input is incomplete. Pandas
filters the partition and applies the percentage to the eligible frames. For unpartitioned static
percentages below 100%, TQL applies the percentage and pandas consumes the fetched sample.
The existing custom query takes precedence over partitioning.

## Consequences

Partitioned percentage profiles can read more TQL pages. The cache bound remains in place and an
over-limit scan reports a failure instead of returning a profile of a partial partition.
