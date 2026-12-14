# Ingestion retries a classification or tag PUT once after a create race

- **Status:** Accepted
- **Revisions:** v1 2026-12-07 (initial)
- **Deciders:** Ingestion maintainers
- **Guard:** `ingestion/tests/unit/ingestion/ometa/test_create_or_update_conflict.py`
- **Related:** [PR #39949](https://github.com/open-metadata/OpenMetadata/pull/39949); [PR #39770](https://github.com/open-metadata/OpenMetadata/pull/39770) (closed)

## Context

A PUT checks whether the entity exists and creates it when it does not. When parallel ingestion
workers PUT the same new classification or tag at once, the server creates it for one of them and
answers the others 409 "Entity already exists". BigQuery datasets that share a label key hit this
on a fresh server, failing the tag as an ingestion error.

Fixing it on the server (#39770) would replay the PUT inside the shared `EntityResource`, which
changes PUT for every entity and skips the existence checks some resources run before
`createOrUpdate`. That was judged too broad for this race.

## Decision

`OpenMetadata.create_or_update` in the ingestion client sends a PUT of a `CreateClassificationRequest`
or `CreateTagRequest` once more when it gets a 409. The entity exists by then, so the second PUT is a
normal update. Any other request type, any other status, or a second 409 is raised as before. The
server is unchanged.

## Consequences

Parallel workers that create the same classification or tag no longer fail. The retried PUT updates
the entity with the losing worker's values, exactly as a PUT sent a moment later would; workers of
one pipeline send the same values, so nothing visible changes. Other API clients still get 409 on
this race. Another entity type joins the allow-list only when ingestion is seen racing on its
creation, and the same one-retry limit applies.
