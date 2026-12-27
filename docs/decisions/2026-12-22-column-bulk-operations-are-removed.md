# Column Bulk Operations are removed: /v1/columns serves only GET and PUT by FQN

- **Status:** Accepted
- **Revisions:** v1 2026-12-22 (initial)
- **Deciders:** harshach, Karan Hotchandani
- **Guard:** reviewer
- **Related:** #41348; supersedes ADR:2026-10-31-column-csv-import-bounds

## Context

Column Bulk Operations (#24012) added a settings page that edited a column's description, tags and
glossary terms across every table and data model that shares its name. It was backed by seven
`/v1/columns` endpoints, an Elasticsearch/OpenSearch column aggregator and six request/response
schemas. The page was already marked deprecated, and product decided to drop the feature from 2.2:
the code goes, not only the menu entry.

## Decision

- `/v1/columns` keeps `GET /name/{fqn}` and `PUT /name/{fqn}`, the single-column read and write
  every inline-child type uses. Nothing else is served under it.
- Removed endpoints: `GET /grid`, `GET /search`, `POST /bulk-update-preview`,
  `POST /bulk-update-async`, `GET /export`, `POST /import`, `POST /import-async`. They now answer
  404.
- Removed code: `ColumnAggregator`, its Elasticsearch and OpenSearch implementations,
  `ColumnGridIndexConfigs`, `ColumnMetadataGrouper`, and the schemas `bulkColumnUpdateRequest`,
  `bulkColumnUpdatePreview`, `columnGridResponse`, `columnGroupUpdateRequest`,
  `groupedColumnsResponse` and `searchColumnsRequest`.
- The per-entity column endpoints (`/v1/tables/.../columns/search`, data model and topic
  equivalents) are separate features and are unchanged.

## Consequences

A client that bulk-edits columns by name must now call `PUT /v1/columns/name/{fqn}` once per
column occurrence, or patch the parent entity. The CSV import bounds in
ADR:2026-10-31-column-csv-import-bounds no longer apply because the endpoint they bounded is gone.
Bringing the feature back means restoring the endpoints with those bounds, the aggregator, and the
schemas together.
