# Lineage Map architecture layer lens rolls up focused lineage by matched layer

- **Status:** Accepted
- **Revisions:** v1 2026-12-22 (initial)
- **Deciders:** muyanli
- **Guard:** `ArchitectureLayerMatcherTest` and the shared-cases test in `architectureLayer.utils.test.ts`
  (both read `openmetadata-service/src/test/resources/lineage/architecture-layer-matcher-cases.json`,
  so the server and the UI put an asset in the same layer); `LineageSceneResolverTest`
  (`focusedLayerSceneRollsUpLineageByArchitectureLayer`,
  `focusedLayerSceneCountsEveryAssetEdgeBetweenTwoLayers`,
  `focusedLayerSceneWithNoLayersShowsAssetsAsThemselves`,
  `rootSceneRejectsTheArchitectureLayerLens`)
- **Related:** #35872, #41412, #41421,
  ADR:2026-12-02-lineage-architecture-layers-are-ordered-groups-matched-by-fqn-or-tag,
  ADR:2026-12-20-lineage-layered-layout-places-each-architecture-layer-in-its-own-elk-partition

## Context
The Lineage Map (`GET lineage/scene`) groups lineage by a lens: `service`, `domain` or
`dataProduct`. A lens maps each scene asset to a container `Ref`
(`LineageSceneHierarchy.lensRef`), and the scene rolls up asset edges between containers. With no
focus, the root scene reads stored container-level lineage from the lens's own index
(`searchPlatformLineage(lens.value(), …)`). With a focus, the server loads the asset's lineage
from search, with each asset's FQN and tags.

Architecture layers are lineage settings (`lineageSettings.architectureLayers`), not entities. An
asset is in the first layer, in order, with an FQN glob that matches its whole FQN (ignoring case)
or a tag it carries (ignoring case). Until now only the UI matched layers.

## Decision
- `lineageLens` and `lineageLevelKind` get `architectureLayer`.
- `ArchitectureLayerMatcher` matches an asset on the server with the UI's rules. The two matchers
  read one shared file of cases, so a rule change must change both matchers and the cases.
- With this lens, the resolver gives each scene asset its matched layer
  (`LineageSceneLayers.assignLayers`), read from the lineage settings on every request. The layer
  is a synthetic container `Ref`: kind `architectureLayer`, label the layer's name, FQN
  `architectureLayer.<name>`, a prefix no asset FQN has, so the scene never treats an asset as
  inside a layer card. Edges roll up between layer cards as between domain cards, with their count.
  A focused scene shows an asset that matches no layer as itself, as the Domain lens does.
- Only focused scenes support this lens. `LineageSceneRequest` rejects a root scene with it (400):
  there is no stored layer-to-layer lineage, and building it from every asset's lineage needs a new
  index or a large aggregation.
- For the same reason no scene can focus on a layer: layer cards are not expandable, and the
  breadcrumb skips the layer. The asset band of the same focus shows the assets themselves.
- The scene schema gets no edge field for layer order. The UI knows the layers' order from the
  settings and judges a rolled-up edge with the phase 1 rules (`backward`, `skipped`).
- No cache change: the scene cache keeps only root scenes
  (`LineageSceneRequest.canUseSharedRootCache`), and this lens has none. A saved layer change shows
  on the next load.

## Consequences
Users can see how one asset's lineage flows between layers, with counts, and spot backward or
skipped-layer flow at a glance. The server now holds a copy of the matching rules, guarded by the
shared cases. The whole-platform view by layer, and drilling into a layer, stay out of reach until
layer-to-layer lineage is stored or aggregated; that would be a new record.
