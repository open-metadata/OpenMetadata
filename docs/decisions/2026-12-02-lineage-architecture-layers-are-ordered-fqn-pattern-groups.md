# Lineage architecture layers are an ordered list of FQN-pattern groups in lineage settings

- **Status:** Accepted
- **Revisions:** v1 2026-12-02 (initial)
- **Deciders:** muyanli
- **Guard:** `architectureLayer.utils.test.ts` (first match in layer order wins, case-insensitive
  whole-FQN glob, unmatched nodes have no layer, backward and skipped edges); the schema limits are
  enforced by `lineageSettings.json`
- **Related:** #35872

## Context
Warehouses are often built in ordered technical layers, such as medallion (`bronze` → `silver` →
`gold`) or Data Vault (staging → raw vault → business vault → marts), and data is expected to move
forward through them. Lineage can group nodes by service, domain or data product, but none of these
says which layer an asset belongs to. Schema names, tiers and tags do not either: the same layer
spans many schemas and services, and teams name layers in their own way.

## Decision
- `lineageSettings` gets an optional `architectureLayers` array. Its order is the layer order, from
  the first layer data enters to the last. Each layer has a unique `name`, an optional `color`
  (`#rrggbb`) and one or more `fqnPatterns`. At most 10 layers, each with at most 20 patterns: more
  would not fit on the canvas as bands and would be slow to match on large graphs.
- A pattern is a glob matched against a node's whole `fullyQualifiedName`, ignoring case. `*`
  matches any run of characters, dots included, and `?` matches one character. For example,
  `warehouse.analytics.bronze_*.*` matches every table in the schemas of `analytics` whose names
  start with `bronze_`. Matching on the FQN alone covers service-, database- and schema-based
  layering for every entity type without extra fields.
- A node belongs to the first layer, in layer order, with a pattern that matches its FQN. A node no
  pattern matches has no layer and is drawn as before.
- `LineageLayer` gets an `ArchitectureLayer` value. It is an overlay on the asset-level canvas, like
  `DataObservability`: it shows each node's layer and colour, and highlights edges whose ends both
  have a layer and that go against the layer order:
  - **backward**: the downstream node's layer comes before the upstream node's layer;
  - **skipped**: the downstream node's layer is more than one step after the upstream node's layer.
- The Lineage Map's layer views (service, domain, data product) are not changed. Rolling the map up
  by architecture layer needs server-side support in the `lineage/scene` API and is a later step.

## Consequences
Admins can describe their layers once, and every lineage graph shows them without changes to
assets. A layer is only as accurate as its patterns: an asset outside the naming convention has no
layer until a pattern covers it. Since the first matching layer wins, overlapping patterns are
resolved by layer order, not by how specific a pattern is. Revisit the FQN-only rule if layers need
to come from tags, classification or dbt metadata; that would add a field to a layer, not change
how patterns match.
