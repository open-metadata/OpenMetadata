# Search hits name only the lineage the caller can view

- **Status:** Accepted
- **Revisions:** v1 2026-12-11 (initial); v2 2026-12-14 (aggregate top hits, source URL lookup)
- **Deciders:** Search and lineage maintainers
- **Guard:** `SearchHitLineageVisibilityIT`, `SearchHitLineageFilterTest`,
  `UpstreamLineageEntriesTest`, `SearchLineagePermissionFilterTest`, `SearchLineageNodeSqlTest`
- **Related:** open-metadata/OpenMetadata#39790,
  ADR:2026-10-30-search-lineage-returns-only-assets-the-caller-can-view

## Context
A search document carries `upstreamLineage`: one entry per incoming edge, with the upstream asset,
an optional pipeline or stored procedure (stored as that whole entity) and the column mappings. The
edges' SQL is stored once per document in `lineageSqlQueries`, and each entry names its query by
`sqlQueryKey`. When Search enforcement filters a caller's reads, the search query decides which
documents are hits, but each hit's entries describe other assets. The search-lineage endpoints already decided
those entries per caller (`SearchLineagePermissionFilter`); the ordinary search responses did not.

## Decision
- One rule, `UpstreamLineageEntries`, decides `upstreamLineage` entries wherever a response returns
  them, lineage nodes and search hits alike:
  - an entry stays only when the caller may `VIEW_BASIC` its upstream asset, and goes with its column
    mappings and SQL; an entry whose upstream asset cannot be identified goes too;
  - a kept entry keeps its pipeline or stored procedure only when the caller may view it; otherwise
    the reference goes with its `pipelineEntityType` and its `docId`, which is built from the
    pipeline's type and id. The pipeline's type is read from `pipelineEntityType`;
  - the document keeps a query in `lineageSqlQueries` only while a kept entry names it. A document
    whose entries are not in the response (excluded by a source filter) keeps none.
- `SearchHitLineageFilter` applies the rule to search responses: `GET` and `POST /v1/search/query`,
  `/v1/search/nlq/query`, `/v1/search/fieldQuery`, `/v1/search/sourceUrl`, `GET` and
  `POST /v1/search/aggregate` and `POST /v1/lineage/aggregate` (whose buckets return documents as
  top hits), and MCP `search_metadata` when `upstreamLineage` or `lineageSqlQueries` is requested. It covers hits,
  inner hits and aggregation hits. The search-lineage endpoints apply the same rule to their nodes:
  graphs, filtered pages (decided on the page or on the walk from the root), entity-count pages and
  the data-quality lineage.
- It applies only when the caller's search reads are filtered: a non-admin, bots included, under an
  `ENFORCED` Search decision. On the query routes and MCP the decision is captured once per request
  and decides both the query and the lineage; NLQ, `fieldQuery`, `sourceUrl` and the aggregate
  routes capture it just before their read. Admins and callers under `NOT_ENFORCED` get the entries as stored.
- The decision is one batched `ViewPermissionFilter` call per response, under the same 1000-reference
  ceiling as search lineage, past which references are hidden unchecked.

## Consequences
A filtered caller's search response that carries lineage costs one batched authorization per
referenced asset type; a response without it is not parsed. A hit whose upstream assets are
hidden reports fewer upstream entries, so the UI's upstream count follows the caller's view.
`tempLineageTables` names temporary tables by name only and is not decided here.
