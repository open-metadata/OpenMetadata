# SAP S/4HANA Application catalogs OData entity sets as external tables

- **Status:** Accepted
- **Revisions:** v1 2026-12-17 (initial); v2 2026-12-19 (discovered paths, collisions, V4 relationships)
- **Deciders:** OpenMetadata ingestion contributors
- **Guard:** `ingestion/tests/unit/ingestion/source/database/saps4hanaapplication/test_saps4hanaapplication.py`
- **Related:** ADR:2026-11-15-unity-catalog-foreign-keys-to-later-tables-are-patched-after-the-run

## Context

Some SAP deployments permit application APIs only. The HANA database connector needs database access, and analytical dashboard models exclude transactional entities. Consumers need stable identities for the entities exposed by each approved service.

## Decision

Use the database service type `SapS4HanaApplication`. Map the SAP client to `Client_<number>`, the OData service to a schema, the entity set to an external table and each property to a column. The client defaults to `100`, matching the existing S/4HANA dashboard connector.

When `services` lists at least one service, read only the listed services' metadata. An absent or empty list enables Gateway discovery, because the server stores an omitted list as an empty one. Keep requests on the configured HTTPS origin, reject redirects and follow pagination only on the catalog endpoint. A 30-second request timeout and a limit of 10,000 continuation links bound stalled or looping discovery.

Use the same schema name for explicit and discovered services so switching modes preserves table FQNs. Gateway discovery uses the path of `ServiceUrl` and falls back to `TechnicalServiceName` when the URL is absent. The scheme and host of `ServiceUrl` are ignored, because Gateway reports the system's internal host, which a Web Dispatcher or proxy hides. Every request therefore goes to the configured origin. A discovered entry outside the OData paths is skipped with a warning. When two discovered paths derive the same schema name, neither is ingested and the run records a failure, so neither service can take over the other's FQNs. Use the last nonempty path segment, including any V2 version suffix such as `API_ORDER;v=0002`. For a path under `/sap/opu/odata4/` ending in a numeric version, combine the preceding segment and the version as `<service>_<version>`, preserving leading zeros.

Foreign keys come from OData V2 association sets and from OData V4 navigation property constraints bound by a `NavigationPropertyBinding`. A key naming a column that either side lacks is dropped. OpenMetadata validates the target column of a foreign key during table creation. When it is unavailable, flush the bulk writes before adding that constraint in a patch that preserves the existing keys.

## Consequences

The catalog describes the exposed API contract. It cannot establish physical table lineage or support sampling. Deploy the server schema and ingestion connector together. Existing HANA and dashboard configurations remain valid.
