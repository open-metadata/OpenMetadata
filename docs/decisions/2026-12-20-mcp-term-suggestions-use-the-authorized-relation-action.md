# MCP term suggestions use the authorized relation action

- **Status:** Proposed
- **Revisions:** v1 2026-12-20 (initial)
- **Deciders:** [#33459 discussion](https://github.com/open-metadata/OpenMetadata/issues/33459#issuecomment-7403181065)
- **Guard:** `CreateTermRelationIT`, `McpTermRelationApprovalIT`, `CreateTermRelationToolTest`
- **Related:** ADR:2026-11-13-an-mcp-write-an-approval-workflow-holds-answers-pending-approval

## Context

An agent could add a relation only by hand-building a JSON Patch on `relatedTerms`, where it also
chooses the provenance. REST adds one relation with `POST /v1/glossaryTerms/{id}/relations`, which
checks permission to edit the source and nothing about the target.

## Decision

- `create_term_relation` calls `GlossaryTermRepository.addTermRelation`, the write behind that
  endpoint, so duplicates, inverse relations and review holds behave as they do over REST. Like the
  other MCP write tools, it authorizes the caller first and calls the repository directly.
- The caller needs `EditAll` on the source, as over REST, and `ViewAll` on both terms, because an
  agent links terms it looked up.
- Terms are named by fully qualified name, which is what search results return. An id would cost a
  lookup per term.
- It accepts only the two terms and `relationType`. The server stamps `AiSuggested`, and a term
  cannot be related to itself.
- Asking for the opposite of a stored relation, such as `narrower` where `broader` is stored, is an
  error. The repository counts the two as one relation and writes nothing, so `unchanged` would
  tell the agent the requested direction is already there.
- The reply names the source term and `_operation` (`updated`, `unchanged` or `pendingApproval`) and
  leaves out the term's other relations, which can point to terms the caller cannot view.

## Consequences

`AiSuggested` records origin, not approval: without a matching approval workflow the relation is
live at once, so the tool description asks the agent to confirm with the user first. The tool is a
write and is unavailable in read-only mode.
