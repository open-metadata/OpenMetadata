# Workflow starts run on the dispatcher's turn, without lanes

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial)
- **Deciders:** Adrià Manero
- **Guard:** reviewer; the numbers come from a burst benchmark kept outside the repository, whose approval probe's 95th percentile during the burst stays within 60 seconds on both databases
- **Related:** ADR:2026-12-09-a-governance-workflow-is-judged-before-it-starts, ADR:2026-12-09-a-workflow-run-starts-once-per-event, ADR:2026-12-09-change-event-consumers-run-on-their-own-runtime

## Context

The workflow dispatcher (`system.governanceWorkflows`) judges a batch of change events and starts
the workflow runs that pass, one after another, inside its own turn on one runtime worker. A start
is a Flowable process start and a few writes, so a burst that passes many filters queues its starts
behind each other. The design kept an option open: lanes, a pool of start threads of their own,
built only if the measured delay of an approval workflow during a burst asked for it. The bar is
the one the benchmark holds approvals to: the approval probe's task opens within 60 seconds at the
95th percentile during a burst.

## Decision

- **No lanes.** Starts stay on the dispatcher's turn. The approval probe's 95th percentile during
  the burst, with the dispatcher on one thread, is far inside 60 seconds on both databases:

  | Run (200 alerts, 2 servers) | MySQL | PostgreSQL |
  | --- | --- | --- |
  | Burst benchmark, branch tip against `main` | 8.7 s (`main` 139.9 s) | 3.4 s (`main` 9.6 s) |
  | Burst benchmark, one server | 3.8 s (`main` 128.8 s) | 2.5 s (`main` 36.4 s) |
  | Full benchmark, clean run | 22.4 s | 3.3 s |

- **The 2,000-alert run is not a reason for lanes.** There the probe's 95th percentile reached
  65 s on MySQL, but the database container was at its 2-core limit through the burst (1.97 cores
  used), so the starts waited on the same database any extra start thread would wait on. That run
  is recorded, not held to the bar.
- **Revisit** if the benchmark's approval probe passes 60 seconds during the burst with the
  database below its limit: lanes would then be a pool of their own, counted in the server's
  connection budget, checking the dispatcher's lease before every start.

## Consequences

- One worker per server runs workflow starts; nothing else to size or configure.
- A burst of starts delays the starts behind it. None is lost: each is claimed by its run id and
  committed with the dispatcher's position, and a start that fails waits as a pending start.
- The dispatcher runs at system priority, so it may use the worker each server reserves for system
  consumers and does not wait behind alerts.
- A start that waits on a database lock holds the dispatcher, and every start behind it on that
  server waits with it. In a loaded integration-test run one start waited about 138 seconds on locks
  held by a long transaction elsewhere. Lanes would not have helped: their starts wait on the same
  locks. Bounding how long a start may wait on a lock is the remedy if this is seen outside tests.
