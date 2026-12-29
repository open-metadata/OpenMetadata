# Resource groups are display metadata

- **Status:** Accepted
- **Revisions:** v1 2026-12-26 (initial)
- **Deciders:** OpenMetadata access control implementation
- **Guard:** `ResourceRegistryTaskOperationsTest`, `AccessPermissionPreviewIT`
- **Related:** `GET /v1/policies/resources`

## Context

Policy editors need a consistent grouping across OpenMetadata and distributions that add resources.

## Decision

Each registered resource can expose an optional display group. The registry assigns the built-in
groups, and extensions can call `ResourceRegistry.registerResourceGroup` after registration.
The built-in page and RDF resources belong to Platform. Unclassified extensions appear under Other. The all-resources selector stands alone.

## Consequences

Policies continue to store plain resource names. Reorganizing a picker changes no grant,
and adding a resource to a group cannot extend existing rules.
