# A parent's owner, domain or tag change restamps its children's chunks from the entity

- **Status:** Accepted
- **Revisions:** v1 2026-12-14 (initial)
- **Deciders:** Search and vector search maintainers
- **Guard:** `VectorChunkParentChangeIT` (both engine pairs), `ChildChunkAccessRefreshTest`,
  `ChunkSetBoundTest` (access refresh cases), `VectorDocBuilderTest` (access fields)
- **Related:** #40459, #36141, ADR:2026-11-03-a-failed-background-propagation-is-replayed

## Context

Vector chunk documents keep their own copy of the fields the vector search access filter reads:
`owners`, `domains`, `tags`, `tier`, `certification`, `reviewers` and `policyTags`. When a schema,
database, service or domain changes an owner, domain or tag that its children inherit,
`SearchRepository.propagateInheritedFieldsToChildren` rewrites the children's entity documents with
an update-by-query, but no lifecycle event reaches the children, so their chunks kept the old
values until each child was written again or reindexed.

Three ways to carry the change to the chunks were compared:

- **The same update-by-query on the chunk index.** The entity scripts tell an inherited value from
  a child's own by `inherited: true` on owners and domains and by `labelType: DERIVED` on tags.
  Chunks carry neither, and `policyTags` is a flat union of entity and column tags, so the script
  either leaves inherited copies alone or overwrites a child's own value.
- **The per-entity chunk refresh for each child.** Owner names, domain names and tags are part of
  the embedded text, so the fingerprint changes and every chunk of every child is embedded again:
  one embedding call per chunk, for a change that does not alter what the filter needs to read.
- **Rewrite the access fields from the entity as it is now** (chosen). The repository already
  resolves inheritance when it reads an entity: owners and domains are inherited only when the
  child has none, a parent tag is merged in as `DERIVED` and the child's own label wins. Writing
  those values over the chunks is right for a grant, a revoke and a child with its own value, and
  needs no embedding call.

Measured on one local node per engine with a schema of 10,000 one-chunk tables and an embedder that
costs nothing: the per-entity refresh took 36 s (Elasticsearch) and 50 s (OpenSearch), with 10,000
embedding calls and about four engine requests per child; the rewrite from the entity took 15 s on
both, with no embedding call, about 20,000 realtime reads (the header multi-get and each partial
update's own read) and a few hundred requests. The update-by-query took 2 to 4 s but overwrote the
chunks of a table with an owner of its own.

## Decision

- When a parent's change description touches `owners`, `domains` or `tags`, the server lists its
  children from the data-asset child indices with the same parent match the update-by-query uses
  (a domain: sub-domains by `parent.id`, data products by `domains.id`), a page of 500 at a time,
  one parent at a time on one background thread with room for 1,000 queued parents.
- Each page is handed to the lifecycle lanes (`submitInEntityOrder`), so a child's refresh runs
  after every update already queued for that child. The lane reads the children with the reindex
  fields plus every access field, reads their chunk headers in one multi-get, and writes
  `VectorDocBuilder.accessFields` over every stored chunk of each child whose header records a
  different `accessFingerprint`, as partial updates in one bulk. A null clears a value the entity no
  longer has. Text, vectors and the text `fingerprint` are left as they are; the child's next update
  or a reindex embeds the new text.
- A staged chunk generation being built by a recreate gets the same rewrite, best effort, as an
  edit's mirror does.
- A lane part that fails, or that a full lane sheds, goes to the search retry queue for each of its
  children. The retry worker, after it reindexes an entity, rewrites that entity's chunk access
  fields the same way. A failed entity-document propagation that `InheritedFieldPropagationCheck`
  replays re-runs `propagateInheritedFieldsToChildren`, which schedules the chunk refresh again;
  the fingerprint check makes a repeat a no-op.

## Consequences

- The vector access filter follows a parent's change within one background pass, with no
  embedding cost, and the per-result permission check on the vector endpoint stays as the last
  check, as before.
- Until a child is written again or reindexed, its chunk text still names the old owner or domain:
  the text, not the filter, is stale.
- A parent whose refresh is dropped because 1,000 parents are already queued, or whose children
  cannot be listed, is logged; its children's chunks keep the old values until their next update or
  a reindex. Refreshes queued in memory when the server stops without draining its lanes are lost
  the same way.
- Revisit if chunks gain a marker that tells an inherited value from a child's own: an
  update-by-query on the chunk index would then be cheaper than reading each child.
