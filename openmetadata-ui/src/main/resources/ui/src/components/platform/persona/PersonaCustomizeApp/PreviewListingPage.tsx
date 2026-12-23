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

import { Box, Card, PageLayout } from '@openmetadata/ui-core-components';
import { useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  DEFAULT_PAGE_VIEW_MODE,
  VIEW_MODE_PAGES,
} from '../../../../constants/platform/personaAppLayout.constants';
import { PageType } from '../../../../generated/system/ui/page';
import { PageViewMode } from '../../../../generated/type/personaPreferences';
import { usePersonaCustomizeStore } from '../../../../hooks/platform/usePersonaCustomizeStore';
import { resolvePersonaViewMode } from '../../../../utils/CustomizePage/PersonaPage.utils';
import ViewToggle from '../../../common/ViewToggle/ViewToggle';
import type { PersonaAppMode } from '../../../discovery/personal-space/Profile/tabs/personas/Personas.types';
import { PreviewListing, PreviewRow } from './PersonaCustomizeApp.types';
import { withPageViewMode } from './personaCustomizeApp.utils';
import PreviewListingGrid from './PreviewListingGrid';
import PreviewListingTable from './PreviewListingTable';
import PreviewListingTree from './PreviewListingTree';
import { getPreviewRows } from './sampleData.utils';

interface PreviewListingPageProps {
  listing: PreviewListing;
  mode: PersonaAppMode;
  /** Opens the details page of the row's type. */
  onOpen: (pageType: PageType) => void;
}

/**
 * Stands in for a listing page with sample rows; it sends no requests. Mount it
 * with a key of page and mode.
 */
const PreviewListingPage = ({
  listing,
  mode,
  onOpen,
}: PreviewListingPageProps) => {
  const { t } = useTranslation();
  const rows = useMemo(() => getPreviewRows(listing), [listing]);
  const title = t(listing.titleKey);
  const { viewModePage } = listing;
  const personaView = usePersonaCustomizeStore(({ draftDocument, persona }) =>
    viewModePage
      ? resolvePersonaViewMode(draftDocument, persona?.id, viewModePage)
      : DEFAULT_PAGE_VIEW_MODE
  );
  // Members can switch views too, without changing the persona's default.
  const [previewView, setPreviewView] = useState<PageViewMode>();
  const view = previewView ?? personaView;

  const handleViewChange = (nextView: PageViewMode) => {
    const { persona, updateDraft } = usePersonaCustomizeStore.getState();

    if (mode === 'preview') {
      setPreviewView(nextView);
    } else if (persona && viewModePage) {
      updateDraft((draft) =>
        withPageViewMode(draft, persona, viewModePage, nextView)
      );
    }
  };

  const handleOpen = ({ pageType }: PreviewRow) => {
    if (pageType) {
      onOpen(pageType);
    }
  };

  const renderRows = () => {
    switch (view) {
      case PageViewMode.Card:
        return <PreviewListingGrid rows={rows} onOpen={handleOpen} />;
      case PageViewMode.Tree:
        return (
          <PreviewListingTree rows={rows} title={title} onOpen={handleOpen} />
        );
      default:
        return (
          <PreviewListingTable
            columns={listing.columns}
            rows={rows}
            title={title}
            onOpen={handleOpen}
          />
        );
    }
  };

  return (
    <Box data-testid="preview-listing-page" direction="col" gap={4}>
      <PageLayout.PageHeader
        subtitle={listing.descriptionKey && t(listing.descriptionKey)}
        title={title}
        variant="gradient"
      />
      <Card>
        {viewModePage && (
          <Card.Header
            extra={
              <ViewToggle
                value={view}
                views={
                  VIEW_MODE_PAGES.find(({ page }) => page === viewModePage)
                    ?.views
                }
                onChange={handleViewChange}
              />
            }
            subtitle={
              mode === 'edit' ? t('message.persona-page-view-hint') : undefined
            }
            title={title}
          />
        )}
        {renderRows()}
      </Card>
    </Box>
  );
};

export default PreviewListingPage;
