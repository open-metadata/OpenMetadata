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
import { useShallow } from 'zustand/react/shallow';
import {
  getCustomUiThemePreference,
  getSystemConfig,
} from '../rest/settingConfigAPI';
import { getThemeConfig } from '../utils/ThemeUtils';
import { useApplicationStore } from './useApplicationStore';

/**
 * Loads the UI theme and system config once on mount and puts them in the
 * application store. Pages already mounted react when they land (e.g. the
 * customize editor's Knowledge Graph tab follows `rdfEnabled`).
 */
export const useApplicationConfig = () => {
  const { setApplicationConfig, setRdfEnabled } = useApplicationStore(
    useShallow((state) => ({
      setApplicationConfig: state.setApplicationConfig,
      setRdfEnabled: state.setRdfEnabled,
    }))
  );

  useEffect(() => {
    const fetchApplicationConfig = async () => {
      try {
        const [themeData, systemConfig] = await Promise.all([
          getCustomUiThemePreference(),
          getSystemConfig(),
        ]);

        setApplicationConfig({
          ...themeData,
          customTheme: getThemeConfig(themeData.customTheme),
        });

        setRdfEnabled(systemConfig.rdfEnabled || false);
      } catch (error) {
        // eslint-disable-next-line no-console
        console.error(error);
      }
    };

    fetchApplicationConfig();
  }, [setApplicationConfig, setRdfEnabled]);
};
