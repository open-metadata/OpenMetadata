# BPMN business processes in OpenMetadata

**Status:** Implemented. The code is on branch `agent/can-we-look-into-https-www-b` at `b4dd7b245a4`.
**Drafted:** 2026-11-09 as a proposal for a `processModel` entity. **Revised:** 2026-11-10 to the design
as built. **Baseline:** `16c6d7fdbe1` on `main`.

## Summary

Teams want a record of how the business runs, step by step, tied to the data each step touches. BPMN
2.0 is the OMG standard notation for business processes. OpenMetadata now has a `businessProcess`
entity. A user draws a process in the browser or imports a `.bpmn` file. OpenMetadata keeps each
published file byte for byte, reads a typed graph out of it on the server, and lets the user link data
stores to tables, tasks to pipelines, lanes to teams, and call activities to other business processes.

Each process has one draft that the designer autosaves and one published document that viewers,
agents and asset pages read. A publish validates the draft, makes it and its staged links public, and
records one entity version that says what changed. Only admins, owners and domain owners publish.

AI agents read a published process through the MCP tool `get_business_process`, which returns an
outline instead of XML. On the 15 MIWG reference models, a prototype outline was a median 8.0 times
smaller than the file (Appendix A.1). Business processes are documentation. Nothing deploys or runs
them, and Flowable, the engine behind governance workflows, never parses them.

The design follows the user's "Business Process Designer" spec v0.1 and its clickable prototype,
received on 2026-11-09. Where this doc first proposed something else, the section says so and names
the record that holds the decision.

## What changed from the proposal

The proposal of 2026-11-09 is superseded in these places. Its reasoning stays in the sections below.

| Proposed | As built | Record |
|---|---|---|
| `processModel` entity, **Processes** under **Govern** | `businessProcess` entity, `/v1/businessProcesses`, a top-level **Business Processes** item in the left sidebar | Spec section 4 |
| bpmn-js modeler, if its watermark is accepted | An in-house canvas on reactflow 11 | ADR:2026-11-09-the-process-designer-is-an-in-house-canvas-over-the-bpmn-dom |
| `PUT .../document` writes the document under `If-Match` with the entity's weak ETag | `PUT .../draft` saves a draft with no version. `PUT .../publish` makes it public. `If-Match` names the draft's sha256 | ADR:2026-11-09-business-process-publication-status-is-derived-and-draft-reads-need-editall |
| A pointer to the current document inside the entity JSON | A `businessProcess.currentDocument` row. The entity field is a projection | ADR:2026-11-09-business-process-documents-live-in-entity-extension-rows-by-content-hash |
| A `links` entity field, `PUT .../links`, 409 on orphaned links | Staged `USES` rows, a delta `PATCH .../links`, a link whose element is gone is flagged `dangling` | ADR:2026-11-09-business-process-links-are-staged-uses-rows-filtered-per-caller |
| Teams and users linked with `assignedTo` | Every link is `uses` | Same |
| A new link needs `ViewBasic` on the entity | It needs `EditLineage` on the entity | Same |
| 2 MiB and 10,000 elements | 5 MiB and 50,000 elements | ADR:2026-11-09-the-bpmn-reader-refuses-dtds-and-caps-a-document-at-5-mib |
| `GET .../graph` | No graph endpoint. The graph is internal to the server | This doc |
| Search fields `stepNames`, `laneNames`, `documentationText` | Search carries status, revision, step count and last edit | This doc |
| Feed entry and an approval workflow for `document` | Neither in v1 | This doc |
| Phase 6, `create_process_model` for agents | Agents only read | ADR:2026-11-09-agents-only-read-published-business-processes |
| A new migration folder after 2.1.0 | `business_process_entity` is appended to `bootstrap/sql/migrations/native/2.1.0/` | This doc |

## The four product decisions

The proposal asked for four decisions before any code. They were settled this way.

1. **The editor.** Harsha chose an editor of our own over bpmn-js and its watermark. See
   [Pick the editor](#pick-the-editor).
2. **The name.** The spec names the entity `businessProcess`. The UI calls it **Business process**
   and lists them under a top-level **Business Processes** item. `pipeline`, `workflow` and
   `workflowDefinition` stay taken, and "process" alone means a lineage transform in Atlan.
3. **When agents can write.** Not in v1. Agents read published processes only.
4. **OSS or Collate.** Everything shipped in OpenMetadata.

## What users and agents get

- A data steward opens **Business Processes**, creates a process from a template (Order to Cash,
  Procure to Pay, Employee onboarding or Blank), or imports `order-to-cash.bpmn` from their modeling
  tool.
- The designer opens on the process page. The steward draws on the canvas, edits step properties,
  and links the **Customer orders** data store to the `sales.public.orders` table. The draft saves one
  second after each edit. The status bar shows the server's validation issues for the last save.
- An owner publishes. The process becomes version v1, and the `orders` table page lists it under
  **Used in business processes** with the step that reads or writes the table.
- An agent asked "which business steps break if `orders` is late?" calls `get_business_process` with
  `focus` set to the table. It gets the steps that read the table, two hops of flow around them, and
  the performer of each step. Links to assets its user can't view are left out and counted.
- A user without `EditAll` opens the same page read-only: no palette, context pad, handles or editable
  fields. Export still works.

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

Each row was read at the baseline commit. The last column says what the row meant for the design as
built.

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
| The version and custom-property readers load `entity_extension` rows by their own prefixes | `EntityRepository.java:3301`, `EntityRepository.java:7621` | Rows under `businessProcess.` reach neither reader |
| A hard delete removes every `entity_extension` row of the entity | `EntityRepository.java:6138` | Document rows need no cleanup code |
| An update's writes commit in one transaction, with deadlock retry | `EntityRepository.java:11174` (`flushUpdate`) | A document row commits or rolls back with its entity |
| `If-Match` takes the weak ETag `W/"<version>"`, and a store with an expected version is one compare-and-set statement | `EntityETag.java:103`, `EntityRepository.java:6930`, `EntityDAO.java:206` | Superseded. Draft saves and publishes take the draft's sha256 as `If-Match` instead |
| Same-user edits within 10 minutes merge into one version, but only for a PATCH without `If-Match` | `EntityRepository.java:13057` | Each publish gets its own version |
| Every entity has its own table, which a native migration creates for MySQL and PostgreSQL. Tag `2.1.0-rc1-release` already contains the 2.1.0 folder, and an applied migration is never edited | `DEVELOPER.md:568`, `bootstrap/sql/migrations/native/1.8.0/mysql/schemaChanges.sql:8`, `.claude/rules/migrations.md:13` | Superseded. `main` kept appending to 2.1.0 after the rc cut, so `business_process_entity` is appended there |
| `entity_relationship` rows carry a `json` payload. Since 1.13.0 their key is `(fromId, toId, relation, relationType)`, and `relationType` defaults to `''` | `v001__create_db_connection_info.sql`, `bootstrap/sql/migrations/native/1.13.0/mysql/schemaChanges.sql:383` | One row per linked entity holds all of its element ids |
| `Relationship` already has `uses` (ordinal 7) and `assignedTo` (ordinal 25) | `type/entityRelationship.json` | No new ordinal. Links use only `uses` |
| Feeds, announcements, and tasks need an allowlist entry | `Entity.java:932` (`supportsFeed`) | Not added in v1 |
| A human edit to an approval-gated field becomes a change request, and nothing is published | `ApprovalGate.java:57` | Not used. Publish writes its version without it |
| Metrics review their `entityStatus` through approval tasks | `MetricRepository.java:151` | Not copied |
| A search document starts from the entity JSON and drops excluded fields | `openmetadata-service/.../search/indexes/SearchIndex.java:94`, `DataContractIndex.java:41` | `document` and `draft` are excluded |
| MCP search returns any source field the caller names | `SearchMetadataTool.java:592` (`cleanSearchResult`) | No search field may hold the names of linked entities |
| A searchable entity needs a mapping file per language | `openmetadata-spec/src/main/resources/elasticsearch/{en,jp,ko,ru,zh}/` | Five mapping files |
| RDF writes unmapped JSON fields as literals of up to 32,768 characters | `RdfPropertyMapper.java:47` | `document` is excluded from RDF |
| RDF projects every relationship except `voted` and `follows`, and it maps `uses` to `prov:used` | `RdfRelationshipScope.java:45`, `RdfRepository.java:963` | A write would read as `prov:used`, so link rows are excluded |
| An MCP tool response is capped at 100,000 characters by default, and an admin can lower the cap to 25,000 | `McpResponseTrim.java:49`, `mcpConfiguration.json:65` | Four of the 15 reference files exceed the default once escaped as JSON |
| An MCP request body is capped at 4 MiB | `HttpServletStatelessServerTransport.java:74`, ADR:2026-11-02-mcp-request-bodies-are-bounded-before-parsing | No agent writes in v1, so the cap does not bind |
| The MCP server declares tools and prompts, and no resources | `McpSdkUpgradeTest.java:310` | Agents get business processes through a tool |
| `create_entity` creates any registered type except a list of dedicated flows | `EntityCreationSpec.java:44` (`DEDICATED_CREATE_FLOWS`) | `businessProcess` is on the list |
| Context Center files keep their bytes in object storage, which is off by default | `conf/openmetadata.yaml:401` | An attachment design fails on a default install |
| Context-file metadata edits never change stored content | ADR:2026-10-30-context-file-metadata-edits-preserve-content | The precedent for a document that only its own endpoint writes |
| The UI has no BPMN library and no XML editor mode. It draws graphs with reactflow 11 and @antv/g6 5 | `openmetadata-ui/src/main/resources/ui/package.json` | The in-house designer adds no dependency |
| Graph and editor code must load lazily | `.claude/rules/frontend-performance.md` | The canvas loads through `React.lazy` |
| The left sidebar has a **Govern** group | `LeftSidebar.constants.ts:179` | Superseded. The spec puts **Business Processes** at the top level |

## Four ways to add BPMN

1. **Process catalog.** A new entity, built as `businessProcess`, keeps the BPMN document, derives a graph from it,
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

**Recommendation, followed.** Build option 1. Options 3 and 4 change what an existing feature means, and option
2 can't link a step to a table. Option 1 costs the most. [How it was built](#how-it-was-built) lists the
commits that shipped it.

## The design as built

### Where each part lives

| Part | Stored in | Written by | Read by |
|---|---|---|---|
| Entity metadata: name, display name, description, owners, domains, tags, `processCategory` | `business_process_entity`, one row per process | Create, `PUT` and `PATCH` on the entity | Every endpoint, search |
| The published document, byte for byte | `entity_extension` row `businessProcess.document.<sha256>`, one per distinct document | Publish | `GET .../document`, MCP, the designer for viewers |
| The published summary (`document`) | `entity_extension` row `businessProcess.currentDocument` | Publish | Every read that asks for `document` or `publicationStatus` |
| The draft summary (`draft`) | `entity_extension` row `businessProcess.draft` | Draft save, link edit, publish | Status, list, search. The `draft` field itself needs `EditAll`: REST reads and MCP tools leave it out for any other caller, and no stored change event, version, RDF triple or JSON-LD document carries it. A draft save, a link edit and a publish answer their own caller with it. Search shows everyone the published step count |
| The draft bytes | `entity_extension` row `businessProcess.draftDocument` | Draft save | `GET .../draft`, link edits, publish |
| Links | One `entity_relationship` row per linked entity, `businessProcess --USES--> entity` | `PATCH .../links`, publish | `GET .../links`, `linkedTo`, the asset widget, MCP |
| The graph | Nowhere. `BpmnDocumentReader` derives it from the bytes when a request needs it | None | Validation, link checks, steps, the publish diff, MCP |

The entity row never holds XML, the graph or links. `document`, `draft` and `publicationStatus` are
projections of the extension rows, filled in two batched reads per page and stripped before the row
is stored (ADR:2026-11-09-business-process-documents-live-in-entity-extension-rows-by-content-hash).
The table is created by `CREATE TABLE IF NOT EXISTS business_process_entity`, appended to
`bootstrap/sql/migrations/native/2.1.0/{mysql,postgres}/schemaChanges.sql`, because `main` kept
appending to 2.1.0 after the rc cut.

The proposal planned to time the full reader and add a cache only past 5 ms for C.8.0. The reader
has no cache. `BpmnDocumentReaderTest.largestReferenceModelParsesQuickly` reads the largest reference
model as a check.

### Schemas

| Schema | Holds |
|---|---|
| `entity/data/businessProcess.json` | The entity. `name` matches `^[A-Za-z_][A-Za-z0-9_.-]*$`, because it is also the `bpmn:process` id. `processCategory` is `Core`, `Supporting` or `Management`. `document` (`documentSummary`), `draft` (`draftSummary`) and `publicationStatus` (`Draft`, `Published`, `UnpublishedChanges`) are read-only |
| `api/data/createBusinessProcess.json` | Name, display name, description, owners, tags, domains, data products, extension, provider, `processCategory`. No document |
| `api/data/businessProcessDraft.json` | `draft`, `publicationStatus`, `issues` and `xml`, the body of the draft endpoints |
| `api/data/businessProcessLinks.json` | `links`, `hiddenLinks`, `restricted` (a count per element) and `linkTargets` (the entity types each element kind may link to, from `BpmnKind`) |
| `api/data/businessProcessLinkChange.json` | `add` and `remove`, lists of `{elementId, entity}` |
| `api/data/businessProcessUsage.json`, `businessProcessUsageList.json` | One process that uses an entity, with `elementIds`, `steps` and `stepCount`, and the list with `total` |

`documentSummary` has `sha256`, `sizeBytes`, `encoding`, `exporter`, `exporterVersion`, `hasDiagram`,
`readerVersion`, `warningCount`, `warnings`, `revision` and `stepCount`. Its `changes` counts
`elementsAdded`, `elementsRemoved`, `elementsChanged`, `flowsAdded`, `flowsRemoved` and
`flowsChanged` against the previous published graph. An element or flow is changed when its kind,
name, lane, documentation, properties, condition or ends differ. Moving it is not a change. When the
current reader refuses the previous published document, `changes` is absent and the publish goes
ahead (ADR:2026-11-09-the-bpmn-reader-refuses-dtds-and-caps-a-document-at-5-mib).
`stepCount` counts events, activities and gateways.

### Endpoints

`BusinessProcessResource` serves every endpoint under `/v1/businessProcesses`.

| Request | Needs | Does |
|---|---|---|
| `GET /v1/businessProcesses[?published=true\|false]` | `ViewBasic` | Lists processes. `published=true` keeps those with a published document, including unpublished changes |
| `GET /{id}`, `GET /name/{fqn}`, versions, followers, vote | As for every entity | Standard entity endpoints |
| `POST` and `PUT /v1/businessProcesses` | `Create`, or the edit rights of an update | Creates or updates a process. A create holds no document. A body that carries `document` is refused |
| `PATCH /{id}`, `PATCH /name/{fqn}` | As for every entity | Edits metadata. A patch of `document`, `draft` or `publicationStatus` changes nothing. A rename is allowed and checks the name pattern |
| `DELETE`, `PUT /restore` | As for every entity | Soft delete and restore, or a hard delete that removes every row of the process |
| `GET /{id}/draft` | `EditAll` | The draft with its issues and its XML, decoded by the encoding the reader detects, which wins when the declared one differs. A published process with no saved draft answers with its published document |
| `PUT /{id}/draft` | `EditAll` | Saves the body as the draft. Takes `application/xml`, `text/xml` or `application/octet-stream`. Any other type is 415. More than 5 MiB is 413 |
| `PUT /{id}/publish` | Admin, owner or domain owner. Whoever may edit the process can also change its owners, and the version history records that change, so edit and publish rights are not separate (ADR:2026-11-09-business-processes-are-published-by-admins-owners-and-domain-owners) | Publishes the draft and its staged links. `?linksRevision=N`, when sent, must be the draft's links revision, else 412 (ADR:2026-11-10-a-business-process-publish-names-the-links-revision-its-caller-saw) |
| `GET /{id}/document[?version=]` | `ViewBasic` | The published bytes, or those of an entity version. 404 when none |
| `GET /{id}/links[?scope=published\|draft]` | `ViewBasic`, or `EditAll` for `draft` | The links the caller may view, and counts of the others. The draft's links carry its `linksRevision`, read before the rows |
| `PATCH /{id}/links` | `EditAll`, and `EditLineage` on each entity named | Adds and removes links in the draft and returns them with the draft's `linksRevision`, one higher when the change changed a link. One change names at most 1000 links, adds and removes together, else 400. The cap is checked before anything per linked entity: the change takes an `EditLineage` check per entity, then runs under the entity row lock with a row write per entity, so the cap keeps one request short. The UI sends a larger edit as several changes |
| `GET /linkedTo/{entityType}/{id}?limit=25` | `ViewBasic` on the entity | The published processes that use the entity and that the caller may view |

The `id` of the draft, document and links paths is a UUID template, so `GET /name/draft` still reads a
process named `draft` (ADR:2026-11-09-business-process-sub-resource-paths-take-only-a-uuid).

`GET .../document` answers with `ETag: "<sha256>"`, `Content-Type: application/xml`,
`Content-Disposition: attachment; filename="<name>.bpmn"`, `X-Content-Type-Options: nosniff` and
`Content-Security-Policy: sandbox`. A browser that opens the URL saves the file instead of rendering
it, because a browser runs XHTML-namespace script elements in an XML document it renders.

### Draft and publish

A draft save, a link edit and a publish each lock the entity row first and compute everything after
the lock (ADR:2026-11-09-business-process-writers-lock-the-entity-row-first). A hard delete takes the
same lock.

`PUT /{id}/draft` applies these rules in order:

1. It reads at most 5 MiB and one byte, and answers 413 beyond 5 MiB.
2. It hashes and parses the body before the transaction opens.
3. Under the lock, bytes equal to the current draft are a 200 that writes nothing.
4. If the process has a draft, or a published document that stands in for one, `If-Match` must name
   its sha256. Missing or `*` is 428 and another value is 412. `If-Match` on a process with neither is
   412.
5. A document the reader rejects is 400 with the reader's error codes.
6. It writes the draft rows, keeps `linksChanged` and `linksRevision`, refreshes the search document, and returns the
   draft with its validation issues. The entity keeps its version and no change event is recorded.

`PUT /{id}/publish` checks the publisher, then under the lock:

1. A process with no draft and no published document is 400.
2. `If-Match` must name the draft's sha256, with the same 428 and 412 rules.
3. A `linksRevision` parameter, when sent, must equal the draft's, else 412 with a message that names
   the links. The designer always sends the revision of the links it shows.
4. A draft that is already public is a 200 that writes nothing.
5. The draft is validated with its staged links. Any error is 400 listing up to 20.
6. It writes the content row and the `currentDocument` summary with `revision` one higher and the
   graph diff, or no diff when the reader refuses the document it replaces, copies each link row's draft set to its published set with fresh steps, deletes rows
   empty on both sides, and clears `linksChanged`.
7. It stores one new entity version through the updater, not `updateIfCurrent`, so `ApprovalGate`
   never holds a publish whose rows are already written. The change event records the new `document`.

A links-only publish is a new revision whose `changes` are all zero. The UI shows a revision as v1, v2
and so on.

`publicationStatus` is derived from the two summaries on every read: `Draft` when nothing was
published, `Published` when the draft is absent or matches the published sha256 with no link edit,
and `UnpublishedChanges` otherwise
(ADR:2026-11-09-business-process-publication-status-is-derived-and-draft-reads-need-editall).

### Who can do what

| Operation | Rule |
|---|---|
| View the process, its published document, links and versions, or call `get_business_process` | `ViewBasic` on the process |
| Read the draft or the draft links | `EditAll` on the process |
| Create, import, duplicate | `Create` on `businessProcess` |
| Save the draft, edit metadata | `EditAll`. The default `OrganizationPolicy` grants owners every operation |
| Add or remove a link | `EditAll` on the process and `EditLineage` on each linked entity |
| Publish | An admin, an owner of the process directly or through a team, or an owner of one of its domains (ADR:2026-11-09-business-processes-are-published-by-admins-owners-and-domain-owners) |
| Delete and restore | As for every entity: `Delete` to delete. A delete is soft and restorable by default |

Links in every response come only for entities the caller may view, checked once per entity type with
`ViewPermissionFilter.hiddenIds`. A hidden link is counted per element in `restricted`, and the UI
shows it as "Restricted asset". The document itself is its author's text: if an author typed a table
name into a step name, anyone who can view the process can read it.

### The reader

`BpmnDocumentReader` is a pure function from bytes to `Parsed(graph, facts, warnings, warningCount)`
or `Rejected(errors)`. It streams with a `WstxInputFactory` that has DTDs and external entities off,
coalesces text, and enforces these limits while it streams
(ADR:2026-11-09-the-bpmn-reader-refuses-dtds-and-caps-a-document-at-5-mib):

| Limit | Value | Source |
|---|---|---|
| Document | 5 MiB | Spec NFR-4 |
| Elements | 50,000 | The prototype's 10,000 binds near 1 MB of vendor-heavy XML |
| Depth | 64 | The deepest reference model nests 11 levels |
| Attribute | 65,536 characters | Woodstox setting |
| Text node | 1,048,576 characters | Woodstox setting |
| Documentation kept in the graph | 8,000 characters | The longest in the corpus is 259 |
| Warnings kept in the summary | 20, each cut to 300 characters | `BusinessProcessDocuments` |

It rejects a DTD (`dtd-not-allowed`), a processing instruction (`processing-instruction-not-allowed`),
a root other than BPMN `definitions` (`root-not-bpmn-definitions`), a limit hit (`limit-exceeded`),
malformed XML (`malformed-xml`), two linkable elements with one id (`duplicate-linkable-id`), and
an `om:dataAsset` (`om-links-in-document`). An id inside `extensionElements` is a vendor id and does
not count. A duplicate id on an element that cannot carry links is a warning. QName references
resolve by their local part, and text-form references such as `<sourceRef>` and `<flowNodeRef>` are
read. A reference to a missing id is a warning, and the graph leaves that flow out. The reader does
not validate against the BPMN XSD.

The graph models participants, processes, lanes, 22 flow node kinds with their event definition (10
kinds plus `multiple`), nesting, boundary attachment, called elements, sequence flows with condition
and default, message flows, data elements with their references, and data associations as node
inputs and outputs. It counts each BPMN element it does not model, such as `choreographyTask`.
`BpmnDocumentReader.VERSION` is 4. Names are cut to 256 characters. An id longer than that is
refused, and so is a reference whose local part, the id it names, is longer; the reader drops a
reference's prefix (ADR:2026-11-09-the-bpmn-reader-refuses-dtds-and-caps-a-document-at-5-mib).

### Validation

`BpmnValidator` runs on the draft graph and the draft links, on every draft read and save and before
every publish. It returns `{severity, code, elementId, message}` per issue, errors first.

| Code | Severity | When |
|---|---|---|
| `noStartEvent` | error | The draft has no start event |
| `noIncomingFlow` | error | A flow node has no incoming sequence flow |
| `noEndEvent` | warning | The draft has nodes and no end event |
| `noOutgoingFlow` | warning | A flow node has no outgoing sequence flow |
| `missingCondition` | warning | An exclusive gateway has two or more outgoing flows, and a non-default one has no condition |
| `deletedAsset` | warning | A link names a soft-deleted entity |
| `danglingLink` | warning | A link names an element the draft no longer has |

Start events, boundary events, link catch events, event sub-processes, compensation activities and
children of ad-hoc sub-processes need no incoming flow. End events, link throw events and the last
three need no outgoing flow. The spec's AC-8.2 and AC-8.3 did not list the last four
(ADR:2026-11-09-bpmn-elements-that-start-or-end-without-a-flow-are-not-flagged). The UI words each
issue from its code. `message` is English for API clients.

### The om namespace

OpenMetadata's own XML lives in `https://open-metadata.org/schema/bpmn`, prefix `om`. The designer
writes step properties as `<om:property name="..." value="..."/>` inside a flow node's
`bpmn:extensionElements`: `performer`, `targetTime`, `implementationType`, `implementation` and
`decisionRef`. The reader exposes them on the graph node, at most 20 per node, names of at most 64
characters and values cut to 1,000. Standard BPMN stays standard: a timer keeps `timeDuration`, a
message event `messageRef`, a script task `bpmn:script` and `scriptFormat`, a flow
`conditionExpression`, a gateway `default`.

An exported `.bpmn` file also carries `om:domain`, `om:owner` and `om:category` attributes on its
first `bpmn:process`, and one `<om:dataAsset type="..." fullyQualifiedName="..."/>` per link the
exporter may view. A stored document never holds `om:dataAsset`.

### Links

| BPMN element | Can link to |
|---|---|
| Any task kind, `subProcess`, `transaction`, `adHocSubProcess`, `dataStore`, `dataObject`, `dataStoreReference`, `dataObjectReference` | `table`, `topic`, `pipeline`, `dashboard`, `container`, `searchIndex`, `dashboardDataModel`, `apiEndpoint`, `mlmodel`, `storedProcedure`, `file`, `spreadsheet`, `worksheet`. Spec AC-7.1 gives activities and data elements one picker over tables, topics, pipelines and dashboards |
| `callActivity` | `businessProcess` |
| `lane`, `participant` | `team`, `user` |

One `USES` row covers every element of one process that links to the same entity. Its `json` is
`{"draft": [...], "elementIds": [...], "steps": [...], "stepCount": n}`: the staged element ids, the
published element ids, and the published steps that use the entity, at most 25, with their total
(ADR:2026-11-09-business-process-links-are-staged-uses-rows-filtered-per-caller). A link edit changes
only `draft`, and one that changes a row counts the draft's `linksRevision` one higher. A publish
copies `draft` to `elementIds` and leaves the revision as it is.

Steps come from the graph, not from more links. A step with a `dataInputAssociation` from a linked
data element `reads` the entity, and one with a `dataOutputAssociation` `writes` it. A linked task
`runs` it, a linked call activity `calls` it, and every flow node in a linked lane or participant
`performs` for it. A link on a data reference counts the steps of the store or object it names. A
flow node whose id an earlier flow node holds counts as that earlier node's step: its lane, process
and data list that step, and a document counts each id once.

A separate element-link table would index step-level queries, but it would also need its own delete
cleanup, RDF handling and readers, which relationship rows already have. The rerun of
`relationship_readers.py` at `b4dd7b245a4` lists 36 `USES` statements: the 31 of the baseline, one in
`RdfRelationshipScope` and four in `BusinessProcessStore`. Each baseline statement names the far-side
type or starts from a type a process cannot link to. It lists the same 12 `ASSIGNED_TO` statements as
the baseline, because links do not use `assignedTo`.

### Storage and history

The server stores the bytes the client sent, base64-encoded, with their SHA-256 and size. Six of the
15 reference files declare ISO-8859-1, so text normalized to UTF-8 would no longer match the upload.
Base64 adds a third, so a 5 MiB draft is a row of about 6.7 MiB.

Each publish stores one entity version whose `document` summary names its content row, so
`?version=` finds any past document. Draft saves and link edits create no versions. A metadata edit
copies only the entity JSON into history. A hard delete removes every extension and relationship row
of the process, and a soft delete keeps them.

### Concurrency

The entity row is the one lock for a process
(ADR:2026-11-09-business-process-writers-lock-the-entity-row-first). Two saves that name the same
draft end with one stored and the other 412. Two first saves end with one stored and the other 428.
Two link edits of one entity both stay. A save racing a publish publishes the draft the publish named
or nothing. A save racing a hard delete leaves no row. A publish that meets a deadlock is replayed by
`DeadlockRetry` and publishes once. `BusinessProcessConcurrencyIT` holds each of these on MySQL and
PostgreSQL.

### Pick the editor

The proposal compared four editors. Harsha chose E3. E1 and the "Avoid E3" recommendation are
superseded.

| | E1. bpmn-js | E2. KIE BPMN editor | E3. Our own, on reactflow (chosen) | E4. Viewer and upload only |
|---|---|---|---|---|
| License | MIT, plus the watermark clause | Apache-2.0, incubating at the ASF | Ours | bpmn-visualization, Apache-2.0 |
| Prebuilt bundle, gzipped | Navigated viewer 55 KB, modeler 161 KB | Standalone 1.0 MB, with its own React and PatternFly | No new dependency. reactflow 11 and dagre already ship | 229 KB |
| MIWG round trip | All 2,716 BPMN elements and all 1,190 ids kept, in MIWG's published bpmn.io 18.31.0 files | Not measured | Edits change only the elements they name. Everything else stays in the DOM | Not applicable. It doesn't write |
| Fit with the UI stack | SVG and CSS that take `--tw-*` variables | PatternFly 5 next to UntitledUI | Native | SVG and CSS |

The proposal's reason to avoid E3 was that it rebuilds a modeler two projects maintain. The choice
trades that cost for no watermark clause, no second component library and a designer built from the
spec's own screens (ADR:2026-11-09-the-process-designer-is-an-in-house-canvas-over-the-bpmn-dom).

### The designer

The process page is the designer. It has a header (breadcrumb, title, status badge that links to the
versions, **Import**, an export menu, **Save draft**, **Publish**), a searchable palette, the canvas,
**Properties** and **BPMN XML** tabs, and a status bar with validation, counts and the last save.

- `ProcessCanvas` draws on reactflow 11 and loads lazily. Zoom runs from 20 % to 300 % with fit.
  The grid is 10 px. **Snap** puts a dragged shape on it and leaves a resize where it was dragged,
  in the preview as in the diagram. A resize moves only the edges the user dragged, by as much as
  they were dragged, so a fraction the file stores on any other edge stays. A press on a resize
  handle that moves nothing is no undo step, and a pool or lane dragged by its header keeps its
  size. After a pool or lane resize the canvas keys act on that pool or lane.
  Undo keeps 100 steps and at most 20 MiB of XML, with edits to one field within
  1,500 ms as one step. A link edit in the asset panel and an import are steps that also record
  what they did to the draft's links: the links of that change the server added and removed, never
  the whole set. Undo sends the inverse of that change and redo the change itself as
  `PATCH .../links`, after saving the document of the step they move to, and the history moves only
  once the server holds it. While such an undo or redo, an import, a link change in the asset panel
  or a rename waits on the server, every other change of the history waits for it: a canvas or property
  edit, **Apply** in the XML tab, another undo or redo, **Save draft** and **Publish**. Each then acts
  on the step the change left, so the server's draft and links are those of one step and redo keeps
  every step. **Publish** shows as busy from the press, and a press while it is busy does nothing.
  Closing the designer drops what still waits. An undo of a diagram edit sends no link change, so a link another editor
  added stays, however it reached this designer. A refused change keeps the step, shows the error and
  reloads the links. An editor opens on the draft's links as the server holds them, never a cached
  copy.
- Link changes go out in requests of at most 1,000 links, removals first, one after another, inside
  the save queue, so a save or a publish started meanwhile waits for them. Each
  response replaces the links on screen and with them the `linksRevision` a publish names. A change
  that did not go through in full is followed by a read of the draft's links.
- Every edit is a function in `bpmnEdit.utils.ts` that `editXml` runs on a parsed copy of the XML.
  The serialized XML is declared UTF-8, because it is sent as UTF-8. The XML tab refuses malformed
  XML before any edit runs. **Save draft**, **Publish** and leaving the designer first apply a
  well-formed edit of the XML tab as **Apply** does; a malformed one shows the tab with its error and
  stops **Save draft** and **Publish**, and closing the tab with an unapplied edit asks first. An edit
  records the document it started from. While the diagram differs from that document (after a canvas
  edit, an undo, a redo or an import) the edit is stale and only **Apply** applies it: **Save draft**
  and **Publish** show it in the tab with a message that the diagram changed after it, and leaving
  keeps the diagram and says the edit was not saved. An undo back to that document makes the edit
  fresh again. A process rename rewrites a well-formed edit and the document it started from as it
  rewrites the history, so a rename alone does not make it stale. An edit that does not parse keeps
  the document it started from, so once fixed it is stale.
- Every save stores the step of the history the user is on as the save runs, read from the history
  itself rather than from the last render, so an undo whose link change lands between a request and
  its turn in the save queue never brings back the document from before it. Two saves store another
  document: an undo, redo or import that changes links first stores the step it moves to, and leaving
  with a fresh, well-formed edit in the XML tab stores that edit. Every edit is likewise made on the
  step the history holds as the edit runs.
- The palette covers the spec's section 5. Every other element in a file is kept, drawn, selectable,
  movable, renamable and deletable. Import converts nothing.
- `useDraftAutosave` saves 1,000 ms after the last edit, on **Save draft**, and on `pagehide` through a
  `keepalive` request. A 412 or 428 opens a dialog that reloads the process. Every request that
  writes the draft or its links runs in its save queue, one at a time: draft saves, link changes,
  the entity edit of a rename and a publish. Once a save meets a newer draft, or a publish is refused
  because someone saved one, none of them is sent again, and an explicit save or a rename reopens the
  dialog. An edit of a field the draft does not hold (owners, domains, category) patches the entity
  directly, and a newer draft does not stop it, because it cannot overwrite that draft.
- Edits to display name, description and name are mirrored into the draft as the process's `name`,
  `documentation` and `id`, with every reference to the id updated. The renamed draft is saved
  first and the entity edited only once the draft holds it, so a newer draft refuses the rename
  before the entity takes it. The mirror then rewrites every step of the undo history and adds none,
  so undo and redo never put the old values back. When the entity refuses the edit, the draft is
  saved back as it was. A new name moves the page to the process's new address only while that
  process is still on screen, so a rename that lands after the user left does not bring them back.
- **Publish** shows for the users `useCanPublish` admits. The server decides.
- The asset panel links an element with the pickers its kind allows, from `linkTargets`.

### Import and export

- **Import** reads `.bpmn`, `.xml` and the JSON export, and refuses a file over 5 MiB before reading
  it. A preview counts what the file holds, with elements the palette cannot create shown as kept but
  not editable. A file without BPMNDI gets a dagre layout, written into the document.
- An import into a new process creates the entity, saves the file as its draft, and turns the
  `om:dataAsset` elements into link changes of at most 1,000 links. A request refused with 400 or 403
  is halved and sent again until the refused links are found, within 100 extra requests per change;
  past that, or after any other failure, the assets left are reported as not linked. The new draft gets
  the `om:owner` the file names when a user or a Group team has that name, beside the importer;
  another owner is reported as not set, and the import goes on. An import into an
  open process is one undo step: it saves the file as the draft, then replaces the old links with the
  imported ones. A save of the file that fails for another reason changes nothing and leaves the
  dialog open. A file picked on the empty state of a process with nothing saved opens the import over
  a blank diagram that is not saved; Cancel, or a save of the file that fails, returns to the empty
  state. Wherever the import started, a save refused because someone else saved first (412 or 428)
  closes the dialog and leaves an ordinary designer that shows the file as an unsaved step, under the
  conflict dialog, which offers to reload onto their draft or download the file. Leaving it then says
  the edits were not saved, closing the tab asks first, and a later **Import** that is cancelled keeps
  the file on screen. The dialog cannot be cancelled while its import is being applied. **Duplicate** copies the links the same way.
- **Duplicate** copies the draft when the caller may read it, else the published document, into a new
  process whose display name is "<name> (copy)".
- **Export** writes `.bpmn`, the Business process JSON (fields, steps, flows, links and the whole
  document), `.svg`, or copies the XML. It works from the loaded state in the browser and writes only
  links the user may view.

### The asset widget

The **Used in business processes** widget (`ProcessesWidget`) reads
`GET /v1/businessProcesses/linkedTo/{entityType}/{id}` and lists each published process with the
steps that use the asset and how they use it. It is registered on the table, topic, pipeline,
dashboard, dashboard data model, container, search index, API endpoint, ML model, stored procedure,
file, spreadsheet and worksheet pages.

### MCP

`get_business_process` is read-only and reads only what was published
(ADR:2026-11-09-agents-only-read-published-business-processes).

| Parameter | Default | Meaning |
|---|---|---|
| `fqn` | Required | The process to read. Its FQN is its name |
| `format` | `outline` | `outline` returns processes, lanes and steps with links resolved. `bpmn` returns the XML |
| `processId` | None | Keeps one process of a collaboration |
| `focus` | None | An element id, or the FQN of a linked asset, team or user. Keeps the steps within `hops` flows of it |
| `hops` | 2 | Flow distance kept around `focus`, 0 to 50 |
| `includeDocumentation` | `true` | Each step's documentation, cut to 500 characters |

A step carries its kind, name, lane, `performer` and `targetTime` when set, the assets it `reads`,
`writes` or `runs`, the process it `calls`, and `next` with conditions. Linked entities are written
`entityType:fqn`. Links to entities the caller can't view are left out and counted in `hiddenLinks`.
An outline over the response cap becomes the process list with step counts and `truncated: true`.
With `format=bpmn` the tool returns the XML whole or an error. It never cuts XML. Escaped as JSON,
four of the 15 reference files exceed the default cap of 100,000 characters (Appendix A.1).

The other MCP changes:

- `get_entity_details` takes `include: ["processes"]` and lists up to 25 published processes that use
  the asset, filtered by view permission, within a quarter of the response budget.
- `create_entity` refuses `businessProcess`, and `patch_entity` refuses `/document`, `/draft` and
  `/publicationStatus` of a business process.
- The server adds no MCP resources.

This outline is illustrative. It is not from the corpus.

```json
{
	"fqn": "order_to_cash",
	"document": {"sha256": "9f2c41d0", "sizeBytes": 48213, "revision": 3, "exporter": "Camunda Modeler", "hasDiagram": true},
	"processes": [{
		"id": "order_to_cash",
		"name": "Order to cash",
		"lanes": [{"id": "Lane_sales", "name": "Sales", "performedBy": ["team:Sales"]}],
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

### Search, RDF, lineage, feed and approval

- **Search.** `business_process_search_index` is in the `all` alias, with mappings in all five
  languages. Its document carries `publicationStatus`, `published`, `revision`, `stepCount`,
  `processCategory`, `lastEditedAt` and `lastEditedBy` (the later of the last entity update and the
  last draft save). It excludes `document` and `draft`. Every draft save, link edit and publish
  refreshes it. The list page reads it. It holds no linked-entity names, because MCP search returns
  any source field an agent asks for. The proposal's `stepNames`, `laneNames` and
  `documentationText` fields were not built.
- **RDF.** `document`, `draft` and `publicationStatus` are excluded from a business process's
  projection and its JSON-LD export, and `om:BusinessProcess` is a class in
  `openmetadata.ttl`. Link rows are excluded from both projection paths
  (`RdfRelationshipScope.isBusinessProcessLink`), because RDF maps `uses` to `prov:used`, which is
  false for a write. The proposal projected them.
- **Lineage.** Nothing changes. Processes are not lineage nodes in v1, and the asset widget is the
  reverse lookup (ADR:2026-11-09-business-processes-are-not-lineage-graph-nodes-in-v1).
- **Feed and approval.** `businessProcess` is not in `Entity.supportsFeed`, and no approval workflow
  gates `document`. Publish is the approval step.

### Business processes don't run

Nothing in this design deploys, schedules, or runs a business process, and no user BPMN reaches
Flowable. A `serviceTask` can name a Java class in `flowable:class`, and a `scriptTask` carries code.
Governance workflows avoid both today because they generate their BPMN from JSON
(`WorkflowHandler.java:475` at the baseline). Flowable's converter can't serve as the reader either.
Its round trip of the corpus dropped every data object reference, performer, and I/O specification.
With `validateSchema=true` and `enableSafeBpmnXml=false` it also fetched a DTD and external entities
over HTTP (Appendix A.3). The reader never calls that converter.

## How it was built

The proposal's six phases became these commits.

| Commit | Ships |
|---|---|
| `04866bd22a6` | `BpmnDocumentReader`, the graph, and tests on the 15 MIWG models and the hostile documents |
| `50dc49dd834` | The reactflow canvas and the gallery script |
| `77b19ea850b`, `2d9f852f377`, `7d3a44e6612` | The `processModel` entity and its first pages and editor, since renamed |
| `73669399f23` | `ViewPermissionFilter.hiddenIds`, shared with `EntityResource`, and link rows kept out of RDF |
| `f50dd0f232f` | The rename to `businessProcess` and the lifecycle contract in the schemas |
| `504c78bcdba` | Draft, publish, staged links, the validator, the lock, the om namespace, search fields, the SDK |
| `1ba8b15eaf4` | The validator exemptions |
| `b103e15ffd6` to `ca4c0d78b5e` | The designer, list, import, export, templates, asset widget and autosave |
| `b4dd7b245a4` | `get_business_process`, `include: ["processes"]`, and the create and patch refusals |

## Risks

| Risk | Basis | Mitigation |
|---|---|---|
| The in-house canvas draws some BPMN wrongly | On 2026-11-09 the gallery lacked the envelope on a message flow with a visible message and a group's category label, and long task labels can overlap the task icon | `render_gallery.mjs` compares every model with its reference image |
| A publish and a generic entity update deadlock | A publish locks the entity row, then the version-history row, and a generic update takes them the other way | `DeadlockRetry` replays the loser, at most 4 attempts. `aPublishThatMeetsADeadlock_isReplayedAndPublishesOnce` |
| A later reader rejects a stored document | `VERSION` changes the rules for every stored document | Bump `VERSION` and decide what happens to stored documents in the same change |
| Vendor extensions make files large | Extensions are 81% of C.8.0's bytes, 45% of C.1.0's, and 44% of C.3.0's | The 5 MiB cap with a 413 that names the limit. Extensions stay in the document and out of the graph |
| RDF has no process links | The rows are excluded because `prov:used` is false for a write | Separate read and write relationships would fix it at the cost of a second row per entity |
| Published documents accumulate | Each distinct published document is a row of up to about 6.7 MiB | Open question 3 |

## Open questions

1. Should the lineage view offer process steps as an optional layer, and should **Used in business
   processes** appear in impact analysis (spec section 10, question 4)?
2. Should agents draft processes for a person to publish? That needs the open question of
   ADR:2026-10-22-agent-glossary-proposals-are-decided-through-the-approval-workflow settled first.
3. Should old published documents be pruned? A process that publishes a changed document every day for
   a year keeps 365 content rows, about 23 MB at the corpus median of 48,346 bytes.
4. The spec's own open questions on lanes as teams or roles, links to glossary terms and KPIs, pools
   in v1 and process hierarchy stay open.

## Decision records

- ADR:2026-11-09-business-process-documents-live-in-entity-extension-rows-by-content-hash
- ADR:2026-11-09-the-bpmn-reader-refuses-dtds-and-caps-a-document-at-5-mib
- ADR:2026-11-09-business-process-links-are-staged-uses-rows-filtered-per-caller
- ADR:2026-11-09-business-process-publication-status-is-derived-and-draft-reads-need-editall
- ADR:2026-11-09-business-processes-are-published-by-admins-owners-and-domain-owners
- ADR:2026-11-09-the-process-designer-is-an-in-house-canvas-over-the-bpmn-dom
- ADR:2026-11-09-agents-only-read-published-business-processes
- ADR:2026-11-09-business-processes-are-not-lineage-graph-nodes-in-v1
- ADR:2026-11-09-business-process-writers-lock-the-entity-row-first
- ADR:2026-11-09-business-process-sub-resource-paths-take-only-a-uuid
- ADR:2026-11-09-bpmn-elements-that-start-or-end-without-a-flow-are-not-flagged

The proposal's slugs `process-document-writes-require-if-match` and
`user-bpmn-never-reaches-the-workflow-engine` were not written. The first is part of the lock record.
The second is the section [Business processes don't run](#business-processes-dont-run), which no code
path contradicts.

## Appendix A. Prototype evidence

These measurements were taken on prototypes before the code existed, and they keep the prototype's
settings. Where the shipped code differs, a note says so. The scripts and the commands that produced
each table are in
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

`ReaderProbe` streams each document through Woodstox with the prototype's settings: 10,000 elements and
2 MiB. The shipped reader allows 50,000 elements and 5 MiB ([The reader](#the-reader)). It builds the id map and checks references, but it doesn't build the
graph. Each timing is the median or 90th percentile of 500 runs after 500 warmup runs, on an Apple M4
Max with Java 21. All 15 reference models parse with no missing reference. These are the three largest.

| File | Bytes | Elements | Median | 90th percentile |
|---|---:|---:|---:|---:|
| C.5.0 | 111,539 | 888 | 0.22 ms | 0.24 ms |
| B.2.0 | 139,196 | 1,302 | 0.27 ms | 0.29 ms |
| C.8.0 | 241,483 | 2,430 | 0.48 ms | 0.50 ms |

A second run, from the README in a fresh directory, gave 0.47 ms and 0.51 ms for C.8.0.

`payloads.py` writes the 11 hostile documents. The probe rejected each one, and the listener received
no request for a payload path. The shipped reader names the same failures with codes, and
`BpmnDocumentReaderTest.hostileDocumentsAreRejectedWithoutAnyConnection` checks documents of the same kinds
against a local listener and counts no connection: `dtd-not-allowed` for the five DTD documents,
`processing-instruction-not-allowed`, `limit-exceeded` for `deep` and `many`, `duplicate-linkable-id`,
`root-not-bpmn-definitions`, and `document-too-large` past 5 MiB.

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
- Business Process Designer spec v0.1 and its clickable prototype, from the user, received 2026-11-09
