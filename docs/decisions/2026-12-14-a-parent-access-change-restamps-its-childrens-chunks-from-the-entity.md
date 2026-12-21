# A parent's owner, domain or tag change restamps its children's chunks from the entity

- **Status:** Accepted
- **Revisions:** v1 2026-12-14 (initial); v2 2026-12-14 (headers read before entities, a
  conflicted header cleared, the move scheduled after commit, the listing's parent match and
  shard check, stops and unexpected failures requeued); v3 2026-12-16 (renames, a column's
  test cases, a test suite's test cases, every level of sub-domains); v4 2026-12-18 (deletes of a
  domain, tag, glossary term or logical test suite; a soft-deleted tag's or glossary term's
  tagged assets evicted from the cache; sub-domains and a suite's test cases listed
  from the database a page at a time; a queued rename keyed by the name it left; the own chunks of
  the domains below a renamed domain; a column-tag change of a table without test cases); v5
  2026-12-21 (a queued rename or delete refresh kept in a retry row of its own and replayed from
  its change); v6 2026-12-21 (the holder listing refreshes the chunk index first; a replaced or
  dropped column counts as a column-tag change; a queued rename or delete row keeps its claim
  until its refresh ends and renews it meanwhile; the exclusions of reviewers, a re-created name
  and a sub-domain's rewrite stated); v7 2026-12-22 (see the amendment)
- **Deciders:** Search and vector search maintainers
- **Guard:** `VectorChunkParentChangeIT` (both engine pairs: schema, sub-domains at two levels
  and their data products, data product move, domain / tag / classification / glossary-term
  rename, domain / nested-domain / tag / soft-deleted tag / glossary-term delete and a name
  created again, column tags and suite reviewers of test cases, logical suite membership and
  delete, multi-chunk children, restricted callers), `ChildChunkAccessRefreshTest`,
  `ScrolledChildPagesTest`, `ChunkSetBoundTest` (access refresh cases), `VectorDocBuilderTest`
  (access fields and the name field paths), `OrderedLaneExecutorTest` (shed batches),
  `SearchRepositoryBehaviorTest` (data product move, rename and delete after commit, the queue
  keys), `SearchIndexRetryWorkerTest` (a queued delete of an entity that is gone)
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
  children from the data-asset child indices on the parent field the update-by-query uses (a
  domain: sub-domains by `parent.id`, data products by `domains.id`), matching the field or its
  `.keyword` subfield: a field missing from a static mapping, such as a domain's `parent.id` or an
  MCP server's `service.id`, is mapped dynamically as text, where a `term` on an id matches
  nothing. The listing is narrowed by an `entityType` filter to the child types that carry chunks,
  since an alias such as `table` also covers column and test-result documents. It is a scroll of
  500 a page; a page answered with a failed shard or a timeout fails the listing. One change is
  refreshed at a time on one background thread with room for 1,000 queued changes.
- When a data product moves to another domain, the moved assets are refreshed themselves and their
  children are listed the same way. The move runs inside the data product's update transaction,
  so the refresh is scheduled after the commit, through the same deferral as the move's other
  search writes, and dropped with a rollback.
- Each page is handed to the lifecycle lanes (`submitInEntityOrder`), so a child's refresh runs
  after every update already queued for that child. The lane reads the children's chunk headers in
  one multi-get, then the children with the reindex fields plus every access field. Reading the
  headers first means a writer that wrote a header before that read had committed its entity, so
  the entity read sees it, and one that writes a header after it makes the version condition on
  chunk 0 fail. For each child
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
  left, so chunk 0's `accessFingerprint` is then cleared with an unconditional partial update,
  before anything else can fail the batch. No header then claims access fields its other chunks
  may not hold: the next pass, the retry worker after a failed part, or the child's next write
  after a restart sees the set as stale and writes every chunk. The obligation lives in the index,
  not in memory.
- The refresh thread waits at most 10 minutes for a page's lane parts. A part a full lane sheds
  completes at once, since its children are already on the retry queue. A page still queued past
  the wait keeps running while the next page is listed. The child scroll's keep-alive is that wait
  plus 5 minutes (15 minutes), so the scroll outlives a page.
- A staged chunk generation being built by a recreate gets the same rewrite, best effort, as an
  edit's mirror does: its headers are read before the entities too, a conflict there clears the
  staged header the same way and the child is read again with the live ones, so a mixed staged set
  is not promoted reading as current. A staged write that throws is logged and left for the
  child's next update, as a missed edit mirror is.
- Failures:
  - A lane part that fails, or that a full lane sheds, goes to the search retry queue for each of
    its children. The retry worker, after it reindexes an entity, rewrites that entity's chunk
    access fields the same way, version condition included.
  - A chunk index that cannot be created or written fails the lane part.
  - A change the queue has no room for, or whose children cannot be listed, goes to the retry queue
    with its propagation context (`enqueueWithPropagation`); a data product move puts each moved
    asset there with a `domains` change. The replay re-runs the propagation, which schedules the
    refresh again; the fingerprint check makes a repeated chunk rewrite a no-op, though the replay
    itself re-indexes the parent and up to 5,000 descendants and re-runs the entity-document
    update-by-query.
  - A refresh that throws something it did not expect goes to the retry queue the same way.
  - At a server stop, the refresh thread is stopped before the lanes close: every change still
    queued, and the one in progress (interrupted at its next page), goes to the retry queue. A
    change scheduled after the stop goes there directly.
  - A full queue, a failed listing (partial shard answers included), a page past its wait, an
    unexpected failure and a stop are counted in `search.vector.chunk_access_refresh.missed`
    (tag `reason`: `queue_full`, `listing_failed`, `page_timeout`, `failed`, `stopped`) and
    logged.
  - The retry queue tries an entity at most three times (`MAX_PROCESSING_ATTEMPTS`) and then
    dead-letters it as `FAILED`. A child whose retry ends there keeps its chunks' old access
    fields until its next write or a reindex; `search.retry.processed{result=exhausted}` counts
    it.
  - A failed entity-document propagation that `InheritedFieldPropagationCheck` replays re-runs
    `propagateInheritedFieldsToChildren` too.
- A domain's change lists its data products from their index, and the domains below it at every
  level from the database (`domain_entity` by `fqnHash` prefix, in id order, 500 a page, the
  domain's name read when the listing runs), each page followed by the data products of each
  domain on it. The refresh holds one page at a time, however wide or deep the tree; no frontier
  or visited set is kept.
- Changes that no update-by-query carries are refreshed the same way, from the same queue:
  - a table change of a column's tags (`columns.<name>.tags`), or a column added or deleted (a
    column whose type changes is recorded as deleted and added again, without a tags entry of its
    own; a nested one under `columns.<parent>`), lists the table's test cases
    (`table.id`), which inherit the tags of the column they test; a table with no test case
    (no `contains` row to a test suite that contains one) schedules nothing;
  - a test suite's reviewer change refreshes its test cases, read from the suite's `contains`
    relationship rows in id order, 500 a page, when the refresh runs, never on the request
    path: a test case's document does not reliably list its suites (a basic suite's
    test cases are indexed with an empty `testSuites`), so the index cannot list them. A test case
    read with `reviewers` now inherits its suites' reviewers whether or not `testSuites` is read
    too, and the suites a list read loads carry their reviewers: before, an unrequested
    `testSuites` was an empty list and the bulk read loaded the suites without reviewers, so the
    authorizer and this refresh both missed the reviewers a test case inherits;
  - a domain, classification, tag, glossary or glossary-term rename, or a move that changes the
    name, lists the chunk headers (chunk 0) of the chunk index that still hold the old name or a
    name below it (`<old>.`): `domains.fullyQualifiedName` for a domain, `tags.tagFQN`,
    `policyTags`, `tier.tagFQN` and `certification.tagLabel.tagFQN` for a label. Only the chunks
    still hold the old name, since the database and the entity documents now hold the new one. The
    refresh is scheduled after the rename commits;
  - after a domain rename, the domains and data products below it have new names of their own,
    which their own chunks carry and the filter reads on their documents: they are written again
    as their own update writes them, on their lanes after the rename commits, 500 a page. Their
    name is part of the embedded text, so this embeds them again; the renamed domain's own chunks
    are written by its own update;
  - a domain, tag or glossary term that is deleted lists the chunk headers that hold its name
    exactly, in the same fields as a rename, and rewrites them from the database, which no longer
    gives the name. A name below the deleted one is not matched: a recursive delete deletes each
    sub-domain, child tag and child term on its own, and each lists its own name. The exact match
    leaves the names below the deleted one to their own deletes; the holders of a domain or tag
    created again under the deleted name are matched too, and the database read gives them the
    value they hold now. A soft-deleted tag or glossary term has its labels
    removed from the assets in the database as a hard delete does, so it lists its holders the
    same way, and the tagged assets' cached tags are evicted on a soft delete as on a hard one, so
    neither a read nor this refresh is served the removed label from the cache; a soft-deleted
    classification or glossary keeps its labels and lists nothing;
  - a logical test suite that is hard-deleted lists the test-case chunk headers that hold one of
    its reviewers (`reviewers.id`, `entityType: testCase`): its relationship rows are gone before
    the search delete runs, so its test cases cannot be listed from the database. A test case is
    added to or removed from a logical suite through an update of the test case, whose own chunk
    write carries the reviewers it gains or loses.
  A change of these that cannot run is queued with its field changes and the retry worker's replay
  schedules the same refresh again. A rename is queued as a `fullyQualifiedName` change from the
  old name to the new; a delete with each value it removed as a deleted field that also names the
  deleted entity's type. Each is queued in a row of its own: the entity's id, and the name it left
  or had with the suffix `::chunkAccessRenamed` (a rename) or `::chunkAccessDeleted` (a delete).
  The deleted values are fields named `chunkAccessValueDeleted`, each holding the value and the
  entity type. Entity names do not contain `::`, except that a test suite's name has no such
  rule. No later rename, and no other queued change or write of the entity, replaces that row.
  The worker takes a row for such a refresh when its name has a suffix and its queued change
  names a rename or a deleted value, so a row of another kind under a name that happens to end in
  a suffix is an ordinary retry row. It replays the refresh from that change alone without
  resolving the row, so the refresh runs the same whether the entity was deleted since or another
  entity now has its name. The suffix lengthens the stored name by 20 characters. The row keeps
  its claim until the refresh it handed to the refresh thread ends: the claim is completed when
  every child was listed (or at once when there is nothing to schedule). A refresh that ran and
  failed (a failed listing, an unexpected failure) records a failed attempt on the same claim
  instead of writing the row again, so the row backs off and is dead-lettered after
  `MAX_PROCESSING_ATTEMPTS`. A refresh that did not run (a full queue) or that a server stop cut
  short gives the claim back with the longer retry backoff and spends no attempt. While the refresh is queued or
  running, the worker renews the claim on its 60-second tick, so the stale recovery does not
  replay a row whose refresh is still working; two hours after the claim was handed to the
  refresh thread (waiting in its queue included) the claim stops being renewed and fails as one
  attempt. A crash renews nothing, so the claim
  goes stale and the stale recovery replays the row after ten minutes.
- A table's owner, domain or tag change refreshes its test suites and test cases through the same
  queue as a schema's or a service's change. They stay in one queue: a change that does not fit
  goes to the retry queue, so a burst of table edits delays a parent's refresh but does not lose
  it, and one thread keeps at most one scroll open.

## Consequences

- The vector access filter normally follows a parent's change within one background pass, with no
  embedding cost. A change that does not fit the queue, whose children cannot be listed in full,
  whose lane parts fail, or that a stop or an unexpected failure ends, follows once the retry queue
  replays it, unless the replay is dead-lettered after three attempts (then at the child's next
  write or a reindex). A crash, unlike a stop, loses the changes in memory, and those children
  follow at their next write or a reindex. The per-result permission check on the vector endpoint
  stays as the last check, as before.
- Until a child is written again or reindexed, its chunk text still names the old owner or domain:
  the text, not the filter, is stale.
- Changes waiting in the refresh queue are in memory until they run. A graceful stop puts them on
  the retry queue: the queued ones before `close()` returns, and the one in progress by the
  refresh thread, which `close()` waits for up to 30 seconds (`STOP_WAIT`) before the database
  closes. If that thread has not ended by then, `close()` logs a warning and returns; the change
  is queued if the thread ends while the database is still open, and is lost otherwise. A crash
  loses them, as it loses anything in memory, and those children's chunks
  keep the old values until their next update or a reindex.
- Soft-deleted children are not read (`NON_DELETED`), so their chunks keep the old access fields
  while deleted. `deleted` is part of the access fingerprint, so a restore rewrites them through
  the ordinary write path.
- A soft-deleted tag or glossary term is removed from the assets' labels in the database, but the
  soft-delete search path leaves it on their entity documents: only the chunks are rewritten
  here.
- A child update whose request read the parent's old value before the parent's change committed,
  and whose lane task is queued after the refresh, writes the old value back; the entity-document
  propagation has the same window. The rewrite reads headers before entities, so its own older
  read is never written over a newer write, on the lanes or off them (the retry worker). A full
  chunk write that reads its entity before its header off that entity's lane, such as another
  server's lanes or the reindex, keeps that window for its own write, as before this change; with
  several servers or a reindex running, a set can then hold values older than the entity until
  its next write.
- A container inherits from its storage service, not from a parent container
  (`ContainerRepository.getParentReference`), so a service change, which lists every container by
  `service.id`, reaches nested containers; a parent container's change has nothing to carry.
- A rename refresh reads only the live chunk index: chunks of a staged generation that still hold
  the old name keep it until the entity's next write or the next recreate.
- After a domain rename the domains and data products below it are embedded again, one embedding
  call per chunk, so a rename near the top of a large domain tree costs as many calls as the tree
  has chunks. The child tags of a renamed classification or tag and the child terms of a renamed
  glossary or glossary term are not rewritten this way: their own chunks keep their old own name
  until their next write or a reindex.
- Chunk writes are not refreshed, so a rename's or a delete's holder listing refreshes the chunk
  index once before it opens its scroll. A first chunk write of the name that is still in flight
  when the scroll opens lands after it and carries the old name, so that entity keeps it until its
  next write or a reindex.
- A queued rename row lives until the retry runs; two renames in a row leave two rows, each
  clearing the name it left.
- A delete's refresh reads the live chunk index only, as a rename's does. A deleted domain or label
  that is created again before the refresh runs is matched too, and the rewrite gives its holders
  the values the database holds now.
- A reviewers-only change on a glossary or a parent term is not refreshed on its child terms'
  chunks; the reviewers trigger covers a test suite's test cases only. A reviewer who was added
  stays refused on those chunks until the term's next write or a reindex.
- A renamed sub-domain's own name on its chunks is rewritten together with its embedding, and a
  failed embedding is not retried by a row of its own: the chunks keep the old name until the
  sub-domain's next write or a reindex.
- The column-tag and reviewer triggers run on the entity update path and after a bulk flush
  (`propagateEntitiesAfterBulkFlush`); a write that reaches the search index by neither is not
  covered.
- Revisit if chunks gain a marker that tells an inherited value from a child's own: an
  update-by-query on the chunk index would then be cheaper than reading each child.

## Amendment

v7 2026-12-22: a domain's own name is now an access field of its chunks, and a domain rename's
refresh also lists the domains named at or below the old name, so a renamed sub-domain's chunks
take the new name through this refresh and its retries, whether or not they are embedded again
(ADR:2026-12-22-a-domain-rename-restamps-the-own-names-of-the-domains-below-it). The consequence
that a sub-domain's failed embedding leaves the old name on its chunks no longer holds for the
name; it still holds for the embedded text.
