# Custom property values need ViewCustomFields on the entity, to read and to write

- **Status:** Accepted
- **Revisions:** v1 2026-12-03 (initial)
- **Deciders:** Sonika Shah
- **Guard:** `CustomPropertyValueAccessIT`, `CustomPropertyFilterTest`, `JsonPatchUtilsTest`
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
- A write response (PUT, PATCH) is the written entity, so it is trimmed the same way.
- Writing a value needs ViewCustomFields as well as the edit permission: a PATCH whose `path` or
  `from` is at or under `/extension` asks for both, and so does a PUT carrying `extension`,
  single or bulk (`/bulk`, where a refused row fails on its own). A
  value the caller may not view is not theirs to overwrite, and a `copy`, `move` or `test` from
  `/extension` would read it back. A write of any other field is unaffected, and its response
  leaves the values out. No new permission: ViewCustomFields already names this boundary.
- The check is skipped when `RowDecisionGate` finds no rule of the caller that can refuse it, so a
  caller granted ViewAll without a condition pays nothing.

## Consequences
A caller holding only ViewBasic, with no ViewAll or ViewCustomFields, no longer receives custom
property values. Seeded roles and bot policies grant ViewAll and are unaffected.

A caller denied ViewCustomFields but granted an edit permission can no longer write custom
property values; it can still edit every other field.

Not covered here, each to be decided on its own: search hits (`customPropertiesTyped`), CSV
export and import, sub-endpoints that return the entity, column-level values, lineage, MCP and
change events.
