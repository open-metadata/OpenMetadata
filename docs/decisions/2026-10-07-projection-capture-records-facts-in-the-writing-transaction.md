# Projection capture records each mutation's facts in the writing transaction, and ships inactive

- **Status:** Accepted
- **Revisions:** v1 2026-10-07 (initial) · v2 2026-12-30 (installed behind
  `projectionJournal.enabled`; every DAO write captured or excluded) · v3 2027-01-02 (MySQL
  capture reads its own snapshot rows by primary key)
- **Deciders:** Sriharsha Chintalapani, Mohit Yadav
- **Guard:** `RepositoryCaptureBoundaryIT`, `RelationshipMutationCaptureIT`, `ProjectionCaptureTransactionIT`, `EntityMutationCaptureIT`,
  `EntityRowCaptureIT`, `EntityFqnRewriteIT`, `ProjectionJournalIT`, `ProjectionJournalRetentionIT`,
  `ProjectionCaptureCoverageTest` and the `*CaptureContractTest` unit tests
- **Related:** `docs/plans/2026-10-06-database-search-indexing-design.md`,
  `docs/plans/2026-10-06-database-projection-implementation.md` (stage 2),
  ADR:2026-10-07-repository-writes-commit-once-and-publish-effects-after-the-commit,
  ADR:2026-12-30-the-projection-worker-delivers-whole-entities-from-committed-state

## Context

A projection (search, RDF) rebuilt from committed database state needs to know which entities a
commit changed, including the ones a write changes only indirectly: renamed descendants,
relationship and tag-usage members, field relationships and extensions. Recording that after the
commit loses it when the process dies between the two; recording one fact per affected row made a
rename of 10,000 descendants about five times slower.

## Decision

- Capture runs inside the writing transaction, through decorators on the entity, relationship,
  tag-usage, field-relationship and extension DAOs, and writes facts to
  `metadata_projection_mutation`; a fact commits or rolls back with the rows it describes.
- An FQN prefix rewrite records one prefix fact. Prefix updates are single parameterized
  statements (`FqnPrefixRewrite` for the entity tables), which capture can read.
- Consumer progress (`metadata_projection_consumer`) and work (`metadata_projection_work`) are kept
  apart from the facts, so one consumer cannot acknowledge another's work; retention keeps a fact
  until every consumer registered for it has passed it.
- Then relationship, tag-usage, field-relationship and extension facts are purged, and so is an
  entity fact that retires no former FQN. Prefix rewrites, and entity facts that retire a former
  FQN, are the only record of the names descendants and deleted entities had, so they stay as
  locator anchors: retention deletes their consumer rows, and purges an entity anchor only once a
  newer anchor for the same entity carries both of its locators.
- Owner lookup fails rather than truncate when one hash resolves to more than 1000 historical
  locators. A transaction's capture buffer flushes at 1000 entries or 1 MiB; a claim takes 1 to
  1000 rows on a lease of at most 10 minutes; a retry waits at most an hour; a retention pass scans
  pages of 100 and deletes at most 1000 rows.
- The journal ships inactive: nothing in production installs the capture plugin until a consumer
  reads it.

## Consequences

The 2.2.0 migration creates the journal tables on every install, empty until capture is turned on.
A new write path that bypasses the decorated DAOs (a raw `Handle` batch, a `@SqlUpdate` on another
interface) is invisible to capture and must be routed through them before capture is enabled.
Turning capture on is a separate decision with its own performance budget. Locator anchors grow with
renames and deletes until compacted, and a hash whose history resolves to more than 1000 locators
fails owner lookup instead of resolving part of it.

## Amendment

**v2 (2026-12-30).** The journal has a consumer, so capture is installed when
`projectionJournal.enabled` is set, before any DAO is attached; it stays off by default.

- Every write on a DAO the server attaches is captured or excluded with its reason. A final
  decorator holds DAOs outside the captured families to `CaptureWritePolicy`, whose exclusions are
  a list of reviewed writes and of DAOs no entity projection reads; an entity DAO is never excluded
  whole. `ProjectionCaptureCoverageTest` runs every write reachable from `CollectionDAO` and the
  server's other DAOs through the installed decorators on both databases and fails on any that is
  neither.
- An unclassified write fails under `projectionJournal.strictCapture`, which the tests use. In
  production it runs, is logged once and counted in `om_projection_uncaptured_writes_total`, and
  the live search and RDF writes still project it.
- A write declared on an entity DAO's own interface is captured from the rows it changes: an insert
  from the id and json it binds; an update or delete from the rows its own predicate selects,
  locked in id order before it runs, then read again for their new names.
- Writes to tables an entity's projection reads besides its row, usage counts and concept bindings,
  record an entity fact without a locator. Retention compacts such a fact under any later fact for
  the entity, so it never removes a former name.
- Time-series records are not captured. Their documents are written by
  `EntityTimeSeriesRepository` and the live pipeline-status and execution writes; their DAOs are
  excluded as a family.
- What a decorator derives from a method alone (statements, selections, bindings) is cached:
  Jdbi decorates a handler again on every attachment, which cost 3 to 34 µs per write.
- A snapshot of a write's rows is read with the write's own MySQL optimizer hint: without the
  write's index, the locking read scanned and locked rows the write never touches, and two
  recursive hard deletes deadlocked.
- `CaptureStatements` marks the statements capture issues on the writing thread. Statement-budget
  tests skip them: they guard what a request reads, and capture's cost is measured by its own
  tests.

**v3 (2027-01-02).** On MySQL under REPEATABLE READ, a statement that read a snapshot table by
mutation (a join DELETE or UPDATE from the retained rows, or an INSERT ... SELECT from them) took
shared next-key locks on the `(mutationId, id)` index. The lock next to its own rows covered the gap
where a concurrent writer appends its snapshot rows, so two writes of unrelated rows waited on
each other's journal rows, and deadlocked when they also shared a relationship row.

- `OwnSnapshotRows` runs such a statement on MySQL once per page of up to 500 of its own snapshot
  ids, found by a plain read that locks nothing, with the table pinned to its primary key: a point
  read of a unique key locks only the record. PostgreSQL takes no gap locks and runs the statement
  once.
- A locator read that locks entity rows by id carries the primary-key hint `EntityDAO` uses, for
  the same reason as the snapshot read above.
- `RelationshipMutationCaptureIT.capturedDeletesOfUnrelatedRowsDoNotWaitOnEachOthersJournalRows`
  holds one captured delete open while a second runs with a 3 s lock timeout. Before the change
  the second timed out on its snapshot insert.
