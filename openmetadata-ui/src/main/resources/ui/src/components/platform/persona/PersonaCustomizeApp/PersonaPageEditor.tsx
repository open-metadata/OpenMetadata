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

import { noop } from 'lodash';
import { lazy, useEffect, useState } from 'react';
import { Page, PageType } from '../../../../generated/system/ui/page';
import { usePersonaCustomizeStore } from '../../../../hooks/platform/usePersonaCustomizeStore';
import { useApplicationStore } from '../../../../hooks/useApplicationStore';
import { useCustomizeStore } from '../../../../pages/CustomizablePage/CustomizeStore';
import { getDefaultTabs } from '../../../../utils/CustomizePage/CustomizePageDispatchUtils';
import { asyncNoop } from '../../../../utils/CustomizePage/CustomizePageWidgetUtils';
import { isSameDetailsPageLayout } from '../../../../utils/CustomizePage/GridLayoutDragUtils';
import {
  getPersonaPage,
  updatePersonaDocumentPage,
} from '../../../../utils/CustomizePage/PersonaPage.utils';
import withSuspenseFallback from '../../../AppRouter/withSuspenseFallback';
import Loader from '../../../common/Loader/Loader';
import type { PersonaAppMode } from '../../../discovery/personal-space/Profile/tabs/personas/Personas.types';

const MarketplaceEditor = withSuspenseFallback(
  lazy(
    () =>
      import(
        '../../../discovery/personal-space/Profile/tabs/personas/customize/MarketplaceEditor'
      )
  )
);

const CustomizeDetailsPage = withSuspenseFallback(
  lazy(() =>
    import('../../../../pages/CustomizeDetailsPage/CustomizeDetailsPage').then(
      (module) => ({ default: module.CustomizeDetailsPage })
    )
  )
);

const CustomizeGlossaryTermDetailPage = withSuspenseFallback(
  lazy(
    () =>
      import(
        '../../../MyData/CustomizableComponents/CustomiseGlossaryTermDetailPage/CustomiseGlossaryTermDetailPage'
      )
  )
);

interface PersonaPageEditorProps {
  pageType: PageType;
  mode: PersonaAppMode;
}

/**
 * Hosts the existing editor of one page. The editor works on `CustomizeStore`
 * as it does in the settings; what it changes is copied into the draft.
 * Mount it with a key of page, mode and draft revision: it reads them once.
 */
const PersonaPageEditor = ({ pageType, mode }: PersonaPageEditorProps) => {
  const persona = usePersonaCustomizeStore((store) => store.persona);
  const [initialDraft] = useState(
    () => usePersonaCustomizeStore.getState().draftDocument
  );
  const currentPageType = useCustomizeStore((store) => store.currentPageType);

  useEffect(() => {
    if (!initialDraft) {
      return undefined;
    }

    const { setDocument, setCurrentPageType, reset } =
      useCustomizeStore.getState();
    setDocument(initialDraft);
    setCurrentPageType(pageType);

    if (mode === 'preview') {
      return reset;
    }

    const withDefaultTabs = (page?: Page) =>
      ({
        ...page,
        pageType,
        tabs:
          page?.tabs ??
          getDefaultTabs(pageType, useApplicationStore.getState().rdfEnabled),
      } as Page);

    const unsubscribe = useCustomizeStore.subscribe(
      ({ currentPage }, { currentPage: previousPage }) => {
        if (
          !currentPage ||
          currentPage === previousPage ||
          currentPage.pageType !== pageType
        ) {
          return;
        }
        const { savedDocument, updateDraft } =
          usePersonaCustomizeStore.getState();
        const savedPage = getPersonaPage(savedDocument, pageType);
        // The grids report their layout as soon as they mount, which is not an
        // edit; keeping the saved page then leaves the draft unchanged.
        const isAsSaved = isSameDetailsPageLayout(
          withDefaultTabs(savedPage),
          withDefaultTabs(currentPage)
        );
        updateDraft((draft) =>
          updatePersonaDocumentPage(
            draft,
            pageType,
            isAsSaved ? savedPage : currentPage
          )
        );
      }
    );

    return () => {
      unsubscribe();
      reset();
    };
  }, [initialDraft, pageType, mode]);

  // The tab editor picks its active tab on the first render, so it must not
  // mount while the store still holds another page.
  if (!persona || !initialDraft || currentPageType !== pageType) {
    return <Loader />;
  }

  if (pageType === PageType.DataMarketplace) {
    return (
      <MarketplaceEditor
        document={initialDraft}
        isReadOnly={mode === 'preview'}
        persona={persona}
        onActionsChange={noop}
        onBack={noop}
        onDocumentSaved={noop}
      />
    );
  }

  const isGlossary = pageType === PageType.Glossary;
  const DetailsEditor =
    isGlossary || pageType === PageType.GlossaryTerm
      ? CustomizeGlossaryTermDetailPage
      : CustomizeDetailsPage;

  return (
    <DetailsEditor
      embeddedMode={mode}
      initialPageData={null}
      isGlossary={isGlossary}
      personaDetails={persona}
      onSaveLayout={asyncNoop}
    />
  );
};

export default PersonaPageEditor;
