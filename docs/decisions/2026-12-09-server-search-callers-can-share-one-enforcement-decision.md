# Server search callers can share one policy enforcement decision

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial)
- **Deciders:** OpenMetadata and Collate search maintainers
- **Guard:** `VectorChunkIndexIT`, `VectorSearchQueryBuilderTest`, `SearchGatewayTest`, `SearchMetadataAccessDecisionTest`, `SearchClientAccessBoundaryTest`, and `McpSearchAccessBoundaryTest`
- **Related:** ADR:2026-12-01-search-and-rdf-reads-enforce-explicit-access-scope, ADR:2026-11-30-all-rbac-pushdowns-compile-from-one-policy-ast, ADR:2026-12-04-rbac-preferences-hold-one-enforcement-toggle-per-surface

## Context

A server request can combine keyword and vector reads. The policy enforcement setting can change between
those reads, so a caller coordinating them needs one decision for the request.

## Decision

This record amends rule 1 of ADR:2026-12-01-search-and-rdf-reads-enforce-explicit-access-scope.
Server callers can capture the Search switch as a `SearchAccessDecision` and pass it to the keyword
search, vector search, and passage retrieval entry points. The captured decision replaces the live
setting read only for the request that captured it. Its source is trusted server code. Client inputs
cannot supply it, and server code must discard it when the request ends. The decision controls row
policy compilation. Vector searches attach the chunk version guard with the compiled policy. Each
read still applies the context visibility and field rules relevant to it.

## Consequences

Existing keyword callers read the live switch. Existing vector and passage callers retain their
policy compilation behavior.
