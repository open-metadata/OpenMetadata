# A version restore skips relationship endpoints deleted since

- **Status:** Accepted
- **Revisions:** v1 2026-12-23 (initial)
- **Deciders:** Sriharsha Chintalapani, Mohit Yadav
- **Guard:** `EntityRelationshipAtomicityIT`
  (`anEditStillWorksAfterAFormerOwnerWasDeletedInTheSameSession`,
  `anEditStillWorksAfterAFormerDataProductWasDeletedInTheSameSession`,
  `relationshipCannotBeAddedAfterAnEndpointWasDeleted`)
- **Related:** #35559, #35570,
  ADR:2026-12-23-entity-writes-lock-their-own-row-then-share-lock-relationship-endpoints

## Context

Edits by one user within a session are folded into one version: the second edit first restores
the version before the first, then applies itself. That restore writes back the previous version's
relationships, and one of their endpoints may have been hard-deleted since (an owner, a data
product). Requiring every endpoint to exist made the later edit fail with 404 over an entity the
user had already removed.

## Decision

When an update restores the relationships of an entity's previous version
(`EntityRelationshipLocks.whileRestoringPrevious`), an endpoint deleted since is skipped: no edge is
written to it and the update continues. Every other relationship writer still fails with 404 on a
missing endpoint.

## Consequences

The restored intermediate state can lack relationships to entities that no longer exist, which is
the state the user's edit then builds on. A new writer that restores relationships outside
`whileRestoringPrevious` refuses missing endpoints, which is the safe default.
