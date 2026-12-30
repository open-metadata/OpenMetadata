# A Context Health fix is a MetadataUpdate task on the custom-task workflow

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial)
- **Deciders:** Context Health backend owner, pmbrull (#project-context-health, 2026-12-09)
- **Guard:** `TaskWorkflowLifecycleResolverTest.contextHealthFixRunsTheCustomWorkflowAsAMetadataUpdate`
- **Related:** open-metadata/openmetadata-collate#9384, open-metadata/openmetadata-collate#9479

## Context

Collate's Context Health page turns every problem it finds into a task for the asset's owner and
lists them in a Tasks tab. The tab needs a type to filter on, and the task has to be reassigned,
commented on and resolved like any other task. Agreed with the backend owner in
#project-context-health on 2026-12-09.

## Decision

- New task type `ContextHealthFix`, category `MetadataUpdate`. The Tasks tab lists them with the
  tasks API filter `type=ContextHealthFix`.
- It has no workflow of its own: it runs on `CustomTaskWorkflow`, the generic one, so assignees
  resolve it through the tasks API as they do a custom task. With no category given, the type
  defaults to `MetadataUpdate`, not the custom workflow's `Custom`.
- OpenMetadata only declares the type. Opening these tasks, and refusing client-created ones, is
  Collate's server work.

## Consequences

- A dedicated workflow can replace `CustomTaskWorkflow` later without changing the type.
- The type is not added to `TaskResource`'s server-opened set: that set also refuses PATCH, which
  would block reassignment.
