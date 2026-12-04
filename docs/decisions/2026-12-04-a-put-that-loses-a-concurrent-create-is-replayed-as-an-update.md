# A PUT that loses a concurrent create is replayed as an update

- **Status:** Accepted
- **Revisions:** v1 2026-12-04 (initial)
- **Deciders:** Backend maintainers
- **Guard:** `ClassificationResourceIT#put_concurrentCreatesOfOneNewClassificationAndTag_allSucceed`
- **Related:** [PR #39770](https://github.com/open-metadata/OpenMetadata/pull/39770), ADR:2026-10-21-bulk-test-case-creation-skips-existing-fqns

## Context

A PUT checks whether the entity exists and creates it when it does not. Two PUTs for the same new
FQN both see "not found" and both insert, so the second fails on the unique key with 409 "Entity
already exists". Ingestion meets this whenever parallel workers create one classification or tag
at the same moment, such as BigQuery datasets that share a label key.

## Decision

In `EntityResource.createOrUpdate(UriInfo, SecurityContext, T)`, a create that fails with a
duplicate key is replayed exactly once as the same PUT, from a copy of the request. The replay
finds the stored entity, so it takes the update branch and is authorized as an update of that
entity. A second duplicate key, or any other failure, is returned unchanged.

The overload that takes caller-built `authRequests` does not replay. Its callers choose the
operation to authorize (CREATE when the entity is missing, an EDIT operation when it exists)
before the call, so a replay would apply an update under the create's authorization. Such a PUT
still returns 409 when it loses the race.

## Consequences

Concurrent first-time PUTs of one entity all succeed, and only one entity is stored. The losing
request's body is applied as an update after the winner's create, so the last writer's fields win,
as with any two sequential PUTs. Each create made through a PUT costs one deep copy of the request.
A resource that moves to the `authRequests` overload loses the replay unless it can rebuild its
auth requests for the update.
