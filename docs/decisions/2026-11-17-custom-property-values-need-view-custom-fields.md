# Custom property values need ViewCustomFields

- **Status:** Accepted
- **Revisions:** v1 2026-11-17 (initial), v2 2026-12-02 (one security class applied at the resource exits; writes authorized)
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
- The rule lives in one security class, `EntityFieldAccess`, which lists the fields that need a
  view operation of their own (today only `extension` → `ViewCustomFields`). It decides per entity
  on authorization copies of the rows, loaded with the fields policies read, since a response may
  have been trimmed of them; `RowDecisionGate` skips the decision when no rule of the caller can
  refuse the operation.
- `EntityResource` applies it at its exits rather than per endpoint: `shownToCaller` for every
  read (GET, listings, search listings) and for resource endpoints that return an entity,
  `shownResponse` for every write response (PUT, PATCH, delete, restore, follow, vote, bare or
  inside a change event, on a copy), and the versions and history paths. A version is decided as
  the entity is now, like the version itself.
- A caller that may not view the values may not write them either. Writing a restricted field
  needs its view operation: `JsonPatchUtils.getMetadataOperations` adds it for a patch with an
  operation whose `path` or `from` is at or under `/extension` or is the document root, and a PUT
  update that carries `extension` is authorized for it. Both go through the authorizer, so every
  patch endpoint and a deny's conditions apply as for any other operation. Merging such a write
  over the stored values was considered and dropped: every patch shape (`null`, operation order, a
  copy out of `/extension`) needed its own rule to keep a value it could not see from being
  cleared or read back.
- Rejected: mapping `extension` to `ViewCustomFields` in `addViewOperation` (a 403 on every entity
  page, which asks for `extension`, and still leaves the change entries); a JAX-RS response filter
  (authorization in the transport layer, and it races the change-event filter that reads the same
  response); redaction in `EntityRepository` or Jackson (no caller there, and the same reads feed
  search indexing, change events and caches).

## Consequences

- A denied caller keeps every entity page; the Custom Properties tab and its values are empty.
- A custom role granting `ViewBasic` without `ViewCustomFields` no longer receives values; the
  seeded roles and bot policies grant `ViewAll` and are unaffected.
- A role that denies `ViewCustomFields` but grants `EditCustomFields` (or `EditAll`) can no longer
  write custom property values; it can still edit every other field.
- A new resource endpoint that returns an entity must return it through `shownToCaller`;
  `CustomPropertyValueAccessIT` reads every GET route of the table API from its OpenAPI document,
  so a table route that does not fails it.
- Not yet covered: search hits (#39569), CSV export and import, bulk writes, the entity endpoints
  of resources other than tables that return an entity outside the exits, glossary term listings
  with their own helpers, column-level values, lineage hydrate, MCP and `GET /v1/events`. Each
  calls the same class. Other fields with a view operation of their own (such as ViewAll-only
  fields) can join its list later.
