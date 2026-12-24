# Entity lists show the display name alone; column tables add the name only when it differs

- **Status:** Accepted
- **Revisions:** v1 2026-12-21 (initial)
- **Deciders:** UI and ingestion maintainers (#38690)
- **Guard:** `DisplayName.test.tsx`, `EntityNameUtils.test.tsx` (`hasDistinctDisplayName`),
  `SchemaTable.test.tsx`, `ModelTab.test.tsx`
- **Related:** #38690, #40321, ADR:2026-12-10-name-sorted-entity-lists-page-on-a-database-sort-key,
  ADR:2026-12-18-the-ui-shows-a-column-name-as-its-source-does

## Context
An entity's `name` is part of its unique key, so ingestion keeps it as the source identifier. For
some connectors that identifier means nothing to a reader: a Power BI report's `name` is a GUID,
and its title is the `displayName`. Lists that printed both put the GUID on every row. A column is
different: its `name` is the physical column name that people query with and that column search
matches.

## Decision
- **Entity lists** rendered through the shared `DisplayName` component (service assets, database
  schemas, schema tables, stored procedures) show the display name alone when it is
  set, and the name otherwise.
- **Column tables** (table, data model, file and worksheet columns) lead with the display name and keep the
  column name as a secondary line only when `hasDistinctDisplayName` is true: the display name,
  trimmed, is non-blank and differs from the trimmed name. Otherwise the name is shown once.
  Where a column table shows a stored name readably (table and data model columns), it compares the
  display name with that readable name, so `a>b` stored as `a__reserved__arrow__b` with display name
  `a>b` shows once.
- A display name that is blank after trimming counts as absent everywhere, so a row never renders
  an empty label.

## Consequences
Rows lead with a recognisable label and never repeat the same text twice. In entity lists the
`name` is visible only on the entity's own page, so a keyword match on `name` can return a row whose
visible label does not contain the term. Revisit if lists need a way to search or copy the source
identifier from the row itself.
