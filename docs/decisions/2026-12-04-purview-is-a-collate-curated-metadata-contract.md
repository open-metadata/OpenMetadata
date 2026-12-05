# Purview is an OpenMetadata connection contract implemented by Collate

- **Status:** Accepted
- **Revisions:** v1 2026-12-04 (initial)
- **Deciders:** Ingestion maintainers
- **Guard:** `MetadataServiceUtils.test.ts` and generated-contract checks
- **Related:** ADR:openmetadata-collate/2026-12-04-purview-curated-metadata-migration

## Context

Collate's Purview migration source needs the upstream metadata-service union to accept its connection. OpenMetadata owns that union and the generated Java, Pydantic and TypeScript contracts; duplicating the service schema in Collate would make workflow validation reject the connection.

## Decision

`MetadataServiceType` includes `Purview`, and `metadataConnection.config` references `connections/metadata/purviewConnection.json`. That schema is the single contract for both repositories. The migration implementation remains in Collate, so the OSS service picker keeps Purview unsupported; Collate's service override enables it. The UI loads the shared schema lazily, and the test-connection definition uses the source's `ReadCuratedMetadata` step. Python mapping patterns are validated by the source rather than a JavaScript-specific JSON Schema `regex` format.

Existing curated objects are patched with merged fields. The ingestion patch allowlist therefore includes the governance fields the source owns: domain type, domains, experts, synonyms, related terms and references. Sources must merge retained values before emitting these patches.

The connection migrates curated governance metadata only. Its dry-run, merge and API-version choices follow ADR:openmetadata-collate/2026-12-04-purview-curated-metadata-migration rather than establishing a second set of rules here.

## Consequences

Schema changes must be regenerated in OpenMetadata and consumed by Collate through a submodule advance, never copied into Collate's schema tree. OSS does not advertise a source it cannot execute. A real Purview tenant dry run remains necessary before enabling writes because the Unified Catalog contract is preview-versioned and asset mappings are customer-specific.
