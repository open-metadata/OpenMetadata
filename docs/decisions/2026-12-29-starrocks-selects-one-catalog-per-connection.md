# StarRocks selects one catalog per connection

- **Status:** Accepted
- **Revisions:** v1 2026-12-29 (initial)
- **Deciders:** StarRocks connector contributors
- **Guard:** test_catalog_on_each_checkout and test_catalog_database_name
- **Related:** #27174 and #25567

## Context
StarRocks resolves databases within the current session's catalog. A schema supplied during MySQL login resolves before a session can switch catalogs.

## Decision
The optional StarRocks connection field `catalog` defaults to `default_catalog`. Connect without a schema. On every checkout, run `SET CATALOG` using the configured catalog or `default_catalog` for an omitted, null or blank value. Then run `USE` if a schema is configured. If either statement fails, abort the checkout so ingestion cannot silently read another catalog. This restores session state after a pooled connection changes catalogs. Usage, lineage and Test Connection read the audit table from `default_catalog`. Qualify the audit table explicitly when the selected catalog is external.

Use the external catalog as the OpenMetadata database unless `databaseName` overrides it. StarRocks databases remain OpenMetadata schemas.

## Consequences
This requires SET CATALOG support even for internal tables. Each checkout adds one statement plus another when a schema is configured. The default external name matches three-part SQL references. A custom alias can require additional lineage mapping. One workflow sees one catalog. Automatic enumeration would require separate rules for filtering and reconciling missing entities.
