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
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import Qs from 'qs';
import { getCustomPropertySubfields } from '../../../../test/unit/queryBuilderHarness';
import CustomPropertyQuickFilter from './CustomPropertyQuickFilter';

jest.mock('../../../../utils/AdvancedSearchClassBase', () =>
  jest.requireActual('../../../../utils/AdvancedSearchClassBase')
);

const mockNavigate = jest.fn();
const mockLocation = { pathname: '/explore/tables', search: '' };
const mockConfig = { fields: {} as Record<string, unknown> };

jest.mock('react-router-dom', () => ({
  ...jest.requireActual('react-router-dom'),
  useNavigate: () => mockNavigate,
}));

jest.mock('../../../../hooks/useCustomLocation/useCustomLocation', () => ({
  __esModule: true,
  default: () => mockLocation,
}));

jest.mock(
  '../../../Explore/AdvanceSearchProvider/AdvanceSearchProvider.component',
  () => ({
    useAdvanceSearch: () => ({ config: mockConfig }),
  })
);

const APPLIED_FILTER = JSON.stringify({
  query: {
    bool: {
      must: [
        {
          bool: {
            must: [
              {
                bool: {
                  must: [
                    {
                      nested: {
                        path: 'customPropertiesTyped',
                        ignore_unmapped: true,
                        query: {
                          bool: {
                            must: [
                              {
                                term: { 'customPropertiesTyped.name': 'strCP' },
                              },
                              {
                                term: {
                                  'customPropertiesTyped.stringValue': 'x',
                                },
                              },
                            ],
                          },
                        },
                      },
                    },
                    { term: { entityType: 'table' } },
                  ],
                },
              },
            ],
          },
        },
      ],
    },
  },
});

const lastSearch = () =>
  Qs.parse(mockNavigate.mock.calls.at(-1)[0].search as string);

const openFilter = () =>
  fireEvent.click(screen.getByTestId('search-dropdown-extension'));

describe('CustomPropertyQuickFilter', () => {
  beforeEach(() => {
    mockLocation.search = '?currentPage=3&search=orders';
    mockConfig.fields = {
      extension: {
        label: 'Custom Properties',
        type: '!group',
        subfields: getCustomPropertySubfields(false),
      },
    };
  });

  it('renders the trigger with the same label as the other quick filters', () => {
    render(<CustomPropertyQuickFilter />);

    expect(screen.getByTestId('search-dropdown-extension')).toHaveTextContent(
      'label.custom-property-plural'
    );
  });

  it('renders nothing when no custom property is defined', () => {
    mockConfig.fields = { extension: { type: '!group', subfields: {} } };
    render(<CustomPropertyQuickFilter />);

    expect(
      screen.queryByTestId('search-dropdown-extension')
    ).not.toBeInTheDocument();
  });

  it('keeps an applied filter clearable when no custom property loads', () => {
    mockConfig.fields = { extension: { type: '!group', subfields: {} } };
    mockLocation.search = `?search=orders&customPropertyFilter=${encodeURIComponent(
      APPLIED_FILTER
    )}`;
    render(<CustomPropertyQuickFilter />);
    openFilter();
    fireEvent.click(screen.getByTestId('clear-filter-btn'));

    expect(lastSearch()).toEqual({ currentPage: '1', search: 'orders' });
  });

  it('counts the applied conditions when reopened', () => {
    mockLocation.search = `?customPropertyFilter=${encodeURIComponent(
      APPLIED_FILTER
    )}`;
    render(<CustomPropertyQuickFilter />);
    openFilter();

    expect(screen.getByTestId('update-btn')).toHaveTextContent(
      'label.apply-count'
    );
  });

  it('disables Apply while a condition is unfinished', async () => {
    render(<CustomPropertyQuickFilter />);
    openFilter();

    await waitFor(() =>
      expect(screen.getByTestId('update-btn')).toBeDisabled()
    );
  });

  it('opens the builder on entity type and property, without a Custom Properties field control', () => {
    mockLocation.search = `?customPropertyFilter=${encodeURIComponent(
      APPLIED_FILTER
    )}`;
    render(<CustomPropertyQuickFilter />);
    openFilter();

    expect(screen.getByDisplayValue('Table')).toBeInTheDocument();
    expect(screen.getByDisplayValue('strCP')).toBeInTheDocument();
    expect(screen.queryByDisplayValue('Custom Properties')).toBeNull();
  });

  it('applies the filter to the URL and returns to the first page', () => {
    mockLocation.search = `?currentPage=3&customPropertyFilter=${encodeURIComponent(
      APPLIED_FILTER
    )}`;
    render(<CustomPropertyQuickFilter />);
    openFilter();
    fireEvent.click(screen.getByTestId('update-btn'));

    expect(mockNavigate).toHaveBeenCalledWith(
      expect.objectContaining({ pathname: '/explore/tables' })
    );
    expect(lastSearch()).toEqual({
      currentPage: '1',
      customPropertyFilter: APPLIED_FILTER,
    });
  });

  it('removes the filter from the URL on Clear all and keeps the other params', () => {
    mockLocation.search = `?search=orders&customPropertyFilter=${encodeURIComponent(
      APPLIED_FILTER
    )}`;
    render(<CustomPropertyQuickFilter />);
    openFilter();
    fireEvent.click(screen.getByTestId('clear-filter-btn'));

    expect(lastSearch()).toEqual({ currentPage: '1', search: 'orders' });
  });

  it('leaves the URL alone on Cancel', () => {
    render(<CustomPropertyQuickFilter />);
    openFilter();
    fireEvent.click(screen.getByTestId('close-btn'));

    expect(mockNavigate).not.toHaveBeenCalled();
    expect(
      screen.queryByTestId('custom-property-quick-filter')
    ).not.toBeInTheDocument();
  });

  it('labels the add-rule link as a condition', () => {
    render(<CustomPropertyQuickFilter />);
    openFilter();

    expect(screen.getByTestId('add-condition-button')).toHaveTextContent(
      'label.add-condition'
    );
  });

  it('disables Clear all while no filter is applied or drafted', () => {
    render(<CustomPropertyQuickFilter />);
    openFilter();

    expect(screen.getByTestId('clear-filter-btn')).toBeDisabled();
  });
});
