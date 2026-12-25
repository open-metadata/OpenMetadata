# Workflow steps lock a guard row per entity first

- **Status:** Accepted
- **Revisions:** v1 2026-12-21 (initial) · v2 2026-12-25 (what is read before the lock is read again after it; outside steps take none; each row is locked by its own statement)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `LockPlanTest`, `JobsLockTheirSubjectFirstTest`, `RunDeletesUseTheirIndexTest`,
  `WorkflowInstanceTerminatorTest`, `WorkflowLayersArchTest`, `DerivedTaskAssigneesIT`,
  `WorkflowCommandTransactionIT`, `UnitOfWorkLockWaitIT`
- **Related:** #40857, ADR:2026-12-09-resolving-a-task-is-never-cancelled-by-its-own-entity-change,
  ADR:2026-11-26-domain-lineage-rollup-writers-lock-guard-rows-in-one-order

## Context
Workflow engine commands run in the OpenMetadata transaction, so one workflow step holds
OpenMetadata rows (the task, the entity, its relationships, the run's records) and engine rows
(`ACT_RU_*`) at once. Before this record each writer locked them in its own order:

- a platform edit writes the entity's relationship rows, then locks the entity row at its version
  check;
- a hard delete locks the entity rows, then ends the entity's workflows (engine rows, the run's
  record);
- a workflow step locked the entity row first, then its task, then engine and OpenMetadata rows as
  it went;
- an engine job or timer locked nothing first.

On MySQL these orders deadlock: `entity_relationship` against `task_entity`, an entity row
against `task_entity` on delete, `ACT_RU_ACTINST` against `workflow_instance_time_series`
between a termination and the run it ends. The retry replays the loser, but which writer wins
changes, and every edit of an entity waited for any step running on it.

Locking the entity row first on every write would fix the order, but it ties the availability of
every edit, for every entity type a trigger can name, to how long workflow steps take, changes the
shared write path of all of them, and leaves every future write path to keep the rule.

## Decision
- **One table, `workflow_subject_guard`, with one row per entity a workflow acted on**, keyed by
  the entity id and created by 2.2.0. The first step that locks an entity adds its row. MySQL adds
  it with `INSERT ... ON DUPLICATE KEY UPDATE`, which locks the row exclusively at once; `INSERT
  IGNORE` would take a shared lock first, and two steps upgrading it deadlock. Postgres adds it with
  `INSERT ... ON CONFLICT DO NOTHING`, then `SELECT ... FOR UPDATE`.
- **Each row is locked by its own statement**, in id order. With a list of ids MySQL may scan the
  whole table instead of looking the ids up, and a locking scan waits on every locked row it
  passes: a delete with many children would wait for a step on an entity it does not touch.
- **An entity's workflow lock is its guard row, never its own row.** `LockPlan` locks the guard
  rows, types then ids sorted, then the task rows by id, and refuses a new subject after a task
  row (ADR:2026-12-09-resolving-a-task-is-never-cancelled-by-its-own-entity-change).
- **Who takes it, before any other row:**
  - every `WorkflowUnit`: task resolutions, closes, a run's open tasks, and the workflow nodes that
    act on an entity;
  - every engine job and timer, for the entity its run's variables name, through a Flowable
    `JobProcessor` at `BEFORE_EXECUTE` (`JobsLockTheirSubjectFirst`): inside the job's
    transaction, after the engine read the job and before it writes anything;
  - a termination, for the entity of the run it ends, before it records a stop or deletes the
    process;
  - a hard delete, for the entities it deletes that have a row, before `lockRowsForDelete`
    (`WorkflowUnit.lockDeletedSubjects`). It never refuses: a cascade reaches entities no step
    locked first. Tasks are never a workflow's subject and take none.
- **A plain edit never takes it.** The task close an edit asks for (a status leaving review, a
  lifecycle transition) runs in `postUpdate` after the edit committed, in a unit of its own that
  takes the guard row, then the task.
- **Not taken:** at job level by a run about no single entity, such as a periodic batch trigger,
  whose steps lock each entity as they reach it; and by a run starting, whose engine rows are new,
  so nobody waits on them.
- **Rows are never removed**, even after a hard delete: one small row per entity a workflow ever
  acted on, and no delete racing a step that is about to lock the row.
- **On MySQL, the deletes that end a run are held to their index** (`RunDeletesUseTheirIndex`).
  Ending a run deletes its rows by a non-unique column (`ACT_RU_ACTINST` by process instance,
  `ACT_RU_VARIABLE` and `ACT_RU_TASK` by execution, and four more). MySQL plans each from table
  statistics, which lag behind these small, fast-changing tables: when a run owns more rows than
  the table's row estimate, the delete scans the whole table. At READ COMMITTED a scanning delete
  skips rows other transactions updated or deleted, but waits on every row another transaction
  inserted and has not committed, so two runs ending at once deadlock whatever entities they were
  about. On one IT run a third of the activity deletes scanned. The engine runs a MySQL copy of
  each of the seven statements with an `INDEX` optimizer hint, and the copy reads only its own
  rows. `RunDeletesUseTheirIndexTest` keeps each copy equal to Flowable's statement but for the
  hint. Postgres needs no copy: it never waits on a row it does not lock.

## Consequences
- Steps on one entity run one at a time, on any server. An edit waits for a step only on a row the
  step writes, such as the entity row at the step's own write, never for the whole step.
- An edit that commits while a step on its entity runs is merged as any concurrent edit is: the
  step writes the entity through the same update path.
- Inside a step the engine still orders its own rows. Runs of different entities never share a
  guard row, and their run endings never wait on each other. Deleting a workflow definition still
  scans `ACT_RE_PROCDEF` and `ACT_RU_EVENT_SUBSCR`, which have no index on the columns it deletes
  by, and can wait on a run that is starting; the deadlock retry handles that rare case.
- Every rolled-back attempt leaves a gap in the `change_event` ids, and the event consumer waits
  up to 30 seconds at each gap before skipping it, so a burst of retried deadlocks delays the
  workflows those events start. Fewer deadlocks is the remedy here; the consumer is unchanged.
- Rejected: locking the entity row first on every write (above); advisory locks (MySQL's
  `GET_LOCK` belongs to the session, and InnoDB's deadlock detection does not see it); closing
  tasks in a background job instead of inline (the user would see the close late).

## Amendment v2 (2026-12-25): lock, then read, then write
Waiting for a lock makes whatever was read before it old. Every holder now reads after it holds:

- A job finds its entity in the variables of its run, so it has loaded the run before it can lock.
  Once it holds the guard row it drops the run and its variables from the engine's cache, and the
  step reads them again. A job whose run ended while it waited does nothing.
- Work on a run's open tasks locks their entities, lists the tasks again, and repeats until the list
  names no new entity. Only then does it lock the tasks, since no entity may be locked after a task.
- An approval given automatically, when an entity ends up with no reviewers, is checked and written
  under the task's lock.

An outside step takes no guard row, because it holds no lock while it calls another system
(ADR:2026-12-25-a-workflow-step-writes-the-database-or-calls-out-never-both-under-a-lock).
