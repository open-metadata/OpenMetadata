# Lineage is read by one walker over the lineage tables

- **Status:** Accepted
- **Revisions:** v1 2026-12-24 (initial)
- **Deciders:** Mohit Yadav
- **Guard:** `LineageArchitectureTest`, `LineageWalkerTest`, `PathFinderTest`, `LineageBisectorTest`,
  `LineageImpactIT`, `LineageFactsIT`
- **Related:** ADR:2026-12-24-lineage-is-stored-as-edge-facts-beside-the-relationship-row,
  ADR:2026-12-24-lineage-is-cached-by-hop-and-follows-a-change-log

## Context

Every lineage screen, count and export walked search documents on its own, hop by hop, and each one
decided for itself about depth, deleted assets, limits and what the caller may see. The answers
disagreed. Columns could only be followed on what the browser had already loaded.

## Decision

- **`LineageWalker` answers every walk.** It goes breadth-first and owns depth, limits and
  visibility. A `LineageEdgeStore` only says what is one hop away, so another store is one class.
- **An asset counts once, at its shallowest depth.** The counts above a graph, its pages and an
  export therefore add up to the same total.
- **A deleted or hidden asset ends the walk.** What lies behind it is left out, and the answer says
  how many assets were hidden. The depth counts the hops this caller can take, so an asset with a
  short way through a hidden one is as deep as its visible way is long. The counts of a pipeline no
  longer include an asset that is upstream
  only of the other end of an edge the pipeline runs.
- **A walk stops at 50,000 assets, 250,000 edges or 2 seconds,** and says which in `truncatedBy`. A
  timeout is never reported as "nothing found". All three are settings under `lineage`.
- **At most 4 requests hold a large walk at once,** half of them for bots. The others wait up to the
  time limit and then get what they have, marked `busy`. Large is over 5,000 assets or 25,000 edges.
- **`POST /v1/lineage/impact` takes one `LineageQuery`** for every option of an analysis: roots,
  columns, direction, the kind of change, filters, grouping, paging. The screen, its link, its CSV,
  an agent and a build send the same query, so they get the same answer.
- **A column is followed through its recorded mappings.** An edge that records none is not silently
  dropped: what lies behind it is `possiblyAffected`, unless the query asks to hide it or to treat it
  as affected. An edge that records mappings, but not for this column, gives `noRecordedUse`.
- **Lineage between services, domains and data products is walked the same way,** over edges counted
  from those of their assets (ADR:2026-12-24-lineage-overviews-are-counted-when-opened).
- **Data quality lineage and the root cause tool walk the tables upstream** and keep the ways that
  lead to an asset with a failing test. Search still says which assets have one.
- **What a caller may view is decided once per asset and question,** and only where a policy depends
  on the asset. Such a policy can read the tags of every column, so it is loaded for each asset the
  walk reaches: about 1.3 seconds per 1,000 tables of 50 columns for a rule on tags, 0.2 for one on
  owners. Everyone else is answered as fast as an admin.
- `GET /v1/lineage/{entity}/{id}` reads the tables too, so it shows every reason for an edge merged
  into one, as the graph does. `GET /v1/lineage/getLineageEdge/{fromId}/{toId}?fields=facts` lists
  what each source says about the edge.
- **One answer holds at most 500,000 column mappings.** An edge between two wide tables has
  thousands, so a request that would show more is refused, never cut short: a mapping that is left
  out looks like one that is missing.
- `lineage.readTables=false` returns the older endpoints to search. The impact endpoints have no
  other source and answer 503 then.

## Consequences

Search still finds and filters documents, but no longer decides what is connected. The older
endpoints keep their responses, and gain `truncatedBy` and `hiddenAssets`.
