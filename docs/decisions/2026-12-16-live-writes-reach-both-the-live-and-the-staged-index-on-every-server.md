# Live writes reach both the live and the staged index, on every server

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial)
- **Deciders:** Mohit Yadav
- **Guard:** `SearchRepositoryBehaviorTest#whileAnyServerReindexesAnEntityItsLiveWritesReachTheLiveAndTheStagedIndex`,
  `SearchRepositoryBehaviorTest#aRecordedStagedIndexThatIsNotARebuildOfTheEntitysIndexIsNeverWrittenTo`,
  `SearchRepositoryBehaviorTest#stagedIndexesReadFromTheJobStopRoutingOnceTheyAreThirtySecondsOld`,
  `StagedIndexRoutingRefresherTest`,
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

Update-by-query writes already fanned out to both indexes (`getWriteFanoutTargets`).

## Decision

**Every live write goes to the live index and, while a reindex builds one, to its staged index
too.** `SearchRepository.getWriteIndexNames` returns the canonical index and the staged index, if
any. Every single-document write site (create, update, scripted update, delete, delete by FQN
prefix, soft delete, lineage, pipeline status, column documents) loops over it, as the
update-by-query paths already did. Search stays current during a run, and a write survives
whichever of the two indexes is served afterwards.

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
before.

For up to one refresh (5 seconds) after a run ends or drops a staged index, other servers may still
write to it. A write to an index that was deleted creates it again if the cluster allows automatic
index creation; such a leftover has no alias and is removed by the orphan cleanup. The coordinator
itself unregisters a staged index as it deletes it.

`getWriteIndexName` (single target) and `routeToStagedIfActive` remain for callers outside this
repository and keep their old meaning.
