# Non-admin root lineage scenes page dataAsset with band-specific source projection and a 64 MiB response budget

- **Status:** Accepted
- **Revisions:** v1 2026-12-28 (initial)
- **Deciders:** Lineage / Search Platform
- **Guard:** `LineageSceneLoaderTest`, `LineageSceneSearchTest`, `LineageSceneQueryTest`, `LineageSceneEdgesTest`, `LineageHydratorTest`, `UpstreamLineageEntriesTest`, `SearchRankingHelperTest`, `ElasticSearchSearchAfterFieldValueTest`, `OpenSearchSearchAfterFieldValueTest`, `NonAdminRootLineageSceneIT`, `SearchAfterNullSortIT`, `LineageResourceIT`
- **Related:** #40988, ADR:2026-11-03-lineage-edge-pipeline-is-restricted-and-view-authorized, ADR:2026-11-13-lineage-scene-edges-weigh-the-asset-edges-they-stand-for

## Context

When a non-admin requests an unfocused `GET /v1/lineage/scene`, `LineageSceneLoader` must build the
scene from individual `dataAsset` documents so per-entity authorization and domain pruning can run
before rolling nodes up to the requested lens (`service`, `domain`, or `dataProduct`). Previously,
this path called `repository.searchPlatformLineage(DATA_ASSET_SEARCH_ALIAS, ...)` in a single
`size(10000)` search with no `_source` projection and a `post_filter`. On large catalogs (e.g.,
5,623 lineage documents totaling 259 MB unfiltered), OpenSearch's `ApacheHttpClient5Transport`
rejected the response against its 100 MB (`104,857,600` byte) buffer limit with
`ContentTooLongException`, returning HTTP 500 before authorization ran.

`_source` excludes alone are insufficient (excluding `columns`, `schemaDefinition`, `customMetrics`,
and `embedding` still produced 168 MB), and even `_source` includes alone cannot prevent
`LineageBand.FIELD` (which requires `columns` and `upstreamLineage.columns`) or 10,000-asset
catalogs from exceeding 100 MB in one response. Moreover, AWS OpenSearch 7.10.2 does not support
Point-in-Time (PIT).

## Decision

Non-admin unfocused root lineage scenes fetch participants through `LineageSceneSearch` using
`SearchRepository.search(...)` (engine-neutral for Elasticsearch and OpenSearch) with the following
bounds and contracts:

1. **Band-specific `_source` includes** (`LineageSceneMapper.rootParticipantSourceFields`):
   - `LAYER`: `BASE_SOURCE_FIELDS` plus `upstreamLineage.{docUniqueId,fromEntity,assetEdges,source}`
     only (omits `upstreamLineage.docId`, which embeds `pipelineType:pipelineId`, because `LAYER`
     does not project or authorize edge pipelines; the `exists("upstreamLineage.docId")` filter
     still matches against the inverted index).
   - `ASSET`: `BASE_SOURCE_FIELDS` plus `LAYER` edge fields, `upstreamLineage.docId`, the 9
     `EntityReference` sub-fields of `upstreamLineage.pipeline.*` (never bare
     `upstreamLineage.pipeline`, which embeds the full pipeline/stored-procedure document),
     `upstreamLineage.pipelineEntityType`, `upstreamLineage.description`,
     `upstreamLineage.sqlQuery`, and `upstreamLineage.tempLineageTables`.
   - `FIELD`: `FIELD_BAND_SOURCE_FIELDS` plus `LAYER` edge fields, `upstreamLineage.docId`,
     `upstreamLineage.pipeline.*`, `upstreamLineage.pipelineEntityType`,
     `upstreamLineage.description`, `upstreamLineage.sqlQuery`, and `upstreamLineage.columns`.
2. **Deterministic `search_after` paging without PIT**: sort by `id.keyword` `asc` (mapped across
   all `dataAsset` indices; tiebroken by `name.keyword` with `FieldValue.NULL` preserved for
   missing values) with user shard `preference` and `bool.filter` (not `post_filter`).
3. **Bounded page sizes and adaptive overflow recovery**:
   - Initial participant page sizes: `500` (`LAYER`/`ASSET`) and `100` (`FIELD`).
   - Missing-root hydration batch sizes: `250` (`LAYER`/`ASSET`) and `50` (`FIELD`).
   - On `ContentTooLongException`, participant paging halves the page size and retries the same
     `search_after` cursor (re-throwing only at size `1`), and hydration splits the batch in half.
4. **Hard ceilings**: stop participant paging at `MAX_ROOT_PARTICIPANTS = 10_000` documents or
   `ROOT_PARTICIPANT_RESPONSE_BUDGET_BYTES = 48 MiB` cumulative UTF-8 response bytes, reserving at
   least `ROOT_HYDRATION_MIN_BUDGET_BYTES = 16 MiB` (up to `MAX_ROOT_RESPONSE_BYTES = 64 MiB` minus
   participant bytes read) for missing-root hydration so source-only upstream assets are still
   hydrated and their edges survive `LineageHydrator.pruneUnauthorizedLineage` even when participant
   paging hits its ceiling or retains an oversized first page. Always retain an already-fetched
   first page before checking the byte ceiling, mark the loaded scene `sampled = true`, and log the
   stop reason when stopping before corpus exhaustion (including `timed_out`, `_shards.failed > 0`,
   or missing/stuck cursor).
5. **Memory cleanup & edge pipeline authorization**: strip raw `upstreamLineage` from each
   participant node map immediately after extracting edges into `SearchLineageResult.upstreamEdges`.
   `LineageHydrator.pruneUnauthorizedLineage` authorizes both surviving edge pipeline references
   (via `UpstreamLineageEntries.edgePipeline`) and any raw node `upstreamLineage` entries present on
   focused scenes (via `UpstreamLineageEntries.addReferencesOf` / `retainViewable`) in one batch
   through `ViewPermissionFilter`, clearing `pipeline`, `pipelineEntityType`, and `docId` (which
   embeds `pipelineType:pipelineId`) on any denied or unresolvable pipeline while retaining the
   authorized asset edge.

## Consequences

- Non-admin unfocused `GET /v1/lineage/scene` succeeds with HTTP 200 across all 9 `(lens × band)`
  combinations on Elasticsearch and OpenSearch (including OpenSearch 7.10.2) without widening the
  HTTP client buffer limit.
- Very large `FIELD`-band catalogs may stop early at the 64 MiB response budget and return a
  partial scene with `sampled = true` and a server warning log.
- Raising or making the 64 MiB budget configurable requires either a schema addition in
  `openmetadata-spec` or replacing root aggregation with an authorization-aware materialized view.
