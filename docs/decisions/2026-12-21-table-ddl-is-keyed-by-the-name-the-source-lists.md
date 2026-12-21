# Table DDL is keyed by the name the source lists, whatever name it is reflected by

- **Status:** Accepted
- **Revisions:** v1 2026-12-21 (initial)
- **Deciders:** Ingestion (OpenMetadata)
- **Guard:** `ingestion/tests/unit/source/database/test_ddl_reflection_signatures.py`
- **Related:** #40893, #41131

## Context
`get_all_table_ddls` reflects a schema with `MetaData.reflect`, which takes the names
`get_table_names` returns as normalized (lowercase for a case-insensitive name). Oracle's override
returns the data dictionary names (`CUSTOMERS`) because entity names, and every lookup keyed by
them, depend on that. Reflecting `CUSTOMERS` as a normalized name asks Oracle for a quoted,
case-sensitive table that does not exist, so the whole schema lost its DDL.

## Decision
1. A source whose `get_table_names` returns names SQLAlchemy has not normalized registers its
   dialect name in `UNNORMALIZED_TABLE_NAME_DIALECTS` (`metadata.utils.sqlalchemy_utils`). Oracle
   is the one today.
2. For such a dialect, `get_all_table_ddls` reflects each table by `dialect.normalize_name(name)`,
   with its foreign key targets, and stores the DDL under the listed name, the key the source
   looks it up by.
3. Entity names do not change: the fix is in DDL reflection, not in `get_table_names`.

## Consequences
A new dialect that overrides `get_table_names` with raw dictionary names gets no table DDL until it
registers. Reflecting table by table costs one round of reflection queries per table instead of
per schema, for the registered dialects only.
