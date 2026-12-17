# SAP S/4HANA Application catalogs OData entity sets as external tables

- **Status:** Accepted
- **Revisions:** v1 2026-12-17 (initial)
- **Deciders:** OpenMetadata ingestion contributors
- **Guard:** `ingestion/tests/unit/source/database/test_saps4hanaapplication.py`
- **Related:** ADR:2026-11-15-unity-catalog-foreign-keys-to-later-tables-are-patched-after-the-run

## Context

Some SAP deployments permit application APIs only. The HANA database connector needs database access, and analytical dashboard models exclude transactional entities. Consumers need stable identities for the entities exposed by each approved service.

## Decision

Use the database service type `SapS4HanaApplication`. Map the SAP client to `Client_<number>`, the OData service to a schema, the entity set to an external table and each property to a column. The client defaults to `100`, matching the existing S/4HANA dashboard connector.

When `services` is supplied, read only the listed services' metadata. Omission enables Gateway discovery. Keep requests on the configured HTTPS origin, reject redirects and follow pagination only on the catalog endpoint. A 30-second request timeout and a limit of 10,000 continuation links bound stalled or looping discovery.

OpenMetadata validates the target column of a foreign key during table creation. When it is unavailable, flush the bulk writes before adding that constraint in a patch that preserves the existing keys.

## Consequences

The catalog describes the exposed API contract. It cannot establish physical table lineage or support sampling. Deploy the server schema and ingestion connector together. Existing HANA and dashboard configurations remain valid.
