# Native concept bindings remain operational metadata

- **Status:** Accepted
- **Revisions:** v1 2026-10-19 (initial) · v2 2026-10-23 (binding rows, bounded paging, the ontology data graph) · v3 2026-10-24 (write confirmation and complete read recovery) · v4 2026-10-26 (paged cleanup under the lock, lineage between returned assets) · v5 2026-10-26 (stateless combined graph pages) · v6 2026-10-30 (Data mode bindings page size and stale reload budget) · v7 2026-11-15 (UI guards moved to Collate) · v8 2026-11-17 (bindings projected into the serving knowledge graph)
  · v9 2026-11-21 (a table binding carries a role, a subject key, a row filter and joins)
  · v10 2026-11-22 (a change set operation also writes a binding)
- **Deciders:** Ontology Studio implementation review
- **Guard:** OntologyConceptBindingsIT, OntologyConceptBindingCleanupIT, NativeOntologyDataGraphIT, NativeOntologyDataGraphEdgeScanIT, NativeOntologyDataGraphBindingScanIT, NativeOntologyDataGraphPageIT, NativeOntologyDataGraphContextIT, NativeOntologyDataGraphPagerTest, NativeOntologyDataGraphPagerRequestTest (including #aTokenTheServerKeySealedGetsTheRandomBytesRefusalBeforeAnyRead and #withoutAServerKeyAContinuedTopologyIssuesACursorTheNextRequestAccepts), NativeOntologyTopologyCursorCodecTest (including #aCursorKeyIsTheHmacOfItsServerKeyAndTheCursorLabel, #aCursorSealedUnderTheDerivedSecondKeyOfARotatedListStillOpens, #withoutAServerKeyOneKeyHeldForTheProcessSealsAndOpensCursors and #withoutAServerKeyACursorSealedWithAnotherKeyGetsTheSameRefusal), OntologyPrefixLineageDaoTest, OntologyBindingRulesTest, OntologyConceptBindingMigrationTest, ontologyAPI.test.ts, useOntologyConceptBindings.test.tsx *(openmetadata-collate)*, OntologyConceptAssets.test.tsx *(openmetadata-collate)*, OntologyColumnBindingEditor.test.tsx *(openmetadata-collate)*, OntologyPropertyBindings.test.tsx *(openmetadata-collate)*, OntologyConceptDataGraph.test.tsx, OntologyConceptInspector.test.tsx *(openmetadata-collate)*
- **Related:** ADR:2026-10-17-glossaries-do-not-own-ontology-models,
  [#35984](https://github.com/open-metadata/OpenMetadata/issues/35984)

## Context

Studio needs catalog asset links and property-to-column assignments. These links depend on current catalog permissions and structure, whereas semantic releases must remain immutable.

## Decision

Store bindings under the concept UUID in the `ontology.conceptBindings` entity extension, with an independent integer revision. Exclude them from generic custom properties, concept JSON, semantic working revisions, release digests, and RDF import/export.

The concept bindings API resolves asset UUIDs through canonical repositories and current target permissions. Reads omit inaccessible or deleted targets without exposing fallback names or counts. Writes require concept `EditAll` and target `ViewBasic`, compare the binding revision under the existing ontology lock, and update one asset association so hidden associations survive. Identical retries are no-ops. Reads do not take a write lock.

A successful association change also removes links to canonically deleted or missing assets under that lock. Permission-hidden live assets remain. Cleanup shares the mutation's single revision increment; a no-op does not perform cleanup. This reclaims capacity without a background job or a read-side write.

Column assignments use a native data-property UUID and exact column-name segments. Named superclass inheritance within the ontology determines applicable properties; SKOS hierarchy does not. Missing columns remain unresolved until explicitly rebound. The API caps a concept at 100 assets and 500 assignments, an asset at 100 assignments, and a column path at 32 segments of 256 characters. These bounds keep editing and selected-concept graph rendering interactive.

## Consequences

Catalog renames resolve through stable UUIDs. Catalog changes do not require semantic publication. Restoring an asset does not restore links already pruned by a later binding change. The Data graph shows the selected concept's authorized assets and columns; it does not infer lineage or aggregate every concept's catalog access.

## Amendment — 2026-10-23: binding rows, bounded paging, and the ontology data graph

Each association is one row of `ontology_concept_binding`, keyed by concept and asset id and indexed by asset id. The binding revision stays in the `ontology.conceptBindings` extension and is still compared under the ontology lock, so the write contract above is unchanged. The 2.1.0 migration copies every existing document into rows once and leaves the documents in place.

The cap of 100 assets per concept is removed. The 500-assignment, 100-per-asset, and column path bounds stay. `GET /ontologyConcepts/{id}/bindings` pages viewable assets in asset id order with a `limit` of at most 100 and an opaque `after` cursor. One request examines at most ten times `limit` rows, so a reader hidden from most of a large concept gets short pages and a cursor instead of a slow request. A page may hold fewer than `limit` assets while a cursor follows, and the last page may be empty. The cursor names the last row examined, which can be an asset the reader cannot view; it carries that asset's id and nothing else.

The binding editor's REST adapter collects all pages for reads, including pages after an empty result. Its asset picker must know every linked asset before deciding that a selection is new; otherwise it could replace an off-page asset's column assignments with an empty list. The collected result retains the first page's revision so an intervening mutation causes the next write to conflict.

Mutation transport confirms HTTP success and discards the response page and revision. The hook then collects a new complete read before permitting dependent edits. A successful write stays confirmed if that read fails. The last complete snapshot remains available for display, but cannot authorize editing until a complete read succeeds. All mounted editors share this admission check through the existing concept query and pending mutation. The pending mutation survives unmount and owns reconciliation for its originating concept. A competing write, an active read, or a stale expected revision is refused before transport.

Conflicts and uncertain responses stop the picker batch. Earlier confirmed selections remain completed, and later selections remain unattempted. Read recovery performs GETs only and never resumes the batch. A deliberate new Save compares the remaining selections against the refreshed complete snapshot. Writes have retries disabled and cannot wait offline for a delayed send after reconnection. Switching concepts stops the unsent remainder and cannot redirect an old completion into the new editor.

`GET /ontologies/{id}/dataGraph` pages an ontology's bound concepts by offset, ranked by stored binding count, so every reader sees the same order and `paging.total`. Each cluster's `assetCount` and its first assets are only what the reader may view, and a concept with nothing viewable is left out. Edges join returned concepts through object property assertions and class restrictions. Axiom `ViewBasic` permission is required before emitting an edge, including one with a local-name label. The property reference and its display name appear only when the reader may view the property. Lineage edges join returned assets. The Data graph shows the concepts the reader may view with their viewable assets and the observed lineage between the returned assets.

Each graph response contains at most 12 concept clusters, four preview assets per cluster, and 500 concept edges. Internal scans use bounded batches while preserving exact visible asset counts and continuing through denied or irrelevant candidates. These response bounds do not limit the total number of bound concepts. Preview continuation starts after the last returned preview asset. Clients advance through stored ranks by the requested page size, including after a short page.

## Amendment — 2026-10-26: paged cleanup under the lock and lineage between returned assets

The cleanup that a successful mutation performs reads the concept's rows in asset id order, 500 per statement, and deletes the dead rows of each page before reading the next. The page cursor is the last asset id examined, so deleting rows already examined never moves it. The capacity check adds up the column assignments of the live rows across every page, so the 500-assignment bound still counts each surviving link. The data graph's binding scan reads pages of the same size. A write therefore holds one page of rows in memory however many assets the concept binds; it holds the ontology lock for the whole cleanup, as before.

Lineage edges in the data graph are selected with both endpoints restricted to the returned assets before the edge limit applies. An asset's edges to assets outside the page cannot consume the limit and hide an edge between two returned assets.

## Amendment 2026-10-26. Stateless combined graph pages

`POST /ontologies/{id}/dataGraph/pages` returns a selected cluster or binding page together with topology over the canonical loaded prefixes. A topology-only selection continues that generation. The existing graph GET and bindings read, write and recovery contracts retain their meanings.

A request carries at most 60 concept prefixes, matching the renderer limit. A prefix consists of a readable same-ontology concept UUID, its binding revision and an optional inclusive asset UUID high-water mark. An absent mark means no loaded assets. The mark includes hidden scan tails from empty binding pages. The server does not check that the mark identifies a binding row, because that check would tell a caller whether an asset they cannot view is bound to a concept. A forged mark only widens the lineage window over rows the caller named, and every endpoint in that window is reauthorized. A bindings selection still requires the mark to equal its decoded cursor. The server reauthorizes concepts and emitted endpoints on each request, rejects invalid context and context-mismatched cursors with 400, and rejects a changed binding revision, a loaded concept that is missing or hidden, and a cursor axiom that no longer qualifies with 412 so a client refreshes instead of reading it as a forged request. Reads take no ontology write lock.

One selection returns at most 12 clusters with four preview assets each, or 100 bindings. A cluster page asks for no more concepts than the context has room for, and it omits clusters already loaded. Once the context holds 60 concepts the response sets `contextFull` and no longer advertises `nextClusterOffset`, so clusters past the 60th are not reachable through that context. Each request examines at most 500 semantic candidates and 500 lineage candidates. Semantic edges join actual axiom targets between loaded concepts. A cursor preserves the target offset within a large axiom. The cursor is opaque. The server encrypts and authenticates it with keys derived from the Fernet keys that every server shares, so it shows no concept, axiom, asset or relation type, even when the last candidate it scanned is one the reader cannot view. Each cursor key is HMAC-SHA256 over one Fernet key and a fixed label, so no other value the server seals opens as a cursor. A cursor that fails authentication, is malformed, uses the earlier unsigned format or was issued for another context returns 400 before any read. Without a configured Fernet key, each server seals cursors with a key it generates at start. A cursor sent to another server or after a restart then gets the same 400, and the client restarts the topology generation. Continuation resolves the name internally after same-ontology and loaded-subject membership checks. That position lookup consumes one of the 500 semantic candidate reads. The scan passes over axioms the reader cannot view, so a 412 can follow a change to a hidden axiom at the sealed scan position. Lineage membership is read from the loaded binding rows, which probe the relationship table by source asset, and requires both endpoints inside the loaded prefixes before the SQL limit. It pages by the full relationship key, then reauthorizes live asset endpoints and deduplicates emitted pairs. This keeps unrelated outgoing lineage from hiding an edge inside the loaded window. The glossary path is unchanged.

Changing the loaded context starts a replacement topology generation. Continuation cursors include its digest and independent semantic and lineage positions. A non-null topology cursor means incomplete topology, including after an empty page. Clients stage and deduplicate pages, retain only edges between currently loaded nodes, and replace the generation when both streams end. No asset snapshot or fabricated concept-to-asset cross-product is part of this API. One page selection is one HTTP request; topology-only continuations are explicit requests.

Binding revisions detect binding changes. They do not freeze axiom, lineage or permission changes across requests. This is a live read, not a snapshot. Exact authorized cluster totals still scan binding rows and require measured performance; candidate bounds are not a constant-time count guarantee.

## Amendment 2026-10-30. Data mode bindings page size and stale reload budget

Native Data mode, the UI client of `POST /ontologies/{id}/dataGraph/pages`, sets two values that the server leaves to it.

Every bindings selection asks for `limit` 25 (`NATIVE_ASSET_PAGE_SIZE` in `OntologyNativeDataGraph.utils.ts`). That covers each **Load more** on a card and each page of the refetch that restores a card's paged rows after a reload. The reason for 25 was not written down when #36724 chose it. The value bounds one **Load more** to 25 new rows, a quarter of the 100-binding cap. A card of 150 assets takes six presses, and restoring 150 paged rows after a reload takes six bindings requests where the cap allows two.

A 412 gets one automatic reload. `useNativeOntologyDataGraph` holds a load generation (`Generation` in the hook, unrelated to the server's topology generation above): an `AbortController` for its requests, a count of stale reloads, and a flag for its single topology restart after a 400. `beginGeneration` starts a new load generation when the hook mounts or its ontology changes, when a model revision or a binding write marks the graph stale (at once if Data mode shows, otherwise when it next shows), and when the user presses Retry. A new load generation aborts the previous one's requests and drops their answers. Within a load generation, the first 412 abandons the selection that received it and reloads from the first clusters page with an empty context. A second 412 before a selection completes and drains its topology ends loading with the stale message and a Retry, which begins a new load generation. A completed selection resets the count, so a later 412 in the same load generation again gets one reload. The reason recorded with the choice is that the client must never retry in a loop. After the second 412 the hook sends nothing on its own, but a **Load more** pressed before the failure still sends its one queued request, because the queue skips only requests from an earlier load generation. A 412 on that request shows the same error without another reload, and nothing else is sent until the user acts. `useNativeOntologyDataGraph.test.tsx` and `OntologyNativeDataGraph.utils.test.ts` assert the limit of 25 and the 412 sequence. The `Guard` line above still names `OntologyConceptDataGraph.test.tsx`, which #36724 deletes. `useNativeOntologyDataGraph.test.tsx`, `OntologyNativeDataGraph.utils.test.ts` and `OntologyNativeDataMode.test.tsx` guard this amendment.

v7 (2026-11-15): the Ontology Studio UI moved to Collate (ADR:2026-11-15-ontology-studio-ui-ships-only-in-collate). The guard files marked *(openmetadata-collate)* moved with it, at the same paths under `collate-ui/src/main/resources/ui/`, and the parts of this rule they check now govern Collate's code. The rest is unchanged.

## Amendment 2026-11-17. Bindings in the serving knowledge graph

Decided by the product owner: bindings are projected into the live serving knowledge graph
(`https://open-metadata.org/graph/knowledge`), so a model exploring the graph can walk from a
business concept to the data that implements it. Releases, release digests and ontology RDF import
and export are unchanged: bindings stay out of them, as the decision above says. The optional
`includeBoundAssets` release export keeps its own permission-filtered links.

- **Shape.** A binding is `<concept> om:boundAsset <asset>`; a column assignment is `<property>
  om:boundColumn <column>`. The subjects are the IRIs the active release gives the concept and the
  property, the objects the IRIs the catalog projection mints (`entity/<type>/<id>`, and the column
  IRI `om:hasColumn` reaches). `om:boundAsset` is the predicate the release export already writes.
- **Served concepts only.** A binding projects only when its concept is a member of the active
  release of a live ontology, and an assignment only when its property is too and its column path
  resolves in the table. Fuseki holds no draft or historical definitions
  (ADR:2026-10-15-fuseki-holds-only-the-active-ontology-release), so a binding to an unreleased
  concept would be an edge whose subject no graph describes. Membership is read from the ontology's
  own active release; a concept reached only through another ontology's import closure projects
  nothing. Deleting a working concept does not change the graph while the active release holds it.
- **The asset owns the edges.** They are part of the asset's projection and inside its write scope
  (`RdfOwnedResources.incomingBindingTriplesPattern`), so every existing write path keeps them in
  step with SQL: a live differential write or replacement, a bulk reconcile, a recreate reindex, a
  rebuild journal replay and an entity delete. Dropping or renaming a column, or deleting the
  asset, removes its edges with no binding-specific hook.
- **Sync.** A committed binding write or removal enqueues the bound asset's ordinary entity update.
  A concept's hard-delete cleanup reads its bound assets before deleting the rows and enqueues
  them. The `ontologyGraph` live write, enqueued on every change of the active release, replaces
  the release graph and then enqueues an entity update for every asset bound to a concept of that
  ontology, in pages of 500; it projects none of them itself. Each asset is then its own queued
  write with its own retries and dead letter, so an asset that cannot be projected neither blocks
  the release nor the other assets. Enqueueing from inside a delivery takes the queue's enqueue
  lock, which is independent of the writer fence the delivery holds. Cleanup under the lock only
  removes rows of deleted assets, whose projection is already gone, and enqueues nothing.
- **Existing installations.** No migration projects existing bindings: a graph shows no binding
  edges until the next RDF reindex, or until each bound asset is written again. During a rolling
  upgrade an older server's entity writes do not know the binding edges are in the asset's scope,
  so a binding change it misses or a column it drops can leave stale binding edges until a
  reindex.

Accepted consequence: the bindings API omits links to assets a reader cannot view, and the serving
graph shows every link to anyone allowed to query it. Access filtering on the graph is deferred
work. Guarded by `RdfConceptBindingProjectionTest`, `RdfConceptBindingWriteTest`,
`OntologyServedBindingsStorageTest`, `RdfLiveWriteTest`,
`RdfUpdaterTest`, `RdfOntologyContractTest`,
`OntologyActiveGraphStorageTest#aWriteBeingDeliveredQueuesTheBoundAssetsItRefreshesAfterItself`
and, against the Fuseki image,
`RdfEntityDiffWriteIT#conceptBindingEdgesFollowTheBindingsAndLeaveTheReleaseGraphAlone`.

## Amendment 2026-11-21. A table binding carries a role, a subject key, a row filter and joins

ADR:2026-11-21-a-table-binding-says-how-its-rows-become-records extends this record in three places.

The binding row gains three nullable columns, `bindingRole`, `subjectKey` and `rowFilter`, and a column assignment gains an optional `join`. They are operational metadata like the rest of the row. They stay out of concept JSON, semantic working revisions, release digests and RDF import and export.

Writes still require concept `EditAll` and target `ViewBasic`. A write that sets or changes a row filter also requires `ViewSampleData` on the table. A write that adds or changes a join also requires `ViewBasic` on the join target.

The decision above describes a column assignment as a data-property UUID. The API also accepts an OBJECT property, and a column assignment to one that a write adds or changes must now carry a join. Once the ontology names a mapping source, a table binding that a write adds or changes must sit in that database.

The identical-retry rule is unchanged. A write that repeats the stored row is a no-op and is checked against none of these rules, so a row written before them stays as it is until someone changes it. The tests that the new record names guard this amendment.

## Amendment 2026-11-22. A change set operation also writes a binding

The Decision gives the concept bindings API as the writer of bindings. An `UPSERT_BINDING` operation of a change set now writes one too (ADR:2026-11-22-an-ontology-change-set-can-carry-table-bindings-and-shapes).

The operation writes through the step that checks and saves a binding row for the API, under the same ontology lock, and as the caller who applies the change set. Every rule of this record and of ADR:2026-11-21-a-table-binding-says-how-its-rows-become-records therefore holds for it: the rights on the concept and the target, the single revision increment for each write that changes something, the cleanup of links to deleted assets, and the identical retry that is a no-op.

Two things differ from the API. An operation proves what it read with the binding revision it carries, where the API takes `expectedRevision`. A stale operation is a 412 that names the binding, where the API answers 409. And the join that an operation writes is stored as `confirmed` only when the bound table declares that foreign key, and as `inferred` otherwise (ADR:2026-11-22-an-ontology-change-set-can-carry-table-bindings-and-shapes, v4). Beyond that, only the API stores `confirmed`.

Bindings stay operational metadata. A binding operation changes no definition, so applying it does not move the semantic working revision, and bindings stay out of concept JSON, release digests and RDF import and export. The tests that the new record names guard this amendment.
