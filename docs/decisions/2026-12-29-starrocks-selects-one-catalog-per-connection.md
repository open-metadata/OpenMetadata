# StarRocks selects one catalog per connection

- **Status:** Accepted
- **Revisions:** v1 2026-12-29 (initial)
- **Deciders:** StarRocks connector contributors
- **Guard:** test_external_catalog_on_each_physical_connection and test_catalog_database_name
- **Related:** #27174 and #25567

## Context
StarRocks resolves databases within the current session's catalog. A schema supplied during MySQL login resolves before a session can switch catalogs.

## Decision
An omitted, blank or default_catalog selection preserves the existing login and database naming behavior. For an external catalog, connect without a schema, select the catalog on each physical connection, then select the optional schema. Keep the audit table in the internal catalog.

Use the external catalog as the OpenMetadata database unless databaseName overrides it. StarRocks databases remain OpenMetadata schemas.

## Consequences
The default external name matches three-part SQL references. A custom alias can require additional lineage mapping. One workflow sees one catalog. Automatic enumeration would require separate rules for filtering and reconciling missing entities.
