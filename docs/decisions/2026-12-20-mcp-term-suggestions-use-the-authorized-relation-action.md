# MCP term suggestions use the authorized relation action

- **Status:** Proposed
- **Revisions:** v1 2026-12-20 (initial)
- **Deciders:** [#33459 discussion](https://github.com/open-metadata/OpenMetadata/issues/33459#issuecomment-7403181065)
- **Guard:** `CreateTermRelationIT`, `McpTermRelationApprovalIT`, `CreateTermRelationToolTest`
- **Related:** ADR:2026-11-13-an-mcp-write-an-approval-workflow-holds-answers-pending-approval

## Context

An agent linking two terms by ID must be able to see both. The glossary relation
action checks permission to edit the source. Calling the repository directly would
skip that check. Replacing the full list could overwrite another editor's work.

## Decision

Require `ViewAll` on both terms. After resource registration, use
`CollectionRegistry.getResource` to call `GlossaryTermResource.addTermRelation`
as the caller. This enforces `EditAll` on the source. If the resource is missing,
fail instead of constructing another instance and registering permissions again.

Accept only `sourceTermId`, `targetTermId` and `relationType`. Stamp `AiSuggested`
on the server. Let the repository handle duplicates, inverse relations and review
holds. Return the source ID, published version and `_operation` without echoing
other relations. An update returns `updated`. A duplicate returns `unchanged`.
A held edit returns `pendingApproval` with `changeRequestId`. Only updates
publish a change event.

## Consequences

`AiSuggested` records origin. A glossary with no matching review rule can save the
edge immediately. The tool is a write and is unavailable in read-only mode.
