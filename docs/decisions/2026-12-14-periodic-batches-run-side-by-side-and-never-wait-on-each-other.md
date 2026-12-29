# Periodic batches run side by side, and an approval waits per batch in one task per run

- **Status:** Accepted
- **Revisions:** v1 2026-12-14 (initial)
- **Deciders:** Ram Narayan Balaji
- **Guard:** `PeriodicBatchEntityTriggerTest`, `FetchEntitiesImplTest`, `TriggerFactoryTest`,
  `BatchExecutionPlanTest`, `ItemVotesTest`, `BatchApprovalNodeTest`, `WorkflowDefinitionResourceIT`
- **Related:** ADR:2026-11-20-periodic-workflows-run-once-per-batch-when-every-node-handles-a-batch,
  ADR:2026-12-03-a-suspended-workflow-finishes-the-runs-it-already-started

## Context

A periodic workflow that runs once per batch fetched a batch, called its main process and waited
for that process to end before fetching the next. A batch reaching an approval node therefore held
up the whole run until a person decided, and an approval node itself kept a workflow running once
per entity: one Flowable process and one Flowable user task per entity, with the next fetch
waiting for every one of them.

## Decision

**Batches run side by side.** A periodic workflow that runs once per batch and has no batch sink
forks after each fetch: one branch calls the batch's main process, the other fetches the next
batch. The run ends when the fetch loop and every batch have ended, through the existing end
listeners.

- At most two batches of a run work at once (`MAX_WORKING_BATCHES`); the fetch waits on a timer
  for a free slot. The shared batch budget (`BatchParallelism`) still bounds the database work of
  every batch together, so more batches would queue on it and hold workflow executor threads other
  workflows need.
- Every step of the trigger process is an exclusive job, the call activity leaves asynchronously
  and keeps its outputs in its own scope, and the main process leaves its start event
  asynchronously so it runs in its own job. Batches that end together never update the trigger
  process at once.
- The fork takes the batch's flow first. Flowable's agenda runs operations in the order planned,
  so the call activity copies this batch's entities before the next fetch replaces them.
- A run that starts while an earlier run of the same trigger is still open fetches nothing.
- A workflow with a batch sink keeps its batches one after another, since each batch writes to
  the same destination. Workflows that run once per entity are unchanged.

**An approval node in such a workflow decides a batch, not an entity.** It is a condition whose
answer comes from people: each batch adds its entities to the run's one `BatchApproval` task, as
items in `workflow_batch_approval_item`, and waits on a message catch raced by a recheck timer;
no Flowable user task exists. Reviewers decide items one by one or all remaining at once; the
item rules are those of a change request's changes (one vote per reviewer, rejection first, the
node's thresholds per item). Items are decided only once the run has added all of them, so a
decision on "every remaining item" covers a fixed set. When a batch's last item is decided the
batch is woken; the approved and rejected entities leave on the node's edges as a check's true and
false entities do. The task completes when no item is pending.

- Who may decide an item: the node's candidates and, as configured, the entity's reviewers and
  owners, teams expanded to members; with none, any assignee of the task. Admins may decide any.
- An approval node that moves lifecycle stages, offers custom transitions or expires on a timer
  keeps the workflow running once per entity.

## Consequences

- A run no longer waits on people to fetch further batches; the batches waiting for a decision
  hold no job, thread or lock.
- A periodic approval creates one task per run and node instead of one per entity.
- A run in flight when a workflow is redeployed with this behaviour starts its later batches on
  the new deployment, as every redeploy does (the call activity starts the latest main version).
- A message lost to a restart delays a batch by at most the recheck interval (15 minutes).
