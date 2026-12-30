# Publish system profiles atomically from zero-based batches

- **Status:** Accepted
- **Revisions:** v1 2026-12-23 (initial) · v2 2026-12-23 (scan expiry) · v3 2026-12-23 (deferred scans) · v4 2026-12-26 (deferred FQN tracking cap)
- **Deciders:** PR #41647
- **Guard:** TableResourceIT.systemProfile_batchesPublishOnlyCompleteScans, OrphanedTimeSeriesCleanupIT, test_system_profile_batches.py
- **Related:** #41601, #41647, #36374

## Context

A table can have more system events than a collector can hold in memory. Readers need a complete
scan even when collection stops or a successful write loses its response.

## Decision

For a fresh scan UUID, ingestion sends one PUT at a time to
`/v1/tables/{id}/systemProfile/{scanId}/{batch}` with 1 to 500 events. The server stages each
zero-based batch under the table UUID and extension `systemProfile.scan.<scanId>.<n>`.
Repeating a batch replaces it until publication. The response echoes its index.

Only PUT `/v1/tables/{id}/systemProfile/{scanId}/complete?batchCount=N` publishes batches
0 through N−1 atomically. It echoes N. Both operations lock the table row before checking
the receipt at `systemProfile.scan.<scanId>`. Publication replaces each table, timestamp and
operation key with its last value in input order and exchanges the batches for the receipt
in the same transaction. A matching completion retry acknowledges the receipt without writing.

## Consequences

The 500-event limit bounds each request and keeps a single request in flight per scan.
Writers for one table serialize during publication. Collection or staging failures leave
system history intact and allow ordinary metrics to be saved independently.

Hard deletion purges both staged batches and receipts.

## Amendment

A scan becomes eligible for cleanup after 24 hours without a batch write. Each write renews
the window for the whole scan so a long-running collector keeps its earlier batches. Retain
publication receipts for seven days so a delayed retry across daily runs remains idempotent.
After expiry, replay the whole window with a fresh UUID.

DataRetention removes eligible scans in order of last activity. Staging batch zero also
cleans up to ten expired scans on that table to limit work under the table lock. When
DataRetention is disabled, expired rows on idle tables remain until staging resumes or
the table is hard-deleted. Both cleanup paths remove whole scans.

## Amendment for deferred scans

A timed-out database query or HTTP upload may still hold its connection and payload.
Count it against the configured worker limit until it exits. While that limit is reached,
finish ordinary profiling first, then append the table snapshot to a temporary file for
the current database source. This keeps memory independent of the number of waiting tables
and avoids serializing database connections. Reopen a runner when capacity returns.

Allow up to 50 pending source groups per workflow. Each group holds a source and an open
file, so this limit bounds file descriptors and retained connection configurations while
allowing ordinary profiling to continue across databases. It does not limit tables per
file. At the limit or end of input, wait for a worker. If the file cannot be created or
written, wait and run the scan inline. A permanently blocked worker can delay completion.
Temporary files are local to one run. Per-source deferred system scans track at most 1000
table FQNs (`MAX_TRACKED_DEFERRED_FQNS`) for failure attribution; scans beyond that are
reported only as an aggregate count. Report corrupt snapshots individually and report
affected tables (plus any remaining count past the 1000-FQN cap) if an entire file becomes
unreadable. Replay affected tables in a new run.
