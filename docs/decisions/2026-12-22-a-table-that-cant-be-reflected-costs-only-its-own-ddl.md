# A table that can't be reflected costs only its own DDL

- **Status:** Accepted
- **Revisions:** v1 2026-12-22 (initial)
- **Deciders:** Ingestion (OpenMetadata)
- **Guard:** `ingestion/tests/unit/utils/test_sqlalchemy_utils_ddl.py`, `ingestion/tests/integration/postgres/test_postgis_ddl.py`
- **Related:** #40870, #40893, #40976, ADR:2026-12-21-table-ddl-is-keyed-by-the-name-the-source-lists

## Context
`get_all_table_ddls` reflects a schema in one `MetaData.reflect` call. One table SQLAlchemy can't
reflect, such as one with a column type it can't build, fails that call, and every table in the
schema lost its DDL.

## Decision
1. A schema is reflected at once where it can be. When that fails, its tables are reflected one
   by one, each with `Table(..., autoload_with=...)` and `resolve_fks=False`, so a table that fails
   costs no other table its DDL, and the schema is not listed again for each table.
2. After that pass, each foreign key's target is loaded on its own, without its own foreign keys.
   A key to another schema is kept this way.
3. A foreign key whose target can't be reflected is left out of the referencing table's DDL, with
   a warning. The referencing table and its column keep their DDL.
4. Only the requested schema's tables are stored; tables of other schemas are only key targets.

## Consequences
The fallback costs one round of reflection queries per table instead of per schema, only for a
schema that fails at once. A table's DDL can lack a foreign key that exists in the source, when
that key's target can't be reflected.
