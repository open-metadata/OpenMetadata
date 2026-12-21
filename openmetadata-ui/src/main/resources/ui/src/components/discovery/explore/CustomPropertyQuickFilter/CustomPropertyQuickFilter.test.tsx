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
import { useState } from 'react';
import { getCustomPropertySubfields } from '../../../../test/unit/queryBuilderHarness';
import CustomPropertyQuickFilter from './CustomPropertyQuickFilter';

jest.mock('../../../../utils/AdvancedSearchClassBase', () =>
  jest.requireActual('../../../../utils/AdvancedSearchClassBase')
);

const mockConfig = { fields: {} as Record<string, unknown> };
const onApply = jest.fn();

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

const openFilter = () =>
  fireEvent.click(screen.getByTestId('search-dropdown-extension'));

describe('CustomPropertyQuickFilter', () => {
  beforeEach(() => {
    onApply.mockClear();
    mockConfig.fields = {
      extension: {
        label: 'Custom Properties',
        type: '!group',
        subfields: getCustomPropertySubfields(false),
      },
    };
  });

  it('renders the trigger with the same label as the other quick filters', () => {
    render(<CustomPropertyQuickFilter value="" onApply={onApply} />);

    expect(screen.getByTestId('search-dropdown-extension')).toHaveTextContent(
      'label.custom-property-plural'
    );
  });

  it('renders nothing when no custom property is defined', () => {
    mockConfig.fields = { extension: { type: '!group', subfields: {} } };
    render(<CustomPropertyQuickFilter value="" onApply={onApply} />);

    expect(
      screen.queryByTestId('search-dropdown-extension')
    ).not.toBeInTheDocument();
  });

  it('keeps an applied filter clearable when no custom property loads', () => {
    mockConfig.fields = { extension: { type: '!group', subfields: {} } };
    render(
      <CustomPropertyQuickFilter value={APPLIED_FILTER} onApply={onApply} />
    );
    openFilter();
    fireEvent.click(screen.getByTestId('clear-filter-btn'));

    expect(onApply).toHaveBeenCalledWith('');
  });

  it('counts the applied conditions when reopened', () => {
    render(
      <CustomPropertyQuickFilter value={APPLIED_FILTER} onApply={onApply} />
    );
    openFilter();

    expect(screen.getByTestId('update-btn')).toHaveTextContent(
      'label.apply-count'
    );
  });

  it('disables Apply while a condition is unfinished', async () => {
    render(<CustomPropertyQuickFilter value="" onApply={onApply} />);
    openFilter();

    await waitFor(() =>
      expect(screen.getByTestId('update-btn')).toBeDisabled()
    );
  });

  it('opens the builder on entity type and property, without a Custom Properties field control', () => {
    render(
      <CustomPropertyQuickFilter value={APPLIED_FILTER} onApply={onApply} />
    );
    openFilter();

    expect(screen.getByDisplayValue('Table')).toBeInTheDocument();
    expect(screen.getByDisplayValue('strCP')).toBeInTheDocument();
    expect(screen.queryByDisplayValue('Custom Properties')).toBeNull();
  });

  it('applies the drafted filter unchanged when nothing was edited', () => {
    render(
      <CustomPropertyQuickFilter value={APPLIED_FILTER} onApply={onApply} />
    );
    openFilter();
    fireEvent.click(screen.getByTestId('update-btn'));

    expect(onApply).toHaveBeenCalledWith(APPLIED_FILTER);
  });

  it('clears an applied filter on Clear all', () => {
    render(
      <CustomPropertyQuickFilter value={APPLIED_FILTER} onApply={onApply} />
    );
    openFilter();
    fireEvent.click(screen.getByTestId('clear-filter-btn'));

    expect(onApply).toHaveBeenCalledWith('');
  });

  it('applies nothing on Cancel', () => {
    render(<CustomPropertyQuickFilter value="" onApply={onApply} />);
    openFilter();
    fireEvent.click(screen.getByTestId('close-btn'));

    expect(onApply).not.toHaveBeenCalled();
    expect(
      screen.queryByTestId('custom-property-quick-filter')
    ).not.toBeInTheDocument();
  });

  it('disables Clear all while no filter is applied or drafted', () => {
    render(<CustomPropertyQuickFilter value="" onApply={onApply} />);
    openFilter();

    expect(screen.getByTestId('clear-filter-btn')).toBeDisabled();
  });

  it('opens from outside with the applied filter, so Apply keeps it', () => {
    const OpenedFromEdit = () => {
      const [isOpen, setIsOpen] = useState(false);

      return (
        <>
          <button data-testid="edit" onClick={() => setIsOpen(true)} />
          <CustomPropertyQuickFilter
            isOpen={isOpen}
            value={APPLIED_FILTER}
            onApply={onApply}
            onOpenChange={setIsOpen}
          />
        </>
      );
    };
    render(<OpenedFromEdit />);
    fireEvent.click(screen.getByTestId('edit'));

    expect(screen.getByDisplayValue('strCP')).toBeInTheDocument();

    fireEvent.click(screen.getByTestId('update-btn'));

    expect(onApply).toHaveBeenCalledWith(APPLIED_FILTER);
    expect(
      screen.queryByTestId('custom-property-quick-filter')
    ).not.toBeInTheDocument();
  });
});
