# An encoded name keeps its source name as its display name

- **Status:** Accepted
- **Revisions:** v1 2026-12-18 (initial) · v2 2026-12-22 (scope is every create request ingestion encodes)
- **Deciders:** ingestion maintainers
- **Guard:** `ingestion/tests/unit/profiler/test_custom_basemodel_validation.py` (`test_an_encoded_column_name_keeps_its_source_name_as_display_name` and its neighbours)
- **Related:** ADR:2026-11-01-openlineage-fields-resolve-against-stored-columns

## Context
A name cannot hold `::`, `>`, `"` or a control character, so ingestion stores keywords in their
place (`Order Total\x0bUSD` is stored as `Order Total__reserved__x0b__USD`). Only the Python models
decode them, so the API, the UI and every other client showed the keywords where the source shows
a readable name.

## Decision
- When ingestion encodes a name on any create request (every non-service `Create*Request`, such
  as a table, schema, dashboard, chart, container or data model) or on a column nested in one
  (`columns`, `children`, a `dataModel`, including a `DataModel` sent to `PUT /tables/{id}/dataModel`),
  it sets that entity's or column's `displayName` to the source name, unless the source already
  gave one.
- A control character has no visible form, so it becomes a space in that display name; `::`, `>`
  and `"` are kept as they are.
- A name that needs no encoding gets no display name from this rule.
- The stored name does not change: FQNs, links, lineage and tests keep using it.

## Consequences
- Every client that shows `displayName` before `name` shows the readable name, and the keyword
  list stays in Python only.
- The server keeps a column display name already stored when a bot sends a new one, so a name a
  user edited is never overwritten; the rule only fills empty ones.
- Tables ingested before this change get their display names on the next ingestion run.
- On main the table Columns tab leads with `displayName` and shows `name` under it (#40321), and
  the UI decodes that stored name for display (#41028). Both are outside this change; with them,
  a re-ingested table shows the same text on both lines, and that view should hide the second line
  when it equals the display name.
