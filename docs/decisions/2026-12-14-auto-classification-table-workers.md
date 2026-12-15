# Auto-classification uses an explicit table concurrency cap with shared models

- **Status:** Accepted
- **Revisions:** v1 2026-12-14 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `test_classification_jobs.py`, `test_shared_classification_models.py`
- **Related:** #39687, ADR:2026-12-02-auto-classification-shares-one-sampler-engine-per-database

## Context

Concurrent table processing must retain one resident spaCy model per package.
Database clients, engine eviction and step statuses require separate ownership
per worker. Operators choose concurrency for their source and runner capacity.

## Decision

Database auto-classification exposes `maxParallelTables`, defaulting to 1 and
bounded to 5. The configured count is used directly. The operating system owns
CPU quota enforcement.

`AutoClassificationWorkflow` owns discovery, step composition, one shared scorer
and tag-policy snapshot, and aggregate status. A standard thread pool processes
complete tables with private catalog clients, sampler engine caches and step
statuses. The existing 32-engine cache budget is divided across workers. An
active table ID is admitted once. Worker log records carry a stable run-scoped ID.

Admission is bounded by the worker count. On interruption or an unrecoverable
error, cooperative cancellation skips subsequent workflow stages. A table already
in its sink step can finish both sample and tag writes. The executor joins running
calls before closing resources. Driver deadlines and the runner's process
termination policy bound blocked native calls. Existing CLI and managed runner
signal handling retain ownership of process termination.

## Consequences

Default pipelines use the serial path. Parallel processing can use native spaCy
inference across CPUs while retaining one model per configured package. A runner
with fewer CPUs than the configured cap still creates the requested workers.
Workers can retain more samples and open more physical database sessions. Logs
and catalog writes can interleave.

The parallel candidate stops admission after a model-load failure. Run-wide
failure policy remains under review before publication. Already-issued writes
can finish.
