# Custom property values need ViewCustomFields

- **Status:** Accepted
- **Revisions:** v1 2026-11-17 (initial)
- **Deciders:** Platform team
- **Guard:** `CustomPropertyValueAccessIT`
- **Related:** open-metadata/OpenMetadata#37845, ADR:2026-11-12-a-column-read-leaves-out-fields-the-caller-may-not-view,
  ADR:2026-11-03-a-listing-returns-only-rows-the-caller-may-read,
  ADR:2026-11-03-a-reference-list-names-only-entities-the-caller-may-view,
  ADR:2026-10-26-service-connection-visibility-follows-edit-permission

## Context

An entity's custom property values live in its `extension` field, which `EntityResource` maps to
`ViewBasic` like owners and tags. A caller whose policies deny `ViewCustomFields` on an asset could
still read the values through any read that returns `extension`, and through the change entries
(`extension`, `extension.<property>`) that every read carries in its change description. The UI asks
for `extension` on every entity page load.

## Decision

- Reads keep authorizing `extension` as `ViewBasic`, so a caller who may view the asset still gets
  it. The values, and the change entries that carry them, are left out for each entity whose
  `ViewCustomFields` the caller lacks, as a column read leaves out the fields its caller may not
  view. A caller lacks it when a deny refuses it or when no allow grants it.
- `EntityResource` decides it per entity on GET by id and by name, every listing, the versions of
  an entity, the entity history, and the response of a PUT or PATCH. `RowDecisionGate` skips the
  decision when no rule of the caller can refuse `ViewCustomFields`. Otherwise a GET or a write
  decides on the context it was authorized with, before the entity is trimmed to the requested
  fields (the trim clears fields a rule reads, such as owners), and a listing loads its rows once
  with their authorization fields and checks them together.
- A version is decided as the entity is now, like the version itself.
- A caller that may not view the values may not write them either: a PUT that carries `extension`,
  or a PATCH with an operation whose `path` or `from` is at or under `/extension` or is the document
  root, is refused with 403, whatever its edit permissions. A write that leaves `extension` alone
  goes through, and a PUT without `extension` keeps the stored values as it does for any caller.
  Merging such a write over the stored values was considered and dropped: every patch shape
  (`null`, operation order, a copy out of `/extension`) needed its own rule to keep a value it
  could not see from being cleared or read back.

## Consequences

- A denied caller keeps every entity page; the Custom Properties tab and its values are empty.
- A custom role granting `ViewBasic` without `ViewCustomFields` no longer receives values; the
  seeded roles grant `ViewAll` and are unaffected.
- A role that denies `ViewCustomFields` but grants `EditCustomFields` (or `EditAll`) can no longer
  write custom property values; it can still edit every other field.
- Not yet covered: bulk and CSV writes, glossary term listings with their own helpers, column-level
  values, search hits, CSV export, lineage hydrate, MCP and change events. Each needs the same
  per-entity decision on its own path.
