/*
 *  Copyright 2026 Collate.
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
import { isEmpty } from 'lodash';
import { useEffect, useMemo, useState } from 'react';
import {
  ArchitectureLayer,
  LineageSettings,
} from '../../generated/configuration/lineageSettings';
import { LineageLayer, SettingType } from '../../generated/settings/settings';
import { getSettingsByType } from '../../rest/settingConfigAPI';
import { getArchitectureLayerMatcher } from '../../utils/Lineage/architectureLayer.utils';
import { useApplicationStore } from '../useApplicationStore';
import { useLineageStore } from '../useLineageStore';

const NO_LAYERS: ArchitectureLayer[] = [];

let layersRequest: Promise<ArchitectureLayer[]> | undefined;

/**
 * The configured layers, fetched once per page load and shared by every
 * caller. A failed request yields no layers and is retried by the next caller.
 */
const loadArchitectureLayers = () => {
  layersRequest ??= getSettingsByType(SettingType.LineageSettings)
    .then(
      (settings) =>
        (settings as LineageSettings).architectureLayers ?? NO_LAYERS
    )
    .catch(() => {
      layersRequest = undefined;

      return NO_LAYERS;
    });

  return layersRequest;
};

/** For tests: forget the shared request. */
export const resetArchitectureLayersRequest = () => {
  layersRequest = undefined;
};

/**
 * The architecture layers configured in lineage settings, a matcher for them,
 * and whether the Architecture Layer overlay is on.
 *
 * The classic app loads lineage settings into app preferences at start; pages
 * of the app shell render outside it, so there the layers are fetched here.
 */
export const useArchitectureLayers = () => {
  const lineageConfig = useApplicationStore(
    (state) => state.appPreferences?.lineageConfig
  );
  const activeLayer = useLineageStore((state) => state.activeLayer);
  const [fetchedLayers, setFetchedLayers] = useState<ArchitectureLayer[]>();

  useEffect(() => {
    if (lineageConfig) {
      return;
    }

    let isMounted = true;
    loadArchitectureLayers().then((loaded) => {
      if (isMounted) {
        setFetchedLayers(loaded);
      }
    });

    return () => {
      isMounted = false;
    };
  }, [lineageConfig]);

  const layers = lineageConfig
    ? lineageConfig.architectureLayers
    : fetchedLayers;

  return useMemo(() => {
    const configuredLayers = layers ?? NO_LAYERS;
    const hasLayers = !isEmpty(configuredLayers);

    return {
      layers: configuredLayers,
      hasLayers,
      isEnabled:
        hasLayers && activeLayer.includes(LineageLayer.ArchitectureLayer),
      // Shared by every node: patterns compile once per layer list.
      matchLayer: getArchitectureLayerMatcher(configuredLayers),
    };
  }, [layers, activeLayer]);
};
