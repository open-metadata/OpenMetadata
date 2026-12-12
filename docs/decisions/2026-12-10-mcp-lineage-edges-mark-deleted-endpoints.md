# MCP lineage edges mark only deleted endpoints

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `GetLineageToolTest.flagsOnlySoftDeletedEdgeEndpoints`
- **Related:** #39720

## Context

The MCP lineage tool returns a slim edge-only graph. Its conversion discarded the `deleted` state
from lineage node references, so a client could not distinguish an edge connected to a
soft-deleted entity from one connected to an active entity.

## Decision

Each MCP lineage edge may contain `fromDeleted` and `toDeleted`. A field is emitted only when that
endpoint is soft-deleted; it is absent for active or unresolved endpoints. Deleted endpoints remain
in the graph, and this change does not add a parameter for excluding them.

## Consequences

Existing responses for graphs containing only active entities do not change. Consumers can treat a
missing flag as not deleted and can identify which end of an edge is deleted without a separate node
list. Any future filtering of deleted endpoints requires a separate contract decision.
