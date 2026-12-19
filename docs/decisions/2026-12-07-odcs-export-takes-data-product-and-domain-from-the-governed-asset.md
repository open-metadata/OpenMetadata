# ODCS export takes dataProduct and domain from the governed asset

- **Status:** Accepted
- **Revisions:** v1 2026-12-07 (initial)
- **Deciders:** Governance (OpenMetadata)
- **Guard:** `ODCSExportContextTest`, `DataContractResourceIT.testODCSExportLabelsComeFromTheGovernedAsset`, `DataContractResourceIT.testODCSExportOmitsLabelsImportedFromAnOlderExport`, `DataContractResourceIT.testODCSExportOmitsLabelsForACallerWhoCannotViewTheAsset`, `DataContractResourceIT.testODCSExportRoundTripKeepsInheritance`
- **Related:** #38981, #39944, ADR:2026-11-04-odcs-preserves-unmapped-fields-as-generic-json, ADR:2026-11-05-odcs-exports-use-versioned-schema-backed-mappers

## Context
The ODCS export wrote the governed asset's FQN as `dataProduct` and its `service.database` prefix
as `domain` (#38981), whatever data product and domain the asset belonged to. Contracts imported
from such exports kept those values as preserved fields and wrote them back on every export.

## Decision
1. All four export routes (`/{id}/odcs`, `/{id}/odcs/yaml`, `/name/{fqn}/odcs`,
   `/name/{fqn}/odcs/yaml`) write the names of the governed asset's data products and domains,
   sorted and comma-separated when there are several, and omit a field when the asset has none. A
   contract on a data product exports that data product's name. A subdomain is written as its FQN
   (`Parent.Child`), quoting kept.
2. `dataProduct` and `domain` are owned by the export, like `version` and `contractCreatedTs`: an
   import neither stores them nor reports them as kept, and a value stored by an earlier import is
   never restored, so the FQN-derived labels older exports wrote cannot come back.
3. ODCS v2.2 requires `quantumName`, so an asset in no data product exports the contract's own name
   there. `datasetName` comes from the parent segment of the governed asset's FQN.
4. Reading the contract is still enough to export it. When the caller may not view the governed
   asset (`VIEW_BASIC`), the document is exported without `dataProduct` and `domain` instead of
   failing.
5. The export remains the stored contract. Parts the asset inherits from a data product or schema
   contract are not exported, for the same reason CSV export leaves inherited values out: an
   import would store them as the asset's own. Showing them read-only is tracked in #39944.

## Consequences
- A `domain` or `dataProduct` written by hand into an imported document is not kept on export; the
  asset's membership is the only source.
- The same contract can export with or without the labels depending on the caller's access to the
  asset.
