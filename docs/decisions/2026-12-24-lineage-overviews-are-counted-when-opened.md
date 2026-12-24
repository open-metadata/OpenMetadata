# Lineage overviews are counted when they are opened

- **Status:** Accepted
- **Revisions:** v1 2026-12-24 (initial)
- **Deciders:** Mohit Yadav
- **Guard:** `OverviewGroupingTest`, `LineageImpactIT`
- **Related:** ADR:2026-12-24-lineage-is-read-by-one-walker-over-the-tables

## Context

How services, domains and data products depend on each other was kept as stored totals, moved by
every lineage, domain and ownership write. The totals drifted and needed a command to rebuild them.

## Decision

- **`GET /v1/lineage/impact/overview/{by}` goes through every edge once and counts** by service,
  domain, data product or architecture layer. Nothing is stored, so nothing can drift.
- The service is the first part of the asset's name. A domain comes from the asset or the nearest
  container that has one, a data product from the asset, a layer from its tag or name pattern.
- An overview that takes over a second is reused for 5 minutes, and `refresh=true` counts again. A
  faster one is counted each time.
- It is for admins, because it covers assets anyone else may not see. The lineage map shows other
  people what they may see.
- `POST /v1/lineage/impact/counts` answers for up to 1,000 assets at once how many each is joined to
  directly, of those the caller may see. Rankings and coverage reports used to count the search list.

## Consequences

Memory grows with the number of assets, about 40 bytes each, and not with edges. The stored totals
stay until the release that removes the old rows, so going back needs no rebuild.
