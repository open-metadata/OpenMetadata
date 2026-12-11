# Purview migration content is gated per type, defaulting on

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial) · v2 2026-12-11 (where experts land)
- **Deciders:** Ingestion maintainers
- **Guard:** the Purview connector's unit tests for the switches (`ingestion/tests/unit/topology/metadata/purview/test_source.py`, the `switched_off` cases)
- **Related:** open-metadata/openmetadata-collate#9337, open-metadata/openmetadata-collate#9338, #40361

## Context

The Purview connection migrates curated metadata from Microsoft Purview onto assets that already
exist in OpenMetadata. Users asked to leave one kind of metadata behind, for example keeping the
descriptions already curated in OpenMetadata while still taking Purview owners and lineage. The
connection and the connector that reads it both live here, and the UI, the schema and the
connector need the same meaning for each switch.

## Decision

`purviewConnection.json` has six booleans, `includeDescriptions`, `includeOwners`, `includeTags`,
`includeGlossaries`, `includeLineage` and `includeCustomProperties`. Each defaults to `true`, and the
connector treats a missing value as `true`, so configs written before the switches keep migrating
everything.

- `includeDescriptions` covers descriptions on assets and their columns. Glossary terms, domains and
  data products always keep their description, which OpenMetadata requires.
  `includeLegacyDescriptions` only applies when `includeDescriptions` is on.
- `includeOwners` covers both owners and experts, on assets and on governance objects. Experts are not written as owners: domains and data products keep them in their `experts` field, and every other entity gets them in an Experts custom property (`purviewExperts`).
- `includeTags` covers Purview classifications only. Glossary term assignments are not tags here.
- `includeGlossaries` covers glossaries, their terms, and term assignments on assets. With it off,
  no term is assigned, since the terms would not exist.
- `includeLineage` covers lineage between existing assets, including column lineage.
- `includeCustomProperties` covers both the custom property definitions and their values.

Switched-off glossaries and lineage are not read from Purview at all. `dryRun` is independent: a
dry run reports only the writes the switches allow. Unified Catalog domains, data products,
critical data elements and data quality rules follow `enableUnifiedCatalog`, not these switches.

## Consequences

- A user can rerun a migration for one kind of metadata without touching the rest.
- Adding a new kind of migrated metadata means deciding whether it gets its own switch or falls
  under an existing one, and recording that here.
- Turning a switch off does not remove metadata an earlier run already wrote.
