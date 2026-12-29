# Periodic batch writes read each entity once and leave search refresh to the index

- **Status:** Accepted
- **Revisions:** v1 2026-11-23 (initial)
- **Deciders:** Ram Narayan Balaji
- **Guard:** `RuleFieldsTest`, `EntityFieldUtilsTest`, `InheritanceParentCacheTest`,
  `ElasticSearchEntityManagerUpdateEntityTest`, `OpenSearchEntityManagerUpdateEntityTest`,
  `BatchModeNodesTest`, `WorkflowBatchScaleIT` (`@Tag("scale")`)
- **Related:** ADR:2026-11-20-periodic-workflows-run-once-per-batch-when-every-node-handles-a-batch,
  ADR:2026-10-09-bulk-edits-compose-single-entity-writes

## Context

A JFR profile of a 100,000-table periodic certification run showed about 90 SQL statements per
table and, once those were cut, about half of each save waiting on search. Every check node read
the whole entity (`"*"`), the setter read it again, and the PATCH read it a third time with its
patch fields. Each save re-read the table's schema, database and service, and their tags, to
apply inheritance, although every table of a batch shares them. Each search document update forced
an index refresh (`refresh=true`), which at 100,000 documents took about 700 ms per save on the
test cluster and loads the cluster users search on.

## Decision

Within a periodic batch (the per-entity work `BatchParallelism` runs for a batch node):

- A check reads only the root fields its rule reads (`RuleFields`, restricted to the entity
  type's allowed fields). A rule whose reads cannot be named before it runs — a computed or
  whole-data `var`, `missing`, an operation not on the list — or that reads a field whose content
  depends on others (`columns` and other nested lists) reads every field, as before. Event-based
  checks use the same field set. Checks keep single-entity reads: a bulk read resolves owners,
  domains and reviewers without soft-deleted ones, which would change rule results.
- A setter reads the batch's entities once, in bulk, with the fields a PATCH loads
  (`EntityRepository.getForPatchByNames`), and saves each through `patchLoaded`: the PATCH
  endpoint's steps with `If-Match: *`, so the save is version-guarded and fails for that entity
  if it changed since the read. An entity the bulk read misses is read and patched on its own.
  This is the composition bulk edits already use (`EntityPatchBatch`).
- Writing a certification an entity already has is skipped: the repository kept the stored
  certification and its dates anyway, so the call only produced an empty `ENTITY_UPDATED` event.
- Inheritance parents are read once per batch (`InheritanceParentCache`). A cached parent records
  every entity its read went through, and any write of one of them — a field, a relationship, a
  tag, or a write on another server — evicts it; an entry also expires five seconds after it was
  read, which bounds staleness if an invalidation is lost.
- Search document updates do not force a refresh (`SearchRefreshPolicy.withoutForcedRefresh`); the
  document becomes searchable at the index's scheduled refresh, every second by default. Only
  `BatchParallelism` opens that scope: API requests, ingestion, reindex and event-based workflows
  keep `refresh=true`. Child propagation (column and test-case documents) is unchanged.

## Consequences

- At 100,000 tables the certification-shaped scale run finished in 2,380.6 s (42.0 tables/s), and
  the search time per save fell from about 700 ms to about 70 ms.
- A table a periodic batch certifies can take up to the index refresh interval to appear in search
  results with its new certification.
- A save inside a batch may fail with a version conflict when the entity was edited between the
  batch's read and its write; the entity is recorded as failed and the rest of the batch goes on.
- Throughput still decays over a long run while Postgres is CPU-bound; that is not addressed here.
