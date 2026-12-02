# Unity Catalog lineage is a LineageSource and reads the system tables one catalog at a time

- **Status:** Accepted
- **Revisions:** v1 2026-12-02 (initial)
- **Deciders:** Ingestion maintainers
- **Guard:** `TestViewLineage` and `TestNativeLineageIsReadPerCatalog` in `ingestion/tests/unit/topology/database/test_unity_catalog_lineage.py`
- **Related:** #18558, ADR:2026-10-19-unity-catalog-lineage-resolves-only-upstreams-across-services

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
  plus one read for targets named only by path when an external table can take them.
- A read that fails is a run failure (a `StackTraceError` naming the catalog), not a warning, and
  the next catalog is still read.

## Consequences
- A dropped read costs one catalog instead of every catalog after it, and the run says so.
- Each catalog re-scans the lookback window of both system tables, which costs more warehouse time
  than one scan. A single catalog whose targets take longer to look up than Databricks keeps a
  result can still be dropped; paging its targets is the next step if that happens.
- `processQueryLineage: false` now turns native lineage off as well, as it does for every other
  connector.
