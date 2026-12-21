# ColumnTypeParser normalizes whitespace in type names, but keeps deleting it from struct field names

- **Status:** Accepted
- **Revisions:** v1 2026-12-18 (initial); v2 2026-12-21 (whitespace normalized
  after splitting field name from type, so a tab in a quoted name stays
  distinct from a space)
- **Deciders:** ksaiharshavinay, IceS2 (split scope)
- **Guard:** `test_multiword_type_names_are_not_unknown`,
  `test_multiword_struct_children_exact_types_and_unchanged_child_names`,
  `test_struct_child_names_keep_old_space_stripping`,
  `test_spaced_type_strings_keep_old_results` and
  `test_tab_in_quoted_struct_field_name_stays_distinct_from_space` in
  `ingestion/tests/unit/test_column_type_parser.py`
- **Related:** #40993, #40994

## Context

`_parse_datatype_string` deleted every space before lookup, so multi-word types
(`double precision`, `character varying(255)`, `timestamp with time zone`,
`interval day to second`) did not match `_SOURCE_TYPE_TO_OM_TYPE` and ingested
as UNKNOWN, including nested struct and array children. The same deletion
rewrote spaced struct field names in the parser output, so `zip code` ingested
as the child name `zipcode`.

Rejected alternative: fixing both at once would rename nested children and
their FQNs on re-ingest (`zipcode` to `zip code`), and the old stored name has
already lost the space, so no clean migration can be defined from stored
metadata alone. This change does not do that. The type fix needs no rename:
the column keeps its name and FQN and only gets its real type.

## Decision

`_parse_datatype_string` does not normalize whitespace on the whole
expression. Each struct field name is split from its type first; whitespace
is normalized only in the type part (runs collapse to one space, spaces
around structural punctuation are dropped), so multi-word type names survive,
lowercased, to the lookup, including a tab-separated spelling such as
`double<TAB>precision`. Struct field names delete their spaces exactly as
before this change and keep any other whitespace, so nested child names and
FQNs are unchanged and a quoted `zip<TAB>code` stays distinct from
`zip code`, as it did before. Preserving spaced child names is a separate
change, to land with whatever upgrade handling the maintainers choose.

## Consequences

Multi-word types that have a mapped key resolve to that OpenMetadata type
instead of UNKNOWN; unmapped spellings (for example `timestamp with local time
zone`, `bit varying`, or `interval day(3) to second(6)`) stay UNKNOWN, as
before. The first re-ingest records a `dataType` change and a new table version
for affected columns, under the same name and FQN. The display string keeps the
source spacing inside field names and normalized spacing inside type names
(lowercased, type whitespace runs collapsed, spaces around structural
punctuation in type parts removed), so a struct with spaced field names, and
complex types such as `map<string,double precision>`, also get a new
`dataTypeDisplay` (and a new table version) on re-ingest even when the resolved
type does not change, and the displayed signature can show `zip code` while the
child is still named `zipcode`. Nested child names keep the historical
space-stripped form (`zip code` stays `zipcode`, including nested structs,
arrays of structs, and backtick-quoted names; a tab in a quoted name is kept, so
`zip<TAB>code` and `zip code` remain two distinct children), so connectors that
store parser child names directly, and DuckDB, which restores the original field
names, see no child rename. The remaining defect is deliberate and documented
here: spaced struct field names still lose their spaces, and `zip code` and
`zipcode` in one struct still map to the same child name, until the separate
rename change lands. Reverting would bring back UNKNOWN types.
