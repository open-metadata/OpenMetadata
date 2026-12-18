# Workflow engine commands commit in the OpenMetadata transaction

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial); v2 2026-12-18 (a transaction the engine opens, and a
  thread it starts, takes its connection from the engine's pool; task numbers come from a
  sequence in the creating transaction)
- **Deciders:** Adrià Manero
- **Guard:** `WorkflowCommandTransactionIT`; `WorkflowLifecycleTransactionIT`;
  `WorkflowStartupDeployIT`; `WorkflowTransactionTest`; `OmTransactionBridgeTest`;
  `WorkflowLocksTest`; `StepSavepointsTest`; `RetryableBoundaryTest`; `DeadlockRetryTest`;
  `RunWaitTest`; `WorkflowConnectionsTest`; `WorkflowHandlerSchemaUpdateTest`;
  `BatchParallelismTest`;
  `SinkTaskDelegateTest`; `WebhookSinkProviderTest`;
  `WorkflowDefinitionResourceIT.test_engineJobsHoldingTheirTransactionsLeaveTheRequestPoolFree`;
  `WorkflowDefinitionResourceIT.test_aStepWaitingForAnAppRunWaitsOnATimerUntilTheRunEnds`;
  `WorkflowDefinitionResourceIT.test_batchSinkWritesTheEntitiesItFailedAgainAfterATimer`;
  `EntityHardDeletionAtomicityIT.workflowCancellationCommitsOrRollsBackWithTheEnclosingTransaction`
- **Related:** #40649; ADR:2026-12-09-resolving-a-task-is-never-cancelled-by-its-own-entity-change
  (v3 replaces its task lock with this record);
  ADR:2026-11-26-domain-lineage-rollup-writers-lock-guard-rows-in-one-order (the same shape: one
  guard row locked first)

## Context
Resolving a workflow task saved three times. Flowable committed its own tables on its own pool;
the node that ran next patched the entity through OpenMetadata on another connection; the resolver
then wrote the task row. Between those saves, any of a dozen other writers (a newer run's
supersede, a user's close, an admin's termination, a timer, an entity edit) could change the same
task, and the outcome depended on timing: a reviewer's error, an Approved entity whose task says
Cancelled, or two approvals left open. #40649 added a per-task lock (an in-memory hold plus a
database advisory lock on its own connection) that each writer had to take. Writers that did not
opt in stayed unguarded, waits reached 30 seconds, and session-level advisory locks do not survive
transaction-pooling proxies.

## Decision
- **Every Flowable command runs inside an OpenMetadata transaction.** It joins the one open on the
  thread, or opens one for its own duration (background jobs, timers). Every OpenMetadata write a
  delegate or listener makes joins it, and one commit saves the engine's tables and OpenMetadata's
  rows together. This is how Flowable's Spring integration behaves. Two exceptions follow
  Flowable's own command configuration: `REQUIRES_NEW` commands (the id generator) commit on their
  own, and `NOT_SUPPORTED` commands run without a transaction, as before. A query run with no
  OpenMetadata transaction open writes nothing and reads on its own connection, as before; inside
  one it joins, to see that transaction's writes.
- The bridge, `governance/workflows/OmTransactionBridge`, is four engine hooks: a pre-command
  interceptor that decides join or not per command, a MyBatis transaction factory that hands a
  joined command the OpenMetadata connection without letting Flowable commit or close it, a
  transaction context whose after-commit listeners run after the OpenMetadata commit, and a
  delegate interceptor that runs each step in a savepoint (below). Flowable's engine-wide
  `transactionsExternallyManaged` flag is not used.
- `WorkflowTransaction` is the boundary: READ COMMITTED (Flowable's MySQL inserts deadlock under
  REPEATABLE READ, and polling nodes must see other commits), row-lock waits bounded to
  `WorkflowTransaction.LOCK_WAIT` (10 seconds, well above a resolution and below MySQL's 50 second
  default; Postgres has no default bound), and post-commit work deferred to the commit. Both apply
  to a transaction it opens: a command that joins one already open, such as an entity's hard delete
  ending that entity's workflows, runs at that transaction's level and lock wait, and JDBI refuses
  a nested one at another isolation level.
- **Connections: what the engine starts runs on the engine's pool.** A transaction the bridge
  opens (a job, a timer, an acquisition) takes its connection from `flowable-runtime-pool`, and so
  do the threads the engine starts (a batch node's helpers, a sink's sub-batch prefetch).
  `WorkflowConnections` routes per thread: the JDBI data source hands out an engine-pool
  connection while the thread is marked, and a request-pool connection otherwise. A command that
  joins a transaction already open uses that transaction's connection, so a request that resolves
  a task still holds the one request connection it holds anyway. Each transaction holds one
  connection, never one from each pool. Engine work cannot drain the pool API requests use, and a
  burst of API requests cannot starve a job. The engine pool is sized to HikariCP's deadlock
  floor: the executor's workers, the batch helpers (`BatchParallelism.MAX_THREADS`, 8 per server),
  four standing engine threads and one, each needing at most two connections at once. That is 33
  with the default 20 workers. Each server holds them beyond its request pool, so the database's
  `max_connections` is sized for both, per server. Batch helpers used to share the request
  pool, a quarter of it; on MySQL they now run at the engine pool's READ COMMITTED, as the
  engine's own transactions do.
- **Lock order: the subject entity's row first, then the task rows, each group in id order, then
  anything else.** `WorkflowLocks` takes them as the first statements of the transaction, subjects
  and tasks in one call so no caller can take them out of order, and every lock waits, bounded by
  `LOCK_WAIT`. Subject first because every path can find it, every path
  writes it, and a newer run writes it before it looks up the older task. Writers that follow the
  order therefore never find a task row held: they queue on the subject, and then read whether the
  task is decided or still open. A run locks its subject by the id its trigger recorded: the name in
  its entity link goes stale when the entity is moved or renamed. A writer that ends a run (a
  supersede, a termination) lists the run's open tasks again once it holds them: a resolution it
  waited for may have opened the next stage's task. A workflow lock refused past `LOCK_WAIT`
  fails the attempt even where a node catches the error, so the boundary replays the unit instead
  of the run taking its failure path.
- **No catch-and-continue inside a workflow transaction**, and **retry only at the outermost
  boundary**, the whole unit, on a deadlock, a lock-wait timeout or a serialization failure. The
  outermost boundary is the one that opened the transaction, read from the JDBI handle open on the
  thread, whichever way it was opened; `DeadlockRetry` runs an operation once inside an open
  transaction. An engine optimistic-lock conflict (another transaction committed the same engine
  row first) in a command that joined an enclosing transaction is recorded as a serialization
  failure, so that transaction's boundary replays the whole unit. In a transaction the bridge opened
  for the command, as for a job or a job acquisition, the conflict goes back to the engine, which
  answers it. `jdbi3` therefore knows nothing of Flowable. A failed engine command marks the whole transaction rollback-only, as under Spring, even when its
  caller catches the error: a delegate inside it may already have written. A caller that expects a
  command to fail checks first instead of catching. Code that catches a deadlock and throws its own
  error, such as a 409, still fails the attempt with the deadlock, so the boundary replays it.
- **A savepoint is taken only where a failure is caught and the transaction carries on: each
  workflow step**, a service task's delegate or a user task's listener (`StepSavepoints`), and each
  entity of a batch run on the calling thread. A step that fails with a BPMN error takes its node's
  error path in the same transaction; its savepoint undoes every write it made and leaves the
  transaction usable (Postgres aborts it otherwise), so the run continues without any of them.
  What it queued to run at the commit (post-commit actions, search, lineage and RDF writes) is
  dropped with them, so a failed step's approval close never runs.
  Execution listeners take no error path and get none. Nested repository writes and joined engine
  commands join plainly: their failure fails the whole unit, and a bulk operation, such as an
  ontology change set of a thousand writes or a hard delete ending hundreds of runs, would
  otherwise hold one Postgres subtransaction per write, past the 64 a backend caches.
- **Side effects leave after the commit:** WebSocket notifications and the end of a superseded run
  go through `PostCommitActionQueue`, as does the approval close an entity's status change makes.
  The one exception is a call that is the step's own work: starting a pipeline or app run, or a
  sink's write. It is made inside the step's transaction, so a replay of that unit, after a
  deadlock or lock-wait timeout in it, makes the call again, as a failed job's retry already could
  before this change. The unit is one short pass of an async node, so a replay is rare. Committing
  a marker before the call would trade that rare duplicate for a run recorded as started that
  never was, which the node would then wait on until its timeout.
- **No job sleeps: a node that waits does so on a BPMN timer** (`RunWait`). Its step runs once,
  and while the step asks to wait, a timer leads back to it, each pass a job of its own. A waiting
  step is one thing: `RunWait.add` builds its loop and refuses a step whose delegate is not a
  `RunWait.Step`, and that base records each pass, the interval it asked for and the node's result,
  and fails the run on an error, so a node cannot get the loop without the step or the step without
  the loop. A node
  that runs an ingestion pipeline or an app tries to start the run on each pass until it starts
  (an app still running for someone else, a pipeline service out of reach), then checks it on each
  pass until it ends, all within the node's timeout. Those passes are 30 seconds apart
  (`RunWait.RUN_POLL_INTERVAL`), as ingestion checks already were; app runs were checked every 5
  seconds. A node therefore ends up to 30 seconds after its run does and fails up to 30 seconds
  past its timeout, in exchange for one short job per check. A sink writes the entities a pass failed again
  in the next pass, as often as its provider's retry policy allows, waiting longer each time.
  Between passes the node holds no thread, connection, transaction or row, so engine jobs stay short
  and the engine pool's connections turn over. Sleeping inside a job would hold all of them for
  the whole wait: on Postgres an open transaction also stops vacuum everywhere. A node's wait state
  lives on its subprocess, so it ends with the node however the node ends, and a workflow that
  comes back to the node starts it afresh. Network-calling nodes
  are async subprocesses, so
  their transaction starts at the node. Batch nodes over
  many entities keep one transaction per entity on their pool threads, each on an engine-pool
  connection (above); the parent locks no batch
  subject, and a batch run on the calling thread takes no batch permit, because waiting on a
  permit while holding rows would be a cycle the database cannot see.
- **A write that changes a workflow in the engine changes it in the same transaction.** Creating a
  workflow-managed task starts its run in the creation's transaction, after the task's subject is
  locked: a run that cannot start fails the creation, and no task is left without a run. Writing a
  workflow definition (create, update, restore, soft or hard delete) then makes the engine match
  the row as stored, read under lock: no row, its deployment is deleted; soft-deleted, it starts
  no new runs; otherwise it is deployed if its BPMN changed, and a restored one its soft delete
  suspended takes new runs again unless its stored flag says suspended. Suspend and resume write the flag and
  the engine together, and AutoPilot suspends through the repository, so the flag never disagrees
  with the engine. The server's deploy on start runs each changed definition in its own
  transaction. Draining the old versions' timer jobs is the one step left after the commit: each
  job delete commits on its own, and a missed one only fires a timer of a superseded version.
- **Task numbers come from a database sequence, in the creating transaction** (`TaskIdGenerator`):
  `task_number_seq` on Postgres; on MySQL, which has no sequence, an `AUTO_INCREMENT` table,
  `task_number`: each number is the key of a row the creating transaction inserts and deletes
  again (one seed row stays, so the counter survives a restart). Neither
  holds anything another creation waits on until the commit, so a task created inside a long
  workflow transaction does not serialize the others, and neither needs a second connection. A
  rolled-back attempt leaves a gap in the numbers. Both start past the last number the old
  one-row `new_task_sequence` table handed out; that table stays, because the 2.0.0 data migration
  reads it. v1 committed that row on a second connection, which a transaction holding one
  connection already could wait on forever once the pool ran dry.

## Consequences
- A decision and everything it causes are saved together or not at all; a crash leaves nothing
  half-saved. Competing writers queue in the database, in one order, whether or not they know
  about each other, so a new writer cannot forget to opt in.
- The task lock, its 30 second waits, the post-commit task persist, the draft-task retry loop and
  the readiness waits are gone.
- A subject stays locked for as long as the inline nodes after a user task run, which a customer's
  workflow definition decides; the lock-wait bound caps what a waiter pays. A writer that still
  cannot get the row gives up after the boundary's four attempts, about 40 seconds, with a 409; a
  periodic batch's termination records its stop request instead and answers 202.
- A run of a workflow definition deployed before this change keeps that definition, which has no
  wait timer. Its first ingestion, app or sink node after the upgrade, including one it was waiting
  in, fails before it starts anything (`RunWait.Step`), so the run is recorded as failed and can be
  run again; without the guard the node would start its run and either end at once or fail its
  outgoing condition, starting the run again on every job retry.
- A task whose run cannot start, for example because its workflow is suspended, is refused instead
  of stored as a task with no run. An ontology review an older server left between the task's
  commit and its run's start is still recovered by `OntologyReviewReconciler`.
- A definition update deploys a new version only when its BPMN changed; it used to deploy one on
  every update.
- A failed engine command inside a task resolution fails the request with its own error; the
  catches that logged it and carried on were inert once the command joined the transaction.
- There is no runtime check that an engine write runs inside a workflow transaction: Flowable
  exposes no way to tell whether a command wrote. The rule is held by the entry points above and
  their tests.
- The bridge relies on Flowable's public configuration hooks and MyBatis' managed transaction: a
  Flowable upgrade must pass the bridge's tests.
- Engine jobs hold engine-pool connections, never request-pool ones: v1 opened every job's
  transaction on the request pool, so jobs held open on a slow call could take every connection API
  requests needed.
- Revisit if the engine runs out of process: the rule needs a command and the OpenMetadata writes
  it causes to share one database connection.
