# A cached listing keeps the generation read before its query

- **Status:** Accepted
- **Revisions:** v1 2026-12-11 (initial)
- **Deciders:** Authors of #40365
- **Guard:** `ContainerCacheCorrectnessIT`, `CachedMemoryGuardsTest`, `ListCountCacheTest`
- **Related:** #40365, ADR:2026-11-24-redis-cache-indirection-compression-and-memory-guards

## Context

A listing can read the database just before a child is restored and receive its result just after
the restore invalidates Redis. Storing that result under the latest generation hides the restored
child from subsequent readers. During a rolling upgrade, an older server can still finish such a
read after a newer server has populated the cache.

## Decision

Read the generation before issuing the database query. Use it for both the cache lookup and the
subsequent fill. A missing generation starts a fresh one. If the generation cannot be established,
serve the database result directly.

- For listing counts, keep the generation in the `version` field of `<ns>:lc:<type>`. Store the
  filtered counts in `<ns>:lc:<type>:<generation>`. Deleting the original hash invalidates the
  counts on either release.
- For children pages, both releases rotate `<ns>:kidsver:<type>:<parentFqnHash>`. New servers
  store pages under `<ns>:kids2:`, which isolates their reads from older servers that write under
  `<ns>:kids:` and select the generation after their query.

## Consequences

A slow reader can finish with its original database result. Readers starting after invalidation
use the new generation. Obsolete entries expire through their configured TTL. The first request
on an upgraded server can miss the cache and repopulate it without an operator flushing Redis.
