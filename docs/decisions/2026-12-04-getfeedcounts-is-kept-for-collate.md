# `getFeedCounts` stays exported, in its callback form, until openmetadata-collate stops calling it

- **Status:** Accepted
- **Revisions:** v1 2026-12-04 (initial)
- **Deciders:** harsh-vador
- **Guard:** `src/utils/FeedUtilsPure.getFeedCounts.test.ts` (openmetadata-ui) calls the callback form; `reviewer` for removal
- **Related:** #39791, open-metadata/openmetadata-collate#9240, open-metadata/openmetadata-collate#9311

## Context
#39791 moved every OpenMetadata entity page to `useEntityFeedCounts`. After it, nothing in this
repository calls `getFeedCounts` in `openmetadata-ui/.../utils/FeedUtilsPure.ts`. openmetadata-collate
still does: its Observability `PipelineDetails` reloads its counts with
`getFeedCounts(EntityType.PIPELINE, fqn, callback)`. Collate compiles against this repository's
`main` through a submodule, so deleting the export, or changing its signature, breaks the Collate
build, and nothing here would warn about it.

## Decision
`getFeedCounts(entityType, entityFQN, callback)` stays exported from `utils/FeedUtilsPure.ts` with
that signature. It calls `callback` with a full `FeedCounts` built by the same fetchers the hook
uses, and shows the `server.entity-feed-fetch-error` toast on failure. The `domain` overload
removed in #39791 had no caller in either repository.

## Consequences
New OpenMetadata code uses `useEntityFeedCounts`, never `getFeedCounts`. The export goes away in two
steps:
1. openmetadata-collate#9311 moves Collate's page to the hook.
2. An OpenMetadata PR deletes `getFeedCounts` and marks this record superseded.
