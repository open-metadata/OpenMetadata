# A periodic batch filter is a search query, checked on save

- **Status:** Accepted
- **Revisions:** v1 2026-12-18 (initial)
- **Deciders:** Governance workflows team
- **Guard:** `WorkflowApprovalRunIT.periodicBatchFilterThatIsNotASearchQueryIsRejected`, `WorkflowApprovalRunIT.periodicBatchFilterStoredAsAStringRuns`, `PeriodicBatchFiltersTest`
- **Related:** #40982, #40984

## Context
A periodic batch trigger's `filters` is a string (one search query for every entity type) or an
object of entity type to search query, with an optional `default`. The trigger turned a string into
JSON again, so every string filter, a valid query included, reached search as a quoted JSON string
and each run ended in EXCEPTION. A migration of older workflows also left the entity-type object
stored as a string. Search reads only a top-level `query`; it ignores any other object, so a
run with such a filter takes every entity of the type. Nothing checked the filters on save.

## Decision
`PeriodicBatchFilters` reads every stored form. Blank, `""` and `{}` mean no filter. A string that
parses to a non-empty object whose values are all strings is the entity-type object (told apart by
value shape, since `query` is also an entity type); any other string is one search query, sent as
it is. In the entity-type object, a type with no value or `""` falls back to `default`, and a type
set to `{}` runs unfiltered, as it did before. On create, and on an update that changes the trigger or the graph,
each filter value must be blank or a JSON object whose top-level `query` is an object; otherwise the request
gets 400 naming the value (`filters`, or `filters.<entityType>`). A stored definition is not
checked otherwise, so a migration or an unrelated edit still saves it, and its run reports the
search error.

## Consequences
String filters run. A filter written as JSON Logic or Lucene text is rejected on save instead of
matching every entity or failing each run. Callers that store such filters must send a search
query.
