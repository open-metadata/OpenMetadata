# Undeclared foreign-key cardinality is inferred from child unique keys

- **Status:** Accepted
- **Revisions:** v1 2026-12-20 (initial)
- **Deciders:** OpenMetadata RDF maintainers
- **Guard:** `RdfTableKeyProjectionTest`, `RdfOntologyContractTest`
- **Related:** #41096, ADR:2026-11-13-column-uniqueness-means-the-column-alone-is-unique

## Context

Most ingested foreign-key constraints do not populate `relationshipType`. Graph consumers and
query planners still need to know whether joining on a foreign key can multiply rows, without
confusing an inferred value with a declared `om:relationshipType`.

## Decision

When a `FOREIGN_KEY` `om:TableConstraint` has no declared `relationshipType` and names at least
one column, RDF projection emits `om:inferredCardinality` on the constraint resource with value
`"ONE_TO_ONE"` or `"MANY_TO_ONE"`:

- `"ONE_TO_ONE"` only when the foreign key's columns cover at least one unique key of the child
  table: a declared `PRIMARY_KEY` or `UNIQUE` table constraint, the composite `PRIMARY_KEY` formed
  by column-level `PRIMARY_KEY` markers when no table-level `PRIMARY_KEY` is declared, or a
  column-level `UNIQUE` / `NOT_NULL_UNIQUE` marker.
- `"MANY_TO_ONE"` otherwise, including foreign keys over a proper subset of a composite primary
  key.
- `om:inferredCardinality` is never emitted when `om:relationshipType` is declared.

Singleton column uniqueness for cardinality inference uses the same `UNIQUE` and `NOT_NULL_UNIQUE`
markers that `retractSharedUniqueness` preserves for `om:isUnique`, keeping inferred cardinality
consistent with column uniqueness in the graph.

## Consequences

Consumers can distinguish declared cardinality (`om:relationshipType`) from schema-inferred
cardinality (`om:inferredCardinality`) and rely on `ONE_TO_ONE` only when child uniqueness is
backed by a key. Changing the inference rule or predicate name requires updating both the ontology
(`openmetadata.ttl`) and downstream SPARQL consumers.
