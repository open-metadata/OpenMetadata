# The UI shows a column name stored with reserved keywords as its source does

- **Status:** Accepted
- **Revisions:** v1 2026-12-18 (initial)
- **Guard:** `EntityNameUtils.test.tsx` (`getReadableColumnName`, `getColumnDisplayName`), `SchemaTable.test.tsx` "should show a column name stored with reserved keywords as the source shows it"
- **Related:** ADR:2026-11-01-openlineage-fields-resolve-against-stored-columns

## Context
A column name cannot hold `::`, `>`, `"` or a control character, so ingestion stores keywords in
their place (`Order Total__reserved__x0b__USD`). Only the Python models decode them,
so the API returns the stored name and the UI showed the keywords where the source shows a readable
name.

## Decision
- The UI decodes the keywords for display only, through `getReadableColumnName` (name) and
  `getColumnDisplayName` (displayName, else readable name) in `utils/EntityNameUtils.ts`.
- `::`, `>` and `"` show as themselves; newline, carriage return, tab and every `__reserved__x<hh>__`
  show as a space, since a control character has no visible form.
- The stored name stays the name everywhere else: FQNs, links, React keys, `data-testid`s,
  constraint matching, search requests and the values edit forms submit.
- `getEntityName` is not changed: it serves every entity type and many of its call sites use the
  result as a value.
- Decoding happens at the caller that knows it holds a stored column name, never inside a shared
  component (`FieldCard`, `DisplayName`), because those also render display names and names of
  entities ingestion never encodes.

## Consequences
- The table Columns tab, the column side panel, the summary panel column cards, the lineage column
  label, the profiler column list and header, and the dashboard data model columns show readable
  names.
- Names the UI builds from an FQN or an entity link (data quality test case column, lineage impact
  table, edge drawer, frequently joined labels), search result cards, the column bulk-operations
  grid, constraints, sample data headers and topic, search index and API endpoint fields still show
  the keywords.
- The keyword list now lives in Python, Java and TypeScript, and no test ties them together.
