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

import { fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { PERSONA_PREVIEW_PAGES } from '../../../../constants/platform/personaPreviewPages.constants';
import { Document } from '../../../../generated/entity/docStore/document';
import { Persona } from '../../../../generated/entity/teams/persona';
import { PageType } from '../../../../generated/system/ui/page';
import {
  selectIsDirty,
  usePersonaCustomizeStore,
} from '../../../../hooks/platform/usePersonaCustomizeStore';
import { PreviewListing } from './PersonaCustomizeApp.types';
import PreviewListingPage from './PreviewListingPage';

const listing: PreviewListing = {
  kind: 'listing',
  path: '/requests',
  titleKey: 'label.request-plural',
  descriptionKey: 'message.requests',
  columns: [{ id: 'status', labelKey: 'label.status' }],
  rows: [
    {
      id: 'opens',
      name: 'Finance',
      description: 'Money',
      cells: { status: 'Open' },
      pageType: PageType.Domain,
    },
    { id: 'plain', name: 'Orders' },
  ],
};

describe('PreviewListingPage', () => {
  it('shows the page title, its columns and the sample rows', () => {
    render(
      <PreviewListingPage listing={listing} mode="edit" onOpen={jest.fn()} />
    );

    expect(screen.getByText('message.requests')).toBeInTheDocument();
    expect(
      screen.getAllByRole('columnheader').map((head) => head.textContent)
    ).toEqual(['label.name', 'label.status', 'label.description']);
    expect(screen.getByTestId('preview-row-opens')).toHaveTextContent(
      'FinanceOpenMoney'
    );
    expect(screen.getByTestId('preview-row-plain')).toHaveTextContent(
      'Orders----'
    );
  });

  it('opens the details page of a row, and nothing for a row without one', () => {
    const onOpen = jest.fn();
    render(
      <PreviewListingPage listing={listing} mode="edit" onOpen={onOpen} />
    );

    fireEvent.click(screen.getByText('Orders'));

    expect(onOpen).not.toHaveBeenCalled();

    fireEvent.click(screen.getByText('Finance'));

    expect(onOpen).toHaveBeenCalledWith(PageType.Domain);
  });

  describe('view toggle', () => {
    const listingOf = (type: PageType) =>
      PERSONA_PREVIEW_PAGES.find(
        (page) => page.kind === 'listing' && page.pageTypes?.includes(type)
      ) as PreviewListing;
    const renderListing = (type: PageType, mode: 'edit' | 'preview') => {
      const onOpen = jest.fn();
      render(
        <MemoryRouter>
          <PreviewListingPage
            listing={listingOf(type)}
            mode={mode}
            onOpen={onOpen}
          />
        </MemoryRouter>
      );

      return onOpen;
    };
    const getState = usePersonaCustomizeStore.getState;

    beforeEach(() =>
      getState().start(
        { id: 'p1', name: 'steward' } as Persona,
        {
          id: 'doc',
          data: { pages: [], personaPreferences: [] },
        } as unknown as Document,
        true
      )
    );

    afterEach(() => getState().stop());

    it('saves the view picked while editing as the one the page opens in', () => {
      const onOpen = renderListing(PageType.Domain, 'edit');

      expect(screen.getByTestId('preview-listing-table')).toBeInTheDocument();

      fireEvent.click(screen.getByTestId('tree-view-toggle'));

      expect(getState().draftDocument?.data.personaPreferences).toEqual([
        {
          personaId: 'p1',
          personaName: 'steward',
          defaultViewModes: { domains: 'tree' },
        },
      ]);

      fireEvent.click(screen.getByText('Platform'));

      expect(onOpen).toHaveBeenCalledWith(PageType.Domain);

      fireEvent.click(screen.getByTestId('table-view-toggle'));

      expect(screen.getByTestId('preview-listing-table')).toBeInTheDocument();
      expect(selectIsDirty(getState())).toBe(false);
    });

    it('switches views in preview without changing the persona', () => {
      const onOpen = renderListing(PageType.DataProduct, 'preview');

      expect(screen.queryByTestId('tree-view-toggle')).toBeNull();

      fireEvent.click(screen.getByTestId('card-view-toggle'));
      fireEvent.click(screen.getAllByTestId('entity-card')[0]);

      expect(onOpen).toHaveBeenCalledWith(PageType.DataProduct);
      expect(selectIsDirty(getState())).toBe(false);
    });

    it('has no toggle on a page members cannot switch', () => {
      renderListing(PageType.Metric, 'edit');

      expect(screen.queryByTestId('card-view-toggle')).toBeNull();
    });
  });
});
