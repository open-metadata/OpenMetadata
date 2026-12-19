# Live writes reach both the live and the staged index, on every server

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial); v2 2026-12-17 (update-by-query on a shared or child
  alias reaches the staged indexes; a promoted or dropped staged index leaves the job's mapping)
- **Deciders:** Mohit Yadav
- **Guard:** `SearchRepositoryBehaviorTest#whileAnyServerReindexesAnEntityItsLiveWritesReachTheLiveAndTheStagedIndex`,
  `SearchRepositoryBehaviorTest#aRecordedStagedIndexThatIsNotARebuildOfTheEntitysIndexIsNeverWrittenTo`,
  `SearchRepositoryBehaviorTest#stagedIndexesReadFromTheJobStopRoutingOnceTheyAreThirtySecondsOld`,
  `StagedIndexRoutingRefresherTest`, `IndexNameBatchesTest`,
  `SearchRepositoryBehaviorTest#anUpdateByQueryOnTheGlobalAliasAlsoReachesTheIndexesBeingRebuilt`,
  `SearchRepositoryBehaviorTest#aChildCascadeReachesOnlyTheChildTypesOwnStagedIndex`,
  `DistributedSearchIndexExecutorTest#aPromotedEntityLeavesTheJobsStagedIndexMappingSoOtherServersStopWritingToIt`,
  `DistributedReindexFinalizerTest#theColumnIndexIsReportedWithTheTableOnceFinalized`,
  `DistributedIndexingStrategyTest#executeReturnsCompletedResultForSuccessfulSinglePassDistributedRun`,
  `StagedIndexClusterRoutingIT`
- **Related:** [ADR:2026-12-16-a-reindex-stops-on-a-cluster-write-block-and-keeps-its-live-indexes](2026-12-16-a-reindex-stops-on-a-cluster-write-block-and-keeps-its-live-indexes.md),
  open-metadata/OpenMetadata#40634

## Context

A reindex builds each entity's new index under a staged name and swaps the aliases onto it at the
end, deleting the index that served until then. Edits made while it runs have to end up in the
staged index, or the swap drops them. Only the server coordinating the run knew the staged names:
it registered them in memory and sent its single-document writes to the staged index instead of the
live one. That left three gaps:

- Every other server kept writing to the live index only, and its edits were deleted with that
  index at the swap.
- On the coordinator, the edits went to the staged index only, so search did not show them until
  the run ended, hours later on a large catalog.
- A staged index that is dropped instead of promoted (an empty build, or a run stopped by a cluster
  write block, which then keeps its live index) took the coordinator's edits with it.

Update-by-query writes rooted on an entity's own index already fanned out to both indexes
(`getWriteFanoutTargets`). Those rooted on a shared alias (`all`, `dataAsset`) or on child-entity
aliases did not: a staged index carries no alias until it is promoted, so a tag rename, a domain,
data product, tag or glossary-term delete, a certification or service-style cascade, or a table
soft delete made during a run was missing from staged documents read before it, and the old state
came back on promotion.

## Decision

**Every live write goes to the live index and, while a reindex builds one, to its staged index
too.** `SearchRepository.getWriteIndexNames` returns the canonical index and the staged index, if
any. Every single-document write site (create, update, scripted update, delete, delete by FQN
prefix, soft delete, lineage, pipeline status, column documents) loops over it. Every
update-by-query and child delete-by-query targets its alias or index plus the staged indexes it
would miss: for an entity's own index its one staged index; for a child alias (inherited-field
propagation, certification and service-style cascades, child deletes) each child type's own staged
index, never another type's, whose documents may not fit the script (`childWriteTargets`); for the
shared `all` and `dataAsset` aliases every staged index (`withStagedIndexes`), as a staged index
carries none of them. The query still matches only the documents it names. An index in that list
that was dropped a moment before is skipped (`ignore_unavailable`) rather than failing the write for
the live indexes. Search stays current during a run, and a write
survives whichever of the two indexes is served afterwards.

**A staged index that is promoted or dropped leaves the job's mapping.** Entities are promoted as
they finish, while the job still runs. The coordinator removes each promoted or dropped entity from
the job's `stagedIndexMapping`, and the finalizer each entity it is done with, so other servers stop
writing to it at their next refresh instead of when the run ends.

**Every server knows the staged indexes.** A `StagedIndexRoutingRefresher`, started with each
server's `DistributedJobParticipant`, reads the newest ready, running, promoting or stopping job's
`stagedIndexMapping` every 5 seconds and hands it to `SearchRepository`. The coordinator's own
in-memory registration still takes precedence. Only a name of the form
`<canonical>_rebuild_<millis>` is accepted. A snapshot older than 30 seconds is ignored, so a
server that can no longer read the job stops writing to indexes that may be gone.

**Indexing starts only after every server has had time to route.** The coordinator waits two
refreshes (10 seconds) after recording the staged indexes before workers read anything. An edit
taken on another server before it learned the staged name is in the database before the reindex
reads that entity, so the staged index gets it either way.

## Consequences

During a run each live edit is written twice, once per index. The staged index has refresh disabled
while it is built; live writes to it keep their usual refresh policy, as the coordinator's did
before. An update-by-query sees only what the staged index's last refresh made visible. Each live
write refreshes the index it writes, so on a catalog being edited that is nearly every document; one
bulk-written after the last refresh keeps the value the reindex read until the next reindex.
Fanning a shared-alias update out to every staged index costs nothing outside a run, and during one
the query matches only the documents it names. A run over every type stages about ninety indexes,
whose names overflow the 4096-byte request line both engines accept, so the clients send such an
update as several requests (`IndexNameBatches`).

For up to one refresh (5 seconds) after a run ends, promotes or drops a staged index, other servers
may still write to it: twice to the same index after a promotion, harmlessly. A write to an index that was deleted creates it again if the cluster allows automatic
index creation; such a leftover has no alias and is removed by the orphan cleanup. The coordinator
itself unregisters a staged index as it deletes it.

`getWriteIndexName` (single target) and `routeToStagedIfActive` remain for callers outside this
repository and keep their old meaning.
