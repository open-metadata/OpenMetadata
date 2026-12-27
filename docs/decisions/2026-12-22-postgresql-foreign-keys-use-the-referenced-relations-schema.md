# Schema-qualified PostgreSQL foreign keys use the referenced relation's schema

- **Status:** Accepted
- **Revisions:** v1 2026-12-22 (initial)
- **Deciders:** @IceS2
- **Guard:** `test_foreign_keys.py::test_target_schema_omitted_from_constraint_definition` and `test_metadata.py::test_cross_schema_foreign_key_persists_encoded_columns` in the PostgreSQL suites
- **Related:** #40462, #41342, ADR:2026-12-22-a-foreign-key-referred-column-uses-the-stored-column-fqn

## Context

`pg_get_constraintdef()` can render `REFERENCES parent(id)` when `public.parent` is visible in
the search path. A child in another schema can also have a same-named table in its own schema, so
the omitted qualifier does not identify which table the foreign key references.

## Decision

When `get_foreign_keys` receives a schema, it uses the referenced relation's catalog namespace
for `referred_schema`. `POSTGRES_FETCH_FK` already selects that namespace as `conschema` by
joining `pg_constraint.confrelid` to the referenced relation and following its `relnamespace`.
Calls with no schema retain SQLAlchemy's search-path behavior, including the
`postgresql_ignore_search_path` option.

## Consequences

Schema-qualified ingestion resolves the parent to the schema PostgreSQL recorded, even when the
rendered definition omits the qualifier. The existing query supplies the namespace in the same
catalog read.
