# An encoded name keeps its source name as its display name

- **Status:** Accepted
- **Revisions:** v1 2026-12-18 (initial)
- **Deciders:** ingestion maintainers
- **Guard:** `ingestion/tests/unit/models/test_custom_basemodel_validation.py` (`test_an_encoded_column_name_keeps_its_source_name_as_display_name` and its neighbours)
- **Related:** ADR:2026-11-01-openlineage-fields-resolve-against-stored-columns

## Context
A name cannot hold `::`, `>`, `"` or a control character, so ingestion stores keywords in their
place (`Order Total\x0bUSD` is stored as `Order Total__reserved__x0b__USD`). Only the Python models
decode them, so the API, the UI and every other client showed the keywords where the source shows
a readable name.

## Decision
- When ingestion encodes a name on a create request (a table, a dashboard data model, or any of
  their columns and nested columns), it sets the entity's `displayName` to the source name, unless
  the source already gave one.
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
- A view that leads with `name` and shows `displayName` under it (the table Columns tab today)
  still shows the keywords on its first line.
- If the UI also decodes the stored name for display, a view that shows both lines (the Columns
  tab) shows the same text twice once a table is re-ingested; that view should then hide the
  display-name line when it equals the decoded name.
