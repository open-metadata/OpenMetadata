# A unit of work writes its change events last

- **Status:** Accepted
- **Revisions:** v1 2026-12-24 (initial)
- **Deciders:** Adrià Manero
- **Guard:** `UnitOfWorkTest` (`aUnitWritesItsChangeEventsAfterEverythingElse`,
  `anAttemptThatFailsTakesNoChangeEventNumber`, `aFailedStepDropsItsChangeEvents`)
- **Related:** #40857

## Context

A row in `change_event` takes the next number of a database sequence. The database does not give
that number back when the transaction rolls back, so a hole stays. An event consumer that meets a
hole cannot tell a rolled back row from one that is about to commit, so it waits 30 seconds
(`AbstractEventConsumer.GAP_RESOLVE_TIMEOUT_MS`) before it steps over it. Alerts, the audit log and
the workflows that start from an event all wait with it.

A unit of work puts the change event in the same transaction as the change it describes. Written
where the code produces it, in the middle of the unit, every later failure left a hole: a workflow
step that failed, and also a deadlock the unit then replayed with success. A run of the workflow
integration tests met ten holes, and a new glossary term waited more than a minute for its review.

## Decision

- `ChangeEventDAO.insert` and `insertBatch` hand their events to the unit of work open on the
  thread. The unit writes them, in the order they came, as its last statements before the commit.
- An attempt that is replayed starts with no events. A savepoint that is rolled back drops the
  events of its step.
- With no unit open, an event is written at once, as before.

## Consequences

- Only a failure of the commit itself, or of the write of the events, still leaves a hole.
- An event and its change commit together. A caller that catches a failed insert no longer sees it
  inside a unit: the unit fails, and the change with it.
- Code inside a unit cannot read back an event it wrote in that unit. Nothing does.
- A unit holds its events in memory until it commits. Work that emits many large events writes them
  outside a unit, or in units of a bounded size
  (ADR:2026-11-05-bulk-status-change-events-are-inserted-a-chunk-at-a-time).
