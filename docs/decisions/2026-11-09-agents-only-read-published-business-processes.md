# Agents only read published business processes over MCP

- **Status:** Accepted
- **Revisions:** v1 2026-11-09 (initial)
- **Deciders:** Harsha
- **Guard:** `McpBusinessProcessIT` (`bpmn_returnsThePublishedXmlNotTheDraft`, `outline_dropsAndCountsTheLinksTheCallerCannotView`, `focusOnAnAssetKeepsTheStepsAroundIt_andOnAHiddenOneFindsNothing`, `agentsCannotPatchTheDocumentOrCreateBusinessProcesses`), `BusinessProcessOutlineTest`, `PatchEntityToolTest`, `CreateEntityToolTest`
- **Related:** ADR:2026-11-09-business-processes-are-published-by-admins-owners-and-domain-owners, ADR:2026-11-09-business-process-links-are-staged-uses-rows-filtered-per-caller, ADR:2026-10-22-agent-glossary-proposals-are-decided-through-the-approval-workflow

## Context
The design proposed a later `create_process_model` tool whose draft a person approves, and left open
whether a write made with a person's token counts as a bot's under
ADR:2026-10-22-agent-glossary-proposals-are-decided-through-the-approval-workflow. A business process
is what accountable people published (ADR:2026-11-09-business-processes-are-published-by-admins-owners-and-domain-owners).
An agent that reads a draft would act on content nobody approved.

## Decision
- `get_business_process` is read-only and needs `ViewBasic`. It reads only the published document and
  the published links, never the draft. A process with no published document is an error that says
  where it is published.
- `format=outline`, the default, returns each process with its lanes and steps: kind, name, lane,
  `performer` and `targetTime` when set, the assets a step `reads`, `writes` or `runs`, the process it
  `calls`, and `next` with conditions. Linked entities are written `entityType:fqn`. Links to entities
  the caller may not view are left out and counted in `hiddenLinks`. A `focus` on such an entity
  answers as if nothing links to it. `processId`, `focus` and `hops` (default 2, at most 50) narrow
  the outline. Documentation is cut to 500 characters (`McpResponseTrim.TEXT_MAX_LENGTH`). An
  outline over the response cap becomes the process list with step counts and `truncated: true`.
- `format=bpmn` returns the XML whole, or an error when it exceeds the response cap. XML is never
  cut, because a cut document no longer parses.
- `get_entity_details` with `include: ["processes"]` lists up to 25 published processes that use an
  asset, filtered to those the caller may view, within a quarter of the response budget, with
  `processesTotal` and `processesTruncated`.
- `create_entity` refuses `businessProcess` (`EntityCreationSpec`). `patch_entity` refuses any
  operation on `/document`, `/draft` or `/publicationStatus` of a business process. Metadata patches
  still work.

## Consequences
Agents see exactly what viewers and asset pages see. An agent cannot draft, link or publish a
process, so no approval flow for agent drafts exists. To let agents draft, add a tool that saves a
draft for a person to publish, and settle the open question of the glossary record first.
