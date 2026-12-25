# Every AI registry asset accepts votes the way other assets do

- **Status:** Accepted
- **Revisions:** v1 2026-12-22 (initial)
- **Deciders:** AI registry maintainers
- **Guard:** `AIRegistrySocialIT`
- **Related:** ADR:2026-12-21-changing-an-approved-ai-asset-returns-it-to-draft

## Context

Only skills had a vote endpoint among the registry types, so the registry page could not offer votes on applications, models, MCP servers and prompt templates.

## Decision

Every AI registry type exposes `PUT /{id}/vote` with the vote request other assets use. A request without a body or with a null `updatedVoteType` gets 400. That check lives in `EntityResource`, so it holds for every entity type with a vote endpoint. A vote never changes the approval of an asset.

## Consequences

The registry page calls one path for all types. A new registry type needs the endpoint before the page can show it.
