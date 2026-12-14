# Change event consumers: runbook

Every change event consumer runs on the consumer runtime: the audit log writer
(`system.auditLog`), the governance workflow dispatcher (`system.governanceWorkflows`), the retrier
of workflow starts, every alert (keyed by its id) and the consumers another distribution adds. A
consumer runs one turn at a time, on whichever server takes its lease, and commits its position with
what it did in the same transaction. See ADR:2026-12-09-a-change-event-consumer-is-owned-by-a-lease-per-turn.

## Where to look

- `GET /api/v1/events/consumers` (admin): every consumer with its position, its lag in events and
  in seconds, whether a turn of it is running, whether it is paused, when and on which server
  its last turn ended, and whether the answering server can run it (`runnable`).
- `PUT /api/v1/events/consumers/{key}/pause` and `/resume` (admin): a paused consumer is taken by no
  server; its turn in progress finishes. Resuming lets the next scan find its work.
- Metrics, tagged with the consumer's key where one applies: `consumer_lag_events`,
  `consumer_lag_seconds`, `consumer_turn_seconds{result}`, `consumer_queue_wait_seconds{queue}`,
  `consumer_turns_skipped_total`, `consumer_turns_lost_total{reason}`, `consumer_renew_seconds`,
  `consumer_events_set_aside_total`, `consumer_events_lost_to_retention_total`,
  `consumer_not_runnable`, `consumer_old_scheduler_checkins_total`; for workflows,
  `workflow_trigger_candidates_total`, `workflow_trigger_filtered_total`,
  `workflow_starts_total{result}` and `workflow_pending_starts{status}`.

## A consumer this server cannot run

`consumer_not_runnable` above zero counts the consumers a source of this server lists that it
cannot build, so no turn of them runs here: usually an alert that names a consumer no registered
factory answers to (its `className`), or a consumer a distribution adds whose jar this server does
not have. It counts them whether or not change events wait for them.

1. List the consumers and find those with `runnable` false; they have no `kind`.
2. Check the server log for `could not be built`, logged once for each version of the consumer.
3. Either deploy the server build that carries that consumer, or edit the alert to name one that
   exists. Disabling the alert stops the gauge counting it.

## Lag age above budget

`consumer_lag_seconds` is how long a consumer has been behind. A consumer that keeps up drains
within seconds of each write.

1. Compare `consumer_turn_seconds{result}` for the consumer: `Failed` turns back off, so a consumer
   failing every turn falls further behind. The server log names the failure
   (`A turn of consumer ... failed`).
2. An alert parked on a paced target, one that answers 429 or 503, or one whose sends time out
   shows short `Ended` turns and a growing lag: its target's rate is the limit (see
   ADR:2026-12-09-alert-targets-are-paced-per-channel-type). A target that refuses the connection
   or names an unknown host does not park its alert; its sends fail and are listed as failed
   events. Fix or disable the target.
3. `consumer_queue_wait_seconds` high for every consumer means the workers are busy. A server runs
   one worker for every 8 connections of its database pool, between 2 and 10, so their
   connections stay within a quarter of the pool: a larger pool gives more workers.
4. An event that kills turns repeatedly is set aside after six attempts
   (`consumer_events_set_aside_total`) and recorded as a failed event of that alert.
5. To move an alert past a backlog it should not send, use the alert's skip, or the
   `alert-backlogs --skip` operations command for every alert above a threshold.

## A workflow start waits for attention

`workflow_pending_starts{status="ATTENTION"}` above zero counts workflow starts that failed five
times in a row, about two and a half minutes of retries. The server log names each one
(`Pending start <run id> failed on attempt 5`) with the error.

- Such a start no longer holds back the later starts of its workflow for that entity; other
  workflows were never held by it.
- It is not tried again on its own. Fix what made it fail (the log's error), then run the workflow
  for that entity by hand if the run is still wanted.
- A workflow suspended while it has a pending start keeps that start, and the workflow's later
  starts for the entity, until it resumes.

## A lost lease

`consumer_turns_lost_total{reason}` counts turns whose lease ended before they finished: `commit`
when another server took the consumer and refused this turn's commit, `renewal` when a renewal
failed. A few during a deploy or a database failover are expected; the other server goes on from
the committed position, and the sends the lost turn made are recorded as delivered.

Steady losses mean turns outlive their lease: a server paused for long stretches (garbage
collection, CPU starvation) or a database that answers renewals late. Look at the server's pauses and
the database's latency: the lease is fixed at 30 seconds and renewed every 5.

## A server of the previous release checks in

While a server of the release that ran alerts on Quartz is still running, it checks in to the
`OMEventSubScheduler` rows of the Quartz tables. A server of this release starts no turn of any
consumer while such a check-in is younger than 15 seconds, so the two never send the same event,
and counts each check-in it sees in `consumer_old_scheduler_checkins_total`.

- During a rolling update, alerts and workflows pause for about 15 seconds after the last old
  server stops. Nothing needs doing.
- A counter that keeps growing after the update means an old server is still running, or was
  started against the upgraded database. Stop it: until it stops, no consumer runs, and an old
  server started against an upgraded database sends again what this release already sent. Rolling
  back means restoring the database backup taken before the upgrade.
- Once no old server has checked in for a minute, each server deletes the rows the old scheduler
  wrote back, at startup and every 10 minutes. Rows of the application scheduler (`AppScheduler`)
  are never touched.
