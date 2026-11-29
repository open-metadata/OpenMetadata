# ODCS export uses the effective contract and asset governance metadata

- **Status:** Accepted
- **Revisions:** v1 2026-11-28 (initial)
- **Deciders:** Governance (OpenMetadata)
- **Guard:** `ODCSExportContextTest`, `DataContractResourceIT.testODCSExportIncludesInheritedContractAndGovernanceMetadata`
- **Related:** #38981, ADR:2026-10-19-a-table-inherits-its-schemas-approved-data-contract, ADR:2026-11-05-odcs-exports-use-versioned-schema-backed-mappers

## Context
The ODCS export endpoints (`/{id}/odcs`, `/{id}/odcs/yaml`, `/name/{fqn}/odcs`,
`/name/{fqn}/odcs/yaml`) exported only the stored `DataContract` record and derived ODCS
`dataProduct` and `domain` by splitting the governed asset's FQN. As a result, contracts that
inherit SLA, security, or terms of use from an approved Data Product or schema contract left those
inherited sections out of the exported YAML/JSON, and every exported table contract mislabeled its
own FQN as `dataProduct` and its `service.database` prefix as `domain`.

## Decision
1. All ODCS export endpoints load the governed asset with only `dataProducts` and `domains` (when
   supported by that entity type), resolve the effective contract via
   `DataContractRepository.getEffectiveDataContract(entity, contract)`, and pass an
   `ODCSExportContext` derived from the asset into `ODCSExportService.export(...)`.
2. `ODCSV31Mapper` populates `dataProduct` and `domain` strictly from `ODCSExportContext` (or the
   entity itself when the contract governs a `DataProduct`), omitting either field when the asset
   belongs to none. Live governance metadata takes precedence over preserved ODCS `domain` /
   `dataProduct` fields during export, while ungrouped assets still retain preserved imported values
   across v3.x and v2.2 profiles.
3. ODCS v2.2 exports derive `datasetName` from the governed entity's FQN parent segment rather than
   splitting `quantumName`, so v2.2 contracts remain schema-valid when `quantumName` holds a real
   Data Product name or falls back to the contract name.
4. Every ODCS export endpoint requires `VIEW_BASIC` on the contract's governed asset in addition
   to read access on the contract itself. A caller denied it receives 403, so the asset's
   governance labels and the inherited parent sections are never exported to them. Before this
   record, contract read access alone was enough to export.

## Consequences
Exported ODCS documents include inherited SLA, security, and terms of use mapped by ODCS across
every supported ODCS profile (`v3.1.0`, `v3.0.x`, `v2.2.x`), while `GET /v1/dataContracts/{id}`
continues to return the raw stored contract for editing (`semantics` rules remain unmapped in ODCS
export). Entities with multiple data products or domains export them as a deterministic sorted
comma-separated list because ODCS models both fields as single strings.
