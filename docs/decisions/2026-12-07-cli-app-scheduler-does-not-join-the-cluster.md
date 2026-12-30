# The operations CLI runs its app scheduler in memory, outside the server's Quartz cluster

- **Status:** Accepted
- **Revisions:** v1 2026-12-07 (initial)
- **Deciders:** Platform
- **Guard:** `OperationsAppSchedulerArchitectureTest` (the CLI calls `initializeLocal`, never `initialize`); `AppSchedulerPropertiesTest` (what each mode configures)
- **Related:** `OpenMetadataApplication.getDao`, the server-side counterpart of `createCollectionDAO`

## Context

`reindex` and `reindexdi` in `OpenMetadataOperations` start `AppScheduler` so they can trigger
`SearchIndexingApplication` and wait for its run record. `AppScheduler` used a JDBC job store on the
shared `QRTZ_` tables with `isClustered=true`. That made the CLI process a full member of the
server's scheduler cluster for as long as it ran. A cluster member claims any trigger it can, so the
CLI also ran other apps' cron schedules.

The CLI is a poor place to run them. `parseConfig` installs a plain `CollectionDAO`, not a
distribution's extended DAO, and skips most of the server's startup. The wait loop also has no
timeout, so a reindex whose run never records completion keeps the process, and its cluster
membership, alive indefinitely. An app that a distribution builds on its own `CollectionDAO`
subtype, and that runs on a schedule, then runs in that process every time its trigger fires. Its
cast of `Entity.getDao()` to that subtype fails there, though it always works in the server.

## Decision

The CLI starts the scheduler with `AppScheduler.initializeLocal`. That uses Quartz's `RAMJobStore`,
is not clustered, and registers no database connection pool. It runs only the jobs this process
triggers. The server keeps `AppScheduler.initialize`, the clustered JDBC store.

`OpenMetadataOperations.createCollectionDAO(Jdbi)` builds the DAO that `parseConfig` installs on
`Entity`. Distributions override it the way they override `OpenMetadataApplication.getDao`.

## Consequences

A CLI reindex can no longer run another app's schedule, or have its own job picked up by a server
node. The work happens in the CLI process that waits for it.

Nothing that guarded the CLI's run is lost. Quartz reports only the jobs running on its own node
(`Scheduler.getCurrentlyExecutingJobs`), and the CLI deleted any stored on-demand job before
triggering its own, so it never saw a server node's run as "already running" even when clustered.
That delete, `AppScheduler.deleteOnDemandJob`, can find nothing in a fresh in-memory store, so it is
removed. Distributed reindexing still refuses to start a second job through its own database record.
