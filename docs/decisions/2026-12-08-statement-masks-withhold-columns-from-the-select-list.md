# A statement request may mask tables and columns, and the mask only changes the select list

- **Status:** Accepted
- **Revisions:** v1 2026-12-08 (initial)
- **Deciders:** harshach
- **Guard:** `OntologyStatementMaskTest` and `OntologyStatementMaskIT`
- **Related:** ADR:2026-11-22-record-statements-start-from-the-identity-table

## Context

A caller of the find, open and expand statement requests sometimes must not receive the values of
some tables or columns, while still needing the records those columns describe. The statement
planner needs one wire shape for that, and callers need to know which parts of the statement the
mask changes. Without a stated rule, a mask could be applied to joins and filters as well, which
changes which records match and breaks the identity of a record.

## Decision

- A find, open or expand request may carry `mask`. `mask.tables` lists table ids whose columns are
  all withheld. `mask.columns` lists `{table, names}` entries, where each name is a column path.
- A name hides the column it names, every column inside it, and every column that holds it.
- A masked column that is not part of a key is written as `NULL AS <name>` in the select list.
- A masked column is still used in joins, filters and ordering. The mask reads only the select
  list.
- Key columns always keep their real value, because the caller needs the key to identify the
  record. The plan flags each column `key` and `masked`.
- Match text against a masked display-name column is refused with a 400, because the match result
  would reveal the values.

## Consequences

Callers can withhold values without changing which records a statement returns or how they are
ordered. A caller that must also hide a key value cannot do it with this mask. Changing the rules
above changes the schema descriptions of `mask` and of the plan columns, which cite this record.
