/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.lineage;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.api.lineage.ArchitectureLayer;
import org.openmetadata.schema.api.lineage.LineageLevelKind;
import org.openmetadata.schema.api.lineage.LineageSettings;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.service.lineage.LineageSceneMapper.Ref;
import org.openmetadata.service.lineage.LineageSceneMapper.SceneAsset;
import org.openmetadata.service.resources.settings.SettingsCache;

/**
 * Groups scene assets by architecture layer for the architectureLayer lens. Each asset gets the
 * card of its matched layer; an asset that matches no layer keeps none. See
 * ADR:2026-12-22-lineage-map-architecture-layer-lens-rolls-up-focused-lineage-by-matched-layer.
 */
@Slf4j
final class LineageSceneLayers {
  /**
   * Prefix of a layer card's FQN. A layer is not an entity, so its card gets an FQN that no asset
   * can have, and the scene never treats an asset as inside a layer card.
   */
  static final String LAYER_FQN_PREFIX = "architectureLayer.";

  private LineageSceneLayers() {}

  /** The layers in the lineage settings, in order; none when the settings cannot be read. */
  static List<ArchitectureLayer> configuredLayers() {
    try {
      LineageSettings settings =
          SettingsCache.getSetting(SettingsType.LINEAGE_SETTINGS, LineageSettings.class);
      return settings == null || settings.getArchitectureLayers() == null
          ? List.of()
          : settings.getArchitectureLayers();
    } catch (Exception e) {
      LOG.warn("Could not read the architecture layers from the lineage settings", e);
      return List.of();
    }
  }

  static Map<String, SceneAsset> assignLayers(
      Map<String, SceneAsset> assets, List<ArchitectureLayer> layers) {
    ArchitectureLayerMatcher matcher = ArchitectureLayerMatcher.of(layers);
    Map<String, SceneAsset> assigned = new LinkedHashMap<>();
    assets.forEach(
        (fqn, asset) ->
            assigned.put(
                fqn,
                asset.withLayer(
                    matcher
                        .match(asset.self().fqn(), asset.tagFqns())
                        .map(LineageSceneLayers::layerRef)
                        .orElse(null))));
    return assigned;
  }

  static Ref layerRef(ArchitectureLayerMatcher.Match match) {
    String name = match.layer().getName();
    return new Ref(
        null, LAYER_FQN_PREFIX + name, null, name, LineageLevelKind.ARCHITECTURE_LAYER, null, null);
  }
}
