# OpenLineage three-part table names resolve only in the catalog they name

- **Status:** Accepted
- **Revisions:** v1 2026-12-11 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `OpenLineageEntityResolverTest#resolveDataset_threePartOutputInAnotherCatalog_createsItInsteadOfReusingTheInput`, `OpenLineageEntityResolverTest#resolveTable_threePartNameInAnotherCatalog_doesNotMatchByDatasourceOrSuffix`
- **Related:** #40448, ADR:2026-11-12-cross-database-lineage-wildcards-the-database-only-for-an-unnamed-database-in-cross-database-services (the same rule for query lineage in ingestion)

## Context
`OpenLineageEntityResolver` tries several lookups for a table dataset. Some of them ignore the
database segment: the namespace mapping's `<service>.%.%<schema>.<table>`, the datasource facet's
`<datasource>.%.<schema>.<table>`, and the bare `<schema>.<table>` suffix. For a
`catalog.schema.table` name such as a Trino dataset, a table with the same schema and name in
another catalog matched one of these. An output that did not exist yet then resolved to that
table, often the event's own input, so the event drew a self-referencing edge and
`autoCreateEntities` never created the output.

## Decision
When the dataset name has three or more parts, its database segment is part of the identity. The
resolver looks the table up only in that database; the catalog-blind lookups above run only for a
name without a database segment. A database taken from the namespace instead of the name, such as
a Glue catalog ID, does not count as named, so those datasets keep the suffix fallback.

## Consequences
Lineage no longer joins tables across catalogs because their schema and table names match. A
producer whose catalog segment differs from the database name ingested into OpenMetadata now
leaves the dataset unresolved, or creates it under the named catalog when auto-create is on, where
it used to match the ingested table. Revisit this only together with a way to map a producer's
catalog name to an OpenMetadata database.
