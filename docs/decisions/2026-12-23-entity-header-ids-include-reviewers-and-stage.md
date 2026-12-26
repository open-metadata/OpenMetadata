# The standard entity header property ids include reviewers and stage

- **Status:** Accepted
- **Revisions:** v1 2026-12-23 (initial)
- **Deciders:** OpenMetadata UI maintainers
- **Guard:** `AIRegistryDetailPage.browser.test.tsx`
- **Related:** #41349, ADR:2026-11-27-persona-entity-header-stores-ordered-property-ids

## Context
AI Registry asset pages use the shared entity header. Their reviewers and development stage need
header properties, and header property ids are persisted in persona pages, so new ids are a
contract persona configurations must agree with.

## Decision
- `HeaderPropertyId` adds `reviewers` and `stage`. Like every standard id they are never renamed.
- `reviewers` shows the asset's reviewers (users only); `owners` accepts users and teams.
- `stage` shows `developmentStage` and applies to AI Applications and MCP Servers; its pencil opens
  the asset form at that field rather than an inline picker. Other types skip the id when drawing.

## Consequences
A persona header saved with these ids draws them on any entity type that has the field and skips
them elsewhere, per the persona header record.
