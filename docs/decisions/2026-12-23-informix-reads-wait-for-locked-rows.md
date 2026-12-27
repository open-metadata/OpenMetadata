# The Informix connector defaults to a 30-second lock wait

- **Status:** Accepted
- **Revisions:** v1 2026-12-23 (initial)
- **Deciders:** harshach
- **Guard:** `ingestion/tests/integration/informix/test_locking.py::test_a_read_waits_for_a_row_another_session_has_locked`
- **Related:** #41621

## Context
The connector reads with Committed Read so that it does not hold locks. Committed Read still has to
find each row unlocked, and by default Informix fails the query at once when another session holds
a lock on one. A nightly run lost a whole ingestion this way: the query that lists the databases met
a locked row in `sysmaster:sysdatabases` ("ISAM error: record is locked").

## Decision
The connector defaults the JDBC URL property `IFX_LOCK_MODE_WAIT` to `30`. An explicit value in
`connectionOptions` takes precedence. For example, `"0"` keeps the driver's fail-fast behavior.

- Failing at once is wrong because most locks are released within moments.
- Waiting without a limit is wrong because one abandoned transaction would hang the ingestion.
- Dirty Read would never wait, but it returns rows that may be rolled back.

30 seconds is a judgment, not a measurement: long enough for an ordinary transaction, short enough
that a stuck one is reported in the same run.

## Consequences
A read on a busy server can finish if the lock is released before the timeout. The wait applies per
lock, so a query that encounters multiple locks can take longer than 30 seconds.
