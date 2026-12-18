# ColumnTypeParser normalizes whitespace in type strings instead of deleting it

- **Status:** Accepted
- **Revisions:** v1 2026-12-18 (initial)
- **Deciders:** ksaiharshavinay
- **Guard:** `test_multiword_type_names_are_not_unknown`,
  `test_multiword_struct_children_exact_types_and_spaced_names` and
  `test_spaced_type_strings_keep_old_results` in
  `ingestion/tests/unit/test_column_type_parser.py`
- **Related:** #40993, #40994

## Context

`_parse_datatype_string` deleted every space before lookup, so multi-word types
(`double precision`, `character varying(255)`, `timestamp with time zone`,
`interval day to second`) did not match `_SOURCE_TYPE_TO_OM_TYPE` and ingested
as UNKNOWN, including nested struct and array children. The same deletion
rewrote spaced struct field names in the parser output, so `zip code` and
`zipcode` in one struct mapped to the same child name.

## Decision

`_parse_datatype_string` normalizes whitespace instead of deleting it: runs
collapse to one space, whitespace is removed on both sides of `< , : ( [ {`
and before `> ) ] }`, and other spaces are kept. Multi-word type names and
spaced struct field names therefore survive, lowercased, in the parser output.

## Consequences

Multi-word types resolve to their mapped OpenMetadata type instead of UNKNOWN;
the first re-ingest records a `dataType` change and a new table version for
affected columns. Connectors that store parser child names directly (not
DuckDB, which restores DuckDB's original field names) get new nested child
names and FQNs on re-ingest when a field name contains whitespace (`zip code`,
not `zipcode`; `zip  code` becomes `zip code`). Metadata and references
attached under the old child FQN do not move automatically. Reverting would
bring back UNKNOWN types and rename those children back.
