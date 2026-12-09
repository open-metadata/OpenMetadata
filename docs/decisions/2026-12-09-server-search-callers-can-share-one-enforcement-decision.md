# Server search callers can share one policy enforcement decision

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial)
- **Deciders:** OpenMetadata and Collate search maintainers
- **Guard:** `VectorSearchQueryBuilderTest` and `SearchMetadataAccessDecisionTest`
- **Related:** ADR:2026-12-04-rbac-preferences-hold-one-enforcement-toggle-per-surface

## Context

A server request can combine keyword and vector reads. The policy enforcement setting can change between
those reads, so a caller coordinating them needs one decision for the request.

## Decision

Server callers can capture the Search switch as a `SearchAccessDecision` and pass it to both the
keyword and vector search entry points. The decision travels separately from keyword tool arguments and
REST request models. It controls row policy compilation. Vector searches attach the chunk version guard
with the compiled policy. Each read still applies the context visibility and field rules relevant to it.

## Consequences

Existing keyword callers read the live switch. Existing vector callers retain their policy compilation
behavior. Callers coordinating multiple reads can share the captured value for the duration of a request.
