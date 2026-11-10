# Business processes are not lineage-graph nodes in v1, and the asset widget is the reverse lookup

- **Status:** Accepted
- **Revisions:** v1 2026-11-09 (initial)
- **Deciders:** Harsha. A default chosen during implementation and reported for review. Harsha did not make this call.
- **Guard:** `BusinessProcessLinksIT.linkedTo_listsOnlyBusinessProcessesTheCallerMayView`, `BusinessProcessLinksIT.aSoftDeletedBusinessProcess_leavesLinkedToUntilItIsRestored`, `ProcessesWidget.test.tsx`, and reviewer for the lineage graph
- **Related:** ADR:2026-11-09-business-process-links-are-staged-uses-rows-filtered-per-caller, ADR:2026-11-03-lineage-edge-pipeline-is-restricted-and-view-authorized

## Context
The Business Process Designer spec v0.1 (AC-7.4) asks that a publish create a lineage edge from the
process to each linked asset, and that the asset's page list the process under "Used in business
processes". A lineage edge in OpenMetadata moves data from one asset to another. A process step does
not move data, and the `pipeline` on a lineage edge must be a `pipeline` or a `storedProcedure`
(`LineageEdgePipeline`). Process nodes in the lineage graph would change what every lineage view and
impact count means. The spec leaves impact analysis open (section 10, question 4).

## Decision
- The published `USES` rows are the process-to-asset edges of AC-7.4. A publish writes them and a
  publish after a removal deletes them. No lineage edge, lineage node or `addLineage` call exists for
  a business process.
- `GET /v1/businessProcesses/linkedTo/{entityType}/{id}?limit=25` is the reverse lookup. It needs
  `ViewBasic` on the asset, lists the published processes the caller may view, sorted by name, with
  the steps from the row json, and counts only those in `total`. `limit` runs from 1 to 1,000. A
  soft-deleted process is left out until it is restored.
- The **Used in business processes** widget (`ProcessesWidget`) calls it and is registered on the
  pages of every type a data element or task may link to: table, topic, pipeline, dashboard,
  dashboard data model, container, search index, API endpoint, ML model, stored procedure, file,
  spreadsheet and worksheet.

## Consequences
Lineage views and impact counts stay as they are. An agent finds processes through
`get_entity_details` with `include: ["processes"]`, not through lineage. To show processes in lineage
later, add them as an optional layer the lineage view draws from these rows, rather than as edges in
the lineage store.
