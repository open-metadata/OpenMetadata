# ColumnTypeParser normalizes whitespace in type names, but keeps deleting it from struct field names

- **Status:** Accepted
- **Revisions:** v1 2026-12-18 (initial)
- **Deciders:** ksaiharshavinay, IceS2 (split scope)
- **Guard:** `test_multiword_type_names_are_not_unknown`,
  `test_multiword_struct_children_exact_types_and_unchanged_child_names`,
  `test_struct_child_names_keep_old_space_stripping` and
  `test_spaced_type_strings_keep_old_results` in
  `ingestion/tests/unit/test_column_type_parser.py`
- **Related:** #40993, #40994

## Context

`_parse_datatype_string` deleted every space before lookup, so multi-word types
(`double precision`, `character varying(255)`, `timestamp with time zone`,
`interval day to second`) did not match `_SOURCE_TYPE_TO_OM_TYPE` and ingested
as UNKNOWN, including nested struct and array children. The same deletion
rewrote spaced struct field names in the parser output, so `zip code` ingested
as the child name `zipcode`.

Fixing both at once would rename nested children and their FQNs on re-ingest
(`zipcode` to `zip code`), and the old stored name has already lost the space,
so no clean migration can be defined from stored metadata alone. The type fix
needs no rename: the column keeps its name and FQN and only gets its real type.

## Decision

`_parse_datatype_string` normalizes whitespace instead of deleting it before
the type lookup: runs collapse to one space, whitespace is removed on both
sides of `< , : ( [ {` and before `> ) ] }`, and other spaces are kept, so
multi-word type names survive, lowercased, to the lookup. Struct field names
then delete their spaces again, exactly as before this change, so nested child
names and FQNs are unchanged. Preserving spaced child names is a separate
change, to land with whatever upgrade handling the maintainers choose.

## Consequences

Multi-word types that have a mapped key resolve to that OpenMetadata type
instead of UNKNOWN; unmapped spellings (for example
`timestamp with local time zone`, `bit varying`, or an interval with precision
parts) stay UNKNOWN, as before. The first re-ingest records a `dataType` change
and a new table version for affected columns, under the same name and FQN. The
display string keeps spaces inside type and field names (lowercased, runs
collapsed, spaces around structural punctuation removed), so a struct with
spaced field names, and complex types such as `map<string,double precision>`,
also get a new `dataTypeDisplay` (and a new table version) on re-ingest even
when the resolved type does not change, and the displayed signature can show
`zip code` while the child is still named `zipcode`. Nested child names keep the
historical space-stripped form (`zip code` stays `zipcode`, including nested
structs, arrays of structs, and backtick-quoted names; other whitespace in a
name, such as a tab, now collapses to a space first and is deleted too), so
connectors that store parser child names directly, and DuckDB, which restores
DuckDB's original
field names, see no child rename. The remaining defect is deliberate and
documented here: spaced struct field names still lose their spaces, and
`zip code` and `zipcode` in one struct still map to the same child name, until
the separate rename change lands. Reverting would bring back UNKNOWN types.
