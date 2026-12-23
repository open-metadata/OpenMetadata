# A foreign key referred column uses the stored column FQN

- **Status:** Accepted
- **Revisions:** v1 2026-12-22 (initial)
- **Deciders:** @IceS2
- **Guard:** `test_metadata.py::test_cross_schema_foreign_key_persists_encoded_columns` in the PostgreSQL integration suite
- **Related:** #40462, #41024, #41273, #41342

## Context

`tableConstraints[].referredColumns` carries column FQNs from ingestion to the server. A source
column named `part.id` has a dot in its stored name but occupies one segment of the FQN. A name
containing a literal quote uses the same reserved keyword as the stored column name.

## Decision

SQL ingestion preserves the resolved parent table FQN and appends the reflected column as one
segment, using `quote_name(replace_separators(column))`. Immediate and deferred foreign keys use
the same construction. The server removes the FQN quoting before comparing that segment with a
stored column name, retaining any reserved keywords. Cleanup keeps the original FQN segment for
matching foreign keys to columns that were actually removed.

## Consequences

Foreign keys to dotted or literal-quote column names use the existing FQN format. A type change
under the same stored name preserves the key, and dropping that column removes the key.
