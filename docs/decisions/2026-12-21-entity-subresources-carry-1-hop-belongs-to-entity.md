# Every entity-owned RDF sub-resource carries a direct 1-hop om:belongsToEntity edge

- **Status:** Accepted
- **Revisions:** v1 2026-12-21 (initial)
- **Deciders:** RDF / Knowledge Graph maintainers
- **Guard:** `RdfEntityOwnershipBenchmarkTest`, `RdfPropertyMapperTest`, `RdfOwnedResourcesTest`
- **Related:** PR #41300, ADR:openmetadata-collate/2026-12-21-knowledge-graph-chained-expand-and-empty-query-diagnosis

## Context

OpenMetadata's RDF projection attaches entity-owned sub-resources — columns and nested struct
child columns, table constraints and constraint members, extensions and extension properties,
lifecycle and access details, custom properties, and pipeline executions — under their
owning top-level entity (`Table`, `DashboardDataModel`, `Pipeline`, `Topic`, `Container`,
`Worksheet`, `GlossaryTerm`, `Metric`, etc.) via forward edges (`om:hasColumn`,
`om:hasChildColumn`, `om:hasConstraint`, `om:hasConstraintMember`, `om:hasExtension`,
`om:hasExtensionProperty`, `om:hasLifeCycle`, `om:hasCustomProperty`, `prov:used`).

Resolving a sub-resource back to its owning entity for visibility filtering or access control
required multi-branch reverse property paths (`^om:hasChildColumn*/^om:hasColumn`,
`^om:hasExtensionProperty?/^om:hasExtension`, `^om:hasConstraint`, etc.), forcing recursive graph
traversals across arbitrary nesting depth on every ownership check.

## Decision

1. **Direct 1-hop ownership predicate (`om:belongsToEntity`).** Every entity-owned sub-resource
   projected during `RdfPropertyMapper` / `RdfTableKeyMapper` / `RdfActivityMapper` translation
   emits exactly one `om:belongsToEntity` triple pointing to its owning top-level entity IRI
   (`rdfs:subPropertyOf dct:isPartOf`, `rdfs:range om:Entity`, `om:projectionStatus om:Stored`).
   For nested sub-resources (child columns at any depth, `ConstraintMember`, `ExtensionProperty`,
   `AccessDetails`), `om:belongsToEntity` points directly to the top-level entity, not to the
   intermediate parent sub-resource. **Shared or referenced resources (e.g. foreign-key
   `referredColumns`, tags, users, teams, domains, glossary terms, or other top-level entities)
   must never carry `om:belongsToEntity`**, because any subject carrying `om:belongsToEntity` is
   treated as owned by the target entity and deleted whenever that entity is updated or deleted.
2. **Coexistence with forward structural edges.** Existing forward edges (`om:hasColumn`,
   `om:hasChildColumn`, `om:hasConstraint`, `om:hasConstraintMember`, `om:hasExtension`,
   `om:hasExtensionProperty`, `om:hasLifeCycle`, `om:hasCustomProperty`, `prov:used`) remain
   unchanged so existing SPARQL queries and pre-reindex graphs keep working without migration.
3. **Update and delete reconciliation invariant.** `RdfOwnedResources.ownedTriplesPattern()` and
   `RdfOwnedResources.ownedSubjects()` match `?subject om:belongsToEntity ?entity` alongside the
   legacy `has*` patterns so both `RdfEntityScope` (entity updates) and
   `RdfRepository.buildEntityDeleteUpdate` (entity deletion) reconcile and delete all owned
   sub-resources and incoming `om:belongsToEntity` triples atomically — without leaking orphans
   on delete or leaving stale sub-resources on update.
4. **Cross-repo compatibility.** Downstream SPARQL consumers (such as Collate's
   `TableVisibility`) may query `om:belongsToEntity` as a 1-hop fast path while keeping legacy
   reverse-path fallbacks until all graphs are reindexed.

## Consequences

- **Easier:** Ownership and visibility checks for any entity sub-resource resolve in a single
  indexed triple lookup instead of multi-branch arbitrary-length property paths.
- **Forbidden:** Emitting `om:belongsToEntity` from any shared/referenced resource (FK
  `referredColumns`, tags, users, teams, glossary terms, etc.) or from any sub-resource not
  projected as part of the owning entity's `toRdf(entity)` write, because
  `RdfOwnedResources.ownedTriplesPattern()` deletes all subjects matched by
  `?subject om:belongsToEntity ?entity` on every entity update (`RdfEntityScope`) and deletion
  (`RdfRepository.buildEntityDeleteUpdate`).
- **Cost:** One additional triple per owned sub-resource in Fuseki.
- **Revisit if:** Quality measurements or pipeline executions move out of `RdfPropertyMapper`'s
  entity projection into independent event-driven writes; in that case they must either keep a
  distinct non-owned predicate or be excluded from `RdfOwnedResources.ownedTriplesPattern()`.
