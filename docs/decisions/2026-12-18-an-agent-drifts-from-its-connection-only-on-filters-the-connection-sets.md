# An agent drifts from its connection only on filters the connection sets, and applying them patches only those fields

- **Status:** Accepted
- **Revisions:** v1 2026-12-18 (initial)
- **Deciders:** @sweta1308
- **Guard:** `IngestionConfigUtils.test.ts` › `getConnectionFilterDriftFields`; `MetadataAgentsView.test.tsx` › `connection filter drift`; `ServiceAgentsConfigState.browser.test.tsx`
- **Related:** [#28465](https://github.com/open-metadata/OpenMetadata/issues/28465), [#40807](https://github.com/open-metadata/OpenMetadata/pull/40807), [#41005](https://github.com/open-metadata/OpenMetadata/pull/41005)

## Context

An ingestion pipeline copies its service connection's filter patterns when the pipeline is
created. After that, ingestion reads only the pipeline's own filters. Editing the connection's
filters later does not change existing pipelines unless the Edit Connection page is told to copy
them (#40807). The service Agents tab therefore marks the agents that a connection edit left
behind, and offers to copy the connection's filters onto them. Both features have to agree on what
counts as a difference, or one will flag an agent that the other leaves alone.

## Decision

- A pipeline's filter field **drifts** from its connection only when all three hold:
  - the pipeline's type takes that field;
  - the connection sets the field, with at least one include or exclude;
  - the pipeline's `includes` and `excludes`, compared as sets, differ from the connection's.
    Neither the order of the patterns nor a repeated pattern counts. A missing list counts as
    empty.
- A filter the connection leaves empty is never drift. This is the rule `getPipelineFilterPatternPatch`
  already applies: an empty connection filter must not overwrite a filter someone tuned on a
  pipeline.
- **Apply connection filters** sends one JSON Patch `add` per drifted field to
  `/sourceConfig/config/<field>` and nothing else.
- The UI does not deploy after applying. The server redeploys a deployed pipeline whose
  `sourceConfig` changes (`IngestionPipelineRepository.requiresRedeployment`). A pipeline that was
  never deployed stays undeployed and shows "Not deployed".

`getConnectionFilterDriftFields` in `utils/IngestionConfigUtils.ts` implements the drift rule.

## Consequences

- The Agents tab badge and the Edit Connection sync use the same rule, built on
  `getSyncedFilterFields` and `isFilterPatternSet`. Changing the rule means changing both.
- An agent whose filters were deliberately set to differ from the connection keeps the badge. The
  badge is informational for that reason, not a warning.
- If the server stops redeploying on a `sourceConfig` change, applying filters leaves a deployed
  agent running its old filters. The apply action would then have to deploy after the patch.
