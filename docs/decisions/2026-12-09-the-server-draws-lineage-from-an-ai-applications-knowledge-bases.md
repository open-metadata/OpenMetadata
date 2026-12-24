# The server draws lineage from an AI application's knowledge bases

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial)
- **Deciders:** Aydin Geeringh
- **Guard:** `AIApplicationKnowledgeBaseLineageIT`, `KnowledgeBaseLineageAuthorizerTest`, `KnowledgeBaseLineageBackfillMigrationIT`, `MigrationArchitectureTest`
- **Related:** [#40168](https://github.com/open-metadata/OpenMetadata/issues/40168), ADR:2026-12-04-the-server-owns-dashboard-to-chart-lineage, ADR:2026-11-26-domain-lineage-rollup-writers-lock-guard-rows-in-one-order

## Context

An AI application lists its `knowledgeBases`: the vector indexes and document stores it retrieves
from, such as a Pinecone namespace catalogued as a table or a container of source documents. The
server stored that list only inside the application's JSON, so the lineage graph never showed what
an application answers from. Users drew those edges by hand, and a hand-drawn edge stays when its
knowledge base leaves the list.

## Decision

The server keeps one lineage edge from every knowledge base an application lists into the
application, following the pattern of ADR:2026-12-04-the-server-owns-dashboard-to-chart-lineage.

- **Source.** The edges carry the `KnowledgeBaseLineage` source, so the server removes only its own
  edges when a knowledge base leaves the list.
- **When.** An application's edges are reconciled after it is created and after every
  update, whether or not the update changed the list. The reconcile reads the stored
  application, adds the missing edges, then reads it again and removes its own edges from knowledge
  bases it no longer lists, so the last of two racing saves decides the edges.
- **Other writers.** An existing edge between the knowledge base and the application with any other
  source is neither replaced nor removed.
- **Any entity type.** A knowledge base may be any entity the lineage graph holds. A reference to an
  entity that does not exist is skipped with a warning, and the other knowledge bases still get
  their edges.
- **Data sources.** `dataSources` lists what an application can reach, not what its answers are
  built from, so it draws no edges.
- **Authorization.** Changing the list writes lineage, so any change needs EditLineage on the
  application, and each knowledge base a write adds needs EditLineage on it too, as `PUT` and
  `DELETE /v1/lineage` need on an edge's ends. Unlike Dashboard to Chart lineage, where the
  dashboard being written is the upstream end, the upstream end here is another asset. Taking a
  knowledge base off the list needs nothing on that asset, so one since deleted can still leave. A
  reference counts as already listed only with the same ID and type, so giving a listed ID another
  type is an addition. An added reference without an ID or type is refused, since an MCP create
  skips the schema check; an entry stored before this rule stays and blocks no other edit. A PUT
  that omits the list keeps the stored one, so it needs no EditLineage.
- **Where the check runs.** In the application's write, through
  `AIApplicationRepository.authorizeWrite`
  (ADR:2026-11-03-metric-writes-run-the-same-checks-through-rest-and-mcp), so REST and the MCP
  `create_entity` and `patch_entity` tools refuse the same writes and a new endpoint or tool needs
  nothing. It runs after the policy check every PATCH gets, so a caller who may not edit the
  application cannot learn its stored values from a failed `test`.
- **Applications saved before 2.2.0.** A 2.2.0 data migration step
  (`KnowledgeBaseLineageBackfill`) adds the edges their lists are missing, with rows and SQL
  (ADR:2026-11-11-a-data-migration-carries-its-own-logic), and leaves stored edges as they are.
  Soft-deleted ends get theirs, so a restore brings the lineage back. A deleted edge takes one from
  the domain and data product rollups, so an added edge nobody counted would take another edge's
  count: when the step adds edges it recounts both rollups with the 2.1.2 rebuilds. The domain
  rebuild reads domains in effect through the running server, which makes the step a named exception
  in `MigrationArchitectureTest`.
- **Ordering.** The edges are written after the application's transaction commits, each as its own
  lineage write, because a lineage write takes its guard locks first in its own transaction. The
  application save and its edges are therefore not atomic.

## Consequences

Every client that writes an application gets the edges, and a re-save with unchanged knowledge bases
writes nothing. Each update costs a few reads to reconcile. Reconciling on every update means an
application whose edge write failed gets its edges at its next save of any kind. The migration
writes database rows only, so the lineage views show the backfilled edges after a reindex. On an
install where it adds edges, it reads all of `entity_relationship` once to recount the rollups; on
any other it reads only the applications.
