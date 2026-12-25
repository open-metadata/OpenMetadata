# Search lineage graph cache uses Redis via CacheProvider instead of JVM Guava

- **Status:** Accepted
- **Revisions:** v1 2026-12-17 (initial) · v2 2026-12-25 (a delete drops every root)
- **Deciders:** Sriharsha Chintalapani
- **Guard:** `RedisLineageGraphCacheTest`, `AbstractLineageGraphBuilderTest`
- **Related:** ADR:2026-10-15-redis-commands-keep-their-keys-in-one-hash-slot,
  ADR:2026-10-30-search-lineage-returns-only-assets-the-caller-can-view,
  ADR:2026-11-24-redis-cache-indirection-compression-and-memory-guards

## Context

`AbstractLineageGraphBuilder` previously backed `LineageGraphCache` with an in-JVM
`GuavaLineageGraphCache` (added before OpenMetadata's Redis `CacheProvider` layer existed). On
multi-pod deployments, per-JVM lineage graph caching fragmented hit rates across pods, could not
propagate invalidations across replicas, and held up to 100 serialized graphs (up to 50,000 nodes
each) on the server JVM heap. Meanwhile, the DB lineage path (`CachedLineage`) already moved onto
`CacheProvider` with O(1) per-root hash invalidation and a short TTL backstop.

## Decision

- Replace `GuavaLineageGraphCache` in `AbstractLineageGraphBuilder` with `RedisLineageGraphCache`,
  backed by the shared `CacheBundle.getCacheProvider()` and `CacheBundle.getCacheConfig()`.
- Store search-lineage graph variants in one Redis hash per root FQN at
  `<ns>:lineage:sgraph:{<fqnHash>}` (single-slot hash tag per
  ADR:2026-10-15-redis-commands-keep-their-keys-in-one-hash-slot), keyed by a 32-hex-char SHA-256
  digest of every field in `LineageCacheKey` (preserving null-vs-false distinctions and
  order-independent `includeSourceFields`).
- Compress serialized `SearchLineageResult` JSON with `CacheValueCodec` (`om:gz1:`) using
  `CacheConfig.compressionThresholdBytes`, skip writes exceeding `CacheConfig.maxEntrySizeBytes`
  or `mediumGraphThreshold`, deserialize a fresh copy on every hit for per-caller RBAC isolation
  (ADR:2026-10-30-search-lineage-returns-only-assets-the-caller-can-view), and evict corrupted
  fields on read.
- Bound the hash TTL via `HSET` + `EXPIRE ... NX` (`expireIfAbsent`) to
  `min(LineageGraphConfiguration.cacheTTLSeconds, CacheConfig.lineageTtlSeconds)` (default 60s), so
  subsequent variant writes on a hot root never extend earlier variants' expiry.
- Invalidate affected root hashes in O(1) via `DEL <ns>:lineage:sgraph:{<fqnHash>}` on both
  lineage edge writes (`LineageUtil.invalidateLineageCaches`) and entity mutations (via
  `RedisLineageGraphCache.invalidator()` registered with `CacheBundle`), relying on the short TTL
  backstop for transitive descendants (matching `CachedLineage` to avoid hub-entity write storms).
- When `cache.provider` is `none` (`NoopCacheProvider`) or `lineageTtlSeconds <= 0`, all operations
  degrade cleanly to no-ops with zero JVM heap retention.

## Consequences

All server pods share warm search-lineage walks and coherent O(1) root invalidations without
pinning large graphs in JVM heap. Non-Redis deployments and tests without an active `CacheProvider`
no longer cache search-lineage graphs in memory. Transitive edge mutations (where the edited edge
is deeper than the cached root) stay bounded by `lineageTtlSeconds` (default 60s) rather than
scanning a reverse index. Revisit only if telemetry shows 60s transitive staleness is unacceptable
on a workload that cannot rely on direct root invalidation.

## Amendment: a delete drops every root (v2, 2026-12-25)

A deleted, soft-deleted or restored asset may sit in the cached page of any root, and only its own
root's hash is known to the per-root invalidation, so pages of other roots kept listing it for the
TTL.

- **Every cached field digest carries a keyspace-wide version stamp** (`<ns>:lineage:sgver`). A
  delete, soft delete or restore of an asset that carries lineage, or holds assets that do, rotates
  it, so no cached variant of any root is read again; the old fields expire with their hash.
- Lineage edge writes keep the per-root invalidation and TTL backstop above.
- A point invalidation needs the stamp to name its field; when Redis cannot give it, the root's
  whole hash is dropped instead.
