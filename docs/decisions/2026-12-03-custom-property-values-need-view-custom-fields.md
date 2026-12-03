# Custom property values need ViewCustomFields on the entity; a read leaves them out without it

- **Status:** Accepted
- **Revisions:** v1 2026-12-03 (initial)
- **Deciders:** Sonika Shah
- **Guard:** `CustomPropertyValueAccessIT`, `CustomPropertyValuesTest`
- **Related:** [#37845](https://github.com/open-metadata/OpenMetadata/issues/37845), ADR:2026-11-12-a-column-read-leaves-out-fields-the-caller-may-not-view, ADR:2026-11-03-a-listing-returns-only-rows-the-caller-may-read

## Context
`extension` is requested as ViewBasic because the UI asks for it on every entity page, so mapping
it to ViewCustomFields would refuse the whole page. ViewCustomFields was checked only on the
custom property definitions (`TypeResource`), and the values came back to any caller who could
read the entity. The values also travel in the change entries named `extension` and
`extension.<property>`, which every read returns whether or not `extension` was requested.

## Decision
- A read of an entity leaves out `extension` and its change entries for a caller who may not
  perform ViewCustomFields on that entity. The entity itself stays readable, as a column read
  leaves out a column field the caller may not view.
- Applied in `EntityResource`: GET by id and by name, cursor and offset listings, listings from
  search, a version, the version list and the entity history. A single entity is decided on the
  context it was authorized on, before that entity is trimmed to the requested fields (a deny may
  read its owners). Rows of a listing are decided in one batch, as the listing decides its rows.
- The check is skipped when `RowDecisionGate` finds no rule of the caller that can refuse it, so a
  caller granted ViewAll without a condition pays nothing.

## Consequences
A caller holding only ViewBasic, with no ViewAll or ViewCustomFields, no longer receives custom
property values. Seeded roles and bot policies grant ViewAll and are unaffected.

Not covered here, each to be decided on its own: write responses (PUT/PATCH return the written
entity), search hits (`customPropertiesTyped`), CSV export, sub-endpoints that return the entity,
column-level values, lineage, MCP and change events. Writing values stays governed by
EditCustomFields.
