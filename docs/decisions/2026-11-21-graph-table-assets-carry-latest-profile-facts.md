# Table assets in a native graph page carry the facts of their latest stored profile

- **Status:** Accepted
- **Revisions:** v1 2026-11-21 (initial); v2 2026-11-21 (pages of a concept's bindings carry the same facts)
- **Deciders:** Ontology Studio team
- **Guard:** `TableProfileFactsTest`, `NativeOntologyDataGraphProfileIT`

## Context
A cluster asset in a native graph page named its table and column count, so a client that wanted a
table's size or the age of its profile made one profile request per table. A page holds up to 12
clusters of several assets each, and profile reads are guarded by `ViewDataProfile`, a narrower
right than viewing the table.

## Decision
Each table asset gains `rowCount`, `profiledAt` and `sampled`, read from the latest stored table
profile of every table on the page with one batched query. They are returned only for a table the
caller holds `ViewDataProfile` on; otherwise the table is returned without them. A table with no
stored profile has none of the three, so a missing profile is never reported as zero rows.
`rowCount` is returned only when the profile holds an exact non-negative whole number.

`sampled` describes the stored profile, not the table's current profiler settings: it is true when
the profile records a percentage below 100, or a row sample smaller than the table (or a row sample
on a profile with no row count). A profile that records no sample is not sampled. `rowCount` itself
is always measured on the whole table, whatever `sampled` says. `sampled` reads only
`profileSample` and `profileSampleType`, so a profile computed on a partition or a custom query
reports `false`. A row sample is compared with the stored row count as it is, whole number or not.

When one table has several latest profiles with the same timestamp, the one with the larger row
count wins (a missing count is smallest), then a sampled one over a whole one, so the result does
not depend on read order. Sampled wins the last tie because a sampled claim made when the server
cannot tell which profile is current only warns the client that the metrics may be partial.

Each table of a page of a concept's bindings carries the same three values (`rowCount`,
`profiledAt`, `sampled`) on its hydrated asset binding, under the same rules: the same stored-profile
reading, the same per-table `ViewDataProfile` check and the same tie rule. A page reads them with
the same single batched query, issued only when the page holds a table the caller may view the
profile of. They are filled on pages of the graph page endpoint only. The concept's own bindings
endpoint returns the same asset type and leaves the three fields absent, so its cost does not change.

## Consequences
One extra read per page, constant in the number of tables. A client tells "no profile" from "not
permitted" only by not needing to: both leave the three fields absent. Changing a table's profiler
settings does not alter `sampled` for profiles already stored.
