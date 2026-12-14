# A parent's owner, domain or tag change restamps its children's chunks from the entity

- **Status:** Accepted
- **Revisions:** v1 2026-12-14 (initial)
- **Deciders:** Search and vector search maintainers
- **Guard:** `VectorChunkParentChangeIT` (both engine pairs), `ChildChunkAccessRefreshTest`,
  `ScrolledChildPagesTest`, `ChunkSetBoundTest` (access refresh cases), `VectorDocBuilderTest`
  (access fields), `OrderedLaneExecutorTest` (shed batches)
- **Related:** #40459, #36141, ADR:2026-11-03-a-failed-background-propagation-is-replayed

## Context

Vector chunk documents keep their own copy of the inheritable fields the vector search access
filter reads: `owners`, `domains`, `tags`, `tier`, `certification`, `reviewers` and `policyTags`.
When a schema, database, service or domain changes an owner, domain or tag that its children
inherit, `SearchRepository.propagateInheritedFieldsToChildren` rewrites the children's entity
documents with an update-by-query, but no lifecycle event reaches the children, so their chunks
kept the old values until each child was written again or reindexed.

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
  (a domain: sub-domains by `parent.id`, data products by `domains.id`), narrowed by an `entityType`
  filter to the child types that carry chunks, since an alias such as `table` also covers column
  and test-result documents. The listing is a scroll of 500 a page. One change is refreshed at a
  time on one background thread with room for 1,000 queued changes.
- When a data product moves to another domain, the moved assets are refreshed themselves and their
  children are listed the same way.
- Each page is handed to the lifecycle lanes (`submitInEntityOrder`), so a child's refresh runs
  after every update already queued for that child. The lane reads the children with the reindex
  fields plus every access field and reads their chunk headers in one multi-get. For each child
  whose header records a different `accessFingerprint` it writes `VectorDocBuilder.accessFields`,
  every value the fingerprint covers (also `deleted`, `serviceType`, `service` and a context file's
  `visibility` and `sharedWithIds`), over every stored chunk as partial updates. A null clears a
  value the entity no longer has. Text, vectors and the text `fingerprint` are left as they are;
  the child's next update or a reindex embeds the new text.
- Chunk 0 carries the fingerprint, and a bulk is not atomic, so the other chunks are updated first
  (with `retry_on_conflict`), and chunk 0 only for children whose other chunks all succeeded, over
  the version read. A failure leaves the old fingerprint, so the retry sees the child as stale. A
  chunk 0 another writer changed since it was read is left as written and the child is read again
  from the database and compared, up to three times; then the lane part fails. The other chunks
  were written before chunk 0 conflicted, possibly with values older than what the other writer
  left, so on the pass after a conflict every chunk of that child is written again whatever its
  header's fingerprint now says.
- The refresh thread waits at most 10 minutes for a page's lane parts. A part a full lane sheds
  completes at once, since its children are already on the retry queue. A page still queued past
  the wait keeps running while the next page is listed. The child scroll's keep-alive is that wait
  plus 5 minutes (15 minutes), so the scroll outlives a page.
- A staged chunk generation being built by a recreate gets the same rewrite, best effort, as an
  edit's mirror does.
- Failures:
  - A lane part that fails, or that a full lane sheds, goes to the search retry queue for each of
    its children. The retry worker, after it reindexes an entity, rewrites that entity's chunk
    access fields the same way, version condition included.
  - A chunk index that cannot be created or written fails the lane part.
  - A change the queue has no room for, or whose children cannot be listed, goes to the retry queue
    with its propagation context (`enqueueWithPropagation`); a data product move puts each moved
    asset there with a `domains` change. The replay re-runs the propagation, which schedules the
    refresh again; the fingerprint check makes a repeat a no-op.
  - A full queue, a failed listing and a page past its wait are counted in
    `search.vector.chunk_access_refresh.missed` (tag `reason`) and logged.
  - A failed entity-document propagation that `InheritedFieldPropagationCheck` replays re-runs
    `propagateInheritedFieldsToChildren` too.
- A table's owner, domain or tag change refreshes its test suites and test cases through the same
  queue as a schema's or a service's change. They stay in one queue: a change that does not fit
  goes to the retry queue, so a burst of table edits delays a parent's refresh but does not lose
  it, and one thread keeps at most one scroll open.

## Consequences

- The vector access filter normally follows a parent's change within one background pass, with no
  embedding cost. A change that does not fit the queue, whose children cannot be listed, or whose
  lane parts fail follows once the retry queue replays it. The per-result permission check on the
  vector endpoint stays as the last check, as before.
- Until a child is written again or reindexed, its chunk text still names the old owner or domain:
  the text, not the filter, is stale.
- Changes waiting in the refresh queue are in memory only. Any server stop, graceful included,
  loses them, as it loses anything in memory at a crash; lane parts still queued at a graceful
  shutdown are shed to the retry queue. Those children's chunks keep the old values until their
  next update or a reindex.
- A child update whose request read the parent's old value before the parent's change committed,
  and whose lane task is queued after the refresh, writes the old value back; the entity-document
  propagation has the same window. The retry worker's refresh runs off the lanes: the version
  condition on chunk 0 stops it from overwriting a write made after its header read, but not one
  made between its entity read and its header read, a window of milliseconds.
- Out of scope, with the same gap on chunks before this change: a domain rename (only
  `domains.fullyQualifiedName` on entity documents is rewritten, by prefix); a tag or glossary-term
  rename; a test case's tags inherited from its column and its reviewers inherited from its test
  suites (only `owners`, `domains` and `tags` changes of the parent trigger a refresh); a domain's
  sub-domains below the first level; the children of a container.
- Revisit if chunks gain a marker that tells an inherited value from a child's own: an
  update-by-query on the chunk index would then be cheaper than reading each child.
