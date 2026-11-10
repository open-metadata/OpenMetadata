# BPMN process models in OpenMetadata

**Status:** Proposed, awaiting review. No code exists yet.
**Drafted:** 2026-11-09. **Baseline:** `16c6d7fdbe1` on `main`.

## Summary

Teams want a record of how the business runs, step by step, tied to the data each step touches. BPMN
2.0 is the OMG standard notation for business processes. This doc proposes a new `processModel`
entity. A user uploads a BPMN file or draws one in the browser. OpenMetadata keeps the file byte for
byte, reads a typed graph out of it, and lets the user link data stores to tables, lanes to teams, and
call activities to other process models.

AI agents read a process through a new MCP tool, `get_process_model`, which returns an outline instead
of XML. On the 15 MIWG reference models, a prototype outline is a median 8.0 times smaller than the
file, and 2.9 times smaller than the file without its diagram. The prototype leaves out performers and
resolved links, so the shipped outline will be larger. Process models are documentation. Nothing
deploys or runs them, and Flowable, the engine behind governance workflows, never parses them.

The doc compares four ways to add BPMN and four editors, and splits the work into six phases. Four
product decisions come first.

## Decide these four things first

No experiment settles these, and each one changes the design.

1. **Accept the bpmn.io watermark or not.** The recommended editor, bpmn-js, is MIT with one added
   clause. The bpmn.io watermark, which links to bpmn.io, must stay fully visible on every rendered
   diagram. The Apache-2.0 alternative is the KIE BPMN editor, which brings PatternFly 5 into an
   UntitledUI app. Its standalone bundle is 1.0 MB gzipped, against 161 KB for the bpmn-js modeler.
   [Pick the editor](#pick-the-editor) compares the four options. Phase 5, the modeler, depends on
   this answer.
2. **The name.** This doc uses `processModel` for the entity and **Processes** for its entry under
   **Govern**. The names `pipeline`, `workflow`, and `workflowDefinition` are taken, and Atlan uses
   "process" for a lineage transform.
3. **When agents can write.** Phase 3 gives agents read access. Phase 6 lets an agent draft a process
   that a person approves. Decide whether drafting ships in the first release.
4. **OSS or Collate.** The doc puts every phase in OpenMetadata. Name any phase that belongs in a
   Collate extension instead.

## What users and agents get

- A data steward uploads `order-to-cash.bpmn` from their modeling tool. The process page shows the
  diagram, the steps grouped by lane, and every element the reader skipped.
- The steward clicks the **Customer orders** data store and links it to the `sales.public.orders`
  table. Then they link the **Finance** lane to the Finance team.
- The `orders` table page lists every process that reads or writes the table, and the step that does
  it.
- An agent asked "which business steps break if `orders` is late?" calls `get_process_model` with
  `focus` set to the table. It gets the steps that read the table, two hops of flow around them, the
  gateways on the way, and the team that performs each step. Links to assets its user can't view are
  left out.
- If decision 1 accepts the watermark, phase 5 adds a modeler, so a team can draw a process in
  OpenMetadata without a desktop tool.

## About BPMN 2.0

The Object Management Group (OMG) publishes BPMN, the Business Process Model and Notation. Version
2.0.2, from January 2014, is the latest formal version. A BPMN file is XML with a `definitions` root in
the namespace `http://www.omg.org/spec/BPMN/20100524/MODEL`. The file has two parts.

The semantic model says what happens. A `process` holds flow nodes, which are events, tasks, gateways,
sub-processes, and call activities. `sequenceFlow` elements connect them. A `laneSet` divides the
process into `lane` elements, usually one per role or team. A `collaboration` holds `participant` pools
and the `messageFlow` elements between them. A `dataStore` or `dataObject` stands for data. A diagram
places it with a `dataStoreReference` or `dataObjectReference`, which names it through `dataStoreRef`
or `dataObjectRef`, so one store can appear in several places. `dataInputAssociation` and
`dataOutputAssociation` connect data to the steps that read and write it. `extensionElements` carries
vendor data.

The diagram, called BPMNDI, says where each element is drawn. `BPMNShape` gives a node its bounds and
`BPMNEdge` gives a flow its waypoints. The diagram adds no process meaning, yet it is 43% of the bytes
in the 15 reference models.

The BPMN Model Interchange Working Group (MIWG) publishes reference models, and each tool's export and
round-trip results for them. This doc uses the 15 reference models A.1.0 through C.9.0 as its test
corpus. The largest is 241 KB. Six of them declare the ISO-8859-1 encoding, and the rest use UTF-8.

## What OpenMetadata already has

Each row was read at the baseline commit.

| Fact | Where | What it means for this design |
|---|---|---|
| Flowable 7.2.0 is a dependency for governance workflows | `openmetadata-service/pom.xml:960` | A BPMN parser is on the classpath, but its round trip loses data (Appendix A) |
| Woodstox 5.4.0 is a direct dependency, so `XMLInputFactory.newInstance()` returns Woodstox | `openmetadata-service/pom.xml:874` | The reader configures Woodstox, not the JDK parser |
| Workflows turn JSON into a Flowable `BpmnModel` and then into XML. Nothing turns XML into a workflow | `WorkflowHandler.java:475` | No endpoint accepts BPMN XML today |
| `validateWorkflowDefinition(String)` parses XML, and no production code calls it | `WorkflowHandler.java:1054` | User XML never reaches Flowable today |
| `workflowDefinition.json` has no layout or diagram fields | `openmetadata-spec/src/main/resources/json/schema/governance/workflows/workflowDefinition.json` | A workflow can't hold a BPMN diagram |
| The `pipeline` on a lineage edge must be a `pipeline` or a `storedProcedure` | `LineageEdgePipeline.java:18` | A process step can't annotate a lineage edge |
| Each update writes the previous entity JSON to `entity_extension`, and a changed string field is recorded whole, old and new | `EntityRepository.java:6840` (`storeVersions`), `EntityRepository.java:12468` (`recordChange`) | A document kept in an entity field would be copied into every version row and change description |
| A change event stores the full entity, masked | `ChangeEventHandler.java:101` | The same copy lands in every change event |
| A field in `getFieldsHiddenFromHistory` stays out of version rows, so it has no history | `EntityRepository.java:6835` | Hiding the XML from history would lose every past document |
| Table sample data lives in `entity_extension` under its own key, outside the entity JSON | `TableRepository.java:156` | The precedent for a large payload stored beside its entity |
| The version and custom-property readers load `entity_extension` rows by their own prefixes | `EntityRepository.java:3301`, `EntityRepository.java:7621` | Rows under `processModel.document.` reach neither reader |
| A hard delete removes every `entity_extension` row of the entity | `EntityRepository.java:6138` | Document rows need no cleanup code |
| An update's writes commit in one transaction, with deadlock retry | `EntityRepository.java:11174` (`flushUpdate`) | A document row commits or rolls back with its entity |
| `If-Match` takes the weak ETag `W/"<version>"`, and a store with an expected version is one compare-and-set statement | `EntityETag.java:103`, `EntityRepository.java:6930`, `EntityDAO.java:206` | The document endpoint reuses both |
| Same-user edits within 10 minutes merge into one version, but only for a PATCH without `If-Match` | `EntityRepository.java:13057` | Every document write gets its own version |
| Every entity has its own table, which a native migration creates for MySQL and PostgreSQL. Tag `2.1.0-rc1-release` already contains the 2.1.0 folder, and an applied migration is never edited | `DEVELOPER.md:568`, `bootstrap/sql/migrations/native/1.8.0/mysql/schemaChanges.sql:8`, `.claude/rules/migrations.md:13` | Phase 2 adds `process_model_entity` in a new version folder after 2.1.0 |
| `entity_relationship` rows carry a `json` payload. Since 1.13.0 their key is `(fromId, toId, relation, relationType)`, and `relationType` defaults to `''` | `v001__create_db_connection_info.sql`, `bootstrap/sql/migrations/native/1.13.0/mysql/schemaChanges.sql:383` | One row per linked entity holds all of its element ids |
| `Relationship` already has `uses` (ordinal 7) and `assignedTo` (ordinal 25) | `type/entityRelationship.json` | No new ordinal |
| Feeds, announcements, and tasks need an allowlist entry | `Entity.java:932` (`supportsFeed`) | Add `processModel` |
| A human edit to an approval-gated field becomes a change request, and nothing is published | `ApprovalGate.java:57` | Phase 6 gates `document` through it |
| Metrics review their `entityStatus` through approval tasks | `MetricRepository.java:151` | Process approval copies that setting |
| A search document starts from the entity JSON and drops excluded fields | `openmetadata-service/.../search/indexes/SearchIndex.java:94`, `DataContractIndex.java:41` | Search fields come from the graph, and `document` is excluded |
| MCP search returns any source field the caller names | `SearchMetadataTool.java:592` (`cleanSearchResult`) | No search field may hold the names of linked entities |
| A searchable entity needs a mapping file per language | `openmetadata-spec/src/main/resources/elasticsearch/{en,jp,ko,ru,zh}/` | Five mapping files |
| RDF writes unmapped JSON fields as literals of up to 32,768 characters | `RdfPropertyMapper.java:47` | Exclude `document` from RDF and project links instead |
| RDF projects every relationship except `voted` and `follows`, and it maps `uses` to `prov:used` | `RdfRelationshipScope.java:45`, `RdfRepository.java:963` | Links reach RDF with no new code, and a write reads as `prov:used` |
| An MCP tool response is capped at 100,000 characters by default, and an admin can lower the cap to 25,000 | `McpResponseTrim.java:49`, `mcpConfiguration.json:65` | Four of the 15 reference files exceed the default once escaped as JSON |
| An MCP request body is capped at 4 MiB | `HttpServletStatelessServerTransport.java:74`, ADR:2026-11-02-mcp-request-bodies-are-bounded-before-parsing | An agent's draft must fit in 4 MiB |
| The MCP server declares tools and prompts, and no resources | `McpSdkUpgradeTest.java:310` | Agents get process models through a tool |
| `create_entity` creates any registered type except a list of dedicated flows | `EntityCreationSpec.java:44` (`DEDICATED_CREATE_FLOWS`) | Add `processModel` to the list |
| Context Center files keep their bytes in object storage, which is off by default | `conf/openmetadata.yaml:401` | An attachment design fails on a default install |
| Context-file metadata edits never change stored content | ADR:2026-10-30-context-file-metadata-edits-preserve-content | The precedent for a document that only its own endpoint writes |
| The UI has no BPMN library and no XML editor mode. It draws graphs with reactflow 11 and @antv/g6 5 | `openmetadata-ui/src/main/resources/ui/package.json` | A modeler adds a dependency |
| Graph and editor code must load lazily | `.claude/rules/frontend-performance.md` | The viewer and the modeler load through `React.lazy` |
| The left sidebar has a **Govern** group | `LeftSidebar.constants.ts:179` | **Processes** goes there |

## Four ways to add BPMN

1. **Process catalog.** A new `processModel` entity keeps the BPMN document, derives a graph from it,
   and links elements to catalog entities.
2. **Attachment.** Upload the `.bpmn` file to the Context Center Drive and let agents read its
   extracted text.
3. **Workflow import.** Convert BPMN into a governance `workflowDefinition` that Flowable runs.
4. **Lineage projection.** Turn each step into a `pipeline` entity and each data association into a
   lineage edge.

| | 1. Process catalog | 2. Attachment | 3. Workflow import | 4. Lineage projection |
|---|---|---|---|---|
| Keeps the user's file intact | Yes | Yes | No. Flowable's round trip of the corpus dropped every data object reference, performer, and I/O specification | No. Lanes, gateways, and events have nowhere to go |
| Links elements to tables and teams | Data elements, lanes, tasks, and call activities | None | None | Data only |
| What agents read | A typed outline. The prototype's is a median 8.0 times smaller than the file | Extracted text | Workflow JSON | Lineage edges without control flow |
| Works on a default install | Yes | No. It needs S3 or Azure object storage | Yes | Yes |
| Runs user content | No | No | Yes. BPMN can name Java classes and carry scripts | No |
| Changes an existing feature | No | No | Yes. Documentation becomes automation | Yes. Lineage fills with nodes that move no data |
| Build cost | Highest. An entity, a reader, an MCP tool, and UI | Lowest | High | Medium |

**Recommendation.** Build option 1. Options 3 and 4 change what an existing feature means, and option
2 can't link a step to a table. Option 1 costs the most, so the phases below ship it in pieces that each
work alone.

## The recommended design

### Three parts with one owner each

| Part | Stored in | Written by | Read by |
|---|---|---|---|
| The BPMN document, byte for byte | `entity_extension` rows keyed `processModel.document.<sha256>`, one per distinct document | `PUT /v1/processModels/{id}/document` only | The viewer, the modeler, `format=bpmn`, exports |
| The graph, a typed projection of the document | Nowhere. The server derives it from the document on each read | `BpmnDocumentReader`, a pure function | `GET .../graph`, MCP, search indexing, link validation |
| `links`, from an element id to a catalog entity | `entity_relationship` rows | The document endpoint and `PUT .../links`, both under `If-Match` | Asset pages, MCP, RDF |

The entity JSON holds a small `document` summary and the `links` field, and never the XML or the
graph. A metadata edit therefore copies only the entity JSON into history, and the search, RDF, and
version code never see the XML.

The server never stores the graph, so the graph can't drift from the document. A streaming pass over
the largest reference model, C.8.0, takes 0.48 ms after warmup (Appendix A.5). The design therefore
has no graph cache. Phase 1 times the full reader on the corpus and adds a bounded cache keyed by
SHA-256 only if a read of C.8.0 takes more than 5 ms. A reader change reaches REST and MCP reads on
the next deploy. Search fields come from the graph at index time, so a release that changes the reader
also reindexes `processModel`.

These types go in `entity/data/processModel.json`:

| Type | Fields |
|---|---|
| `documentSummary` | `sha256`, `sizeBytes`, `encoding`, `exporter`, `exporterVersion`, `hasDiagram`, `warnings` |
| `processGraph` | `participants`, `processes`, `lanes`, `nodes`, `flows`, `dataElements`, `messageFlows`, `skipped` |
| `participant` | `id`, `name`, `processId` |
| `node` | `id`, `name`, `kind`, `eventDefinition`, `processId`, `laneId`, `parentId`, `attachedToId`, `calledElement`, `inputs`, `outputs`, `documentation` |
| `flow` | `id`, `name`, `sourceId`, `targetId`, `condition`, `isDefault` |
| `dataElement` | `id`, `name`, `kind`, `refId`, `isCollection` |
| `elementLink` | `elementId`, `entity` |

`node.kind` is an enum of the 22 BPMN flow node types. `eventDefinition` is an enum of the 10 BPMN
event definitions plus `multiple`, and it is null on a plain event. `dataElement.kind` is one of
`dataStore`, `dataObject`, `dataStoreReference`, `dataObjectReference`, `dataInput`, and `dataOutput`.
A reference's `refId` names the store or object behind it. A node's `inputs` and `outputs` list the
data elements its associations read and write. `skipped` counts each BPMN element name the reader does
not model, such as `choreographyTask`. `elementLink.entity` is an `EntityReference`. `processGraph` is
the body of `GET .../graph`, not an entity field.

### Create a process model

A process model can exist without a document. `POST` and `PUT /v1/processModels` take a
`CreateProcessModel` with the usual name, display name, description, owners, tags, and domains, and no
document. The process page then shows an empty state with **Upload**, and with **Draw** after phase 5.
The upload flow creates the entity and then writes the document with the ETag the create returned. A
CI job does the same with `PUT` by name.

### The document endpoint

`PUT /v1/processModels/{id}/document` is the only way to change a document. As
ADR:2026-10-30-context-file-metadata-edits-preserve-content does for context files, a `PUT` or `PATCH`
on the entity keeps the stored document, and a request that sets `document` gets 400.

The endpoint takes either body:

- `Content-Type: application/xml` with the BPMN file.
- `Content-Type: application/json` with `{"bpmn": "<the file, base64>", "links": [...]}`, which replaces
  the document and its links together. Base64 keeps the bytes exact whatever encoding the file
  declares.

The server applies these rules in order:

1. It reads at most 2 MiB of document and answers 413 beyond that.
2. It answers 428 when `If-Match` is missing. The value is the entity's weak ETag, `W/"<version>"`,
   the validator every entity write takes. Other entity writes treat `If-Match` as optional
   (`EntityETag.java:243`). This one requires it, because a lost update here throws away a person's
   drawing.
3. If the new SHA-256 equals the current one and the links are unchanged, it returns the current
   entity and writes nothing, whatever version `If-Match` names. A retry of a write that already
   committed therefore succeeds instead of failing with 412.
4. It answers 412 when `If-Match` names an older version.
5. The reader parses the document and answers 400 with its named errors.
6. If a link names an element id that the new document lacks, it answers 409. The body lists each
   orphaned link with the elements of the same kind and name in the new document, so the UI can offer
   to re-attach it. With `dropOrphanedLinks=true` the server drops those links, and the version history
   records the removal.
7. If the allowlist forbids a link, it answers 400.
8. The updater writes the document row and the entity in one transaction. The entity row is stored
   with its expected version, so of two writers that hold the same ETag, one commits and the other gets
   412 with nothing written.

`GET /v1/processModels/{id}/document` returns the stored bytes, with the entity's ETag. With
`?version=0.3` it returns the document as it was at entity version 0.3. The response carries
`Content-Disposition: attachment`, `X-Content-Type-Options: nosniff`, and
`Content-Security-Policy: sandbox`. A browser that opens the URL saves the file instead of rendering
it, because a browser runs XHTML-namespace script elements in an XML document it renders.

`GET /v1/processModels/{id}/graph` returns the `processGraph` of the current document, or of
`?version=`.

`PUT /v1/processModels/{id}/links` replaces the links under the same `If-Match` rules. It checks each
link against the current graph and the allowlist. A `PATCH` on the entity can't change `links`, because
the server can't check a JSON patch against a graph it didn't parse.

### Who can do what

| Request | Needs |
|---|---|
| `GET` of the entity, `.../document`, `.../graph`, or their versions, and `get_process_model` | `ViewBasic` on the process model, the check `GET /v1/processModels/{id}` makes |
| `PUT .../document` and `PUT .../links` | `EditAll` on the process model |
| A new link | `ViewBasic` on the linked entity too, so a link can't confirm that a hidden entity exists |
| `links` in any response | Each link appears only when the caller can view its entity |

A `focus` on an entity the caller can't view answers as if nothing links to it. `hiddenLinks` counts
the links left out without naming them. The document itself is its author's text. If an author typed a
table name into a step name, anyone who can view the process model can read it. Only links, which come
from the catalog, are filtered.

### Parsing rules

`BpmnDocumentReader` is a pure function from bytes to either a parsed result or a list of named errors.
The result holds the graph, the summary, and the warnings. The reader streams with Woodstox, which
`XMLInputFactory.newInstance()` returns on the OpenMetadata classpath, and never uses Flowable's
converter. Its factory sets `SUPPORT_DTD` and `IS_SUPPORTING_EXTERNAL_ENTITIES` to false and caps the
element count, depth, attribute size, and text length through `WstxInputProperties`. A prototype of
these rules rejected all 11 hostile documents in Appendix A.5 with a named error and made no network
request.

- It rejects a document with a DOCTYPE when the parser reports the DTD event, before any entity
  resolves. BPMN needs no DTD, and a DTD is how an XML document tells a parser to fetch a URL or read a
  file.
- It rejects processing instructions. None of the 15 reference models has one, and an
  `xml-stylesheet` instruction makes a browser fetch a stylesheet.
- The root must be `definitions` in the BPMN model namespace.
- It stops at 10,000 elements and a depth of 64. The largest reference model has 2,430 elements, and
  the deepest nests 11 levels. Woodstox enforces both limits while it streams, before the reader builds
  anything.
- It joins every text event of an element before it uses the text. A StAX parser may split one text
  node into several events, and Flowable on the JDK parser kept only the last piece of 11 vendor
  texts (Appendix A.2).
- It keeps the first 8,000 characters of each `documentation` element in the graph, and the document
  keeps all of it. The longest documentation in the corpus is 259 characters.
- A duplicate `id` among BPMN and BPMNDI elements is an error, because links key on element ids. Ids on
  vendor elements don't count. C.8.0 repeats a process id on a BOC extension element, and the
  prototype rejected that reference model until the rule left vendor elements out.
- A reference to a missing id, such as a `sequenceFlow` whose `targetRef` doesn't exist, is a warning.
  The graph leaves that flow out, and the document is stored unchanged.
- It does not validate against the BPMN XSD. All 15 reference models pass Flowable's XSD check, so the
  corpus argues neither way. The graph needs only ids and references. A guess, not yet tested, is that
  an XSD failure on a vendor extension would block a file the user's own tool accepts. bpmnlint in the
  browser reports modeling problems without blocking a save.

The 2 MiB cap is 8.7 times the largest reference model.

### Storage and history

The server stores the bytes the client sent, base64-encoded in the row's JSON, with their SHA-256 and
size. Six of the 15 reference files declare ISO-8859-1, so text normalized to UTF-8 would no longer
match the upload, and its hash would no longer identify it. Base64 adds a third, so the largest allowed
document becomes a row of about 2.7 MiB.

`entity_extension` holds the document rows, so documents need no table of their own. Table sample data
already lives there under its own key. The version and custom-property readers select rows by their own
prefixes, so they never load a document. A hard delete already removes every row of the entity, and a
soft delete keeps them. The entity itself gets the `process_model_entity` table that every entity has,
which phase 2 creates.

A document write that changes the SHA-256 bumps the entity version. Writes require `If-Match`, and the
updater never merges an optimistic write into an earlier version, so each document write gets its own
version. The change description records the old and new `document` summaries. Link changes go through
`recordListChange` (`EntityRepository.java:12521`) like any list field. Each version row holds the
summary of its document, so `?version=` finds any past document by its hash.

The row is written inside the updater's transaction (`flushUpdate`, `EntityRepository.java:11174`),
through the DAO that `RepositoryTransactionContext.currentDAO()` binds to it. A write that fails its
version check, or crashes, leaves no row behind. The row is keyed by hash, and the extension insert is
an upsert, so a deadlock retry, which replays the transaction body, writes the same row again and ends
in the same state. No row is ever orphaned, so nothing needs a sweep.

The XML stays out of the entity JSON because of three copies. Each update copies the previous entity
JSON into `entity_extension`, `recordChange` records a changed string whole, and each change event
carries the full entity. One edit to a 241 KB document would put the old XML in a version row, and both
versions in the change description and in the change event. Hiding the field from history would avoid
the copies, but it would also drop every past document. The extension rows store each distinct document
once.

Object storage is the other place a document could go, and it is off by default. Context Center files
keep their bytes in S3 or Azure, and `objectStorage.enabled` defaults to `false` at
`conf/openmetadata.yaml:401`. An install with the default setting couldn't store a process.

### Links

| BPMN element | Can link to | Relationship row |
|---|---|---|
| `dataStore` or `dataObject` | `table`, `topic`, `container`, `searchIndex`, `dashboard`, `dashboardDataModel`, `apiEndpoint`, `mlmodel`, `storedProcedure`, `file`, `spreadsheet`, `worksheet` | The process model `uses` the asset |
| Any task kind | `pipeline`, `apiEndpoint`, `storedProcedure`, `mlmodel` | The process model `uses` the asset |
| `callActivity` | `processModel` | The calling process model `uses` the called one |
| `lane` or `participant` | `team`, `user` | The team or user is `assignedTo` the process model |

A link made on a `dataStoreReference` or `dataObjectReference` attaches to the store or object its
`dataStoreRef` or `dataObjectRef` names. Every reference to the same store on a diagram then shares one
link. A reference without that attribute takes the link itself.

The `assignedTo` direction matches task assignees, which `TaskRepository` already stores as a row from
the user or team to the task.

One row covers every element that links to the same entity. The row key is
`(fromId, toId, relation, relationType)`. `relationType` exists for typed relations such as glossary
term relations, and process links leave it at its default `''`. The row's `json` holds the element
ids, for example `{"elementIds": ["DataStore_orders", "DataObject_7"]}`. The API shows `links` as a
flat list of `{elementId, entity}` pairs, and the repository groups them by entity when it writes.

Reads and writes per step come from the graph, not from more links. A step with a
`dataInputAssociation` from a linked data store reads that asset. A step with a `dataOutputAssociation`
to it writes the asset. From one link, the `orders` table page can say that **Create order** in
**Order to cash** writes the table. The page finds the linking rows by the indexed `toId` and parses each
linking process's document. It lists at most 25 process models per page, so one page parses at most 25
documents.

A separate element-link table, keyed by process model, element id, and entity, would index step-level
queries. It would also need its own delete cleanup, RDF projection, and readers, which
`entity_relationship` rows already have. The design keeps the relationship rows.

Phase 2 reruns the reader audit. `relationship_readers.py` lists 31 statements in
`openmetadata-service` that use `Relationship.USES` and 12 that use `Relationship.ASSIGNED_TO`. Each
`uses` statement names the entity type on the far side, or starts from an entity type a process can't
link to. The six `assignedTo` subqueries at `ListFilter.java:403` through `:462` and at `:1368` don't
filter on `toEntity`. They sit inside the task list's `id IN (...)` clause, so process rows only add
rows to scan. No SQL in the service or MCP modules names either ordinal as a number.

### Pick the editor

| | E1. bpmn-js | E2. KIE BPMN editor | E3. Our own, on reactflow | E4. Viewer and upload only |
|---|---|---|---|---|
| License | MIT, plus the watermark clause | Apache-2.0, incubating at the ASF | Ours | bpmn-visualization, Apache-2.0 |
| Prebuilt bundle, gzipped | Navigated viewer 55 KB, modeler 161 KB | Standalone 1.0 MB, with its own React and PatternFly | Not built | 229 KB |
| MIWG round trip | All 2,716 BPMN elements and all 1,190 ids kept, in MIWG's published bpmn.io 18.31.0 files. Not run here | Not measured | Whatever our serializer keeps | Not applicable. It doesn't write |
| Fit with the UI stack | SVG and CSS that take `--tw-*` variables | PatternFly 5 next to UntitledUI | Native | SVG and CSS |
| Users can draw | Yes | Yes | Only after we build BPMN shapes, DI, and XML output | No |

**Recommendation.** Choose E1 if decision 1 accepts the watermark. Otherwise ship E4 for viewing first,
and measure KIE's round trip on the corpus before choosing E2. Avoid E3. It rebuilds a modeler that two
maintained projects already provide.

The E1 figures come from MIWG's published files, not from a run of the bpmn-js library this design
would ship. Phase 5 therefore starts by saving the 15 reference models with `Modeler.saveXML` and
comparing them with `fidelity.py`. Two defects in the published files need that check. They drop the
shapes of 11 flow nodes that B.1.0 and B.2.0 draw inside an expanded call activity, and the C.1.0 file
double-encodes "klären" as "klÃ¤ren".

E1 fits in like this:

- The process page loads `bpmn-js/lib/NavigatedViewer` lazily. Edit mode loads `bpmn-js/lib/Modeler`.
- The viewer fetches the document as bytes, decodes them with the encoding the XML declaration names,
  and passes the text to bpmn-js. The download headers on `GET .../document` don't affect a fetch.
- The element panel is a React component built from `openmetadata-ui-core-components`. It follows the
  bpmn-js `selection.changed` event and shows the selected element's kind, name, documentation, and
  links. The design leaves out `bpmn-js-properties-panel`, which edits Camunda execution attributes
  that the catalog doesn't use.
- bpmn-js overlays badge each linked element with its entity's icon.
- Diagram colors come from the `--tw-*` bridge variables, so dark mode works.
- A document without BPMNDI gets a layout from `bpmn-auto-layout` in the browser, with a notice that
  the layout is generated. A save keeps the generated layout.
- `bpmnlint` runs in the browser and fills a **Problems** panel. Its findings never block a save.
- Panels and overlays leave the watermark in the bottom-right corner uncovered, as the license
  requires.

### MCP

`get_process_model` is a new read-only tool.

| Parameter | Default | Meaning |
|---|---|---|
| `fqn` | Required | The process model to read |
| `format` | `outline` | `outline` returns the graph with links resolved. `bpmn` returns the document |
| `processId` | None | Keeps one process of a collaboration |
| `focus` | None | An element id or a linked entity's FQN. The response keeps only the steps within `hops` flows of it |
| `hops` | 2 | The flow distance kept around `focus` |
| `includeDocumentation` | `true` | Includes each element's documentation, cut to 500 characters like other MCP descriptions |

The outline lists each participant and process with its lanes and steps. Each step carries its kind,
name, and lane, the team or user that performs it, the assets it reads and writes, the next steps with
their conditions, and the process it calls. The tool fits the response to the configured cap with
`ResponseBudget`. If the outline still doesn't fit, the tool returns the process list with step counts
and asks for `processId` or `focus`. It drops links to entities the caller can't view and counts them
in `hiddenLinks`, the way the lineage tool counts hidden nodes (`GetLineageTool.java:163`).

With `format=bpmn` the tool returns the XML when it fits the configured cap, and it never truncates XML.
Escaped as JSON, four of the 15 reference files exceed the default cap of 100,000 characters, and 12
exceed the 25,000 minimum. For those the tool answers with an error that points to `outline` and
`focus`. The largest prototype outline, 19,955 bytes for B.2.0, fits under the minimum.

This outline is illustrative. It is not from the corpus.

```json
{
  "fqn": "order_to_cash",
  "document": {"sha256": "9f2c41d0", "sizeBytes": 48213, "exporter": "Camunda Modeler", "hasDiagram": true},
  "processes": [{
    "id": "Process_O2C",
    "name": "Order to cash",
    "lanes": [{"id": "Lane_sales", "name": "Sales", "performedBy": "team:Sales"}],
    "steps": [
      {"id": "Task_create", "kind": "userTask", "name": "Create order", "lane": "Lane_sales",
       "writes": ["table:sales.public.orders"], "next": [{"to": "Gateway_credit"}]},
      {"id": "Gateway_credit", "kind": "exclusiveGateway", "name": "Credit OK?",
       "next": [{"to": "Task_ship", "condition": "approved"}, {"to": "Task_hold", "condition": "rejected"}]}
    ]
  }],
  "hiddenLinks": 1
}
```

The other MCP changes are small:

- `get_entity_details` takes `include: ["processes"]` on any asset. It lists up to 25 process models
  that link to the asset, with the linking steps, filtered by the caller's view permission.
- `processModel` joins `DEDICATED_CREATE_FLOWS`, so agents create process models only through the phase
  6 draft flow. `patch_entity` keeps working for description, owners, tags, and domains, and the
  repository refuses patches to `document` and `links`.
- The server adds no MCP resources. It declares none today, and a tool works in every client.

Phase 6 adds `create_process_model`. The agent sends outline-shaped JSON with processes, lanes, steps,
flows, data, and links, which must fit the 4 MiB request cap. The server writes BPMN XML without a
diagram, and the browser lays it out on first view. The new model starts as a Draft that a person
approves, following ADR:2026-10-22-agent-glossary-proposals-are-decided-through-the-approval-workflow.
Research supports an outline as the agent's input. In the BPMN Assistant study (arXiv 2509.24592), the
JSON representation edited processes as well as raw XML or better for every model tested, and it failed
generation 2 times against 11.

### Search, feed, approval, RDF, and lineage

- **Search.** Add a `processModel` index with the flat fields `stepNames`, `laneNames`, and
  `documentationText`, built from the graph at index time. Add mappings in all five languages and a
  place in the `all` alias. `getExcludedFields` drops `document`, as `DataContractIndex.java:41` drops
  its large fields. The index holds no linked-entity names, because MCP search returns any source field
  an agent asks for. A search for `orders` therefore finds a process only when its own text mentions
  orders. The table page lists linked processes through the permission-filtered API.
- **Feed.** Add `processModel` to `Entity.supportsFeed`, so conversations and tasks work on processes.
- **Approval.** Set `approvalTaskReviewsEntityStatus = true` as `MetricRepository.java:151` does. Phase
  6 seeds an approval workflow and makes `document` a gated field. `ApprovalGate` then turns a later
  human edit into a change request. That request's proposed document is stored as a row when the
  request is made, and rejecting the request deletes the row unless a version references it.
- **RDF.** Exclude `document` from the projection. Links reach RDF as relationship triples with no new
  code. RDF maps `uses` to `prov:used`, which fits a read and stretches for a write, because the read and
  write split lives in the graph, not in the relationship. Mint process terms in OpenMetadata's own
  namespace. The one BPMN 2.0 ontology found, BBO, is in a GPL-3.0 repository and has no resolvable IRI.
- **Lineage.** Nothing changes. A process model links to assets, and it is not a lineage node.

### Imports

- A user uploads a `.bpmn` file from the **Processes** list or from a process page.
- CI reads the ETag with a `GET` and calls `PUT .../document`, so a Git repository of BPMN files stays
  in sync. An unchanged file writes nothing. A re-export that renames a linked element fails with 409
  and names the links to re-attach.
- The Python SDK gets the generated entity and a small helper for the document endpoint.
- Connectors that pull from Camunda, Signavio, or other process tools are out of scope.

### Process models don't run

Nothing in this design deploys, schedules, or runs a process model, and no user BPMN reaches Flowable.
A `serviceTask` can name a Java class in `flowable:class`, and a `scriptTask` carries code. Governance
workflows avoid both today because they generate their BPMN from JSON (`WorkflowHandler.java:475`).
Flowable's converter can't serve as the reader either. Its round trip of the corpus dropped every data
object reference, performer, and I/O specification. With `validateSchema=true` and
`enableSafeBpmnXml=false` it also fetched a DTD and external entities over HTTP (Appendix A.3). The
reader never calls that converter, so those flags don't apply to it.

## Phases

| Phase | Ships | Done when |
|---|---|---|
| 1. Reader | `BpmnDocumentReader` with the Woodstox settings above, the graph types in JSON Schema, and tests on the 15 MIWG models and the 11 hostile documents from `payloads.py` | Every reference model parses with the node and flow counts in Appendix A. Each hostile document fails with its named error and makes no network request. A read of C.8.0 is timed |
| 2. Entity and API | Schema, repository, resource, the `process_model_entity` table in a new native migration folder after 2.1.0 for MySQL and PostgreSQL, document rows in `entity_extension`, the document, graph, and links endpoints, the permission checks, the search index, and the feed entry | `ProcessModelIT` covers create without a document, document `PUT` and `GET` with the download headers, 428 without `If-Match`, 412 on a stale one, two writes with the same ETag where exactly one commits, the retried no-op, 409 for orphaned links, reads by version, a hard delete that removes the document rows, and a link hidden from a user who can't view its table. `relationship_readers.py` finds no new reader |
| 3. MCP reads | `get_process_model`, `include: ["processes"]`, and the create-flow entry | Tool tests assert the outline of a reference model, a fit under the 25,000 minimum cap, `hiddenLinks`, and a `focus` on a hidden entity |
| 4. UI read | **Processes** under **Govern**, the process page with the lazy viewer, the empty state, the element panel, overlays, upload, and the list on asset pages | A Playwright test uploads a file, links a data store to a table, and finds the process on the table page |
| 5. Modeler, if decision 1 accepts the watermark | The bpmn-js modeler, `If-Match` conflict handling, the **Problems** panel, and auto-layout | `Modeler.saveXML` keeps what Appendix A.2 reports for bpmn.io. A Playwright test draws, saves, and reopens a process, and a conflicting save shows a reload prompt |
| 6. Agent drafts | `create_process_model`, Draft status, the approval workflow, and `document` as a gated field | An agent's process lands in review, and only a person approves it |

Phases 3 and 4 can run in parallel once phase 2 merges.

## Risks

| Risk | Basis | Mitigation |
|---|---|---|
| The watermark clause conflicts with how a downstream distributor ships OpenMetadata | The ASF license policy doesn't list the clause | Decision 1 |
| bpmn-js loses data that MIWG's published files don't show | The E1 figures are MIWG's files, not a run of bpmn-js 18.31.1 | Phase 5 runs `Modeler.saveXML` on the corpus first |
| KIE's round-trip fidelity is unknown | Not measured | Measure on the corpus before choosing E2 |
| Another tool renames element ids on each export, so every CI sync hits 409 | bpmn.io kept all 1,190 ids. Flowable lost only the ids of elements it dropped. Other tools are not measured | The 409 lists re-attach candidates by kind and name. `dropOrphanedLinks=true` is explicit, and history records the removal |
| Vendor extensions make files large | Measured. Extensions are 81% of C.8.0's bytes, 45% of C.1.0's, and 44% of C.3.0's | The 2 MiB cap with a 413 that names the limit. Extensions stay in the document and out of the graph |
| The full reader is slower than the streaming pass | The 0.48 ms figure covers parsing and the id map, not the graph | Phase 1 times the full reader and adds a bounded cache past 5 ms |
| RDF calls a write `prov:used` | `RdfRepository.java:963` maps every `uses` that way | Accept it in the first release. Separate read and write relationships would fix it at the cost of a second row per asset |
| Document versions accumulate | Each distinct document is a row of up to 2.7 MiB | Open question 4 |

## Open questions

1. Where does an asset page show its processes, in a tab or in the overview?
2. Should the lineage view offer process steps as an optional layer?
3. Does an MCP write made with a person's token count as a bot's create under
   ADR:2026-10-22-agent-glossary-proposals-are-decided-through-the-approval-workflow? Phase 6 depends on
   the answer. `ApprovalGate` gates an impersonated request as the human, and lets a bot's own write
   through.
4. Should old document versions be pruned? A process whose file changes every day for a year keeps 365
   rows. At the corpus median of 48 KB that is about 23 MB, and the 2 MiB cap bounds it at about 1 GB.

## Decision records to write

Write these records when the design is approved. The slugs are proposals.

- `a-process-model-stores-its-bpmn-bytes-verbatim`
- `process-document-writes-require-if-match`
- `bpmn-documents-are-capped-and-never-carry-a-doctype`
- `process-links-are-relationship-rows-keyed-by-element-id`
- `the-process-modeler-is-bpmn-js-with-its-watermark`, or its replacement under decision 1
- `user-bpmn-never-reaches-the-workflow-engine`

## Appendix A. Prototype evidence

The scripts and the commands that produced each table are in
[`docs/artifacts/bpmn-process-models/`](../artifacts/bpmn-process-models/README.md). The inputs are the
15 reference models from the MIWG test suite and MIWG's published bpmn.io 18.31.0 round-trip files.

### A.1 XML size against the outline

Sizes are in bytes. `di` is the BPMNDI part, `semantic` is the rest, and `outline` is the compact JSON
that the prototype emits. ElementTree writes `di` and `semantic` out again with its own prefixes, so
they don't add up to `xml` exactly. The prototype emits steps with their lane, reads, writes, and
documentation, plus flows and named data. It has no performers, resolved links, or `hiddenLinks`, so
the designed outline will be larger.

| File | xml | di | semantic | outline | xml / outline | nodes | flows | processes |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| A.1.0 | 6,978 | 4,244 | 2,330 | 870 | 8.0 | 5 | 4 | 1 |
| A.2.0 | 12,712 | 7,607 | 4,522 | 1,626 | 7.8 | 8 | 9 | 1 |
| A.3.0 | 13,454 | 8,062 | 4,786 | 1,922 | 7.0 | 10 | 8 | 1 |
| A.4.0 | 25,384 | 15,483 | 8,867 | 3,174 | 8.0 | 17 | 13 | 2 |
| B.1.0 | 48,346 | 27,467 | 18,971 | 6,493 | 7.4 | 29 | 26 | 4 |
| B.2.0 | 139,196 | 79,150 | 55,017 | 19,955 | 7.0 | 94 | 85 | 4 |
| C.1.0 | 67,504 | 20,631 | 46,131 | 4,974 | 13.6 | 21 | 20 | 2 |
| C.2.0 | 42,828 | 24,585 | 16,516 | 6,049 | 7.1 | 29 | 25 | 4 |
| C.3.0 | 49,984 | 16,862 | 33,740 | 3,838 | 13.0 | 14 | 15 | 1 |
| C.4.0 | 97,992 | 59,085 | 35,409 | 10,611 | 9.2 | 40 | 41 | 4 |
| C.5.0 | 111,539 | 65,239 | 41,639 | 11,646 | 9.6 | 37 | 40 | 2 |
| C.6.0 | 66,836 | 43,216 | 20,589 | 7,350 | 9.1 | 40 | 32 | 1 |
| C.7.0 | 43,812 | 21,024 | 20,351 | 4,140 | 10.6 | 11 | 12 | 1 |
| C.8.0 | 241,483 | 24,235 | 205,405 | 4,322 | 55.9 | 18 | 16 | 1 |
| C.9.0 | 33,482 | 12,368 | 20,103 | 5,097 | 6.6 | 25 | 21 | 1 |
| **Total** | **1,001,530** | **429,258** | **534,376** | **92,067** | **10.9** | | | |

The median file is 8.0 times its outline, and the whole corpus is 10.9 times. Against the semantic
part alone, the median is 2.9 times and the corpus 5.8 times. Vendor data explains the outliers.
`extensionElements` hold 81% of C.8.0's bytes, 45% of C.1.0's, and 44% of C.3.0's. Without C.8.0 the
corpus ratio is 8.7.

Element ids are 51% of the outline bytes, and they limit the ratio. The median id in the corpus is 37
characters, and each flow repeats two ids. Short aliases could shrink the outline by about half, but
links key on the real ids, so the outline keeps them.

Escaped as a JSON string, as an MCP response carries it, four files exceed the default
100,000-character cap. They are B.2.0 at 146,129 characters, C.4.0 at 102,792, C.5.0 at 116,582, and
C.8.0 at 253,135. Twelve files exceed the 25,000 minimum. The largest outline, B.2.0, is 19,955 bytes.

### A.2 Round-trip fidelity

The probe parsed each reference model and wrote it back. The counts compare the elements in the output
with the reference by namespace and element name, so an element that comes back with changed text
still counts as kept. The text checks below cover that gap.

| Tool | BPMN elements lost | DI elements lost | Vendor elements kept | BPMN ids kept |
|---|---:|---:|---:|---:|
| Flowable 7.2.0 `BpmnXMLConverter` | 1,156 of 2,716 | 827 of 3,949 | 2,284 of 2,546 | 964 of 1,190 |
| bpmn.io 18.31.0, from MIWG's published files | 0 of 2,716 | 90 of 3,949 | 2,546 of 2,546 | 1,190 of 1,190 |

Of Flowable's 1,156 lost elements, 734 are `incoming` and `outgoing` back-references, which the sequence
flows already imply. The other 422 are real losses. They include all 12 `dataObjectReference` elements,
all 5 `performer` and 5 `potentialOwner` elements, and all 35 `ioSpecification` elements with their
inputs and outputs. All 59 generic `task` elements came back as `manualTask`. Flowable gave the same
counts with the JDK parser and with Woodstox on the classpath.

bpmn.io's 90 lost DI elements are layout detail, mostly waypoints, bounds, and labels, plus 11 shapes
and 9 edges. The 11 shapes belong to the flow nodes of a called process that B.1.0 and B.2.0 draw
inside an expanded call activity. Those nodes survive in the semantic model, but the diagram no longer
draws them.

The text checks compare, after collapsing whitespace, the name of each BPMN element present in both
files, the 30 `documentation` texts, and the 722 text values of vendor elements.

| Tool | Names changed | Documentation lost | Vendor texts lost |
|---|---:|---:|---:|
| Flowable with Woodstox | 0 of 507 | 0 of 30 | 63 of 722 |
| Flowable with the JDK parser | 0 of 507 | 0 of 30 | 74 of 722 |
| bpmn.io, from MIWG's published files | 2 of 589 | 0 of 30 | 1 of 722 |

With Woodstox, 61 of Flowable's 63 lost texts sat inside elements it dropped. The JDK parser lost 11
more. In each one Flowable kept only the last piece of a split text, so a Camunda form in C.8.0 came
back starting partway through its JSON. bpmn.io's two changed names are in C.1.0, which double-encodes
"klären" as "klÃ¤ren".

### A.3 Flowable parser flags

The probe parsed four documents under each flag combination. One document declared an entity that
reads a local file. The other three asked for a URL on a local HTTP listener, one each through a general
entity, a parameter entity, and an external DTD.

| `validateSchema` | `enableSafeBpmnXml` | File entity expanded | Requests to the listener |
|---|---|---|---:|
| false | false | No | 0 |
| false | true | No | 0 |
| true | false | No | 3 |
| true | true | No | 0 |

The results were the same with the JDK parser and with Woodstox. The count includes only requests for
the payloads' own paths, because something else on the test machine polled the listener's root.

### A.4 Editor bundles

These are each package's prebuilt production bundles, gzipped at level 9. A Vite build of the same
imports will differ.

| Package | File | Raw bytes | Gzipped bytes |
|---|---|---:|---:|
| bpmn-js 18.31.1 | `dist/bpmn-navigated-viewer.production.min.js` | 194,764 | 54,887 |
| bpmn-js 18.31.1 | `dist/bpmn-modeler.production.min.js` | 571,729 | 161,121 |
| bpmn-visualization 0.48.0 | `dist/bpmn-visualization.min.js` | 1,005,699 | 229,489 |
| @kie-tools/bpmn-editor-standalone 10.2.0 | `dist/index.js` | 3,179,896 | 1,018,879 |

### A.5 The hardened reader

`ReaderProbe` streams each document through Woodstox with the settings in
[Parsing rules](#parsing-rules). It builds the id map and checks references, but it doesn't build the
graph. Each timing is the median or 90th percentile of 500 runs after 500 warmup runs, on an Apple M4
Max with Java 21. All 15 reference models parse with no missing reference. These are the three largest.

| File | Bytes | Elements | Median | 90th percentile |
|---|---:|---:|---:|---:|
| C.5.0 | 111,539 | 888 | 0.22 ms | 0.24 ms |
| B.2.0 | 139,196 | 1,302 | 0.27 ms | 0.29 ms |
| C.8.0 | 241,483 | 2,430 | 0.48 ms | 0.50 ms |

A second run, from the README in a fresh directory, gave 0.47 ms and 0.51 ms for C.8.0.

`payloads.py` writes the 11 hostile documents. The reader rejected each one, and the listener received
no request for a payload path.

| Documents | Error |
|---|---|
| `xxe`, `general`, `param`, `dtd`, `laughs` | `DOCTYPE is not allowed` |
| `stylesheet` | `processing instruction xml-stylesheet is not allowed` |
| `deep` | `Maximum Element Depth limit (64) Exceeded` |
| `many` | `Maximum Element Count limit (10000) Exceeded` |
| `duplicate` | `duplicate id t` |
| `foreign` | `root is not BPMN definitions` |
| `oversized` | `document exceeds 2 MiB` |

## Appendix B. Sources read

- OMG BPMN specification page: https://www.omg.org/spec/BPMN
- BPMN site: https://www.bpmn.org/
- bpmn-js license, including the watermark clause: https://raw.githubusercontent.com/bpmn-io/bpmn-js/develop/LICENSE
- bpmn.io forum thread on the watermark: https://forum.bpmn.io/t/bpmn-js-license-watermark-doubt/11267
- ASF third-party license policy: https://www.apache.org/legal/resolved.html
- MIWG test suite: https://github.com/bpmn-miwg/bpmn-miwg-test-suite
- bpmn-visualization: https://github.com/process-analytics/bpmn-visualization-js
- KIE Tools repository: https://github.com/apache/incubator-kie-tools
- KIE 10.2.0 release notes: https://kie.apache.org/blog/kie_10_2_0_release
- BPMN Assistant, JSON against XML for LLM edits: https://arxiv.org/html/2509.24592v2
- LLM comprehension of process model formats: https://arxiv.org/html/2408.08892v1
- Process model representations for LLMs: https://arxiv.org/html/2507.11356v1
- BBO ontology: https://github.com/AminaANNANE/BBO_BPMNbasedOntology
- Atlan processes: https://docs.atlan.com/product/capabilities/lineage/concepts/what-are-processes
