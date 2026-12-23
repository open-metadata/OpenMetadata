# Deleting or restoring an owner evicts the cached reads of the assets it owns

- **Status:** Accepted
- **Revisions:** v1 2026-12-23 (initial), v2 2026-12-23 (teams deleted with their parent)
- **Deciders:** harshach
- **Guard:** `OwnerDeleteAndRestoreIT` and `RdfSoftDeleteIT.restoringAnOwnerBringsBackOwnershipOfTheirAssets`
  in the PostgreSQL + OpenSearch + Redis lanes
- **Related:** ADR:2026-12-20-a-deleted-label-leaves-tag-usage-before-its-assets-are-evicted

## Context

Redis caches an asset's owners without the deleted ones. A soft delete or a restore changes only the
owner's own row, and a hard delete removes the ownership rows with direct SQL, so none of them
evicted the assets. An asset kept showing a deleted owner, or no owner after a restore, until the
cache expired. The RDF replay of a restore read the same stale owners.

## Decision

`UserRepository` and `TeamRepository` evict the assets an owner owns (`evictOwnedAssets`) when it is
soft-deleted, restored or hard-deleted, on its own or with a parent team. A hard delete finds the
assets before it deletes the ownership rows, which name them, and evicts them after the commit: a
read in between would cache the owner again. The RDF replay reads entities from the database, not
from the shared cache, since it can run before the eviction.

## Consequences

Deleting or restoring an owner costs one eviction for each asset it owns, so it is slower for an
owner of very many assets. Without Redis nothing is evicted.
