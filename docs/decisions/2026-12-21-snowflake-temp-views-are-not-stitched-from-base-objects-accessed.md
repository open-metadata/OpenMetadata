# Snowflake temp views are not stitched from BASE_OBJECTS_ACCESSED

- **Status:** Accepted
- **Revisions:** v1 2026-12-21 (initial)
- **Deciders:** ulixius9
- **Guard:** reviewer — a lineage edge built from `ACCESS_HISTORY.BASE_OBJECTS_ACCESSED` (or
  column-level `baseSources`) into the temp-table lineage graph is a review finding
- **Related:** open-metadata/OpenMetadata#41183

## Context
With `enableTempTableLineage`, the Snowflake ACCESS_HISTORY lineage path keeps edges whose end is
not in OpenMetadata (temporary and transient tables) in a graph and stitches `A -> TMP -> B` into
`A -> B`. A temporary *view* (dbt-snowflake's default `__DBT_TMP` relation) is different: creating
it is DDL, so ACCESS_HISTORY never records its `input -> view` hop as an edge. The tempting source
for that hop is `BASE_OBJECTS_ACCESSED` on the query that reads the view. Snowflake documents that
it lists only base tables and omits intermediate views: a temp view over a view that is in
OpenMetadata (`STG`, over `RAW`) would yield `RAW -> X` and never the real `STG -> X`.

## Decision
The ACCESS_HISTORY path stitches only through edges that ACCESS_HISTORY records, passing through
any end that is not in OpenMetadata (temporary and transient tables, and tables this service does
not ingest; ACCESS_HISTORY does not mark which tables are temporary). A temporary view stays an
unresolved end, as before, and no hop is derived from `BASE_OBJECTS_ACCESSED` or `baseSources`.

## Consequences
dbt incremental models built through a temp view still get no upstream lineage on this path; the
workaround is `useAccessHistory: false` with `enableTempTableLineage: true`, which parses the
`CREATE TEMPORARY VIEW` statement. Revisit when the path reads a source that names a view's direct
inputs, such as that statement from QUERY_HISTORY.
