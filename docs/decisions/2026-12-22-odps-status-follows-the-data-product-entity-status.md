# ODPS status follows the data product's entity status

- **Status:** Accepted
- **Revisions:** v1 2026-12-22 (initial)
- **Deciders:** Ram Narayan Balaji, Pere Miquel Brull
- **Guard:** `ODPSConverterTest`, `DataProductIndexMappingTest`, `DataProductOdpsContractIT`, `DataProductLifecycleStageMigrationIT`
- **Related:** [#38967](https://github.com/open-metadata/OpenMetadata/issues/38967);
  ADR:2026-12-01-odps-export-defaults-a-missing-data-product-type-to-dataset

## Context

Data products carried two lifecycle fields. `entityStatus` is the one the page shows and lifecycle
playbooks and workflows move. `lifecycleStage` (Ideation to Retired, default Development) was never
read or written by any feature, yet the API returned it and search indexed it, so API consumers
assumed it was live. A PATCH that changed only `lifecycleStage` returned 200 without storing it, and
the two fields could disagree (Deprecated status with a Production stage) with nothing to reconcile
them. Its only reader was the ODPS export, which filled the required ODPS `status` from it.

## Decision

1. `lifecycleStage` is removed from the data product schema, the search mapping, the RDF ontology
   and the workflow trigger fields. The 2.1.3 data migration step
   (`DataProductLifecycleStageRemoval`) deletes the key from stored data products and their version
   snapshots, because the schema rejects unknown fields on read. It walks data product ids in pages
   and reaches each page's snapshots through the `entity_extension` primary key, so its cost follows
   the number of data products, not the size of `entity_extension`. It copies the value nowhere: no
   feature ever set it on purpose, so it is not a stage to carry into `entityStatus`.
2. The ODPS export derives `status` from `entityStatus`:

   | entityStatus | ODPS status |
   |---|---|
   | Draft | draft |
   | In Review | acceptance |
   | Approved | production |
   | Deprecated | sunset |
   | Archived | retired |
   | Rejected | draft |
   | Unprocessed, or none | development |

3. ODPS import never writes `entityStatus`; workflows own it.

## Consequences

`entityStatus` is a review state, not a product phase, so the mapping is lossy: ODPS `announcement`
and `testing` are never exported, and a rejected product exports as `draft` because a rejection
asks for a revision. A product no workflow has reviewed exports as `development`, which is what the
export emitted for the old default stage, so ungoverned products export unchanged. Removing the
field is a breaking API change: clients that read `lifecycleStage` stop receiving it. Revisit if a
product phase separate from review is needed again; it would be a new field, not this one.
