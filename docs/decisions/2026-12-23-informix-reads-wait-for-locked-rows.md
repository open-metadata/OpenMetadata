# The Informix connector waits up to 30 seconds for a row another session has locked

- **Status:** Accepted
- **Revisions:** v1 2026-12-23 (initial)
- **Deciders:** harshach
- **Guard:** `ingestion/tests/integration/informix/test_locking.py::test_a_read_waits_for_a_row_another_session_has_locked`
- **Related:** #41621, #39679

## Context
The connector reads with Committed Read so that it does not hold locks. Committed Read still has to
find each row unlocked, and by default Informix fails the query at once when another session holds
a lock on one. A nightly run lost a whole ingestion this way: the query that lists the databases met
a locked row in `sysmaster:sysdatabases` ("ISAM error: record is locked").

## Decision
Every connection runs `SET LOCK MODE TO WAIT 30`. A read waits up to 30 seconds for a locked row,
then fails as before.

- Failing at once is wrong because most locks are released within moments.
- Waiting without a limit is wrong because one abandoned transaction would hang the ingestion.
- Dirty Read would never wait, but it returns rows that may be rolled back.

30 seconds is a judgment, not a measurement: long enough for an ordinary transaction, short enough
that a stuck one is reported in the same run.

## Consequences
An ingestion on a busy server is slower instead of failing. The wait applies to each query, so a row
that stays locked can cost 30 seconds every time it is read. Revisit the value if users report
either lock errors after the wait or long stalls.
