# A periodic workflow runs once per batch when every node handles a batch

- **Status:** Accepted
- **Revisions:** v1 2026-11-20 (initial)
- **Deciders:** Ram Narayan Balaji
- **Guard:** `BatchExecutionPlanTest`, `BatchModeNodesTest`, `TriggerFactoryTest`
- **Related:** #34373 (batch sink and per-entity batch nodes)

## Context

A periodic-batch workflow started one main process per entity: the trigger's multi-instance call
activity ran with cardinality `numberOfEntities`, so a run over 100k tables created 100k Flowable
process instances, each with its own variables, history and stage rows. #34373 made six nodes
(the two checks, the three setters and rollback) handle a whole batch, but switched a workflow to
one process per batch only when it held a batch sink, and only for a single path of nodes. The
default certification workflows branch at every check (true goes to a setter, false to the next
check), so they kept running once per entity.

## Decision

A periodic-batch workflow runs its main process once per fetched batch when either it holds a
batch sink (as before), or every node handles a batch and the graph is one the batch can follow.
`BatchExecutionPlan` decides; `TriggerFactory` builds the trigger's cardinality from it,
and `MainWorkflow` the node fields.

Without a sink, a check whose `true` and `false` edges both continue splits the batch:

- it writes each outcome's entities to `<check>_<outcome>Branch_entityList` and whether the run
  takes that branch to `<check>_<outcome>Branch_taken`;
- its two edges are `${<check>_<outcome>Branch_taken}`: a branch is taken when it has entities,
  and the `false` branch also when neither has any, so the run always leaves the check (Flowable
  throws when no outgoing flow can be taken);
- every batch node after it reads and narrows its branch's list, named by the plan in the
  `batchSourceExpr` field (`batchBranchesExpr` names the prefix a splitting check writes under).

These variable names are written into deployed edge expressions, so they cannot change once
shipped. The `Branch` suffix keeps a branch namespace apart from a node named `<check>_true`.

Branches never merge: a node reached by two edges, a node that cannot handle a batch, or a check
splitting in a workflow with a sink still runs the workflow once per entity. A workflow without a
batch sink is never rejected for its graph; only a workflow with a batch sink, which has to run
once per batch, is.

## Consequences

- The default certification workflows and every single-path periodic workflow run one process
  per batch (500 entities by default, at most 5000) instead of one per entity. Each entity still
  takes the same edges and ends in the same state; a failed entity is recorded and the rest go on.
- `global_relatedEntity` names only the first entity of the batch in these runs, as it already
  did for batch-sink workflows.
- A deployed workflow keeps its BPMN until it is redeployed or saved again; until then it runs
  once per entity, as before.
- Supporting merges, data-completeness bands or approvals in a batch needs a join of the branch
  lists and is out of scope here.
