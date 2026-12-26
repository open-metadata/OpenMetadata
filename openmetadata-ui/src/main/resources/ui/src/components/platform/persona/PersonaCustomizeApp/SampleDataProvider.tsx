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

import { QueryClientProvider } from '@tanstack/react-query';
import { PropsWithChildren, useCallback, useState } from 'react';
import type { PersonaAppMode } from '../../../discovery/personal-space/Profile/tabs/personas/Personas.types';
import { WidgetOverrideContext } from '../../../MyData/LandingPageWidgetRenderer/WidgetOverrideContext';
import { createSampleQueryClient, hasLiveWidget } from './sampleData.utils';
import SampleWidget from './SampleWidget';

interface SampleDataProviderProps {
  mode: PersonaAppMode;
}

/**
 * Home widgets inside it show samples: the real widget over seeded data where
 * there is some, a picture of the widget everywhere else.
 */
const SampleDataProvider = ({
  mode,
  children,
}: PropsWithChildren<SampleDataProviderProps>) => {
  const [client] = useState(createSampleQueryClient);
  const getOverride = useCallback(
    (widgetKey: string) =>
      hasLiveWidget(widgetKey, mode) ? undefined : SampleWidget,
    [mode]
  );

  return (
    <QueryClientProvider client={client}>
      <WidgetOverrideContext.Provider value={getOverride}>
        {children}
      </WidgetOverrideContext.Provider>
    </QueryClientProvider>
  );
};

export default SampleDataProvider;
