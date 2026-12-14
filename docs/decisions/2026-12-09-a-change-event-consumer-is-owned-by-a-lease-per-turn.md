# A change event consumer is owned by a lease taken for one turn, and its commit is fenced by that lease

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial) · v2 2026-12-10 (where a server's scan starts, so no turn reads past an offset not yet committed, and how long it waits at an old gap)
- **Deciders:** Adrià Manero
- **Guard:** `JdbiClaimStoreIT`, `TwoServerConsumerIT`, `TwoServerConsumerPgBouncerIT`, `ConsumerArchitectureTest` and `ConsumerRuntimeTest`
- **Related:** ADR:2026-12-09-change-event-consumers-run-on-their-own-runtime

## Context

With more than one server, every consumer of the change event table must run on one server at a
time, or an alert sends twice and a workflow starts twice. Quartz kept that by locking its own rows
for the life of a job. A consumer runtime that wakes consumers on any server needs its own rule,
and the rule must hold when a server pauses for longer than its lease (a garbage collection, a
frozen container) and then wakes up believing it still owns the consumer.

## Decision

- **One claim row per consumer** in `consumer_claim`: a random token, the lease's expiry, when and
  where its last turn ended, and whether an operator paused it.
- **A lease is taken for one turn, not for a server's lifetime.** A turn takes the lease by setting
  its token where there is none or the old one has expired, runs for at most 5 seconds, and gives
  the lease back when it ends. Any server can run the next turn.
- **Expiry is on the database's clock.** The lease is written and compared as the database's time
  plus 30 seconds; server clocks are never compared with each other.
- **The turn renews** every 5 seconds, so the lease outlasts two renewals. The turn trusts its lease
  on its own monotonic clock only until one renewal before it would expire, and stops counting on it
  once a renewal finds the token gone.
- **These timings are fixed, not settings, and so is the number of workers:** one for every 8
  connections of the server's database pool, between 2 and 10, so a worker's two connections keep
  the runtime within a quarter of the pool.
- **The commit is fenced.** A turn commits its position, and any records it writes with it, in one
  transaction that first locks its claim row with its own token (`SELECT ... FOR UPDATE`). If the
  token is gone the transaction writes nothing. That fence, not the local clock, is what makes a
  paused server harmless.
- **No turn reads past an offset that is not committed yet.** A server scans the log's offsets and
  types, and a turn reads only up to what the scan has passed. The scan waits at a missing offset
  only while it could still be an insert in flight: until it has been open 30 seconds. Offsets are
  taken in increasing order, so one below the head read when the scan started has been open at
  least since then, and walking a backlog with old gaps waits 30 seconds once, not at each gap. A
  row's own time is not used for this: it is when the change happened (an entity's update time, a
  test result's run time), not when the row was inserted. The scan starts, and starts again after a
  database failover, at the lowest committed position of the unpaused log consumers the server
  runs, so a server that starts, or takes over a consumer, behind the head checks that range too.
  A paused consumer is left out: it takes no turn, and counting it would hold every other consumer
  until the scan walks its whole backlog.
- **Positions stay where they were** (`change_event_consumers`), so a consumer moved onto the
  runtime keeps its offset.

## Consequences

- At most one turn of a consumer can commit at a time, on any number of servers, through
  connection poolers in transaction mode, with no server-to-server coordination.
- A server that dies mid turn delays that consumer by at most one lease. A turn that loses its
  lease redoes no committed work; the next turn starts from the last committed position, so a
  consumer's side effects outside the fenced transaction must tolerate being repeated.
- Each turn costs a claim, a few renewals and a fenced commit. The benchmark behind
  ADR:2026-12-09-change-event-consumers-run-on-their-own-runtime measured that cost against the
  Quartz driver.
- After a start or a database failover, a server whose walked range holds a gap reads nothing past
  it for up to 30 seconds, once: without an insert time per row it cannot tell an old gap from an
  insert still in flight sooner.
- A consumer resumed after a pause reads up to the scan's head without its own range having been
  checked, so an insert still in flight across both a server start and the resume, below every
  running consumer's position, could be passed over. All three must coincide within the seconds an
  insert is in flight; holding a resumed consumer until a scan has walked its range would close it.
- To revisit: a workload whose turns cannot fit in a lease even with renewals, or a database whose
  row locks do not hold through the pooler.
