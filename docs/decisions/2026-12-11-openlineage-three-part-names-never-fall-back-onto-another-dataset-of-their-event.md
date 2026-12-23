# OpenLineage three-part names never fall back onto another dataset of their event

- **Status:** Accepted
- **Revisions:** v1 2026-12-11 (initial) · v2 2026-12-22 (the database-blind lookups stay on by default and skip the event's other datasets; strict matching is opt-in) · v3 2026-12-23 (outputs are also kept off the tables of outputs listed after them; a match the guard did not change is cached)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `OpenLineageEntityResolverTest#resolveDataset_threePartOutputInAnotherCatalog_createsItInsteadOfReusingTheInput`, `OpenLineageEntityResolverTest#resolveDataset_catalogNamedUnlikeTheIngestedDatabase_stillMatchesByDefault`, `OpenLineageEntityResolverTest#resolveTable_threePartNameInAnotherCatalog_strictMode_doesNotMatchByDatasourceOrSuffix`, `OpenLineageMapperTest#mapRunEvent_outputIsResolvedAwayFromTablesOfDifferentlyNamedInputs`, `OpenLineageMapperTest#mapRunEvent_laterOutputIsResolvedAwayFromAnEarlierOutputsTable`, `OpenLineageMapperTest#mapRunEvent_outputThatLandedOnALaterOutputsTable_isResolvedAgainAwayFromIt`, `OpenLineageEntityResolverTest#mapRunEvent_missingOutputListedBeforeAnExistingOne_isCreatedNotMatchedToIt`
- **Related:** #40448, ADR:2026-11-12-cross-database-lineage-wildcards-the-database-only-for-an-unnamed-database-in-cross-database-services (the same rule for query lineage in ingestion)

## Context
`OpenLineageEntityResolver` tries several lookups for a table dataset. Some of them ignore the
database segment: the namespace mapping's `<service>.%.%<schema>.<table>`, the datasource facet's
`<datasource>.%.<schema>.<table>`, and the bare `<schema>.<table>` suffix. For a
`catalog.schema.table` name such as a Trino dataset, a table with the same schema and name in
another catalog matched one of these. An output that did not exist yet then resolved to the
event's own input, so the event drew a self-referencing edge and `autoCreateEntities` never
created the output.

The same lookups are also what lets a producer whose catalog is named differently from the
ingested database find its table: a Trino `hive` catalog over a metastore ingested as database
`default` resolves `hive.sales.orders` to `hive_svc.default.sales.orders` only through them. The
resolver cannot tell the two cases apart from the names alone.

## Decision
For a dataset name with three or more parts, a match from a lookup that ignores the database is
dropped when a differently named dataset of the same event resolved to that table: any of its
inputs, or any of its other outputs, in whatever order the event lists them. The output then
falls through, and is created in its named catalog when auto-create is on. A dataset with the
output's own name, and an exact match in the named database, are always kept.

Outputs are resolved in event order, so an output first only knows the outputs before it. Once
every output is resolved, one that shares its table with a later, differently named output is
resolved again with all of the event's tables known. A match is cached for later events unless
the guard turned a lookup away from one of these tables, because only then can it differ from
what the same lookup finds without the guard.

`openLineageSettings.restrictMatchToNamedDatabase` (default `false`) turns those lookups off for
three-part names altogether, so such a name resolves only in the database it names. A database
taken from the namespace instead of the name, such as a Glue catalog ID, does not count as named
in either mode.

## Consequences
By default an output no longer resolves across catalogs to a table that another dataset of its
event already stands for, and producers
whose catalog names differ from the ingested database keep resolving as before. A cross-event
case is not covered by default: writing `dev.sales.orders` before `dev` is ingested still
matches `prod.sales.orders` when it exists, as it did before. Deployments with several catalogs
that share schema and table names turn on strict matching, and then need every producer's catalog
named like its ingested database. Revisit this together with a way to map a producer's catalog
name to an OpenMetadata database.
