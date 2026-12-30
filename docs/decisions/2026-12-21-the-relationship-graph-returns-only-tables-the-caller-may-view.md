# The relationship graph returns only tables the caller may view

- **Status:** Accepted
- **Revisions:** v1 2026-12-21 (initial)
- **Deciders:** OpenMetadata maintainers (search, graph and access control)
- **Guard:** `EntityRelationshipVisibilityIT` (run with Search policy enforcement on and off)
- **Related:** open-metadata/OpenMetadata#41288, ADR:2026-11-03-a-listing-returns-only-rows-the-caller-may-read,
  ADR:2026-11-13-a-listing-filters-its-rows-in-sql-compiled-from-the-callers-policies

## Context
The table relationship graph (`/v1/tables/entityRelationship`) and the schema relationship graph
(`/v1/databaseSchemas/entityRelationship`) return tables, the edges between them and, on each node,
counts and references to its neighbours. A listing never returns a row its item endpoint refuses,
and the graph is a listing of tables, so it follows the same rule.

## Decision
- Both routes leave out every table the caller may not view: as a node, as either end of an edge,
  and as a neighbour counted or referenced by a node that is returned. A table that is not
  returned is not named anywhere in the response, including the foreign-key fields of the tables
  that are returned.
- Tables named only in foreign keys are resolved by name in batches and decided with the same
  view check; a name that does not resolve is left out.
- Each node's upstream and downstream counts are capped independently to the neighbours that are
  returned.
- The schema route pages with the caller's access scope. With Search policy enforcement on, its
  `paging.total` counts only the tables of the schema the caller may view. With enforcement off,
  `paging.total` counts every table of the schema, while each page still leaves out the tables the
  caller may not view, as `/v1/search/query` does.

## Consequences
A page of the schema graph can hold fewer nodes than its `limit` when enforcement is off, and the
total can exceed what the pages add up to. Making the total exact with enforcement off needs the
access conditions applied in the search query, as the listing record describes for database
listings. Each graph request costs one view check per table it would otherwise return.
