# A new pipeline never inherits runs left under its name

- **Status:** Superseded by ADR:2026-12-10-pipeline-runs-are-ordered-by-their-start-time
- **Revisions:** v1 2026-12-11 (initial)
- **Deciders:** Harsh Vador
- **Guard:** `PipelineResourceIT#test_hardDeletedPipelineLeavesNoRunsForItsNamesake`,
  `#test_hardDeletedServiceLeavesNoRunsForItsPipelinesNamesakes`,
  `#test_createdPipelinesDropRunsLeftUnderTheirNames`
- **Related:** #40388, #40394,
  ADR:2026-11-03-a-hard-delete-removes-only-rows-of-the-deleted-entity,
  ADR:2026-11-18-a-hard-delete-keeps-the-rows-of-entities-that-share-its-fqn

## Context
A pipeline's runs live in `entity_extension_time_series` under its FQN hash and the
`pipeline.pipelineStatus` extension, with no pipeline id. Until #40394 a hard delete left them
there, so a pipeline later created with the same FQN (re-ingesting a DAG, recreating a service)
showed every run of the deleted one. Fixing the delete stops new orphans, but databases already
hold orphans from earlier deletes. A migration cannot find them without scanning the whole table:
no index leads with `extension`, and an orphan is exactly a hash that matches no pipeline.

## Decision
- A hard delete of a pipeline, direct or through its service's recursive delete, removes its
  `pipeline.pipelineStatus` rows in the delete's cleanup transaction.
- Creating a pipeline, single or bulk, removes any `pipeline.pipelineStatus` rows already under
  its FQN hash, in the create's transaction, before the pipeline is visible.
  `pipeline_entity.fqnHash` is unique and runs can only be posted to an existing pipeline, so
  rows under a hash that no pipeline holds belong to a deleted one.
- Both deletes match the FQN hash **and** the extension, so rows of other entity types under the
  same FQN (an ingestion pipeline's `ingestionPipeline.pipelineStatus`) are kept.

## Consequences
A recreated pipeline starts with no runs, including after an upgrade from a version that left
orphans, with no migration and no table scan. Orphans whose name is never reused stay as rows no
read path reaches (the run reads join `pipeline_entity` on the FQN hash). Removing them would need
an index on `extension`, or a sweep that pays for the scan outside the upgrade.
