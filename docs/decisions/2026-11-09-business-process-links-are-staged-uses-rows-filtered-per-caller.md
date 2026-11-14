# Business process links are USES rows staged with the draft and filtered per caller, never stored in the XML

- **Status:** Accepted
- **Revisions:** v1 2026-11-09 (initial) · v2 2026-11-13 (activities link the same asset types as data elements)
- **Deciders:** Harsha. Harsha chose EditLineage on the linked entity as the right a link needs. Keeping links out of the stored XML, staging them with the draft and the per-caller filter are defaults chosen to meet the Business Process Designer spec v0.1 section 7 ("Restricted asset"). Harsha did not make those calls.
- **Guard:** `BusinessProcessLinksIT` (all cases, including `withoutEditLineageOnTheLinkedEntity_403`, `aLinkToATableTheCallerCannotView_isOnlyCounted`, `aRemovedLink_staysPublicUntilThePublish`), `BusinessProcessDraftIT.aDocumentThatCarriesLinks_400`, `ElementLinksTest`, `BpmnDocumentReaderTest.linkAllowlistFollowsTheDesignTable`, `RdfRestorePlannerTest.aBusinessProcessLinkIsNotRestoredAsAnEdgeWhileOtherUsesRowsAre`
- **Related:** ADR:2026-11-03-a-reference-list-names-only-entities-the-caller-may-view, ADR:2026-11-09-business-process-publication-status-is-derived-and-draft-reads-need-editall, ADR:2026-11-09-business-processes-are-not-lineage-graph-nodes-in-v1, ADR:2026-11-09-business-process-writers-lock-the-entity-row-first

## Context
A link ties a diagram element to a catalog entity: a data store to a table, a lane to a team, a call
activity to another business process. A link names its entity, and a viewer of the process may not
be allowed to view that entity. The spec shows such a link as "Restricted asset". A fully qualified
name inside the stored XML would reach every viewer of the file, every version row and every change
event. The spec also says viewers keep seeing the last published version until the next publish
(AC-12.3), so a link edit cannot be public at once.

## Decision
- One `entity_relationship` row per linked entity: `businessProcess --USES--> target`,
  `relationType` `''`. Its `json` is `{"draft": [...], "elementIds": [...], "steps": [...],
  "stepCount": n}`. `draft` is the staged set of element ids, `elementIds` the published set, and
  `steps` the published steps that use the entity (at most 25, each `{id, name, access}`) with their
  total. A row empty on both sides is deleted.
- `PATCH /v1/businessProcesses/{id}/links` takes `{add, remove}` and changes only `draft`. It is a
  delta and idempotent, needs no `If-Match`, bumps no version and records no change event. It sets
  `draft.linksChanged` when the staged and published sets differ. It needs `EditAll` on the process
  and `EditLineage` on every entity it names, the right a lineage edge to that entity needs.
- An add must name an element of the draft whose kind may link to that entity type (`BpmnKind`):
  every task kind, every sub-process kind (`subProcess`, `transaction`, `adHocSubProcess`), data
  stores, data objects and their references link to `table`, `topic`, `pipeline`, `dashboard`,
  `container`, `searchIndex`, `dashboardDataModel`, `apiEndpoint`, `mlmodel`, `storedProcedure`,
  `file`, `spreadsheet` or `worksheet`. A `callActivity` links to `businessProcess`, and a lane or
  participant to `team` or `user`.
  Otherwise 400. An unknown or soft-deleted entity is 404. A removal is never checked against the
  draft, so a link whose element is gone can be removed. A process with neither a draft nor a
  published document takes no link (400).
- Publish copies `draft` to `elementIds` and recomputes `steps` from the published graph. A link on
  a data reference counts the steps of the store or object its `dataStoreRef` or `dataObjectRef`
  names.
- `GET .../links?scope=published` (default, `ViewBasic`) or `scope=draft` (`EditAll`) returns links
  to entities the caller may view, checked once per entity type through
  `ViewPermissionFilter.hiddenIds`. Any other link is only counted, per element, in `restricted`
  and in `hiddenLinks`, with no id, name or type. A link carries `dangling: true` when its element is
  not in the document and `deleted: true` when its entity is soft-deleted.
- A document that holds `om:dataAsset` is refused with `om-links-in-document`. An export writes one
  `om:dataAsset` per link the exporter may view, and an import turns them back into a links `PATCH`.
- RDF projects none of these rows. `RdfRelationshipScope.isBusinessProcessLink` excludes them from
  both projection paths, because RDF maps `uses` to `prov:used`, which is false for a write.

## Consequences
The `uses` readers already name the far-side type or start from a type a process cannot link to:
`relationship_readers.py` lists 36 `USES` statements at `b4dd7b245a4`, the 31 of the baseline, one in
`RdfRelationshipScope` and four in `BusinessProcessStore`. Teams and users are linked with `uses`, not
`assignedTo`, so one reader and one writer cover every link. An asset page lists processes from the row json and never parses a document. Separate read and
write relationships would fix the RDF meaning at the cost of a second row per entity.

## Amendment

v2, 2026-11-13. Tasks linked only `pipeline`, `apiEndpoint`, `storedProcedure` and `mlmodel`, and a
sub-process linked nothing. Spec AC-7.1 says activities, data objects and data stores share one
picker over tables, topics, pipelines and dashboards, and the prototype links tables to user,
service and receive tasks. Harsha asked for the designer to follow the spec and prototype exactly,
so every activity, each sub-process kind included, now takes the data elements' set plus
`pipeline`.
The union of linkable types is unchanged, so the asset pages that list processes are the same.
