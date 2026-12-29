# Governance workflow engine refactor (2.2)

- **Status:** In progress
- **Owner:** Ram Narayan Balaji
- **Baseline:** `origin/main` `78e4716b17b` (2026-11-20); facts below were checked against that tree.
- **Related:** #26715 (closed; batch, change-event trigger, inclusive gateways, scheduleRunId), #34373 (batch sink and
  per-entity batch nodes), ADR:2026-11-20-periodic-workflows-run-once-per-batch-when-every-node-handles-a-batch

## Why

Governance workflows run on an embedded Flowable engine. The engine works, but the code around it has grown into a few
large classes that own unrelated concerns, and periodic workflows do one Flowable process per entity:

| Fact | Where |
|---|---|
| `WorkflowHandler` is 2,598 lines with 60 public methods: engine lifecycle, deploy/drain, triggers, task resolution and votes, instance control and BPMN inspection | `governance/workflows/WorkflowHandler.java` |
| `TaskWorkflowHandler` 1,744 lines, `TaskResource` 2,463 lines, `CreateTask` 1,644 lines | `tasks/`, `resources/tasks/`, `elements/nodes/userTask/` |
| A periodic workflow without a batch sink starts one main process per entity: the call activity's cardinality is `${numberOfEntities}` and every child also receives the whole `entityList` | `PeriodicBatchEntityTrigger.java:194, 215-218` |
| Event workflows run inline on one cluster-wide Quartz consumer (`@DisallowConcurrentExecution`, clustered `JobStoreTX`) | `AbstractEventConsumer.java:47`, `WorkflowEventConsumer.java:175`, `WorkflowHandler.java:945` |
| 13 automated-task builders repeat the same SubProcess + start + service task + end + boundary shape | `elements/nodes/automatedTask/*Task.java` |
| 17 delegates copy the same `LOG.error` + `global_exception` + `BpmnError` block | e.g. `CheckEntityAttributesImpl`, `RunAppDelegate`, `SinkTaskDelegate`, `CreateTask:257` |
| Raw Flowable services leak out of `WorkflowHandler` (`getRuntimeService`, `getRepositoryService`, …) and `WorkflowFailureListener` reaches the engine through `ProcessEngines` directly | `WorkflowHandler.java:2563-2598`, `WorkflowFailureListener.java:130` |
| Deploys always create a new deployment, even when the BPMN is unchanged | `WorkflowHandler.java:577-602` |
| `inputNamespaceMap` is inlined in 17 node schemas (17 generated classes) | `openmetadata-spec/.../governance/workflows/elements/nodes/**` |

Already on main, so not part of this plan: closing a task ends its workflow process (`TaskRepository.closeTaskAndCancelWorkflowRun`),
workflow writes impersonate `governance-bot`, the Flowable task lookup narrows by run business key first
(`FlowableTaskLookup.findFlowableTasks`), a settings save keeps in-flight jobs locked while the engine is rebuilt
(`WorkflowHandler.retireEngine` / `keepOwnedJobsLocked`), and event workflows judge the triggering version's change
(`TriggeringChange`).

## How we deliver it — lessons from the 2.0 Task V2 refactor

The 2.0 split of tasks out of feed threads (#25894) is the model for the **boundaries**: tasks got their own entity,
repository, resource, resolver and form schemas. It is not the model for **delivery**: it landed as one PR of +76k/−14k
lines in 498 files, merged with 11 tests disabled, and was followed by about 30 fix PRs. `WorkflowHandler` grew from
1.5k to 2.6k lines afterwards.

Rules for every PR here:

1. **Pin behaviour before moving code.** Characterisation tests first (the #30645 filter inversion came from a refactor
   without them).
2. **Deployed BPMN is a persisted contract.** Delegate and listener class names and every injected field name stay as
   they are. `DeployedFieldInjectionTest` builds every seed workflow and fails when a field a builder writes does not
   exist on its class.
3. **Facade first.** `WorkflowHandler` keeps its public API; code moves behind it one area at a time.
4. **No schema field is removed without a strip migration**, and only where no older migration reads it: stored
   definitions are read with a mapper that fails on unknown properties, and upgrades that skip versions run older Java
   migrations against today's classes.
5. **Debuggable by default.** Log lines carry the run id, plus the partition or task id where there is one.

## Target layout

```
governance/workflows/
  api/        WorkflowHandler            facade, same public API, no raw Flowable services
  engine/     WorkflowEngineLifecycle    datasources, build/retire the engine, settings
  compile/    MainWorkflow, TriggerFactory, Edge, BatchExecutionPlan, BatchWorkflowGraph, variable names
  deploy/     WorkflowDeployer           deploy, redeploy, drain, deploy only when the BPMN changed
  bpmn/       DeployedBpmnInspector      key parsing, expected result of an active task
  trigger/    WorkflowTriggerService     by key, by signal, manual run, per-entity start ordering
  instance/   WorkflowInstanceControl    terminate, cancel, suspend/resume, end
  task/       WorkflowTaskBridge         OM task <-> Flowable task, resolve, votes
  periodic/   partitioned periodic engine (PR C)
  approval/   approval node shapes (PR E)
  elements/   node builders on one base; *Impl delegates keep their class names
tasks/        TaskResolutionService (out of TaskResource), bulk resolve job (PR D)
```

## The five PRs

### A + B. Batch execution, engine plumbing and throughput (OSS, one PR)

**Batch execution.**

- A periodic workflow runs one main process per batch (500 entities by default, at most 5,000) whenever every node
  handles a batch and the graph is one the batch can follow — not only when it has a batch sink. A check whose `true`
  and `false` edges both continue splits the batch: each outcome's entities go to `<check>_<outcome>Branch_entityList`,
  the edge is `${<check>_<outcome>Branch_taken}`, and every batch node on a branch reads and narrows that branch's list.
  Branches never merge. A workflow whose graph does not fit keeps running once per entity and is never rejected for it.
  The default Table and Dashboard certification workflows qualify.
- Per-entity failures are recorded and the rest of the batch goes on. A node that fails for every entity of an
  unsplit batch still raises the node's error, and only that batch's main process ends (the error end terminates its
  process, not the trigger). On a branch, a node that fails for every entity leaves that branch empty instead: the
  error end would also end the other branch's entities, which share the process.
- `BatchExecutionPlan` is split: the graph analysis lives in `BatchWorkflowGraph`, the batch-sink checks moved off
  `TriggerFactory` (no more cycle), and the injected batch fields travel as one `BatchFields` record.
- Removed: `BaseDelegate` (never subclassed), seven `"governance-bot"` literals.

**Engine plumbing.**

- `WorkflowHandler` split behind the facade into `deploy/`, `bpmn/`, `trigger/`, `instance/`, `task/` (engine
  lifecycle stays in the facade for now, since it owns the live engine reference). Collaborators read the current
  engine through `ProcessEngineAccess`, never a cached copy, because a settings save swaps the engine.
- One shared builder base for the single-service-task builders; one helper for the 17 copied catch blocks.

**Throughput.** Deploying only when the generated BPMN changed and a stable job lock owner per server are already on
main. Not in this PR, left for a later one: async event starts with a per-workflow, per-entity start guard (the
change-request lane stays synchronous).

**Schema (spec-only, no stored data changes), not in this PR.** Pin the auto-numbered generated class names that are imported
(`Assignees__1`, `RetryConfig__1/__2`, userTask `Config__1`, trigger `Config`); replace the 17 inline
`inputNamespaceMap` blocks with shared definitions (sink keeps its own, because its `updatedBy` defaults to `global`):
17 → 5 generated classes; delete the unreferenced `baseSinkConfig.json`.

**Migration 2.2.0, not in this PR.** Strip the two `workflowSettings` fields the server never reads
(`runTimeCleanUpConfiguration`, `historyCleanUpConfiguration.batchSize`). No redeploy migration is needed: the first
start after an upgrade deploys every workflow whose generated BPMN changed
(ADR:2026-11-23-a-changed-workflow-is-deployed-when-the-server-starts), keeping deployments that still have running
instances. A periodic run already looping once per entity at that start keeps running once per entity:
`PerEntityRunListener` narrows each process it starts to that process's own entity.

**Scale test.** `WorkflowBatchScaleIT` (`@Tag("scale")`) seeds 2,000 tables in one schema and runs a branching
certification-shaped workflow over them, writing `target/benchmark/workflow-batch-scale-<label>.json`.

| Build | Tables | Run time | Tables/s |
|---|---|---|---|
| main `5af6f6ab7a2` (one process per entity) | 2,000 | 165.3 s | 12.1 |
| an earlier build of this branch (one process per batch of 500) | 2,000 | 46.4 s | 43.1 |
| an earlier build of this branch, after the `WorkflowHandler` split | 2,000 | 50.7 s | 39.4 |

Same machine, same embedded Postgres + OpenSearch test stack, one run each (2026-11-22): about 3.6× faster. Both runs
finished and every table ended with the description of its branch. Single runs, not a statistical benchmark.

Table certification shape (three chained checks, four certification setters; a quarter of the tables per outcome,
seeded through the bulk API), after the per-entity cost work below (2026-11-23, Postgres and Elasticsearch on the
container disk, one 16 GB laptop):

| Build | Tables | Run time | Tables/s |
|---|---|---|---|
| narrowed reads, bulk-read originals, unchanged certification skipped | 20,000 | 674.1 s | 29.7 (profiler attached part of the run) |
| + inheritance parents read once per batch | 20,000 | 512.7 s | 39.0 |
| + no forced search refresh for batch writes | 100,000 | 2,380.6 s | 42.0 |

The 100k run peaked near 120 tables/s in its first minutes and settled near 30–40/s as Postgres, CPU-bound on the
laptop's container disk, slowed. Main was not run at this scale.

**Per-entity cost.** A JFR profile of the 100k run on the earlier build showed about 90 SQL statements per table: each
check and the setter loaded the whole entity (`"*"`), and the PATCH loaded it again. Checks now load only the fields
their rule reads (`RuleFields`, falling back to every field for a rule whose reads cannot be named); the setter reads the
batch's entities once in bulk with the patch fields (`EntityRepository.getForPatchByNames`) and saves each without a
reload (`patchLoaded`, still version-guarded); writing a certification an entity already has is skipped (it never
renewed the dates); inheritance parents are read once per batch (`InheritanceParentCache`, evicted on any write of a
parent or of an ancestor it inherited from, and after five seconds); and batch writes leave search refresh to the index's
scheduled refresh (`SearchRefreshPolicy`), which cut the search time per save from about 700 ms to about 70 ms at 100k.

**Speed-ups considered and not taken here.** #26715's bulk write wrapped `bulkUpdateEntities`, which is a PUT with a
different version history, restores soft-deleted entities and drops `impersonatedBy`, so workflow writes could start
the entity's workflows again; per-entity PATCH stays. Its resilience4j retries would turn today's failures into
successes. Loading all entities of a batch in one call (`getByNames` + `setFieldsInBulk`) is the largest remaining win
for chained checks, but needs a per-type test that a bulk-loaded entity equals a single-loaded one first.

### C. Batches side by side and batch approval (OSS) — replaces the partitioned engine

Built on Flowable's own constructs instead of new partition tables
(ADR:2026-12-14-periodic-batches-run-side-by-side-and-never-wait-on-each-other):

- **Batches run side by side.** After each fetch the trigger forks: one branch calls the batch's main
  process, the other fetches the next batch. At most two batches of a run work at once; the shared
  batch budget still bounds their database work. Every trigger step is an exclusive job and the call
  activity leaves asynchronously with local outputs, so batches ending together never race. A
  workflow with a batch sink keeps its batches one after another.
- **A run never overlaps itself:** a run that starts while an earlier run of the same trigger is open
  fetches nothing.
- **An approval node decides a batch.** Each batch adds its entities to the run's one `BatchApproval`
  task (`workflow_batch_approval_item`) and waits on a message catch raced by a 15-minute recheck
  timer, holding no job or thread. Reviewers decide items one by one or all remaining at once, with
  the node's thresholds per item; decisions open only once the run has added every item. The
  approved and rejected entities leave on the node's edges as a check's true and false do. No
  Flowable user task exists for it.
- **API:** `GET /v1/tasks/{id}/batchItems`, `GET /v1/tasks/{id}/batchItems/summary`,
  `POST /v1/tasks/{id}/batchItems/decide` (`{decision, itemIds | remaining, comment}`).
- **UI:** a batch approval panel in the task inbox: counts, filter, paginated items with selection,
  approve or reject selected, approve or reject remaining.

### C (previous plan, superseded). Partitioned periodic engine (OSS) + C′ (Collate)

The periodic trigger stops looping and waiting inside one trigger process.

- A planner per entity type pages the search index for ids (the same entity set today's search scan returns),
  stores partitions in OM tables (`workflow_batch_job`, `workflow_batch_partition`, `workflow_batch_failure`, 2.2.0),
  and starts each partition as its own main process with the run id as business key (run retention keeps a run while
  any execution carries that key).
- Partitions claim themselves with a compare-and-set, the job finishes by an atomic remaining count, and a watchdog
  reconciles partitions whose process is gone. Failed nodes go to a partition failure path, not a terminating end.
- Run status, stop and terminate come from the job table. Engine selection per workflow lives in its own table.
- Incremental mode (opt-in): partitions from `change_event` offsets with a full-scan fallback for the first run, a
  purge gap or a definition change. Full sweeps of every asset belong to Automations.
- Run and partition progress in the execution history.
- C′: the Git sink keeps one writer per sink; the certification seeds and dual-mode tests.

### D. Bulk resolve of existing tasks (OSS)

- `TaskResolutionService` takes the resolve checks out of `TaskResource` (`checkPermissionsForResolveTask`,
  `validateTaskCanBeResolved`, `requireExplicitResolveIntent`, `validateTransition`, `validateTransitionComment`,
  `requireReassignForPayloadAssignees`), shared by `/resolve`, `/bulk` and the job.
- `POST /v1/tasks/bulk/resolve` returns 202 and a job on `background_jobs`; each task is re-checked as the submitter
  when it runs, against a task-type allowlist, and reported as ok, failed or skipped. The job type goes into the OSS
  and Collate `backgroundJob.json`.
- `workflowDefinitionId` / `workflowInstanceId` become indexed columns on `task_entity`, with list filters.
- OSS inbox multi-select and "select all matching filter".

### E. Approvals rework (OSS) + E′ (Collate)

- The OM task is the only task: the approval node becomes a service task that creates it, then a wait on a message
  with a timer for expiry, as Collate's `PolicyAgentTask` already does (event-based gateway racing a message catch and
  a timer catch). Resolve sends one message with the result, votes and rejection comment and stays synchronous.
- `WorkflowTaskBridge` is the only code that touches Flowable for tasks; OM changes to a task reach Flowable through an
  outbox.
- Old Flowable `UserTask` instances keep their resolve path until they drain (DAR grants and incidents live for months).
- Periodic batch approval: one task per run with fixed assignees, items in `workflow_batch_approval_item`; partitions
  never wait on a person; deciding starts an async continuation down the approve and reject edges.
- E′: DAR and PolicyAgent on the new shape.

## Order

A+B and D can run in parallel. C needs A+B. E comes last.

## Not doing

- Pinning a running periodic run to the main version it started with. The trigger's call activity
  starts the latest main version (Flowable resolves `calledElement` by key), as on main; pinning
  would need trigger and main in one deployment with `sameDeployment`. A run looping once per entity
  whose workflow comes to run once per batch keeps handling one entity per process
  (`PerEntityRunListener`). The other way round, a save during a run that makes the workflow run once
  per entity hands each later process only the first entity of its batch for the rest of that run,
  as a save that removes a batch sink does on main.
- Bulk reads for check nodes. A bulk read resolves owners, domains and reviewers without
  soft-deleted ones while a single read includes them, which would change rule results such as
  `!!owners`. Checks read each entity on its own, with only the fields their rule reads.

- Removing node `input`, `output` or `branches`, or the trigger's deprecated `entityType`: `output` is validated, old
  migrations still read these fields, and the UI and Collate depend on them.
- Renaming or moving any `*Impl` delegate or injected field.
- Porting #26715's change-event trigger as written: it replaced the full scan, started its first run from the oldest
  retained event, and its purge recovery could not trigger.
