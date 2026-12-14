# Change event consumers run on their own runtime, not on one Quartz job per consumer

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial)
- **Deciders:** Adrià Manero
- **Guard:** reviewer; the numbers were measured with a burst benchmark kept outside the repository, while the branch still carried both drivers, which it no longer does
- **Related:** ADR:2026-12-09-a-change-event-consumer-is-owned-by-a-lease-per-turn

## Context

Every alert, and the governance workflow trigger, reads the change event table through its own
Quartz job. Each job polls on a fixed interval whether or not an event it wants was stored, keeps
its offset in its own row, and on a cluster relies on Quartz's row locks to stay single. The
consumer runtime replaces that with one scheduler per server: consumers are woken by the events
they are interested in, each turn is owned by a lease, and positions are committed under that
lease.

Before building the governance and alert consumers on the runtime, it had to earn its place
against the best the Quartz driver can do. The control is the Quartz driver with every consumer
reading to the head of the table on each tick (the read that stops a consumer falling behind on a
busy table). The runtime side runs the same number of test consumers, each with the interest and
matcher of one of the control's alerts and no delivery; delivery is the same code under both
drivers.

**Measures.** One and two servers, 50 and 200 consumers, MySQL and PostgreSQL. Each run has a
probe-only minute (a person edits a topic, a table, a metric and a glossary term every 2 seconds)
and a two-minute burst of about 6,100 events, then waits for every consumer to catch up (capped at
10 minutes).
- **Pickup:** the time from an event being stored to a consumer reading it, from the
  `consumer_pickup_seconds` histogram of every server; quantiles are histogram bucket bounds.
- **Statements per event processed:** the run's database statements from burst start to catch-up,
  divided by the events its consumers read in that window.
- **Database CPU:** in cores.

**Rule.** Continue unless the runtime is more than 10% worse than the control on the 99th
percentile pickup, on statements per event processed, or on database CPU, at either scale.

The first version of the rule compared statements a second. That penalises the driver that keeps
up: on MySQL at 200 consumers the control fell behind (it never caught up on one server, and took
222 seconds on two), so it ran fewer statements a second while doing less of the work. The rule
was restated to compare cost per event processed. Statements a second stays below as context.

## Decision

Change event consumers run on the consumer runtime. The governance workflow dispatcher and the
alert consumers are built on it, and the per-consumer Quartz jobs are retired.

The restated rule passes on PostgreSQL at every point. On MySQL it triggered once, on the burst
pickup at 50 consumers on two servers (runtime 7,158 ms, control 5,727 ms). Those are adjacent
histogram buckets, measured while other builds and tests ran on the same machine. Rerun on a quiet
machine, the same point passes every measure (burst pickup p99 1,074 ms against 4,295 ms). The
decision to continue was taken before the quiet rerun, on the weight of the other 39 comparisons.

| Database | Consumers, servers | Pickup p99 probe-only ms (control / runtime) | Pickup p99 burst ms | Statements per event | Idle DB cores | Burst DB cores |
| --- | --- | --- | --- | --- | --- | --- |
| MySQL | 50, 1 | 3,221 / 537 | 3,937 / 1,790 | 4.01 / 1.97 | 0.305 / 0.045 | 0.770 / 0.499 |
| MySQL | 50, 2 (loaded machine) | 22,906 / 626 | 5,727 / **7,158** | 4.07 / 2.04 | 0.286 / 0.053 | 0.911 / 0.688 |
| MySQL | 50, 2 (quiet rerun) | 22,906 / 447 | 4,295 / 1,074 | 4.43 / 2.01 | 0.254 / 0.042 | 0.749 / 0.496 |
| MySQL | 200, 1 | 2,863 / 716 | beyond 28,633 / 3,221 | 6.98 / 0.91 | 0.932 / 0.044 | 1.291 / 1.092 |
| MySQL | 200, 2 | 11,453 / 537 | 28,633 / 3,937 | 3.41 / 1.09 | 0.962 / 0.052 | 1.776 / 1.421 |
| PostgreSQL | 50, 1 | 10,022 / 626 | 7,158 / 1,074 | 4.38 / 1.92 | 0.158 / 0.021 | 0.503 / 0.257 |
| PostgreSQL | 50, 2 | 22,906 / 537 | 2,505 / 984 | 3.96 / 2.04 | 0.163 / 0.026 | 0.406 / 0.285 |
| PostgreSQL | 200, 1 | 1,074 / 716 | beyond 28,633 / 1,432 | 1.70 / 0.84 | 0.556 / 0.018 | 0.583 / 0.470 |
| PostgreSQL | 200, 2 | 10,022 / 716 | 5,727 / 1,432 | 2.63 / 1.06 | 0.624 / 0.030 | 1.049 / 0.544 |

"Beyond 28,633" is past the histogram's last finite bucket.

Context, not gated: statements a second, median burst pickup, and catch-up time after the burst.

| Database | Consumers, servers | Idle statements/s (control / runtime) | Burst statements/s | Pickup p50 burst ms | Catch-up s |
| --- | --- | --- | --- | --- | --- |
| MySQL | 50, 1 | 2,390 / 93 | 4,112 / 2,178 | 1,074 / 895 | 30.2 / 10.1 |
| MySQL | 50, 2 (loaded machine) | 2,416 / 113 | 4,116 / 2,124 | 1,432 / 895 | 30.2 / 10.1 |
| MySQL | 50, 2 (quiet rerun) | 2,432 / 118 | 4,162 / 2,205 | 1,074 / 805 | 50.4 / 10.2 |
| MySQL | 200, 1 | 7,449 / 93 | 2,552 / 3,884 | 28,633 / 2,147 | not within 10 min / 20.2 |
| MySQL | 200, 2 | 9,282 / 113 | 4,153 / 4,812 | 7,158 / 2,505 | 222.2 / 10.1 |
| PostgreSQL | 50, 1 | 2,078 / 81 | 3,744 / 2,164 | 1,074 / 716 | 80.3 / 10.1 |
| PostgreSQL | 50, 2 | 2,110 / 98 | 3,962 / 2,295 | 895 / 716 | 40.2 / 10.1 |
| PostgreSQL | 200, 1 | 8,060 / 81 | 5,029 / 3,711 | 22,906 / 805 | 40.2 / 10.1 |
| PostgreSQL | 200, 2 | 8,072 / 118 | 9,435 / 4,691 | 1,432 / 805 | 40.2 / 10.1 |

On MySQL at 200 consumers the runtime runs more statements a second during the burst than the
control because it keeps up; per event processed it runs a third or less. In the quiet rerun one
of the probe's approvals had not opened when the run ended; approvals are started by the Quartz
workflow consumer under both drivers in this benchmark, and the probe creates one every 4 seconds
while an approval takes about 2 seconds to open, so the run's end can fall inside one.

## Consequences

- **The runtime is not only for alert load.** The governance workflow dispatcher needs a lease per
  turn to start each run exactly once with two servers, and to hold an event while a start is
  pending; the notification consumers need turns that commit their position with the records they
  write. Neither fits a Quartz job that only knows "run every N seconds".
- **Idle cost no longer grows with the number of alerts.** Idle statements a second fall about
  twentyfold at 50 consumers, and idle database CPU by more than tenfold at 200, because a consumer
  with nothing to read is not polled.
- **Pickup p99 is a bucket bound.** A single bucket step reads as a 30% to 100% change, so a
  failure on one point within one bucket is rerun before it decides anything.
- **What would reopen this:** a workload where wake-ups cost more than polling, such as thousands of
  consumers that each want every event type, measured with this benchmark.
