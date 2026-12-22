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
import { useEffect } from 'react';
import { useLimitStore } from '../context/LimitsProvider/useLimitsStore';
import { LineageSettings } from '../generated/configuration/lineageSettings';
import { SettingType } from '../generated/settings/settings';
import { getLimitConfig } from '../rest/limitsAPI';
import { getBootstrapSettingsByType } from '../rest/settingConfigAPI';
import { usePersistentStorage } from './currentUserStore/useCurrentUserStore';
import { useApplicationStore } from './useApplicationStore';
import { useLineageStore } from './useLineageStore';
import { useSearchStore } from './useSearchStore';

/**
 * Loads the app-wide configuration (limits, lineage settings and whether the
 * server offers natural-language search) once the user is known, and applies
 * the user's saved NLQ choice, so every search reads both from the start
 * instead of fetching them when it mounts. Both the classic `AppContainer` and
 * the app-mode `AppShell` call it, because app-mode routes render outside
 * `AppContainer`.
 */
export const useAppConfigurations = () => {
  const currentUserId = useApplicationStore((state) => state.currentUser?.id);
  const setAppPreferences = useApplicationStore(
    (state) => state.setAppPreferences
  );
  const { setConfig } = useLimitStore();
  const { setSavedLineageConfig } = useLineageStore();
  const initNLP = useSearchStore((state) => state.initNLP);
  const setNLPActive = useSearchStore((state) => state.setNLPActive);
  const isNLPEnabled = useSearchStore((state) => state.isNLPEnabled);
  const userName = useApplicationStore((state) => state.currentUser?.name);
  // A selector, not useCurrentUserPreferences: the app shells call this hook,
  // and the whole-store subscription would re-render them on every preference
  // write (recent views, recent searches).
  const savedNLPActive = usePersistentStorage((state) =>
    userName ? state.preferences[userName]?.isNLPActive : undefined
  );

  useEffect(() => {
    if (currentUserId) {
      initNLP();
    }
  }, [currentUserId, initNLP]);

  // A saved "on" outlives the server setting; restoring it while the server
  // has natural-language search off would show AI suggestions with no toggle.
  useEffect(() => {
    setNLPActive(isNLPEnabled && savedNLPActive === true);
  }, [isNLPEnabled, savedNLPActive, setNLPActive]);

  useEffect(() => {
    if (!currentUserId) {
      return;
    }

    const fetchAppConfigurations = async () => {
      try {
        const [response, lineageConfig] = await Promise.all([
          getLimitConfig(),
          getBootstrapSettingsByType(SettingType.LineageSettings),
        ]);

        const defaultLineageConfig = lineageConfig as LineageSettings;

        setSavedLineageConfig({
          upstreamDepth: defaultLineageConfig.upstreamDepth,
          downstreamDepth: defaultLineageConfig.downstreamDepth,
          pipelineViewMode: defaultLineageConfig.pipelineViewMode,
          nodesPerLayer: 50,
        });

        setConfig(response);
        setAppPreferences({ lineageConfig: defaultLineageConfig });
      } catch (error) {
        // eslint-disable-next-line no-console
        console.error('Error fetching app configurations:', error);
      }
    };

    fetchAppConfigurations();
  }, [currentUserId, setAppPreferences, setConfig, setSavedLineageConfig]);
};
