# MCP lineage filters judge an edge by the asset it leads to

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `LineageEdgeFilterTest`,
  `McpIntegrationIT.lineageServicesFilterKeepsTheEdgeIntoTheServicePastADroppedHop`,
  `McpIntegrationIT.lineageFilterKeepsTheEdgePastADroppedHopForANonAdmin`,
  `McpIntegrationIT.columnLineageCountsUnmappedEdgesBeforeTheFilters`
- **Related:** #32487, #34375, ADR:2026-12-08-lineage-authorizes-up-to-10000-nodes-per-request,
  ADR:2026-12-10-lineage-graph-filters-apply-before-the-page-is-cut

## Context

`get_entity_lineage` returns every edge within the requested depth. Questions like "which tables
consume this column" or "what depends on this outside the dashboards" had to page through every
edge and drop the unwanted ones in the client. A filter needs a rule for which end of an edge it
reads, and for where it runs relative to authorization and paging.

## Decision

`entityTypes`, `excludeEntityTypes`, `services` and `owners` judge each edge by the asset it leads
to: the target of a downstream edge, the source of an upstream one. The asset an edge starts from
is not checked, so excluding a hop keeps the edges past it. Types and names match regardless of
case; a service is the first FQN segment; an owner is any user or team in the asset's owners as
get_entity_details returns them, inherited owners included, with no team-membership expansion,
matched by its name; the owned asset is matched by type and FQN, since an FQN repeats across types
(a Superset chart and dashboard). An unknown entity type is an error naming it.
Only the type lists are split on commas; a service or team name may contain one, so a lone string
is one name. With `column`,
`columnUnmappedEdges` is counted before the filters, and a filtered call says so: judging unmapped
ends would mean authorizing nodes outside the column's graph past the node ceiling, or else letting
the count reveal assets the caller cannot view.

The filter runs on the slim graph after the permission filter and before paging. `filteredEdges`
is returned whenever a filter is set, including 0.

## Consequences

Filtering before the permission filter would make a non-admin lose everything past an excluded
hop, because that filter keeps only what stays connected to the root. The cost of filtering after
it is that the 10,000-node authorization limit is spent on the unfiltered graph. Paging after the
filter keeps `nextCursor` stable and makes `totalEdges` count the kept edges. Owners are read only
for nodes the caller can already see, so an owner filter never reveals whether a user or team
exists elsewhere. Reading inherited owners means a bulk entity read of the graph's nodes, in
chunks of 500, on calls that set `owners`, repeated on every page. A kept edge can start at an
asset of an excluded type; a client that wants only table-to-table edges filters the near end
itself. The UI's lineage filters keep every route from the root to a match
(ADR:2026-12-10-lineage-graph-filters-apply-before-the-page-is-cut); this tool keeps only the edge
into it, since an agent asking which tables consume a column wants the matches, and each kept edge
names where it comes from.
