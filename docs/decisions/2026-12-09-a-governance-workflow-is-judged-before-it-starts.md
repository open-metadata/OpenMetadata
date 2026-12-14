# A governance workflow is judged before it starts, from the first release

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial) · v2 2026-12-10 (one filter implementation replaces the
  equivalence test as the guard) · v3 2026-12-10 (a turn that begins with too narrow an interest
  reads nothing) · v4 2026-12-14 (a glossary term's property value removal is judged as a filter
  both sides build)
- **Deciders:** Adrià Manero
- **Guard:** `TriggerIndexTest`, `EventBasedEntityTriggerTest`, `WorkflowDispatcherTest`,
  `WorkflowDispatcherIT` and `TriggerArchitectureTest`
- **Related:** ADR:2026-12-09-a-workflow-run-starts-once-per-event, ADR:2026-12-09-change-event-consumers-run-on-their-own-runtime, ADR:2026-12-09-a-change-event-consumer-is-owned-by-a-lease-per-turn

## Context

A change event started every governance workflow listening to its entity type, and the trigger
process then judged the workflow's filter and ended at once when it failed. Most runs ended that
way: each cost a Flowable process, its history rows and an entity read, and filled the runs list
with runs that did nothing. Judging the filter before starting needs the same answer the process
gives, for the same entity, or a run that should start would be skipped where nobody can see it.

## Decision

- **The workflow dispatcher judges each candidate's filter before it starts a run.** A
  `system.governanceWorkflows` consumer on the runtime reads a batch of events, asks the trigger
  index which workflows each event could start, reads the batch's entities once per type, judges
  every candidate's filter on that read, and starts only the workflows that pass.
- **No shadow release.** The filter before the start decides from the first release; nothing runs
  it beside the old path to compare first. Instead:
  - it reads the entity with every field, as the trigger process did;
  - the dispatcher and each trigger's filter task judge with one implementation: both build the
    filter records through `EntityTriggerFilters`, the filter task from its field extensions, so
    the two cannot judge a declaration differently. A glossary term's change that only takes away
    values of properties the term no longer declares starts no run (`PropertyRemovalTriggerFilter`);
    it judges the term's effective properties, which the read of every field carries, so no filter
    reads anything itself.
    What each side reads is tested with literal values: `TriggerIndexTest` asserts the filter
    records each definition yields, and `EventBasedEntityTriggerTest` the field extensions the
    filter task carries. (v1 compared the two implementations over generated fixtures; once
    there was one, the comparison proved nothing more.) A listed bot is judged by
    `BotTriggerFilter` in the dispatcher and, before the read, by the workflow's `triggeringBots`
    in the task, both resolved by `WorkflowTriggeringBots`;
  - the trigger process keeps its filter as a second check, reading from the run's read context,
    which the dispatcher seeds with its own read, so it costs no read. A run that ends there counts
    `workflow_prestart_disagreements_total{direction="started_but_filtered"}`.
- **The dispatcher is built directly on the runtime.** The intermediate form inside the workflow
  trigger alert is skipped; the index, the filter before the start, idempotent starts and the read
  context are parts of the dispatcher.
- **A turn reads with the interest of the index it began with.** A workflow deployed during a turn
  on a type no workflow started on before ends that turn before its batch moves the position, and
  the next turn reads with the wider interest, so no event of the new type is passed over. A turn
  that begins with an interest the definitions have already outgrown, as after a resume or a seed
  load that writes no workflow definition event, reads nothing and ends: a turn that reads nothing
  lets the runtime move the position to the head of the log, past the events it did not ask for.

## Consequences

- An event a workflow's filter rejects starts no process: the runs list no longer shows runs that
  ended at their filter, and those rejections cost no Flowable rows.
- The other disagreement, a run skipped that the process would have passed, cannot be seen in
  production. One implementation is the guard: a new kind of filter is a `TriggerFilter` both
  sides build, with its rows in `TriggerIndexTest` and `EventBasedEntityTriggerTest`.
- During a rolling update the old release's trigger alert and this dispatcher could both start a
  run for one event within the clock difference between servers; the run's claim on its id starts
  it once on this release's side.
- To revisit: if production counts of `started_but_filtered` stay at zero across releases, the
  second check in the trigger process can go.
