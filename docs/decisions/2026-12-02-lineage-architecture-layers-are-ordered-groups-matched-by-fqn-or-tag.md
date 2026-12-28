# Lineage architecture layers are an ordered list of groups matched by FQN pattern or tag

- **Status:** Accepted
- **Revisions:** v1 2026-12-02 (initial) · v2 2026-12-13 (names are unique ignoring case; the
  settings editor rejects a layer with no pattern and no tag)
- **Deciders:** muyanli
- **Guard:** `architectureLayer.utils.test.ts` (first match in layer order wins, case-insensitive
  whole-FQN glob, tag match, unmatched nodes have no layer, backward and skipped edges); the schema
  limits are enforced by `lineageSettings.json`; `architectureLayerEditor.utils.test.ts` (unique
  names ignoring case, a pattern or a tag on every layer)
- **Related:** #35872, #39598

## Context
Warehouses are often built in ordered technical layers, such as medallion (`bronze` → `silver` →
`gold`) or Data Vault (staging → raw vault → business vault → marts), and data is expected to move
forward through them. Lineage can group nodes by service, domain or data product, but none of these
says which layer an asset belongs to. Teams record layers in one of two ways: in names (a schema,
service or table prefix per layer) or in tags (for example `dbtTags.layer_*` from dbt). Tags alone
carry no order, so they cannot tell a backward edge from a forward one.

## Decision
- `lineageSettings` gets an optional `architectureLayers` array. Its order is the layer order, from
  the first layer data enters to the last. Each layer has a `name`, unique ignoring case as patterns
  and tags are, an optional `color` (`#rrggbb`), and `fqnPatterns`, `tags` or both. The schema can
  only require `name`, so the settings editor rejects a layer with neither patterns nor tags, which
  would match nothing. At most 10 layers, each with at most 20 patterns and 20 tags: more would not
  fit on the canvas as bands and would be slow to match on large graphs.
- A pattern is a glob matched against a node's whole `fullyQualifiedName`, ignoring case. `*`
  matches any run of characters, dots included, and `?` matches one character. For example,
  `warehouse.analytics.bronze_*.*` matches every table in the schemas of `analytics` whose names
  start with `bronze_`. Matching on the FQN covers service-, database- and schema-based layering for
  every entity type without extra fields.
- A tag is a tag FQN, such as `dbtTags.layer_raw`, compared with the node's tags ignoring case.
- A node belongs to the first layer, in layer order, with a pattern that matches its FQN or a tag the
  node carries. A node no layer matches has no layer and is drawn as before.
- `LineageLayer` gets an `ArchitectureLayer` value. It is an overlay on the asset-level canvas, like
  `DataObservability`: it shows each node's layer and colour, and highlights edges whose ends both
  have a layer and that go against the layer order:
  - **backward**: the downstream node's layer comes before the upstream node's layer;
  - **skipped**: the downstream node's layer is more than one step after the upstream node's layer.
- The Lineage Map's layer views (service, domain, data product) are not changed. Rolling the map up
  by architecture layer needs server-side support in the `lineage/scene` API and is a later step;
  the server must then match layers by these same rules.

## Consequences
Admins can describe their layers once, and every lineage graph shows them without changes to
assets, whether their convention lives in names or in tags. A layer is only as accurate as its
patterns and tags: an asset outside the convention has no layer until one covers it. Since the
first matching layer wins, overlaps are resolved by layer order, not by how specific a pattern is or
whether the match came from a pattern or a tag. Another source, such as classification or other dbt
metadata, would add a field to a layer, not change how patterns and tags match.
