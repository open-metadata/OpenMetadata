# The Lobster database alias map is one JSON string on the connection

- **Status:** Accepted
- **Revisions:** v1 2026-12-17 (initial)
- **Deciders:** Akash Verma
- **Guard:** Collate `test_lobster_lineage.py::TestDatabaseAliasMap`
- **Related:** ADR:2026-12-16-lobster-connection-also-offers-a-lobster-database;
  ADR:2026-10-14-dbt-catalog-mapping-resolves-engine-database-names

## Context

A Lobster profile names its input database by an alias set up in Lobster_data, not by a server or
database name, and neither export nor the Lobster database says which database an alias points
to. The connector so looked up every table of a profile's input SQL in every
`lineageInformation.dbServiceNames` service, and a table name found in two databases got no edge.
One customer has 34 aliases, so the mapping has to be entered in one go, in the UI and in YAML, for
every source the connection offers.

## Decision

`lobsterConnection.json` has `databaseAliasMap`, a string holding a JSON object, default `"{}"`,
as Data360's `serviceMapping` does. Each key is a Lobster alias and each value names an OpenMetadata
database service, or `service.database`. A string is used instead of an object map because the
connection form renders an object map as one key and value row per entry, and a JSON string can be
pasted whole.

The Collate connector parses a mapped profile's SQL in the dialect of the mapped service and looks
each table up there first, with the mapped database filling a database the SQL leaves out. A table
not found there, and every unlisted alias, is searched as before in every `dbServiceNames` service,
so a wrong or stale entry never removes an edge the search would find. Keys match in any case, so
an entry need not copy the case each export writes. Invalid JSON, a value that is not an object, and an
entry that does not name a service or `service.database` are reported as warnings and skipped; the
run does not fail, because lineage is an extra of the metadata run, as storage's `defaultManifest`
treats a broken manifest.

## Consequences

The field is shared by the export and the database sources. The connection form shows it as a
one-line text field; a multi-line widget needs a UI change in both repositories and is left out.
Nothing matches aliases to databases by name automatically, and unmatched aliases are not listed at
the end of a run; either can be added later without changing the field.
