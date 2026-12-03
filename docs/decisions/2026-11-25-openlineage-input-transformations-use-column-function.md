# OpenLineage records each input column's transformations in the lineage function

- **Status:** Accepted
- **Revisions:** v1 2026-11-25 (initial) · v2 2026-12-01 (the lineage UI parses the function format) · v3 2026-12-02 (add structured dependencyType, indirectColumns, transformationType, transformationSubtype, and showIndirectEdges default)
- **Deciders:** iamkiayun
- **Guard:** `OpenLineageMapperTest`, `LineageRepositoryTest`, `LineageSceneResolverTest`, `LineageUtilTest`, `LineageDomainRollupsTest`, `OpenLineageLineageResolutionIT`, `test_column_transformations_are_kept_with_their_input_columns`
- **Related:** #38485, #35862

## Context

A source column can supply a value or determine which rows contribute to it. Producers can report both roles for a single output column. OpenMetadata stores one function string per column mapping. [OpenLineage column lineage facet 1-2-0](https://openlineage.io/spec/facets/1-2-0/ColumnLineageDatasetFacet.json)

## Decision

The REST mapper and ingestion connector group source columns on the same table edge by destination column and function. For example, an amount used in a sum carries `DIRECT/AGGREGATION`, while a predicate contributing to that same sum can carry `INDIRECT/FILTER`.

For each input, render transformations in producer order. Each label starts with the type, followed by an optional slash and subtype, an optional description in parentheses, and ` [masked]` when masking is true. Join labels with a comma and a space. If the input has no usable transformation, use the legacy field-level description, then the legacy type. Leave the function unset when all are absent.

## Consequences

Producers using either event shape can write the same lineage API. Consumers may see multiple mappings for one destination column. The function is display text. A consumer that needs structured transformation attributes would need a typed lineage field.

## Amendment — 2026-12-01: the lineage UI parses the function format

The lineage UI reads `function` back to tell a producer's labelled mapping from user text, so that its edits keep each mapping's inputs intact (`columnTransformation.utils.ts`, ADR:2026-11-28-lineage-ui-edits-keep-openlineage-column-mappings-intact). The format is now a contract between the REST mapper, the ingestion connector and that parser: a change to it must update all three. A value the parser cannot read falls back to user text, so a drifted format fails silently.

## Amendment — 2026-12-02: structured dependencyType, indirectColumns, and transformation fields

To support structured filtering, indirect-edge rendering, and OpenLineage 1-2-0 dataset-level indirect dependencies (#35862) without breaking display consumers of `ColumnLineage.function`:

- `ColumnLineage` carries optional structured `transformationType` and `transformationSubtype` alongside the preserved `function` display text. When an input field has multiple transformations, any `DIRECT` transformation takes precedence for the structured classification while `function` continues to render all transformations in producer order.
- `LineageDetails` and `EsLineageData` carry optional `dependencyType` (`DIRECT` | `INDIRECT`, unset/null treated as `DIRECT` for backward compatibility) and optional `indirectColumns` (dataset-level upstream columns from OpenLineage 1-2-0 `columnLineage.dataset` or SQL/dbt indirect references without a single `toColumn`). `LineageSceneEdge` propagates `dependencyType`.
- Edge-level classification and edge merges are conservative: `DIRECT` always beats `INDIRECT` (if any effective column mapping is `DIRECT` or lacks `transformationType`, or an existing explicitly `DIRECT` edge is merged with an `INDIRECT` signal, the edge is `DIRECT`; legacy edges with unset `dependencyType` and no direct column mappings can take an initial `INDIRECT` classification; `indirectColumns` are unioned without duplicates).
- Container rollups (`CHILD_ASSETS` edges across services, domains, and data products) persist an optional `indirectAssetEdges` refcount alongside `assetEdges` on `LineageDetails` so rollup `dependencyType` stays consistent in O(1) across child PUT, PATCH, DELETE, domain/data-product membership moves, and rebuild/recount paths via `LineageRepository.resolveContainerDependencyType`: a `CHILD_ASSETS` rollup is `INDIRECT` iff all contributing child edges are `INDIRECT` (`indirectAssetEdges >= assetEdges > 0`), `DIRECT` when any non-indirect child exists alongside an explicit or indirect signal, and `null` when all children are unclassified legacy rows. Manually drawn container edges (`source != CHILD_ASSETS`) are never downgraded to `INDIRECT` by child rollups.
- `LineageSettings.showIndirectEdges` defaults to `true` so existing deployments see no edges disappear on upgrade until an admin or user chooses to hide indirect edges.
