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
import { act, fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { EntityFields } from '../../../../enums/AdvancedSearch.enum';
import { SearchIndex } from '../../../../enums/search.enum';
import { getAggregateFieldOptions } from '../../../../rest/miscAPI';
import GlobalSearchFilterBar from './GlobalSearchFilterBar';

jest.mock('../../../../rest/miscAPI', () => ({
  ...jest.requireActual('../../../../rest/miscAPI'),
  getAggregateFieldOptions: jest.fn(),
}));

jest.mock('../../../../utils/AdvancedSearchClassBase', () =>
  jest.requireActual('../../../../utils/AdvancedSearchClassBase')
);

// The provider loads the custom properties; here it hands the builder fixture ones straight away.
jest.mock(
  '../../../Explore/AdvanceSearchProvider/AdvanceSearchProvider.component',
  () => ({
    AdvanceSearchProvider: ({ children }: { children: React.ReactNode }) =>
      children,
    useAdvanceSearch: () => ({
      queryFilter: undefined,
      config: {
        fields: {
          extension: {
            label: 'Custom Properties',
            type: '!group',
            subfields: jest
              .requireActual('../../../../test/unit/queryBuilderHarness')
              .getCustomPropertySubfields(false),
          },
        },
      },
    }),
  })
);

const renderBar = (category?: string, hostUrl = '/') =>
  render(
    <MemoryRouter initialEntries={[hostUrl]}>
      <GlobalSearchFilterBar
        category={category}
        customPropertyFilter=""
        facets={{}}
        query="customer"
        onCustomPropertyFilterChange={jest.fn()}
        onFacetChange={jest.fn()}
      />
    </MemoryRouter>
  );

describe('GlobalSearchFilterBar', () => {
  beforeEach(() => {
    (getAggregateFieldOptions as jest.Mock).mockResolvedValue({
      data: { aggregations: {} },
    });
  });

  it('renders nothing without a tab or for a type without filters', () => {
    const { unmount } = renderBar();

    expect(
      screen.queryByTestId('global-search-filter-bar')
    ).not.toBeInTheDocument();

    unmount();
    renderBar('user');

    expect(
      screen.queryByTestId('global-search-filter-bar')
    ).not.toBeInTheDocument();
  });

  it('shows the Domains listing filters on the domain tab', () => {
    renderBar('domain');

    expect(
      screen.getByTestId(`search-dropdown-${EntityFields.DOMAIN_TYPE}`)
    ).toBeInTheDocument();
  });

  it('counts a glossary term filter for the typed query, ignoring the page behind', async () => {
    // The host page shows deleted entities; the search's facets must not.
    renderBar('glossaryTerm', '/explore?showDeleted=true');

    await act(async () => {
      fireEvent.click(
        screen.getByTestId(`search-dropdown-${EntityFields.OWNERS}`)
      );
    });

    expect(getAggregateFieldOptions).toHaveBeenCalledWith(
      SearchIndex.GLOSSARY_TERM,
      EntityFields.OWNERS,
      '',
      expect.stringContaining('"deleted":false'),
      EntityFields.OWNERS,
      false,
      false,
      'customer'
    );
  });

  it('offers the Custom Properties filter beside the tab filters', async () => {
    renderBar('table');

    expect(
      await screen.findByTestId('search-dropdown-extension')
    ).toBeInTheDocument();
  });
});
