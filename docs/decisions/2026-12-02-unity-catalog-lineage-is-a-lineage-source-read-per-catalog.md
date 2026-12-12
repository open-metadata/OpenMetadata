# Unity Catalog lineage is a LineageSource and reads the system tables one catalog at a time

- **Status:** Accepted
- **Revisions:** v1 2026-12-02 (initial)
- **Deciders:** Ingestion maintainers
- **Guard:** `TestViewLineage` and `TestNativeLineageIsReadPerCatalog` in `ingestion/tests/unit/ingestion/source/database/unitycatalog/test_unity_catalog_lineage.py`
- **Related:** #39541, #18558, ADR:2026-10-19-unity-catalog-lineage-resolves-only-upstreams-across-services

## Context
#18558 moved view lineage from the metadata workflow into `LineageSource`. The Unity Catalog
lineage source subclassed plain `Source`, so it lost view lineage and never read
`processViewLineage`: a materialized view's upstreams came from the system tables alone.

Those were read in one query over the whole metastore, ordered by target and streamed while every
target was looked up in OpenMetadata. On a large metastore that held the result open for hours
until Databricks dropped it (`RESOURCE_DOES_NOT_EXIST: Command ... does not exist`). The failure
was logged as a warning and the run reported success, so every catalog sorted after the drop got
no lineage, night after night.

## Decision
- `UnitycatalogLineageSource` extends `LineageSource`. View, stored procedure, query and cross
  database lineage run behind their own pipeline toggles, in the base order: views first. Only the
  query lineage step is Unity Catalog's: the system tables, then external locations. Metric-view
  lineage runs after the base steps.
- Native lineage is read once per catalog ingested in this service and kept by the catalog filter,
  plus one read for targets named only by path when an external table can take them. That read
  goes first, keeping the order the single read had (NULL target names sort first): an edge
  reported both by path and by name is sent twice, `addLineage` keeps the last request's details,
  and the named rows carry the column mappings.
- A read that fails is a step failure (a `StackTraceError` naming the catalog) rather than a
  warning, and the next catalog is still read. The run's state then follows `successThreshold`
  like any other failure: it is `partialSuccess`, not `success`, while the ratio stays above it.

## Consequences
- A dropped read costs one catalog instead of every catalog after it, and the run says so.
- Each catalog re-scans the lookback window of `table_lineage`, `column_lineage` and, when it is
  readable, `system.query.history`: N catalogs cost N scans of that window instead of one.
- A single catalog whose targets take longer to look up than Databricks keeps a result can still
  be dropped. Paging its targets is the next step if that happens.
- Spooling the one read to local disk before the lookups was the alternative: one scan and nothing
  held open on the warehouse. It was not taken because the spool must hold the whole window,
  statement text included, on the ingestion container's disk, and an excluded catalog's rows would
  still be read.
- `processQueryLineage: false` now turns native lineage off as well, as it does for every other
  connector.
