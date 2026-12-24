# A deleted label leaves tag_usage before its assets are evicted from the cache

- **Status:** Accepted
- **Revisions:** v1 2026-12-20 (initial); v2 2026-12-23 (search matches the label exactly)
- **Deciders:** manerow
- **Guard:** `EntityRepositoryTagCacheTest.aReadRightAfterTheEvictionCannotCacheTheLabelOfADeletedTerm`;
  `GlossaryTermDeleteAndRenameIT.hardDeletingTerm_removesItsTagFromAssets` in the
  PostgreSQL + OpenSearch + Redis lane
- **Related:** ADR:2026-10-19-a-rolled-back-transaction-evicts-the-cache-keys-it-wrote

## Context

Assets cache their tags in Redis by entity id (the tag cache and the read bundle). `tag_usage` keys
a label by the target's FQN hash, so deleting a tag or glossary term cannot name the assets to
evict from the database. `EntityRepository.invalidateCacheForTaggedEntities` finds them in search
instead, which still carries the label until `deleteFromSearch` runs after `postDelete`.

`TagRepository.postDelete` and `GlossaryTermRepository.postDelete` evicted those assets first and
deleted the `tag_usage` rows second. The search loop takes a page per round trip, so under load
the gap between an asset's eviction and the row delete reached seconds. Any read of the asset in
that gap rebuilt its cache entry from rows that still held the label. `EntityCacheRepair` evicts
once more 500 ms after the first eviction, so a read later in the gap left an entry nothing evicted.
The asset kept serving the deleted label until the tag TTL. A recursive hard delete made it likely
for a child term, whose eviction runs early in the cascade.

## Decision

Removing a deleted label from its assets deletes the `tag_usage` rows first and evicts the assets'
caches second, both through `EntityRepository.removeDeletedLabelFromAssets`. The eviction still
runs before `deleteFromSearch`, so search still finds the assets.

v2: search matches the label as the exact term it is indexed as (`ReindexingUtil`). It was a full-text
query, which on OpenSearch exceeded the clause limit for a name of a few hundred characters. The
lookup then failed with a warning and evicted nothing.

## Consequences

A read that starts after the row delete can only cache the asset without the label. A read that
loaded the rows before the delete and writes its entry after the eviction is the residual race
every eviction has; `EntityCacheRepair` evicts again shortly after to cover it. A new path that
removes labels by tag rather than by target uses the same helper instead of evicting first.
