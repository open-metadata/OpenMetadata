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

import { isEqual } from 'lodash';
import { useCallback, useMemo, useState } from 'react';
import { Page, PageType } from '../../../../generated/system/ui/page';
import { usePersonaCustomizeStore } from '../../../../hooks/platform/usePersonaCustomizeStore';
import { WidgetConfig } from '../../../../interface/customization.interface';
import { resolveLandingPageLayout } from '../../../../utils/CustomizeMyDataPageLayoutUtils';
import { asyncNoop } from '../../../../utils/CustomizePage/CustomizePageWidgetUtils';
import {
  getPersonaPage,
  updatePersonaDocumentPage,
} from '../../../../utils/CustomizePage/PersonaPage.utils';
import type { PersonaAppMode } from '../../../discovery/personal-space/Profile/tabs/personas/Personas.types';
import CustomizeMyData from '../../../MyData/CustomizableComponents/CustomizeMyData/CustomizeMyData';
import TopicsSection from '../../../MyData/HomeLandingPage/TopicsSection';
import SampleDataProvider from './SampleDataProvider';

// What an admin can change: which widgets, where, and a widget's own settings.
// Not `h`: widgets cannot be resized, and the grid reports `h: 3` for all of them,
// so a layout saved with another height would look edited as soon as it opens.
const toComparable = (layout: WidgetConfig[]) =>
  layout.map(({ i, x, y, w, config }) => ({ i, x, y, w, config }));

interface PersonaHomePageProps {
  mode: PersonaAppMode;
}

/** Home with sample data. Mount it with a key of mode and draft revision. */
const PersonaHomePage = ({ mode }: PersonaHomePageProps) => {
  const persona = usePersonaCustomizeStore((store) => store.persona);
  const [initialPage] = useState(
    () =>
      getPersonaPage(
        usePersonaCustomizeStore.getState().draftDocument,
        PageType.LandingPage
      ) ?? null
  );
  const initialLayout = useMemo(
    () =>
      resolveLandingPageLayout(
        initialPage?.layout as WidgetConfig[] | undefined
      ),
    [initialPage]
  );

  const handleLayoutChange = useCallback((layout: WidgetConfig[]) => {
    const { savedDocument, updateDraft } = usePersonaCustomizeStore.getState();
    const savedPage = getPersonaPage(savedDocument, PageType.LandingPage);
    // The grid reports its layout on mount too, which is not an edit.
    const isAsSaved = isEqual(
      toComparable(layout),
      toComparable(
        resolveLandingPageLayout(
          savedPage?.layout as WidgetConfig[] | undefined
        )
      )
    );
    updateDraft((draft) =>
      updatePersonaDocumentPage(
        draft,
        PageType.LandingPage,
        isAsSaved
          ? savedPage
          : ({ ...savedPage, pageType: PageType.LandingPage, layout } as Page)
      )
    );
  }, []);

  return (
    <SampleDataProvider mode={mode}>
      {mode === 'edit' ? (
        <CustomizeMyData
          embeddedMode="edit"
          initialPageData={initialPage}
          personaDetails={persona}
          onLayoutChange={handleLayoutChange}
          onSaveLayout={asyncNoop}
        />
      ) : (
        <TopicsSection layout={initialLayout} />
      )}
    </SampleDataProvider>
  );
};

export default PersonaHomePage;
