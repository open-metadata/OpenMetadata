# Power BI lineage without a database links a source table only when exactly one table matches

- **Status:** Accepted (supersedes the last Decision bullet of
  ADR:2026-12-03-powerbi-directlake-lineage-links-only-a-unique-source-table)
- **Revisions:** v1 2026-12-16 (initial); v2 2026-12-23 (unqualified PostgreSQL tables, MySQL spelling)
- **Deciders:** ksaiharshavinay
- **Guard:** `test_parse_sql_source_parameterised_postgresql_catalog_access`,
  `test_parse_sql_source_mysql_catalog_access`,
  `test_create_dataflow_table_lineage_ambiguous_unique_match_creates_no_edge`,
  `test_directlake_renamed_table_lineage_searches_source_table` and
  `test_parse_sql_source_postgresql_dotted_and_unqualified_schema`,
  `test_parse_table_info_from_directlake_entity_source` in
  `ingestion/tests/unit/topology/dashboard/test_powerbi.py`
- **Related:** #40711, #40716,
  ADR:2026-12-03-powerbi-directlake-lineage-links-only-a-unique-source-table

## Context
The 2026-12-03 record limited `unique_match` resolution to the DirectLake bare-identifier
branch and kept first-hit resolution for every other parser. Parsing `PostgreSQL.Database`
and `MySQL.Database`/`MySql.Database` sources (#40711) reaches the same ambiguity through the SQL-connector
parsers: when the connector's database argument is a parameter, the expression names no
database, so the lineage search is `<service>.*.<schema>.<table>` and the same
`schema.table` can exist in several databases. Taking the first search hit could link a
model or dataflow to another environment's table, depending on search order. MySQL adds a
second case: a MySQL database is an OpenMetadata schema under a synthetic database, so
matching the connector's database argument as the database would never resolve.

## Decision
- The DirectLake rule from the 2026-12-03 record is unchanged: a bare-identifier source
  expression returns `{"schema", "table"}` with `unique_match: True`, and the edge is
  created only when exactly one table matches.
- `Sql.Database`, `PostgreSQL.Database` and `MySQL.Database`/`MySql.Database` sources whose database is
  unknown (a parameterised database argument, or a MySQL database held as the schema, see
  below) set `unique_match` and link a source table only when exactly one `schema.table`
  matches. This applies to catalog access, inline `[Query=...]` and `Value.NativeQuery`,
  in both data model and dataflow lineage; with more than one match no edge is created.
- A `MySQL.Database`/`MySql.Database` database argument maps to the OpenMetadata schema: it is the default
  schema for unqualified tables, the database part of the search stays a wildcard, and a
  database qualifier in the SQL is ignored.
- A `Sql.Database` or `PostgreSQL.Database` source that names its database keeps
  first-hit resolution; a MySQL source always matches on `schema.table` as above.
- An unqualified PostgreSQL table names no schema, so the same table can exist in
  several schemas of the named database. It also sets `unique_match` and links only
  when exactly one table matches, instead of taking the first across schemas. A
  dotted PostgreSQL qualifier is one quoted schema (for example `"sales.eu"`)
  unless its first part is the database the connector connected to.

## Consequences
A SQL-connector source with a parameterised database that previously linked to the first
hit now gets no edge when its `schema.table` is ambiguous, instead of a possibly wrong
one; users disambiguate with `dbServicePrefixes`. MySQL sources resolve on `schema.table`
where matching on the database never could. Revisit if the scan starts exposing the
resolved parameter values, or if the remaining parsers move to unique-match resolution.
