# Documents link data assets through relatedEntities, stored as asset RELATED_TO document

- **Status:** Accepted
- **Revisions:** v1 2026-12-07 (initial)
- **Deciders:** Karan Hotchandani
- **Guard:** `ContextFileIT` (`testRelatedEntitiesLinkAFileToAnAsset`,
  `testAnAssetListsOnlyTheLinkedFilesTheCallerMaySee`,
  `testRelatedEntitiesEndpointsAddAndRemoveIdempotently`, `testRelatedEntitiesRejectAUser`),
  `ContextFileRepositoryTest`, `ListFilterTest.relatedEntityIdKeepsOnlyFilesLinkedToThatAsset`
- **Related:** open-metadata/openmetadata-collate#7952,
  ADR:2026-11-09-a-documents-owner-or-an-admin-starts-or-retries-its-extraction,
  ADR:2026-11-03-a-reference-list-names-only-entities-the-caller-may-view

## Context

Articles (`page`) can be linked to the data assets they describe and are listed on those assets'
pages. Context Center documents (`contextFile`) had no such link, so a document about a table could
not be found from the table.

## Decision

- **Field.** `ContextFile.relatedEntities` (an `entityReferenceList`) names the data assets a file is
  about. It is not on `CreateContextFile`: links are set by PATCH or by the endpoints below.
- **Storage.** One edge per asset, `asset --RELATED_TO--> contextFile`, never in the file's JSON.
  Not `HAS`, because a file's domains and data products are already `HAS` edges into it, and a
  reader that walks `HAS` would take a linked asset for a domain. The direction and relation are
  the ones Context Memory uses for its own `relatedEntities`.
- **Only data assets.** A reference to a user, team, domain, data product or another file is
  refused with 400: owners, domains and data products have their own fields.
- **Listing.** `GET /v1/contextCenter/drive/files?relatedEntityId=<asset id>` lists the files linked
  to that asset, on the default cursor listing and on `orderBy`, under the same visibility filter
  and visible total as every other listing. The parameter is not `entityId`, because a listing with
  `entityId` authorizes against that entity as its parent.
- **Linking from the asset.** `PUT` and `DELETE /v1/contextCenter/drive/files/{id}/relatedEntities`
  take a list of asset references and add or remove them; an asset already linked, or not linked,
  changes nothing. They need `EditAll` on the file, as an article's usage endpoints need on the
  article, and a caller the file's sharing hides gets the same refusal as a read. They apply the
  change as a PATCH of `relatedEntities`, so it is versioned, evented and reindexed, and a link to
  an asset the caller may not view is kept. Both answer 200 with the file as the Documents list
  reads it.
- **Reading.** `relatedEntities` needs `ViewBasic`, like the other relationship fields, and lists
  only assets the caller may view.

## Consequences

- An asset's page can list its documents with one listing call, and the UI can link and unlink from
  either side.
- Deleting an asset or a file drops its edges with the rest of its relationships; nothing else
  cleans them up.
- The Documents list's field set grows by `relatedEntities`, so the Extract 200 and the link
  endpoints' 200 carry it too.
- No migration: the edges live in `entity_relationship`, and files without links read an empty list.
