# Power BI DirectLake lineage links a source table only when exactly one table matches

- **Status:** Accepted; the last Decision bullet ("Every other parser keeps first-hit
  resolution") superseded by
  ADR:2026-12-16-powerbi-sql-connector-lineage-without-database-links-only-a-unique-table
- **Revisions:** v1 2026-12-03 (initial); v2 2026-12-15 (no `schemaName`; renamed columns)
- **Deciders:** lboscherie-prog
- **Guard:** `test_directlake_renamed_table_lineage_searches_source_table` and
  `test_parse_table_info_from_directlake_entity_source` in
  `ingestion/tests/unit/topology/dashboard/test_powerbi.py`
- **Related:** #39643, #39644

## Context
For a DirectLake table, the admin scanner `scanResult` gives the source table as a bare name in
`source[0].expression` and its schema in `source[0].schemaName`. `schemaName` is not in the
documented `ASMashupExpression` contract, but real responses carry it (DirectLake on SQL endpoint
and on OneLake). The table level names no database or lakehouse, so the lineage search is
`<service>.*.<schema>.<table>`, with `*` for the service unless `dbServicePrefixes` sets one. The same
`schema.table` commonly exists in several lakehouses (dev and prod workspaces, medallion copies). The
other Power BI parsers take the first search hit; doing so here could link a model to another
environment's table, depending on search order.

## Decision
- When no M parser matches and the expression is a bare identifier (`[\w-]+`),
  `_parse_table_info_from_source_exp` returns `{"schema", "table"}` with `unique_match: True`.
  `schemaName` narrows the search when present; a lakehouse without schemas gives none, and the
  search is then `<service>.*.*.<table>`.
- For entries flagged `unique_match`, `_get_table_and_datamodel_lineage` fetches every match and
  creates the table → data model edge only if exactly one table matches. With more than one match
  it creates no edge and logs at debug level.
- When the expression is not a bare identifier, the branch does not apply: the table keeps the
  existing fallback to the model table name.
- A model column with no same-named warehouse column links to the warehouse column whose name is
  equal once case, spaces and punctuation are dropped (`Card Number` from `card_number`), only when
  exactly one column matches. The scan has no `sourceColumn`, so this is the only signal it gives.
- Every other parser keeps first-hit resolution; this record does not change them.

## Consequences
A table renamed in a DirectLake model gets lineage when its `schema.table` is unique across the
searched services; an ambiguous one gets no edge instead of a possibly wrong one. Users disambiguate
with `dbServicePrefixes` (service and database), which narrows the search to one table. Column
lineage for a column renamed beyond case, spacing and punctuation (`Amount` from `amt_eur`) is
still not resolved, since the scan returns no `sourceColumn`; resolving it needs the model
definition (Fabric `getDefinition`, which requires write access to the model). Revisit if the scan starts exposing the lakehouse at table level, or if the other
parsers move to unique-match resolution.
