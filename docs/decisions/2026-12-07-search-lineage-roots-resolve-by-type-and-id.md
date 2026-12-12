# Search lineage roots resolve by entity type and id

- **Status:** Accepted
- **Revisions:** v1 2026-12-07 (initial) · v2 2026-12-07 (data quality lineage, same-type copies,
  the root passed to counts and exports, SDK overloads)
- **Deciders:** Sonika Shah
- **Guard:** `LineageRootTypeIT`; `ESLineageGraphBuilderTest`, `OSLineageGraphBuilderTest`
  (`executeInMemory_withRootIdLoadsTheRootByIdAndKeysItsFirstHopById`);
  `AbstractLineageGraphBuilderTest`; `LineageUtilTest`; `LineageCacheKeyTest`;
  `DataQualityLineageIT`
- **Related:** open-metadata/OpenMetadata#38138, open-metadata/OpenMetadata#38139,
  ADR:2026-10-27-a-missing-search-lineage-root-returns-404,
  ADR:2026-10-30-search-lineage-returns-only-assets-the-caller-can-view

## Context
FQNs are unique per entity type, not across types: a chart and a dashboard of one dashboard service
can both be `metabase.1`. Search lineage found its root by FQN hash alone. It authorized the first
indexed document under that hash, rooted the graph on whichever document the root search returned,
seeded the first hop with every edge leaving that FQN, and cached the graph under the FQN. For two
entities sharing an FQN that gave the wrong root, one graph mixing both entities' branches, a policy
check on one entity and a graph of the other, and one entity's cached graph served for the other.

## Decision
- **The resource resolves the root once.** Every search lineage endpoint resolves it before any
  search, the way `/lineage/scene` does. With an entity type, the root is the entity of that type
  and name in the database, deleted ones included (`Entity.getEntityReferenceByName`); a type that
  does not name the FQN is a 404. Without one, the root is the one live indexed entity under the
  FQN, or the deleted one when none is live. Two live entities of different types are a 400 asking
  for the type. An empty `fqn` is a 400. Non-admins are authorized on that exact entity.
- **The graph is built from the root's id.** `searchLineageRequest` and `entityCountLineageRequest`
  carry an optional `entityType` and `rootId`. The graph builders load the root by `_id` when
  `rootId` is set, else by FQN hash filtered to `entityType`, else by FQN hash as before. The first
  hop matches the root's id (`_id`, `upstreamLineage.fromEntity.id`, `upstreamLineage.pipeline.id`)
  instead of its FQN hash. Later hops stay on FQN hashes.
- **The cache key carries `entityType` and `rootId`.**
- Internal callers (CSV exports, the lineage scene, the MCP root cause tool) pass the entity type
  they already hold.

## Consequences
- A typed request costs one indexed database lookup more than before. An untyped one reads two
  search hits for its root instead of one. `/getPaginationInfo` makes one more search, to resolve
  the root it counts from.
- An untyped request on a shared FQN fails with 400 where it used to return a wrong graph. Clients
  that know the type should send it. The UI does; the Java SDK does on `searchLineage` and on the
  `getLineageByEntityCount` overload that takes an entity type.
- The id-keyed first hop relies on the dynamic `.keyword` mapping of `upstreamLineage.*.id`, which
  every lineage index mapping inherits (none sets `dynamic: false` on `upstreamLineage`).
- Nodes in a response are still keyed by FQN, so a graph that reaches both entities sharing an FQN
  shows one node for them, and the walk does not continue past the second one. Fixing that needs a
  response shape change.
- The untyped lookup reads two hits. With three or more entities sharing an FQN and only one live,
  the live one can sit outside those two; send the type.

## Amendment

v2 (2026-12-07):
- `/getDataQualityLineage` takes the same optional `type` and resolves its root like the other
  endpoints, instead of always as a table. Its walk starts at the root's id; later hops stay on FQN
  hashes. The UI sends the type.
- Copies of one type under one FQN (e.g. a document a failed delete left behind) are not a 400:
  the lowest id is picked, and an untyped request takes its id from the database by that type.
  Only candidates of different types are a 400.
- A root id indexed under another FQN (renamed since it was resolved) is a 404, not a 500.
- Every caller, admins included, resolves the root, so a root that does not exist is a 404. A
  type with no repository (e.g. `tableColumn`) is a 404 when named, but resolves untyped.
- `/getPaginationInfo` and the CSV exports take the resolved root's type and id instead of looking
  it up again. Async exports re-resolve the id from the queued type when the job runs, rather than
  carrying it in the job arguments, which servers of the previous version parse strictly.
- An untyped pipeline or stored procedure root traverses pipeline edges, as a typed one does,
  because the edge mode comes from the resolved type.
- The Java SDK has typed overloads of `searchLineageWithDirection` and `getLineageByEntityCount`.
- The lineage scene (its focus and child seeds) and the MCP root cause tool pass the root's id as
  well as its type, so a same-type copy left in the index never becomes their root.
