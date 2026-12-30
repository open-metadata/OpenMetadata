# The workflow alert wakes on insert and polls every 30 seconds as a fallback

- **Status:** Accepted
- **Revisions:** v1 2026-12-27 (initial)
- **Deciders:** Alerting maintainers
- **Guard:** `WakeOnCommitTest`, `AlertWakeTest`, `CursorParityTest`, `WorkflowAlertPollSqlMigrationIT`
- **Related:** ADR:2026-10-26-alerting-bounds-the-work-of-each-request-and-tick

## Context

`WorkflowEventConsumer` starts governance workflows from change events. Since 2.0.0 it has polled
every second, so that an approval task appears soon after the change. On an idle 2.1.2 server with
two alerts, the alert scheduler issued about 458 application statements and about 1,004 `QRTZ_*`
statements a minute. Almost all of them came from this one-second poll finding nothing.

## Decision

- **Wake on commit.** `ChangeEventDAO.insert` and `insertBatch` hand their handle to `AlertWake`.
  Inside a transaction the wake is registered with `Handle.afterCommit`, so it never fires on a
  rollback, including a batch that rolls back. Under autocommit the event is already committed, and
  the wake is requested at once. Only the alerts in `AlertWake.WOKEN_ON_INSERT` are woken; today
  that is `WorkflowEventConsumer`.
- **One wake per alert, cluster-wide.** `AlertJobs.wake` writes the alert's single wake trigger,
  `(alertId, OMAlertWakeGroup)`, in the clustered job store:
  - A wake that is still waiting covers the request, because its tick has not read yet.
  - A wake that has fired belongs to a tick that may already have read. It is rescheduled, so it
    fires once more after that tick ends. Quartz keeps a trigger that is rescheduled while its job
    runs.
  - A wake Quartz left in ERROR (its job could not be loaded) keeps its fire time but never
    fires. Only a wake that is waiting or held behind a running tick covers a request; any other
    is rewritten by the next request.
  - A tick that stops for its time budget runs again through the same trigger, so budget stops
    and wakes asked for meanwhile share it rather than queueing one trigger each.
  - A cluster therefore holds at most one wake trigger per alert, plus the alert's timetable.
- **Coalescing.** Each server asks for at most one wake per second, and every request is followed
  by a wake that starts after it. A cached alert id that wakes nothing is read again from the
  stored row, past the entity cache, and retried once.
- **Follow-up.** A tick that ends with its committed position behind the newest offset it saw asks
  for a wake. This covers a tick held by its batch size, its byte budget or a gap, so it runs again
  within a second, as the old poll did, rather than at the fallback. A tick that stopped for its
  time budget already runs again at once.
- **Fallback.** The alert's `pollInterval` becomes 30 seconds: in the seed data, and through the
  2.2.0 migration for a stored value of 1. Any other stored value was chosen by someone and stays.

## What this guarantees, and what it does not

- **Healthy path, one server.** An event committed through `ChangeEventDAO` puts a wake in the job
  store within one second, usually at once. Quartz signals its own scheduler thread for a new
  trigger, so the tick starts as soon as a worker thread is free. This is no slower than the old
  one-second poll. It is a target, not a bound.
- **Several servers.** The wake trigger is shared. Another server picks it up on its next
  acquisition, and the writing server's own scheduler thread is signalled.
- **Slow tick or blocked job.** `ConsumerJob` never runs twice at once for one alert. A wake asked
  for during a tick waits for that tick to end, then runs exactly one more tick. If all ten scheduler
  threads are busy, a wake waits for a thread like any other trigger.
- **A lost wake waits for the alert's own poll.** This happens when:
  - the server stops between the commit and the wake;
  - the wake cannot be written, for example because the job store is down;
  - an event is written outside `ChangeEventDAO`.
  The wait is 30 seconds by default, or the alert's own `pollInterval` when someone set a different
  value. A value above 30 lengthens the wait.
- **Baseline load.** While idle, the timetable fires once every 30 seconds for the whole cluster,
  not per server: two ticks a minute instead of sixty. While events are written, each writing
  server adds at most one wake a second, and the cluster never holds more than one wake trigger for
  the alert.

## Consequences

- An alert added to `WOKEN_ON_INSERT` keeps a fallback poll, and its interval bounds the delay of a
  lost wake.
- A new way of writing change events must go through `ChangeEventDAO`, or accept the fallback delay.
- Revisit this if a deployment needs a lost wake to wait less than 30 seconds, or if the wake's
  statements (one trigger read, plus at most one trigger write per second per server) show up in
  measurements.
