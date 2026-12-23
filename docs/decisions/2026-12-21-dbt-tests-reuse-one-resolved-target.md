# A dbt test uses one resolved target for its definition, case, and results

- **Status:** Accepted
- **Revisions:** v1 2026-12-21 (initial)
- **Deciders:** Ingestion maintainers
- **Guard:** `TestDbtTestOnMissingColumn` in `ingestion/tests/unit/ingestion/source/database/dbt/test_dbt.py`
- **Related:** #39871, #40796, #41254; ADR:2026-10-27-nested-column-dq-tests-address-nested-paths; ADR:2026-11-29-a-test-case-entity-link-carries-its-column-path-verbatim

## Context

A dbt manifest can put a column path or a SQL expression in `column_name`. An identifier pattern
can reject a real column such as `order-id`. Once a catalog lookup identifies the column, passing
the raw manifest string to the entity-link builder can lose the path's boundaries or use reserved
delimiters.

## Decision

Resolve the target once per dbt test record. A recognizable identifier path retains its scope.
For an ambiguous name, a match in the target table supplies the column's stored path. Without a
match or a way to represent the name in an entity link, the expression is table-scoped. A
recognizable column path absent from known metadata still produces a missing-column warning for
a new case.

Reuse an existing case's differently spelled link only when it resolves to the same column.
Use the chosen link for case creation and derive the result FQN from that same link.

## Consequences

The definition, case, and result agree on the target. An ambiguous name requires a table lookup,
and a different legacy spelling can require a case lookup. The resolved target is reused by all
stages of that dbt test.
