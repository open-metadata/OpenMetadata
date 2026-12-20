# AI asset consumer links retain the side that declared them

- **Status:** Accepted
- **Revisions:** v1 2026-12-11 (initial)
- **Deciders:** AI registry maintainers
- **Guard:** `AIApplicationUsesBackfillIT` and `AIApplicationResourceIT`
- **Related:** OpenMetadata PR #40365

## Context

An application can declare the models and MCP servers it uses. Existing catalogs also contain applications entered directly in a model's `usedByAgents` or a server's `usedByApplications`. A direct model link carries no model purpose or selection parameters.

## Decision

Both declarations produce a `USES` edge from the application to the asset. Application-declared edges use the default empty `relationType`. Direct declarations use `assetConsumer`. The upgrade imports each source independently and includes soft-deleted applications and assets so their links survive restoration.

Model and server consumer lists show each visible application once. PATCH can add or remove direct links. Echoing an existing consumer preserves its source. Removing an application-declared link requires editing the application. An application write rebuilds only the edges that the application declared.

## Consequences

A direct link survives unrelated writes and carries no invented model configuration. When both sides declare a use, remove the application declaration first and then remove the direct link to clear it from the asset.
