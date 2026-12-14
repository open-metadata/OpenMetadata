# Change event consumers: runbook

The consumer runtime runs the change event consumers another distribution adds; alerts, the audit
log writer and the governance workflow trigger still run on the Quartz alert scheduler. A consumer
runs one turn at a time, on whichever server takes its lease, and commits its position with what it
did in the same transaction. See ADR:2026-12-09-a-change-event-consumer-is-owned-by-a-lease-per-turn.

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
  `consumer_not_runnable`.

## A consumer this server cannot run

`consumer_not_runnable` above zero counts the consumers a source of this server lists that it
cannot build, so no turn of them runs here: usually a consumer a distribution adds whose jar this
server does not have. It counts them whether or not change events wait for them.

1. List the consumers and find those with `runnable` false; they have no `kind`.
2. Check the server log for `could not be built`, logged once for each version of the consumer.
3. Deploy the server build that carries that consumer.

## Lag age above budget

`consumer_lag_seconds` is how long a consumer has been behind. A consumer that keeps up drains
within seconds of each write.

1. Compare `consumer_turn_seconds{result}` for the consumer: `Failed` turns back off, so a consumer
   failing every turn falls further behind. The server log names the failure
   (`A turn of consumer ... failed`).
2. `consumer_queue_wait_seconds` high for every consumer means the workers are busy. A server runs
   one worker for every 8 connections of its database pool, between 2 and 10, so their
   connections stay within a quarter of the pool: a larger pool gives more workers.
3. An event that kills turns repeatedly is set aside after six attempts
   (`consumer_events_set_aside_total`).

## A lost lease

`consumer_turns_lost_total{reason}` counts turns whose lease ended before they finished: `commit`
when another server took the consumer and refused this turn's commit, `renewal` when a renewal
failed. A few during a deploy or a database failover are expected; the other server goes on from
the committed position.

Steady losses mean turns outlive their lease: a server paused for long stretches (garbage
collection, CPU starvation) or a database that answers renewals late. Look at the server's pauses and
the database's latency: the lease is fixed at 30 seconds and renewed every 5.

