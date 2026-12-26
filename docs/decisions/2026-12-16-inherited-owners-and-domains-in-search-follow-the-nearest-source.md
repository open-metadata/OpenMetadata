# Inherited owners and domains in search follow the nearest ancestor that holds one

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial); v2 2026-12-16 (table, API collection and spreadsheet join the reconciled levels); v3 2026-12-16 (a domain move chunk and a bulk write each take one queue slot; a parent with nothing to reconcile takes none); v4 2026-12-17 (a table's owner or domain change writes its column documents with a write that retries version conflicts; a failed change of many parents requeues only those not done; a descendant created concurrently with the skip check); v5 2026-12-17 (a domain or data product move queues the moved assets' own documents on the same queue, not only their descendants); v6 2026-12-17 (a change's own-document writes are batched in pages before its descendants; the table's column write leaves a newer column document alone; a column write that failed is left to the propagation); v7 2026-12-17 (a replay keeps its retry row claimed until the reconcile it queued ends and counts a failure on that row; a replay reconciles owners and domains; a queued change keeps only its owners and domains changes; a failed read of a move's assets queues them; a stop that outlasts its wait requeues the change in progress; the cross-server window can stay); v8 2026-12-17 (a requeued owners-and-domains change joins a change already waiting on the parent's retry row instead of replacing it); v9 2026-12-21 (a table owner or domain change, or a replay, that did not write its column documents has its reconcile write their owners and domains with the table's own document; a failed column write upserts the columns rather than deleting them first); v10 2026-12-22 (a replay's row stays claimed until its chunk refreshes report too, with or without a reconcile)
- **Deciders:** Felipe Maciel Cardoso
- **Guard:** `NearestInheritedDatabaseValuePropagationIT`, `NearestInheritedApiAndDriveValuePropagationIT`, `NearestInheritedGlossaryTagAndDashboardValuePropagationIT`, `InheritedDomainReplayVisibilityIT`, `InheritedReferenceReconcilerTest`, `InheritedReferenceListPropagationTest`, `SearchRepositoryBehaviorTest`, `SearchIndexRetryWorkerTest`, `SearchIndexRetryQueueTest`, `SearchIndexRetryQueueIT`
- **Related:** #40779, ADR:2026-11-03-a-failed-background-propagation-is-replayed, ADR:2026-12-14-a-parent-access-change-restamps-its-childrens-chunks-from-the-entity

## Context

An entity with no owner or domain of its own takes the one of its nearest ancestor that has one,
and only where its type inherits that field. Search applied a parent's change to every document
that matched the parent's id, at any depth, and replaced any value marked inherited. Under a
database, a schema with its own owner therefore lost that owner on its tables in search when the
database owner changed, while the API kept it. A service's owner was also written onto the
documents of its assets, which do not inherit it in the API. Search-time filters on owners and
domains then disagreed with what the API returns.

## Decision

- **Nearest source.** After an owner or domain change of a parent, each descendant document gets the
  value the API reads for that descendant: its own value, else that of its nearest ancestor that
  holds one, through the chain its type inherits along. Only active values count: an owner that is
  soft-deleted is not a value, and the next ancestor's applies, as in the API read. Descendants that
  are themselves soft-deleted are reconciled too.
- **Where it applies.** The hierarchies in which a descendant can sit below a nearer source:
  database service, database, schema (databases, schemas, tables, stored procedures, basic test
  suites, test cases, and the column documents of the tables); API service (collections,
  endpoints); glossary and glossary term (nested terms); drive service and directory (directories,
  files, spreadsheets, worksheets; a directory's owner is not inherited by its files). The levels
  that sit between a service and the entries that inherit from them are in the list too, each with
  the children that inherit from it: a table (test suites and test cases), an API collection
  (endpoints) and a spreadsheet (worksheets). Their children have no nearer source, but a change
  at such a level must be ordered against a reconcile of a level above it, as described under
  "Off the request thread". Other parents keep the single update-by-query that replaces inherited
  values, because their children have no nearer source: a classification's tags, a storage
  service's containers and a dashboard service's dashboards and charts inherit from the
  classification or the service directly.
- **Services.** A service's owners are not inherited by its assets, for every service type.
  Owner inheritance starts at the first asset level (database, dashboard, API collection,
  directory, ...), and search does not carry a service's owners to its children. Domains still flow
  from the service. Ingestion pipelines resolve their service's owners in the catalog and are not
  a service child alias.
- **Neither dashboards nor test suites are sources.** A dashboard's owners and domains do
  not reach its charts, and a test suite's do not reach its test cases: charts inherit from the
  service and test cases from their table.
- **How.** The values are read from the catalog, not computed in the script: the descendants are
  listed by `fqnHash` prefix, 128 at a time (`InheritedReferenceListPropagation.PAGE_SIZE`), read
  with their inherited fields resolved, and written by one `_id` update-by-query per index that
  carries each child's lists. A document whose own `updatedAt` is newer than the read is left
  alone. 128 keeps each request's script parameters near 66 KB for children with one owner and one
  domain, so a page stays far below the engines' request limits even when children carry many
  owners, and a version conflict retried by the engine client redoes little; it was a judgment
  call, not a measured optimum.
- **Off the request thread.** The reconcile runs on one background thread per server, one change at
  a time in the order the changes were queued (`InheritedReferenceReconciler`), with room for 1,000
  changes. A change at any level that can hold a source for its children goes through the same
  queue, so that it always runs after a reconcile that had already read those children; if it were
  written at once, a page that read the children before the change could write the previous value
  back, because the change leaves the children's own `updatedAt` alone. A domain or data product
  move is such a change for the assets it re-homes: it rewrites their domain relationships and
  their search documents and leaves their `updatedAt`, so a page of a database, schema or service
  that read a moved table before the move would pass the guard and write the old domain over the
  asset's document, and over its column documents. The move therefore queues each moved asset of a
  reconciled type (a level in the list above, or a child of one) with its own document, which the
  queued change writes from a catalog read made after any page already running, as it writes the
  asset's descendants. The write is immediate as well, so the move shows at once and the queued
  write only repairs a document an older page overwrote. A change that cannot be
  queued, fails at any page or is stopped by a server stop goes to the search retry queue with its
  parent and change, and is counted in `search.propagation.reconcile.missed` once per parent. A
  change of many parents runs them one after the other, and on a failure or a stop only the parent
  in progress and those after it go there. A page that outlasts the 30-second stop wait (one blocked
  in a search request does not see the stop) is sent there from the stop, and an `Error` on the
  reconcile thread sends its change there too. The retry worker replays each parent's propagation,
  which queues the reconcile again from the first page. A queued change holds each parent's
  reference and the owners and domains part of its change (a table update from ingestion also
  carries its column diffs, which the change's own update-by-query already sent), not the parent
  entity. Fresh changes accepted into the in-memory queue have no durable row until a failure or
  graceful stop requeues them. An abrupt process death can lose them. The retry row keeps one
  payload per (entity id, FQN) key. A requeued owners-and-domains change joins the waiting payload
  for the same key under the row lock, so the replay also carries other fields such as tags
  whose update-by-query failed. Tag replay combines the deltas that still hold on the parent. If
  the row is claimed, the active replay keeps its original snapshot and the joined payload waits
  for the claim to end before it can be replayed.
- **A replay ends with its reconcile.** A change queued on a row that has used its attempts
  (`FAILED`) replaces that row's change, so an owner change whose reconcile failed can still be
  replaced by a later domain change of the same parent; a replay therefore reconciles every
  reference list its level passes down, whatever its change names. The row stays claimed while the reconcile it queued waits and runs, and the retry worker
  renews held reconcile claims on an independent timer (every minute; a claim goes stale after 10).
  The row ends once the reconcile and every chunk refresh of the replay have reported (v10).
  Every child chunk refresh scheduled by a replay reports to that replay's claim, including when
  the replay has no descendants to reconcile.
  A failed page or chunk refresh consumes one attempt per replay, while a full reconcile queue or
  server stop defers the row with backoff without consuming an attempt unless work has failed.
  A fresh change can reset the row's retry count; repeated failed replays without a fresh change
  reach `FAILED` after three attempts. A server that dies with the reconcile queued leaves the claim to go stale, and another
  server replays the row. A replay whose level has nothing to reconcile ends its row when its chunk
  refreshes have reported (v10).
  Asynchronous tag tasks can outlive that completion and may overlap a later replay.
- **A move whose assets cannot be read.** A database error while a domain or data product move
  reads the assets it re-homed does not skip the move's direct domain write to their children, and
  queues each moved asset, by id and type, for a replay of its domain change.
- **Queue slots.** One slot holds one change, which can cover many parents of one type. A domain
  or data product move queues one change per chunk of up to 1,024 moved assets, covering each
  asset's own document and its descendants. The own documents of a change's assets are written first,
  `PAGE_SIZE` (128) at a time, each page one read of the catalog and one update-by-query on the
  asset index (and for tables one on the column index); the descendants are then walked one parent
  at a time, as for any change. A bulk write
  queues one change per parent type and set of fields for all its entities. A single change first
  lists one descendant per child type it would reconcile, and takes no slot when there is none, as
  for a table without test suites or test cases. The order above still holds: every change is
  queued after its parents' commit and reads their descendants when it runs. A descendant whose
  create reads the parent after the parent's commit is indexed with the committed value. One
  created concurrently, whose create read the parent before that commit and committed after the
  listing found nothing, keeps the value it read, as with any cascade; the next change of either,
  or a reindex, corrects it.
- **Nested glossary term chunks.** A glossary term's owner or domain change also refreshes the
  vector chunks of its nested terms, from the pages the reconcile writes: the chunk refresh of
  ADR:2026-12-14-a-parent-access-change-restamps-its-childrens-chunks-from-the-entity lists only the
  children that name the term in their parent field, and a term below a nested term does not. Those
  pages include soft-deleted terms. A failed chunk refresh of a fresh change queues the term's
  propagation. During a replay, it counts one attempt on the claim when the claim ends (v10). A first
  failure reported after a stop gave the row back queues the replay's original payload with its
  incremented attempt count and backoff (or `FAILED` at the cap); a fresh waiting change retains its
  attempt budget. A chunk refresh dropped by a server stop, queued or in progress, consumes no
  attempt, even if its reconcile already finished. The replay is deferred with backoff, and a
  refresh that fails still consumes an attempt. At a server stop the reconcile is closed before the
  chunk refresh, because its pages queue chunk refreshes.

## Consequences

Search filters on owners and domains agree with the API in these hierarchies. The parent's update
returns before its descendants are rewritten: on a large service the rewrite takes minutes of
catalog reads and search requests, during which the descendants still show the previous values.
On one server an ancestor change that commits during a page queues its own reconcile behind it,
which rewrites those descendants. Across servers nothing orders the pages: a page of another
server that read the descendants before a nearer ancestor's change and writes after this server's
reconcile of that change leaves the farther ancestor's value on those documents until the next
change of either or a reindex, and nothing counts or retries it. A follow-up will stamp each
document with the catalog read behind it, so that an older page skips it. This holds at every level in the list above for the descendants the queue
writes. A table's owner or domain reaches its test suites and test cases through this queue,
behind any reconcile already waiting, rather than at once. A table moved to another domain by a
data product move reaches its own document and its column documents through this queue too, as
well as at once, for the reason given under "Off the request thread". Only changes that leave an
entity's `updatedAt` need that: an owner or domain change made through the entity's own update
writes a newer `updatedAt`, which a page that read it earlier leaves alone. The other changes that
do rewrite asset documents without it are a domain's rename and delete, which reach them with an
update-by-query over the domain's name and list no assets to queue; a page in flight on the same
server keeps its window there. Its column documents are still written
at once, with the table's own document, which a database, schema or service page also writes from
its read of the table. For an owner or domain change that write is a synchronous update-by-query
that retries the documents a concurrent write changed, rather than a background one that skips
them: a page that read the table before the change and writes the columns in between makes the
table's write retry, and a page that writes after it finds the newer `updatedAt` and leaves the
documents alone. The retried write leaves a column document alone whose `updatedAt` is newer than
the table state it carries, so a newer write of the same table that landed in between is kept. If
that write fails, the columns are upserted from the table by their ids, never deleted first, so a
failed upsert leaves the older documents in place until the retry queue processes the failed
column ids; the upsert reports its failures to the retry queue, not to the change, so the table is not reported as having written them. It costs one
refreshed update-by-query over one table's columns on the request thread. A table owner or domain
change that did not write its column documents (that failure, or a bulk write) and a replay of a
table's queued change have the table's reconcile write the table's own document and the owners and domains of its
column documents from a read of the table, on this queue. A column document carries its table's
owners and domains without the inherited mark, so the plain update-by-query, which changes only
values marked inherited, would leave them as they were; it leaves those two fields of the column
documents to the reconcile. Their other fields reach them through the plain background
update-by-query, whose version conflicts are replayed from the search retry queue
(ADR:2026-11-03-a-failed-background-propagation-is-replayed) rather than avoided. Writers that
are not on the queue keep a window on one server too: a descendant's own
index write (its create, a full rebuild on its own update, or a retry-worker reindex) that read an
ancestor before the ancestor's change and lands after that change's reconcile keeps the older
inherited value, and its newer `updatedAt` makes later pages leave it, until the next change of
either or a reindex. Documents written before this rule keep their old inherited values until a
reindex, so a release that takes it runs a search reindex of the affected indices. Adding a
hierarchy, or a level between a service and its leaves that holds a source for its children, means
adding it to `InheritedReferenceListPropagation.DESCENDANTS`, and its child aliases then skip the
owners and domains of the plain update-by-query. `InheritedReferenceListPropagationTest` reads the
child aliases of the index mapping and fails for a level that has inheriting children and is
missing from the list, and for a child of a listed level that is neither reconciled with it nor
named in `InheritedReferenceListPropagation.WRITTEN_WITH_THE_PARENT`, the children a level's own
write reaches with a write that does not give up on a version conflict.

## Amendment v10 (2026-12-22): a replay's row waits for its chunk refreshes

A replay that queued no reconcile completed its row as soon as it returned, and one that queued a
reconcile completed it when the reconcile finished. The chunk refreshes the replay scheduled, and
those its reconcile scheduled for nested glossary terms, run later on their own thread. A server
that died before they ran had already deleted the row, so the refresh was lost; one that failed
later queued the change again on a new row.

- The claim counts the work it waits for: the reconcile, when one was queued, and each chunk
  refresh the replay or its reconcile schedules. It ends once the replay has returned and each of
  them has reported, with one outcome for the row: completed when all finished, one counted
  attempt when any failed, given back with backoff and no attempt when any was not run (its queue
  was full or the server stopped) and none failed.
- Until then the claim is held and renewed like a reconcile's (the timer above, no expiry). A
  server that dies before the reports arrive leaves the claim to go stale, and another server
  replays the row.
- Only a reconcile that a stop took over and that kept running can schedule a chunk refresh after
  the claim ended. The row was then already given back, or its attempt counted. A failure not yet
  counted still queues the replay's payload with its counted attempt; a refresh that was not run
  writes nothing more.
- Cost: a new failed change of the same parent joins the held row and is replayed only after the
  claim ends, so it can wait for the whole chunk refresh queue (one thread, up to 1,000 changes).
  Before, the row of a replay without a reconcile was free as soon as the replay returned.
