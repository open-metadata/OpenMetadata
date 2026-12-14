# The Quartz alert scheduler is retired in one release

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial)
- **Deciders:** Adrià Manero
- **Guard:** `ConsumerArchitectureTest`, `HandoverTest`, `JdbiOldSchedulerIT`, `AlertSchedulerRowsMigrationIT` and `RollingUpdateFromPreviousReleaseIT`
- **Related:** ADR:2026-12-09-change-event-consumers-run-on-their-own-runtime, ADR:2026-12-09-a-change-event-consumer-is-owned-by-a-lease-per-turn, ADR:2026-12-09-a-governance-workflow-is-judged-before-it-starts

## Context

Alerts, the audit log writer and the workflow trigger ran as Quartz jobs of the `OMEventSubScheduler`
scheduler. The consumer runtime replaces it. Moving consumers one release at a time would keep two
drivers for every alert, a setting to choose between them, and stored Quartz jobs that name consumer
classes for a release longer. Doing it in one release means a rolling update has servers of both
releases running at once, and a server of the old release can still send what the new one sends.

## Decision

- **No Quartz fallback.** There is no driver setting. `OMEventSubScheduler`, the audit log schedule
  and the Quartz parts of the alert scheduler are deleted in the same release that moves every
  consumer onto the runtime. What the scheduler hosted besides Quartz (alerting settings, the stop
  hook, the alert API's reads, removing a deleted alert's leftover rows) moves to `AlertingLifecycle`.
- **Rolling update.** A server of this release starts no turn of any consumer while the Quartz
  tables show an `OMEventSubScheduler` check-in younger than 15 seconds on the database's clock, and
  counts each check-in it sees (`consumer_old_scheduler_checkins_total`). The handover costs about
  15 seconds of delay after the last old server stops.
- **Leftover rows.** The upgrade migration deletes every row of the `QRTZ_` tables whose scheduler
  name is `OMEventSubScheduler`. An old server still running during the update writes some back, so
  each server deletes them again at startup and every 10 minutes, once no such check-in younger than
  60 seconds exists. No row of another scheduler, the application scheduler among them, is touched.
- **Rollback is a database restore.** A server of the previous release started against an upgraded
  database stores Quartz jobs again and sends again what this release sent; positions cannot move
  back. Restoring the backup taken before the upgrade is the way back.
- **No bridge for stored jobs.** No server of this release starts `OMEventSubScheduler`, so no stored
  job naming a consumer class is ever loaded and nothing needs to keep those classes loadable.
- **Quartz stays the application scheduler's.** Outside the applications and the health check, only
  a frozen list of classes may import it, and no consumer, alert or workflow dispatch may.

## Consequences

- Each server uses 13 fewer database connections: the alert scheduler's job store pool is gone.
- During a rolling update alerts and workflows pause for about 15 seconds while the last old server
  stops; within the clock difference between servers, a notification or a workflow start can repeat.
- An operator who starts an old server against an upgraded database sees the check-in counter grow
  and every consumer stop; the runbook says to stop that server.
- To revisit: the leftover-row sweep can go one release after this one, once no supported upgrade
  path starts from a release that ran the alert scheduler.
