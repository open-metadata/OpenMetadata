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
import { useMemo } from 'react';
import { ArchitectureLayer } from '../../generated/configuration/lineageSettings';
import { LineageLayer } from '../../generated/settings/settings';
import { getArchitectureLayerMatcher } from '../../utils/Lineage/architectureLayer.utils';
import { useApplicationStore } from '../useApplicationStore';
import { useLineageStore } from '../useLineageStore';

const NO_LAYERS: ArchitectureLayer[] = [];

/**
 * The architecture layers configured in lineage settings, a matcher for them,
 * and whether the Architecture Layer overlay is on.
 *
 * Lineage settings are loaded into app preferences at app start (see
 * `useAppConfigurations`), in both the classic app and the app shell.
 */
export const useArchitectureLayers = () => {
  const lineageConfig = useApplicationStore(
    (state) => state.appPreferences?.lineageConfig
  );
  const activeLayer = useLineageStore((state) => state.activeLayer);
  const layers = lineageConfig?.architectureLayers;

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
