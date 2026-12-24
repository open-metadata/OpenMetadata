# An OpenLineage field resolves through the stored columns, and a column it creates takes the connector's reserved-keyword name

- **Status:** Accepted
- **Revisions:** v1 2026-11-01 (initial) · v2 2026-12-11 (every control character gets a keyword) · v3 2026-12-24 (the server matches a field ignoring case, like the connector)
- **Deciders:** ccurve1870
- **Guard:** `OpenLineageMapperTest` (incl. `mapRunEvent_fieldInAnotherCase_reachesTheStoredColumn`), `OpenLineageColumnMapperTest`, `test_custom_basemodel_validation.py::test_every_control_character_is_stored_in_a_name_the_server_accepts`, `test_openlineage.py::test_get_column_lineage_uses_stored_fqn_of_special_column_names`, `OpenLineageLineageResolutionIT#columnLineage_reachesStoredColumnsOfSpecialFieldNames`
- **Related:** #36788, #35969, #30211, #31651, #25447

## Context
OpenLineage producers report columns as the source names them, so a field can be `a>b` or `c.d`.
Since #30211 a column name cannot hold `::`, `>`, `"` or control characters, and connectors store
keywords in their place (`a__reserved__arrow__b`). A dot stays in the name and is quoted in the FQN
(`"c.d"`). A column FQN built by appending a field to the table FQN therefore misses these columns,
and `LineageRepository.validateLineageDetails` drops the entry without reporting it. Quoting every
dotted field is no answer either: `s.x` also names the child `x` of a struct `s`, and that FQN is
not quoted.

## Decision
- A column FQN in OpenLineage lineage comes from the stored column, never from the field name
  alone.
- On the server (`OpenLineageMapper`), a field resolves against a table's stored columns by the
  dotted path of their names: first as sent, then with reserved keywords, then ignoring case (see
  v3), and only then as `<datasetFqn>.<field>`. Trying it as sent first keeps a column stored with a
  raw `>` matching.
  Datasets that are not tables always use `<datasetFqn>.<field>`.
- In the connector (`OpenlineageSource._match_column_fqn`), a field matches a fetched column by
  case-insensitive name and takes that column's `fullyQualifiedName`. A fetched name has its
  reserved characters decoded, so it cannot be used to rebuild the FQN.
- A column created from an event takes `OpenLineageColumnMapper.toStoredName`, which must produce
  what `replace_separators` in `custom_basemodel_validation.py` produces: `::`, `>`, `"`, newline,
  carriage return and tab become `__reserved__colon__`, `__reserved__arrow__`,
  `__reserved__quote__`, `__reserved__newline__`, `__reserved__carriage_return__` and
  `__reserved__tab__`, and every other character in `\x00`-`\x1f` becomes `__reserved__x<hh>__`.

## Consequences
- A later metadata ingestion updates a column created from an event instead of adding a second one.
- The keyword list lives in Python and Java, and no test ties the two together: changing one means
  changing the other.
- A column literally named `s.x` and the child `x` of a struct `s` in the same table share one
  field path, so a field reaches the one that comes later in the table.
- An event with column lineage reads the stored columns of its outputs and of each input it
  references, once per event.

## Amendment

v2 (2026-12-11): the keyword list covered only newline, carriage return and tab of the control
characters #30211 refuses, so a table with any other control character in a column name, such as a
vertical tab, was rejected whole. Every other character in `\x00`-`\x1f` is now stored as
`__reserved__x<hh>__`, its code in two lower-case hex digits (`\x0b` is `__reserved__x0b__`), and
decoded back on fetch. Newline, carriage return and tab keep their named keywords, so names stored
before this still match. `OpenLineageColumnMapper.toStoredName` writes the same hex form, so an
OpenLineage field holding one of these characters reaches its stored column, and a column created
from an event takes the name a later metadata ingestion stores.

v3 (2026-12-24): a producer can report a column in another case than the catalog stores it. Spark
reads an Iceberg table's schema as written (`UserUUID`), while the Athena and Glue connectors store
the same column as `useruuid`. The server built `<datasetFqn>.UserUUID`, `validateLineageDetails`
dropped it, and only the table edge reached the lineage graph; the connector has matched ignoring
case since #31651. The server now tries a field ignoring case after its exact and reserved-keyword
spellings, through `OpenLineageColumnMapper.fqnsByLowerCaseFieldPath`. A lower-case path that two
stored columns share (`id` and `Id`) is left out of that lookup, so such a field keeps its spelling
and is dropped rather than reaching a column it does not name; an exact match still wins.
