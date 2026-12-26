# A domain rename restamps the own names of the domains below it

- **Status:** Accepted
- **Revisions:** v1 2026-12-22 (initial)
- **Deciders:** Search and vector search maintainers
- **Guard:** `VectorChunkParentChangeIT` (a sub-domain whose chunks cannot be embedded again after
  its parent's rename, and its retry), `VectorDocBuilderTest` (a domain's own name is an access
  field), `ChunkSetBoundTest` (the access refresh writes a renamed domain's name),
  `SearchRepositoryBehaviorTest` (a domain rename and its queued replay list the domains named at
  or below the old name)
- **Related:** #41286, #40913, ADR:2026-12-14-a-parent-access-change-restamps-its-childrens-chunks-from-the-entity

## Context

After a domain rename, the domains below it have new fully qualified names of their own. Their
chunks carry that name, and the vector access filter matches a domain's chunks by it (the domain
hierarchy clause on `entityType: domain` and `fullyQualifiedName`). The chunks were brought to the
new name only by embedding them again on their lanes, best effort: a failed or skipped embedding
left the old name, and no retry row was written. The retry worker's access refresh did not cover
it, because a chunk's own name was not one of its access fields.

Two ways to make the rewrite durable were compared:

- **A retry row for each descendant whose embedding fails, and a replay that compares the stored
  name with the entity's and embeds again when they differ.** The embedding failure is logged deep
  in the vector service and not returned, so the rename would need a new failure signal, and the
  worker a new domain-specific replay branch.
- **The domain's own name as an access field of its chunks** (chosen). The rename's chunk access
  refresh, which already lists the chunks that hold the old name and has a durable retry of its
  own, also lists the domains named at or below the old name and restamps them from the database.
  No embedding call is needed, and no new row type or queue.

## Decision

- `VectorDocBuilder.accessFields` writes `fullyQualifiedName` for a domain, and
  `computeAccessFingerprint` covers it for a domain. No other entity's own name is an access field,
  so their fingerprints and chunks are unchanged.
- A domain rename's chunk access refresh lists, besides the chunks whose `domains.fullyQualifiedName`
  holds the old name or one below it, the chunk headers of `entityType: domain` whose
  `fullyQualifiedName` is the old name or below it. Their chunks get their access fields, the new
  name included, from the database.
- The refresh keeps the retries it has: one that cannot run is queued under the renamed domain's id
  and the old name with the `::chunkAccessRenamed` suffix, and its replay lists the same names; a
  lane part that fails queues an entity row for each domain on it, and the retry worker's access
  refresh of that domain writes the new name.
- The embedding again of the domains and data products below the renamed one stays, best effort:
  it brings their text to the new name.

## Consequences

- A sub-domain's chunks follow its new name within the rename's background pass, whether or not
  the embedding provider answers, or once the retry queue replays the refresh.
- The access fingerprint of every domain's chunks changes once, so each domain's next write or
  access refresh restamps its chunks, without an embedding call.
- A sub-domain whose embedding failed keeps the old name in its embedded text and its `fqnParts`
  until its next write or a reindex: the text, not the filter, is stale.
- Data products are not restamped this way: the access filter does not read their own name, and a
  data product's name is its own, not built under its domain's.
- The renamed domain's own chunks are listed too (its old name matches exactly), so a failed
  embedding of its own update also leaves a durable rewrite of its name.
