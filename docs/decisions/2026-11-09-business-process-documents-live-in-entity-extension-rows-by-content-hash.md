# A business process keeps its BPMN documents in entity_extension rows by content hash, never in its entity row

- **Status:** Accepted
- **Revisions:** v1 2026-11-09 (initial)
- **Deciders:** Harsha. The storage layout is a default chosen during implementation and reported for review. Harsha did not make this call.
- **Guard:** `BusinessProcessLinksIT.aHardDelete_removesTheDocumentsTheDraftAndTheLinks`, `BusinessProcessPublishIT.aMetadataEdit_keepsThePublishedDocument`, `BusinessProcessResourceIT.put_rejectsClientDocument`, `BusinessProcessResourceIT.patch_clientCannotSetDraftOrPublicationStatus`, `BusinessProcessListIT.aPage_readsItsDocumentsAndDraftsInTwoStatements`
- **Related:** `docs/plans/2026-11-09-bpmn-process-models-design.md`, ADR:2026-10-30-context-file-metadata-edits-preserve-content, ADR:2026-11-09-business-process-writers-lock-the-entity-row-first, ADR:2026-11-09-the-bpmn-reader-refuses-dtds-and-caps-a-document-at-5-mib

## Context
A BPMN document can be 5 MiB (ADR:2026-11-09-the-bpmn-reader-refuses-dtds-and-caps-a-document-at-5-mib).
An entity field would be copied three times on every edit. `storeVersions` writes the previous
entity JSON to a version row, `recordChange` records a changed string whole, and every change event
carries the full entity. One edit to the largest MIWG reference model, 241,483 bytes, would put the
old XML in a version row and both versions in the change description and the change event. Hiding
the field from history avoids the copies but loses every past document. A blind entity `PUT` or
`PATCH` could also write back a stale document. Object storage is off by default
(`objectStorage.enabled` is `${ASSET_UPLOADER_ENABLE:-false}` in `conf/openmetadata.yaml`), so an install with the default setting
could not store a process there.

## Decision
`BusinessProcessStore` keeps five kinds of row beside the `business_process_entity` row, all keyed
by the entity id:

- `businessProcess.document.<sha256>` holds one published document as `{"base64": ...}`. A distinct
  document is stored once, and every version of the entity keeps its bytes.
- `businessProcess.currentDocument` holds the published `documentSummary`: `sha256`, `sizeBytes`,
  `encoding`, `exporter`, `exporterVersion`, `hasDiagram`, `readerVersion`, `warningCount`, the first
  20 `warnings`, `revision`, `stepCount` and `changes`. Text from the document is cut to 300
  characters (`BusinessProcessDocuments.MAX_TEXT_CHARS`).
- `businessProcess.draft` holds the `draftSummary`: `sha256`, `sizeBytes`, `stepCount`, `savedAt`,
  `savedBy`, `linksChanged`.
- `businessProcess.draftDocument` holds the draft bytes as base64. Every save overwrites it. It is
  apart from the summary because a list page reads the summary of every row on the page, and one row
  with base64 would load up to 5 MiB per process.
- `entity_relationship` rows hold the links (ADR:2026-11-09-business-process-links-are-staged-uses-rows-filtered-per-caller).

The bytes are the bytes the client sent, base64-encoded. Six of the 15 MIWG reference models declare
ISO-8859-1, so text normalized to UTF-8 would no longer match the upload or its hash.

The entity fields `document`, `draft` and `publicationStatus` are projections. `fetchDocumentState`
fills them in at most two batched extension reads per page. `getFieldsStrippedFromStorageJson`
removes them before the entity row is written. The updater sets `document` from the
`currentDocument` row it reads inside the flush transaction, so a value from a client never moves
it. A consolidation that replays a stored version keeps that version's document. Each version row
holds the summary of its document, so `GET /v1/businessProcesses/{id}/document?version=` finds any
past document by its hash.

A hard delete removes every extension and relationship row of the entity. A soft delete keeps them.

## Consequences
A metadata edit copies only the small entity JSON into history, and search, RDF and the version
readers never load XML. Published documents accumulate. A process that publishes a changed document
every day for a year keeps 365 content rows. At the MIWG corpus median of 48,346 bytes that is about
23 MB with the base64 overhead of one third. The 5 MiB cap bounds it at about 2.4 GiB. Nothing prunes
the rows. Revisit when a measured install shows the growth matters, and then prune only content rows
that no version summary names.
