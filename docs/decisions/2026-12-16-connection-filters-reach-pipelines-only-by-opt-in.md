# A connection's filters reach an existing ingestion pipeline only when the user opts in

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial)
- **Deciders:** UI team, in review of #32971
- **Guard:** `EditConnectionFormPage.browser.test.tsx` ("Edit connection: applying filters to pipelines"), `EditConnectionFormPage.test.tsx` ("should leave every pipeline alone unless the user opts in"), `IngestionConfigUtils.test.ts` ("should keep a pipeline filter the connection does not set") and `ApplyFiltersToPipelines.test.tsx`
- **Related:** #32971, open-metadata/openmetadata-collate#6460

## Context
Filter patterns live in two places: the service's `connection.config` and each ingestion
pipeline's `sourceConfig.config`. Ingestion reads only the pipeline's. The connection's filters
seed a pipeline once, when it is created; after that, editing them on Edit Connection changed
nothing that ran, while the page reported the save as successful.

## Decision
Saving filters on Edit Connection still writes them to the connection. The page also offers
"Apply Filters to Ingestion Pipelines", **off by default with no pipeline preselected**. Only the
pipelines the user picks are patched. In them, each filter field the connection sets, and both the
connection form and the pipeline's schema carry, is **replaced whole** (one JSON Patch `add` per
field, so a stale copy never edits single array entries). A filter the connection does not set, or
one its form does not offer, keeps the pipeline's value: nothing is removed. A connection filter
with no include and no exclude counts as not set, because the filters form holds every field and
an empty one would otherwise wipe a filter tuned on the pipeline. Only pipelines that share a
filter field with the connection form are offered. The UI sends no
deploy of its own: the server's update already redeploys a deployed pipeline whose `sourceConfig`
changes, and fails the PATCH if that deploy fails. Nothing on the server copies connection filters
to pipelines.

## Consequences
A user editing a connection cannot silently overwrite filters someone tuned on one pipeline, and
the save now does what the page shows for the pipelines picked. The connection's and a pipeline's
filters may still differ when the user does not opt in. Revisit if the connection's filters should
become the single source for its pipelines; that would be a server-side change and supersede this.
