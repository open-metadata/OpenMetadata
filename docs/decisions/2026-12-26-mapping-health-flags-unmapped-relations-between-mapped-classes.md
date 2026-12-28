# Mapping health flags unmapped relations between mapped classes

- **Status:** Accepted
- **Revisions:** v1 2026-12-26 (initial)
- **Deciders:** Ontology Studio maintainers
- **Guard:** `OntologyMappingHealthRulesTest`, `IndependentOntologyMappingHealthIT`
- **Related:** ADR:2026-11-21-a-table-binding-says-how-its-rows-become-records

## Context

`GET /v1/ontologies/{id}/mappingHealth` checks table bindings for missing identity tables,
unassigned roles, key/type mismatches, unconfirmed joins, and relation columns bound without a join
(`relationColumnWithoutJoin`). When an `OBJECT` property exists in the ontology model between two
classes that both have identity tables, but no column on the domain class's tables has been bound
to that property at all, Mapping health emitted no finding and reported the mapping as healthy.
Expanding a record along that relation in Live data then failed with no join.

## Decision

An `OBJECT` property whose domain class and range class are both viewable by the caller and both
have a live identity table is reported once per domain class as `relationWithoutJoin` when no table
binding of the domain class already joins to the range class's identity table on that property and
no table binding of the domain class already binds that property without a join (an unjoined column
binding is left to `relationColumnWithoutJoin` to avoid double-reporting).

- `concept` names the domain class, `property` names the `OBJECT` property (when viewable by the
  caller), `asset` names the domain class's identity table (when viewable), and `relatedAsset`
  names the range class's identity table (omitted when the target table is hidden from the caller).
- Because the finding is emitted when a concept first enters the cursor's `settled` set, cursor-paged
  reads never duplicate `relationWithoutJoin` across pages.
- Relations whose range class is hidden from the caller are filtered out via `targets.viewable`
  before checking range identity tables, so Mapping health never reveals whether a hidden class is
  mapped.

## Consequences

Mapping health now surfaces unmapped model relations between mapped classes before a user hits a
missing-join error in Live data. Consumers reading `OntologyMappingHealth` (such as Collate UI)
handle `relationWithoutJoin` alongside `relationColumnWithoutJoin`.
