# ODCS exports the stored contract by id and the effective contract by asset

- **Status:** Accepted
- **Revisions:** v1 2026-12-05 (initial)
- **Deciders:** Governance (OpenMetadata)
- **Guard:** `ODCSInheritanceTest`, `ODCSExportContextTest`, `DataContractResourceIT.testODCSStoredExportRoundTripKeepsInheritance`, `DataContractResourceIT.testODCSEffectiveExportRoundTripKeepsInheritance`, `DataContractResourceIT.testODCSEffectiveExportOfInheritedOnlyTableDescribesTheTable`, `DataContractResourceIT.testODCSExportOmitsLabelsImportedFromAnOlderExport`
- **Related:** #38981, #39203, ADR:2026-10-19-a-table-inherits-its-schemas-approved-data-contract, ADR:2026-11-04-odcs-preserves-unmapped-fields-as-generic-json, ADR:2026-11-05-odcs-exports-use-versioned-schema-backed-mappers

## Context
An asset's Contract tab shows its effective contract: its own contract plus the SLA, security, terms
of use and semantics it inherits from the approved contract of its data product or, for a table, of
its schema. "Export ODCS" described something else. It exported the stored contract by id, so the
inherited parts were missing, and it wrote the asset's FQN as `dataProduct` and `service.database`
as `domain` (#38981).

A first attempt put the effective contract behind the by-id export routes. Review found that it
broke two things. A document exported that way and imported again stored the inherited SLA on the
asset's own contract, which stopped the asset from following its parent. And an asset with no
contract of its own shows its parent's contract id in the tab, so the by-id export returned the
parent's contract, not the asset's.

OpenMetadata already separates the two: `GET /v1/dataContracts/{id}` returns the stored contract and
`GET /v1/dataContracts/entity` returns the effective one.

## Decision
1. **By id or name, the export is the stored contract.** `/{id}/odcs`, `/{id}/odcs/yaml`,
   `/name/{fqn}/odcs` and `/name/{fqn}/odcs/yaml` export what the contract itself defines. Exporting
   one and importing it again changes nothing the asset inherits.
2. **By asset, the export is the effective contract.** `GET /v1/dataContracts/entity/odcs` and
   `/entity/odcs/yaml` take `entityId`, `entityType`, `odcsVersion` and `fields`, and export the
   contract `/entity` returns. An asset that only inherits is exported as the empty contract
   validation would create for it (`<parent contract> - <asset name>`, status draft) merged with
   its parent, so the document carries the asset's name and labels and never the parent contract's
   id, owners or description. Its `id` is a UUID derived from the asset's type and id: it is the
   same on every export and is no stored entity's id. An asset with no contract that inherits none
   gets 404. The asset's Contract tab exports through this route.
3. **An effective export names what is inherited.** When anything is inherited, three root
   `customProperties` are appended after the document is built, identically in v3.1.0, v3.0.x and
   v2.2.x:
   - `openMetadataInheritedFrom`: fully qualified name of the parent contract;
   - `openMetadataInheritedSections`: the inherited sections among `sla`, `security`, `termsOfUse`,
     `semantics`;
   - `openMetadataInheritedSemantics`: names of the inherited semantics rules, when there are any.

   On the wire `sla` is `slaProperties`, `security` is `roles`, and `termsOfUse` is the
   `terms-of-use` tag. ODCS has no field for semantics rules, so neither own nor inherited rules
   are in the document; inherited ones are only named.
4. **An import leaves marked parts out.** Every import and validate route reads through
   `ODCSImportService.read`, which removes the three marker properties and each section they name
   before anything is converted or preserved, and reports it as an info issue. The parts are never
   stored on the asset's contract, in merge or replace mode, in any version.
5. **`dataProduct` and `domain` come only from the governed asset.** Both routes write the names of
   the asset's data products and domains, sorted and comma-separated when there are several, and
   omit a field when the asset has none. A contract on a data product exports that data product's
   name. A value an imported document carried for either field is never restored on export, so the
   FQN-derived labels older exports wrote cannot come back.
6. **ODCS v2.2 keeps its required fields.** `quantumName` is required there, so an asset in no data
   product exports the contract's own name in it. `datasetName` comes from the parent segment of the
   governed asset's FQN, not from splitting `quantumName`.
7. **Authorization follows what each route reads.** The asset-keyed routes require `VIEW_ALL` on the
   asset, like `/entity`, because they expose what the asset inherits. The by-id and by-name routes
   keep the contract read check and add `VIEW_BASIC` on the governed asset, because they now read
   its data product and domain names. Before this record, contract read access alone was enough to
   export by id; a caller who cannot view the governed asset now gets 403.

## Consequences
- A round trip through either route is safe: by id nothing inherited is in the document, by asset it
  is marked and skipped.
- A document handed to a consumer outside OpenMetadata is self-describing: it says which parts are
  the parent's and which contract they come from.
- The marker property names are part of the export format. Renaming one would make older effective
  exports import their inherited parts as the asset's own, so a rename has to keep reading the old
  names.
- A `domain` or `dataProduct` written by hand into an imported document is not kept on export; the
  asset's own membership is the only source.
- Semantics rules still have no ODCS representation. Revisit when ODCS gains one or when the rules
  are mapped to a custom property with their full definition.
