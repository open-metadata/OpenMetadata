# A business process's publicationStatus is derived from its draft and published document, and reading the draft needs EditAll

- **Status:** Accepted
- **Revisions:** v1 2026-11-09 (initial) · v2 2026-11-10 (what a viewer sees) · v3 2026-11-10 (every channel that carries the entity)
- **Deciders:** Harsha. The three statuses come from the Business Process Designer spec v0.1 (section 4, AC-12.2, AC-12.3), which Harsha set as the target. Deriving the status and gating draft reads on EditAll are defaults that follow the two ontology records below. Harsha did not make those calls.
- **Guard:** `BusinessProcessPublishIT.publicationStatus_followsTheDraftAndItsLinks`, `BusinessProcessPublishIT.publishingAnUnchangedDraft_changesNothing`, `BusinessProcessDraftIT.aViewer_readsWhatWasPublishedAndNotTheDraft`, `BusinessProcessDraftIT.draftSavesAndLinkEdits_recordNoChangeEventAndThePublishRecordsOne`, `BusinessProcessListIT.thePublishedFilter_listsAndCountsWhatHasAPublishedDocument`, `BusinessProcessResourceIT.patch_clientCannotSetDraftOrPublicationStatus`, `BusinessProcessDraftIT.noStoredChangeEvent_carriesTheDraftSummary`, `McpBusinessProcessIT.entityDetails_leaveTheDraftSummaryOutForACallerWithoutEditAll`, `ChangeEventMaskingTest.theDraftSummaryOfABusinessProcessLeavesItsEvent`, `JsonLdTranslatorTest.leavesTheDraftSummaryOfABusinessProcessOutOfTheDocument`
- **Related:** ADR:2026-10-21-ontology-definition-status-is-derived-from-releases, ADR:2026-11-03-ontology-working-draft-reads-require-edit-rights, ADR:2026-11-09-business-process-documents-live-in-entity-extension-rows-by-content-hash, ADR:2026-11-09-business-process-links-are-staged-uses-rows-filtered-per-caller

## Context
The designer autosaves a draft one second after the last edit (AC-12.1). A process is Draft,
Published or "Unpublished changes", and viewers see the last published version until the next
publish (AC-12.3). A stored status would be a second lifecycle that could disagree with the rows it
describes, which ADR:2026-10-21-ontology-definition-status-is-derived-from-releases already refuses
for ontologies. A draft holds content nobody approved, which
ADR:2026-11-03-ontology-working-draft-reads-require-edit-rights already gates on `EditAll`.

## Decision
- `publicationStatus` is read-only and never stored. `BusinessProcessDocuments.status` computes it on
  every read from the `currentDocument` and `draft` rows. It is `Draft` when no document was ever
  published. It is `Published` when one was, and the draft is absent, or has the published sha256
  with `linksChanged` false. Otherwise it is `UnpublishedChanges`. `ViewBasic` reads it.
- A draft save (`PUT /{id}/draft`) and a link edit (`PATCH /{id}/links`) bump no entity version and
  record no change event. A publish (`PUT /{id}/publish`) is one new version with one change event
  whose change names `document`. A publish of a draft that is already public is a 200 that writes
  nothing. A publish keeps the draft rows and clears `linksChanged`.
- `GET /{id}/draft` and `GET /{id}/links?scope=draft` need `EditAll`. A process that was published and
  has no saved draft answers `GET /{id}/draft` with its published document. Every other read
  (`GET /{id}`, `GET /{id}/document[?version]`, published links, `linkedTo`, MCP) serves published
  content with `ViewBasic`.
- `GET /v1/businessProcesses?published=true` lists processes with a `currentDocument` row, including
  those with unpublished changes. `published=false` lists the others. Totals are exact. The search
  document carries `publicationStatus`, `published`, `revision`, `stepCount`, `lastEditedAt` and
  `lastEditedBy`, and every draft save, link edit and publish refreshes it.

## Consequences
The status cannot drift from the rows, and no migration or backfill exists for it. A page of
processes costs two batched extension reads for the status. A viewer never reads the draft's content
or its summary through any endpoint, and sees only the derived facts the amendment lists. An owner who lacks `EditAll` would see only the published diagram, but the default
`OrganizationPolicy` grants owners every operation. The first publish invalidates the list count
cache, because only then does a process move between the two filtered lists.

## Amendment (v2, 2026-11-10): what a viewer sees of a draft
A caller without `EditAll` on the process gets no `draft` field. `GET /{id}`, `GET /name/{fqn}` and
the list leave it out when `fields` asks for it, and answer the rest, so asking for several fields
at once is not an error. A caller with `EditAll` gets it as before.

A viewer does see three facts that are derived from the draft, because the spec's list (FR-1) shows
status, steps and last update to everyone who can view:

- `publicationStatus`, including `UnpublishedChanges`.
- `lastEditedAt` and `lastEditedBy` in the search document. A draft save later than the entity's
  last update moves them, so they name the person who last saved the draft.
- `stepCount` in the search document. It is the published document's count when one exists, so a
  list row never counts steps a viewer cannot open. A process never published has no document, and
  its row shows the draft's count.

The search document carries no other draft field. `RdfPropertyMapper` keeps `draft` and
`publicationStatus` out of the graph, so a SPARQL reader sees none of this either.

## Amendment (v3, 2026-11-10): every channel that carries the entity
v2 held for the REST reads only. `get_entity_details` read the entity with every field and returned
the draft summary to any viewer, and the publish response put it on the stored change event, which
`GET /v1/events`, every alert and the audit log return without asking for `EditAll`.

- `BusinessProcessAccess.withDraftForEditors` is the one rule. `GET /{id}`, `GET /name/{fqn}`, the
  list, and every MCP tool that answers with an entity (`get_entity_details`, `patch_entity`,
  `create_entity`, through `CommonUtils.withVisibleEvidence`) apply it.
- `draftSummary` is marked `"mask": true`, so no stored change event and no entity version carries
  it, whichever write made the event
  (ADR:2026-10-26-masked-fields-stay-out-of-change-events-and-version-history). A draft save and a
  link edit record no event, and the entity row never stores the field.
- The RDF graph and the JSON-LD export of `GET /v1/rdf/entity/businessProcess/{id}` leave out
  `document`, `draft` and `publicationStatus`.

A viewer reads the summary through none of these. It reaches a caller in one place: the answer to
that caller's own draft save, link edit or publish, because the designer reads it there. A draft
save and a link edit need `EditAll`. A publish needs an admin, an owner or a domain owner, who may
lack `EditAll` and still gets the summary of the draft they published. The derived facts listed in
v2 stay visible to every viewer.
