# A query builder that opts in offers each rule only the values its AND-ed rules still allow

- **Status:** Accepted
- **Revisions:** v1 2026-11-30 (initial)
- **Deciders:** UI maintainers
- **Guard:** `valueScope.test.ts`, `AdvancedSearchClassBase.test.ts` (`autocomplete withScope`, which pins the fields that narrow), `QueryBuilder.test.tsx` (`value options scope`)
- **Related:** openmetadata-collate#1336

## Context
Every value dropdown in the query builder listed the whole catalogue, whatever the other rules said.
In Collate's Automator, picking Service = A and then a Database from service B built a filter that
matched no asset, and nothing said so until the automation ran on nothing.

## Decision
`QueryBuilder` takes `valueOptionsScope` (unset by default): an optional `searchIndex` (defaults to
the entity type's index) and an optional `baseQueryFilter`. When set, a rule's options come from
**its own field aggregated over that asset index**, filtered by the base filter AND the rules that
every match must also satisfy:
- the rule's siblings in each enclosing **AND** group; an **OR** or **negated** group's siblings are
  alternatives, not constraints, so that level adds nothing, but the levels around it still do;
- never the rule itself, and never an unfinished rule (it formats to no clause);
- nothing inside a `rule_group`: its children only mean something within that nested query.

The asset index, not the field's own entity index, because the rules are written against asset
fields: `service.displayName.keyword = A` means nothing on the `database` index, while
`database.displayName.keyword` aggregated over the matching assets is exactly "databases that still
match". The bucket key is the same display name the rule stores, so saved rules still load.

Only fields whose option value is the bare bucket key narrow (`autocomplete` without `q`,
`sourceFields` or `sourceFieldOptionType`): among the common fields, owners, domains, data
products, display name, service type, entity type and `createdBy`, plus per-entity ones such as
service, database and schema. Tags, glossary terms, tier, certification and `name.keyword` read a
label from another index's `_source` or filter by another index's fields, so they keep their own
lookup. A scoped lookup that fails falls back to the unscoped options.

The option lookup applies its own `deleted` flag on top of the filter, so a "Deleted is true" among
the constraints (directly or inside an AND-ed sibling group) is passed as that flag rather than
only as a clause; otherwise the two would AND to nothing.
Scope changes are debounced (500 ms) per rule, so typing in one rule re-queries the others once.

Each scoped fetcher gets its own debounce slot (`createDebouncedOptionsFetch`), so two rules on one
field refetching together cannot settle each other's search as empty.

## Consequences
Explore's Advanced Search does not opt in, so its options are unchanged. Two widget behaviours do
apply to every caller: a select keeps its chosen value in the list even when the fetched options no
longer hold it, so the rule still names what it matches, and a multi-select reloads its catalogue
when its lookup changes (which, without a scope, only a new config does). A field whose key the
assets cannot aggregate on lists its unscoped options rather than none.
Revisit if Explore wants the same narrowing, or if tag and glossary fields need it (they would need
a scoped lookup that reads labels from the asset's own fields).
