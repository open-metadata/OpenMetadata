# A governance workflow run starts once per event, claimed by its run id row

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial); v2 2026-12-10 (a start waits behind its own workflow's pending start only, and one waiting for attention holds nothing)
- **Deciders:** Adrià Manero
- **Guard:** `WorkflowStartIT`, `WorkflowStartSchemaIT`, `ChangeRequestResourceIT`, `JdbiPendingStartsIT` and `WorkflowDispatcherTest`
- **Related:** ADR:2026-12-09-a-change-event-consumer-is-owned-by-a-lease-per-turn, ADR:2026-10-29-a-workflow-redeploy-deploys-before-it-drains, ADR:2026-12-03-a-suspended-workflow-finishes-the-runs-it-already-started

## Context

A change event starts a governance workflow by sending a Flowable signal. Nothing ties the run to
the event: a consumer that retries a batch after a crash, a lease that moved to another server
mid batch, or a change request delivered twice all start a second run that opens a second approval
task for the same change. Flowable's own transaction cannot prevent it, because the signal and the
consumer's position are written on different connections.

## Decision

- **A run has an id derived from what starts it.** `RunId.of(eventId, workflow)` for a change
  event, `RunId.ofChangeRequest(id, revision, workflow)` for a change request: a name-based UUID,
  so the same start made twice has the same id. The id is the run's Flowable business key.
- **A start is claimed by inserting its row in `workflow_start`** (primary key `runId`). The insert
  runs in a transaction that stays open while Flowable starts the run on its own connection. A
  second starter's insert of the same id waits on that row: it finds it once the first commits and
  starts nothing, or inserts it once a failed start rolled it back.
- **That transaction is on a handle of its own, never bound to the thread.** A run's first steps
  write while it starts (its task, the close of a task it supersedes), and other threads act on
  those writes before the start returns, so they must commit on their own.
- **A row inserted with a run already in Flowable's history starts nothing.** That covers runs
  started before this table existed and rows removed by retention while the run's history stayed.
- **Every start goes through this claim:** the change event dispatcher and change request delivery
  alike. A start returns `STARTED`, `ALREADY_STARTED`, `SUSPENDED` (the workflow keeps its
  subscription but takes no new runs) or `NOT_LISTENING` (no deployed trigger takes the signal).
- **Starts that fail their quick retries wait in `workflow_pending_start`**, retried with backoff.
  A workflow's later starts for an entity wait behind that workflow's oldest pending start for it,
  so one workflow's runs of an entity start in event order; other workflows of the entity go on.
- **A start that fails its last retry waits for attention and holds nothing back.** The starts
  behind it then go ahead, out of order with it; one workflow that cannot start for an entity
  must not stop that workflow, or any other, for the entity for good.
- **Retention deletes a run's start row with the run.**

## Consequences

- A run starts at most once per event and workflow, through retries, crashes, lease moves and
  redelivered change requests, with no lock held across servers beyond the one row.
- A start holds a database connection for the length of Flowable's start, on top of the one
  Flowable uses.
- The id is a contract: changing how it is derived starts every in-flight event again. Add a new
  kind of start as a new prefix rather than changing an existing one.
- To revisit: if Flowable gains a uniqueness constraint on the business key that the start itself
  enforces, the row can go.
