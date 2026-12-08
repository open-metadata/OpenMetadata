# Documents link data assets through relatedEntities, stored as asset RELATED_TO document

- **Status:** Accepted
- **Revisions:** v1 2026-12-07 (initial); v2 2026-12-07 (allow-listed types, unknown assets 404,
  links kept out of search); v3 2026-12-08 (link endpoints write one edge per asset, unversioned;
  listing condition scoped to the Documents filter)
- **Deciders:** Karan Hotchandani
- **Guard:** `ContextFileIT` (`testRelatedEntitiesLinkAFileToAnAsset`,
  `testAnAssetListsOnlyTheLinkedFilesTheCallerMaySee`,
  `testRelatedEntitiesEndpointsAddAndRemoveIdempotently`,
  `testConcurrentLinkAndUnlinkCallsKeepEveryChange`, `testRelatedEntitiesRejectAUser`,
  `testRelatedEntitiesRejectKnowledgeEntities`, `testRelatedEntitiesRefuseAnAssetThatDoesNotExist`,
  `testRelatedEntitiesEndpointsNeedEditAllOnTheFile`,
  `testALinkToAnAssetTheCallerMayNotViewIsHiddenAndKept`,
  `testTheSearchDocumentNeverNamesTheLinkedAssets`,
  `testLinkingKeepsTheSearchDocumentsGovernanceFields`), `ContextFileRepositoryTest`,
  `ContextFileIndexTest.theIndexedDocumentNeverNamesTheLinkedAssets`,
  `ListFilterTest.relatedEntityIdKeepsOnlyFilesLinkedToThatAsset`,
  `ListFilterTest.relatedEntityIdFiltersNoListingButTheDocumentsOne`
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
- **Only data assets, by allow-list.** `ContextFileRepository.LINKABLE_ASSET_TYPES` names the types
  a file can be about: the members of the search `dataAsset` alias in `indexMapping.json`, less the
  knowledge and governance types it also holds (`page`, `glossaryTerm`, `tag`, `dataProduct`) and
  `tableColumn`, which is not an entity. `ContextFileRepositoryTest` pins the list to the alias. Any
  other type (a user, team, domain, folder, article, memory, query, test case, service, another
  file, …) is refused with 400. An allow-list, because the shared picker searches every index: a
  deny-list would store whatever it forgot to name as a "data asset".
- **Unknown assets are a 404.** A PATCH or `PUT …/relatedEntities` naming an asset that does not
  exist, or is deleted, answers 404 and links nothing, rather than dropping the reference and
  answering 200. `DELETE …/relatedEntities` stays idempotent: an asset that is not linked, including
  one that no longer exists, changes nothing and answers 200. A soft-deleted asset's link is not
  read, so it cannot be removed either, and comes back if the asset is restored; a hard delete drops
  the edge with the asset.
- **Listing.** `GET /v1/contextCenter/drive/files?relatedEntityId=<asset id>` lists the files linked
  to that asset, on the default cursor listing and on `orderBy`, under the same visibility filter
  and visible total as every other listing. The parameter is not `entityId`, because a listing with
  `entityId` authorizes against that entity as its parent. The condition lives on the Documents
  listing's own filter (`ContextFileRepository.ContextFileListFilter`), not the shared `ListFilter`,
  so another listing given `relatedEntityId` is not filtered on document links.
- **Linking from the asset.** `PUT` and `DELETE /v1/contextCenter/drive/files/{id}/relatedEntities`
  take a list of asset references and add or remove them; an asset already linked, or not linked,
  changes nothing. They need `EditAll` on the file, as an article's usage endpoints need on the
  article, and a caller the file's sharing hides gets the same refusal as a read. Each inserts or
  deletes only the requested assets' edges, as an article's usage endpoints and a follow do, never
  a rewrite of the whole list: two calls on one file at once would otherwise both read the old
  list, and the later write would drop the earlier call's link. So, like a follow, a link records
  a change event and reindexes the file but is not a new version of it. A link to an asset the
  caller may not view is never touched. Both answer 200 with the file as the Documents list reads
  it. A PATCH of `relatedEntities` still replaces the whole list as a versioned edit.
- **Reading.** `relatedEntities` needs `ViewBasic`, like the other relationship fields, and lists
  only assets the caller may view.
- **Never from search.** The `contextFile` search document leaves `relatedEntities` out
  (`ContextFileIndex.getExcludedFields`): a hit would name every linked asset to anyone who may see
  the file, unfiltered. Links are read only through the REST API, which filters them per caller;
  "documents about this asset" is the `relatedEntityId` listing, not a search query.

## Consequences

- An asset's page can list its documents with one listing call, and the UI can link and unlink from
  either side.
- Deleting an asset or a file drops its edges with the rest of its relationships; nothing else
  cleans them up.
- The Documents list's field set grows by `relatedEntities`, so the Extract 200 and the link
  endpoints' 200 carry it too.
- No migration: the edges live in `entity_relationship`, and files without links read an empty list.
