/*
 *  Copyright 2022 Collate.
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

import type { FilterSelectProps } from '@openmetadata/ui-core-components';
import {
  act,
  fireEvent,
  render,
  screen,
  waitFor,
} from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { EntityFields } from '../../enums/AdvancedSearch.enum';
import { SearchIndex } from '../../enums/search.enum';
import {
  getAggregationOptions,
  getAggregationOptionsWith,
} from '../../utils/ExploreUtils';
import { ExploreQuickFilterField } from './ExplorePage.interface';
import ExploreQuickFilters from './ExploreQuickFilters';
import {
  mockAdvancedFieldDefaultOptions,
  mockAggregations,
} from './mocks/ExploreQuickFilters.mock';

const mockUseCustomLocation = jest.fn();
const mockQueryFilter = {};
const mockUseAdvanceSearch = jest.fn();
const mockUseSearchStore = jest.fn();

const mockDebounceCancel = jest.fn();
const mockDebounce: { held?: () => void; hold: boolean } = { hold: false };

jest.mock('lodash', () => ({
  ...jest.requireActual('lodash'),
  // The component debounces search; tests drive it synchronously, unless one
  // holds the call to observe the wait, and assert that closing a dropdown
  // cancels a pending keystroke.
  debounce: (fn: (...args: unknown[]) => unknown) =>
    Object.assign(
      (...args: unknown[]) => {
        if (mockDebounce.hold) {
          mockDebounce.held = () => fn(...args);
        } else {
          fn(...args);
        }
      },
      { cancel: mockDebounceCancel }
    ),
}));

jest.mock('../../hooks/useCustomLocation/useCustomLocation', () => ({
  __esModule: true,
  default: () => mockUseCustomLocation(),
}));

jest.mock('react-router-dom', () => ({
  useParams: jest.fn().mockReturnValue({
    tab: 'tables',
  }),
}));

jest.mock('./AdvanceSearchProvider/useAdvanceSearch', () => ({
  useAdvanceSearch: () => mockUseAdvanceSearch(),
}));

jest.mock('../../hooks/useSearchStore', () => ({
  useSearchStore: () => mockUseSearchStore(),
}));

const mockOnFieldValueSelect = jest.fn();
const mockGetAggregationOptions = jest.fn();

jest.mock('@openmetadata/ui-core-components', () => ({
  ...jest.requireActual('@openmetadata/ui-core-components'),
  FilterSelect: ({
    'data-testid': testId,
    options,
    selectedValues,
    selectionMode,
    nullOption,
    hideCounts,
    isLoading,
    isOpen,
    onChange,
    onSearch,
    onOpenChange,
  }: FilterSelectProps) => {
    const searchKey = (testId ?? '').replace('search-dropdown-', '');

    return (
      <div data-testid={testId} tabIndex={-1}>
        <span data-testid={`label-${searchKey}`}>{searchKey}</span>
        <span data-testid={`single-select-${searchKey}`}>
          {selectionMode === 'single' ? 'true' : 'false'}
        </span>
        <span data-testid={`has-null-option-${searchKey}`}>
          {nullOption ? 'true' : 'false'}
        </span>
        <span data-testid={`hide-counts-${searchKey}`}>
          {hideCounts ? 'true' : 'false'}
        </span>
        <span data-testid={`selected-count-${searchKey}`}>
          {selectedValues?.length ?? 0}
        </span>
        <span data-testid={`is-open-${searchKey}`}>{String(isOpen)}</span>
        <span data-testid={`suggestions-loading-${searchKey}`}>
          {isLoading ? 'true' : 'false'}
        </span>
        {options.map((option, index) => (
          <div data-testid={`option-${searchKey}-${index}`} key={option.value}>
            {option.label} - {option.count}
          </div>
        ))}
        <button
          data-testid={`onGetInitialOptions-${searchKey}`}
          onClick={() => onOpenChange?.(true)}>
          Get Initial Options
        </button>
        <button
          data-testid={`onSearch-${searchKey}`}
          onClick={() => onSearch?.('test')}>
          Search
        </button>
        <button
          data-testid={`onClose-${searchKey}`}
          onClick={() => onOpenChange?.(false)}>
          Close
        </button>
        <button
          data-testid={`onChange-${searchKey}`}
          onClick={() => onChange(['test-key'])}>
          Change
        </button>
        <button
          data-testid={`onChangeStagedTier-${searchKey}`}
          onClick={() => onChange(['tier.tier1'])}>
          Change Staged Tier
        </button>
      </div>
    );
  },
}));

jest.mock('../../utils/ExploreUtils', () => ({
  ...jest.requireActual('../../utils/ExplorePureUtils'),
  getAggregationOptions: jest.fn(),
  getAggregationOptionsWith: jest.fn(),
}));

jest.mock('../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

const index = SearchIndex.TABLE;
const mockFields: ExploreQuickFilterField[] = [
  {
    label: 'Column',
    key: 'columns.name',
    value: undefined,
  },
  {
    label: 'Schema',
    key: 'databaseSchema.name',
    value: undefined,
  },
  {
    label: 'Database',
    key: 'database.name',
    value: undefined,
  },
  {
    label: 'Owner',
    key: 'owner.displayName',
    value: undefined,
  },
  {
    label: 'Tag',
    key: 'tags.tagFQN',
    value: undefined,
  },
  {
    label: 'Service',
    key: 'service.name',
    value: undefined,
  },
];

const mockProps = {
  index,
  fields: mockFields,
  aggregations: mockAggregations,
  onFieldValueSelect: mockOnFieldValueSelect,
};

describe('ExploreQuickFilters component', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockDebounce.hold = false;
    mockDebounce.held = undefined;
    mockUseCustomLocation.mockReturnValue({ search: '' });
    mockUseAdvanceSearch.mockReturnValue({ queryFilter: mockQueryFilter });
    mockUseSearchStore.mockReturnValue({ isNLPActive: false });
    (getAggregationOptions as jest.Mock).mockImplementation(
      mockGetAggregationOptions
    );
  });

  describe('Rendering', () => {
    it('should render all filter fields', async () => {
      render(<ExploreQuickFilters {...mockProps} />);

      mockFields.forEach((field) => {
        expect(
          screen.getByTestId(`search-dropdown-${field.key}`)
        ).toBeInTheDocument();
      });
    });

    it('should render correct labels for each field', () => {
      render(<ExploreQuickFilters {...mockProps} />);

      mockFields.forEach((field) => {
        expect(screen.getByTestId(`label-${field.key}`)).toHaveTextContent(
          field.key
        );
      });
    });
  });

  describe('Props handling', () => {
    it('should pass hasNullOption for fields in fieldsWithNullValues', () => {
      const fieldsWithNullValues = ['owner.displayName' as EntityFields];
      render(
        <ExploreQuickFilters
          {...mockProps}
          fieldsWithNullValues={fieldsWithNullValues}
        />
      );

      expect(
        screen.getByTestId(`has-null-option-owner.displayName`)
      ).toHaveTextContent('true');

      expect(
        screen.getByTestId(`has-null-option-database.name`)
      ).toHaveTextContent('false');
    });

    it('should pass hideCounts from field configuration', () => {
      const fieldsWithHideCounts: ExploreQuickFilterField[] = [
        {
          label: 'Column',
          key: 'columns.name',
          value: undefined,
          hideCounts: true,
        },
      ];

      render(
        <ExploreQuickFilters {...mockProps} fields={fieldsWithHideCounts} />
      );

      expect(screen.getByTestId(`hide-counts-columns.name`)).toHaveTextContent(
        'true'
      );
    });
  });

  describe('URL parameter parsing', () => {
    it('should parse showDeleted from URL query string', () => {
      mockUseCustomLocation.mockReturnValue({
        search: '?showDeleted=true',
      });

      render(<ExploreQuickFilters {...mockProps} />);

      expect(mockUseCustomLocation).toHaveBeenCalled();
    });

    it('should parse quickFilter from URL query string', () => {
      mockUseCustomLocation.mockReturnValue({
        search: '?quickFilter=test',
      });

      render(<ExploreQuickFilters {...mockProps} />);

      expect(mockUseCustomLocation).toHaveBeenCalled();
    });

    it('should handle URL search string with leading question mark', () => {
      mockUseCustomLocation.mockReturnValue({
        search: '?showDeleted=true&quickFilter=test',
      });

      render(<ExploreQuickFilters {...mockProps} />);

      expect(mockUseCustomLocation).toHaveBeenCalled();
    });

    it('should handle URL search string without leading question mark', () => {
      mockUseCustomLocation.mockReturnValue({
        search: 'showDeleted=false',
      });

      render(<ExploreQuickFilters {...mockProps} />);

      expect(mockUseCustomLocation).toHaveBeenCalled();
    });

    it('should pass search query text to getAggregationOptions', async () => {
      mockUseCustomLocation.mockReturnValue({
        search: '?search=pets',
      });
      mockGetAggregationOptions.mockResolvedValue(
        mockAdvancedFieldDefaultOptions
      );

      render(<ExploreQuickFilters {...mockProps} aggregations={undefined} />);

      const initialButton = screen.getByTestId(
        'onGetInitialOptions-database.name'
      );

      await act(async () => {
        userEvent.click(initialButton);
      });

      await waitFor(() => {
        expect(getAggregationOptions).toHaveBeenCalledWith(
          SearchIndex.TABLE,
          'database.name',
          '',
          expect.any(String),
          false,
          false,
          undefined,
          false,
          'pets',
          undefined
        );
      });
    });
  });

  describe('Options fetching - Aggregations', () => {
    it('should use aggregations when available', async () => {
      render(<ExploreQuickFilters {...mockProps} />);

      const searchButton = screen.getByTestId('onSearch-database.name');
      await act(async () => {
        userEvent.click(searchButton);
      });

      await waitFor(() => {
        expect(getAggregationOptions).toHaveBeenCalledWith(
          SearchIndex.TABLE,
          'database.name',
          'test',
          '{"query":{"bool":{"must":[{"match":{"deleted":false}}]}}}',
          false,
          false,
          undefined,
          false,
          '',
          undefined
        );
      });
    });

    it('should fetch options from API when aggregations not available', async () => {
      mockGetAggregationOptions.mockResolvedValue(
        mockAdvancedFieldDefaultOptions
      );

      render(<ExploreQuickFilters {...mockProps} aggregations={undefined} />);

      const initialButton = screen.getByTestId(
        'onGetInitialOptions-database.name'
      );

      await act(async () => {
        userEvent.click(initialButton);
      });

      await waitFor(() => {
        expect(getAggregationOptions).toHaveBeenCalledWith(
          SearchIndex.TABLE,
          'database.name',
          '',
          expect.any(String),
          false,
          false,
          undefined,
          false,
          '',
          undefined
        );
      });
    });

    it('fetches options through postAggregation when the host passes one', async () => {
      const postAggregation = jest.fn();
      const scopedOptions = jest
        .fn()
        .mockResolvedValue(mockAdvancedFieldDefaultOptions);
      (getAggregationOptionsWith as jest.Mock).mockReturnValue(scopedOptions);

      render(
        <ExploreQuickFilters
          {...mockProps}
          independent
          aggregations={undefined}
          postAggregation={postAggregation}
        />
      );

      await act(async () => {
        userEvent.click(
          screen.getByTestId('onGetInitialOptions-database.name')
        );
      });

      await waitFor(() => {
        expect(getAggregationOptionsWith).toHaveBeenCalledWith(postAggregation);
        expect(scopedOptions).toHaveBeenCalledWith(
          SearchIndex.TABLE,
          'database.name',
          '',
          expect.any(String),
          true,
          false,
          undefined,
          false,
          '',
          undefined
        );
      });

      expect(getAggregationOptions).not.toHaveBeenCalled();
    });

    it('should pass optionPageSize to getAggregationOptions', async () => {
      mockGetAggregationOptions.mockResolvedValue(
        mockAdvancedFieldDefaultOptions
      );

      render(
        <ExploreQuickFilters
          {...mockProps}
          aggregations={undefined}
          optionPageSize={50}
        />
      );

      const initialButton = screen.getByTestId(
        'onGetInitialOptions-database.name'
      );

      await act(async () => {
        userEvent.click(initialButton);
      });

      await waitFor(() => {
        expect(getAggregationOptions).toHaveBeenCalledWith(
          SearchIndex.TABLE,
          'database.name',
          '',
          expect.any(String),
          false,
          false,
          50,
          false,
          '',
          undefined
        );
      });
    });
  });

  describe('Search functionality', () => {
    it('should report loading from the keystroke until the searched options arrive', async () => {
      mockGetAggregationOptions.mockResolvedValue(
        mockAdvancedFieldDefaultOptions
      );
      render(<ExploreQuickFilters {...mockProps} />);

      expect(
        screen.getByTestId('suggestions-loading-database.name')
      ).toHaveTextContent('false');

      mockDebounce.hold = true;
      fireEvent.click(screen.getByTestId('onSearch-database.name'));

      // Before the debounce fires, so the previous options are not offered.
      expect(getAggregationOptions).not.toHaveBeenCalled();
      expect(
        screen.getByTestId('suggestions-loading-database.name')
      ).toHaveTextContent('true');

      await act(async () => {
        mockDebounce.held?.();
      });

      expect(getAggregationOptions).toHaveBeenCalled();
      expect(
        screen.getByTestId('suggestions-loading-database.name')
      ).toHaveTextContent('false');
    });

    it('should stop loading when the dropdown closes before the search fires', () => {
      render(<ExploreQuickFilters {...mockProps} />);

      mockDebounce.hold = true;
      fireEvent.click(screen.getByTestId('onSearch-database.name'));
      fireEvent.click(screen.getByTestId('onClose-database.name'));

      expect(mockDebounceCancel).toHaveBeenCalled();
      expect(
        screen.getByTestId('suggestions-loading-database.name')
      ).toHaveTextContent('false');
    });

    it('should call getAggregationOptions on search with value', async () => {
      mockGetAggregationOptions.mockResolvedValue(
        mockAdvancedFieldDefaultOptions
      );

      render(<ExploreQuickFilters {...mockProps} />);

      const searchButton = screen.getByTestId('onSearch-database.name');

      await act(async () => {
        userEvent.click(searchButton);
      });

      await waitFor(() => {
        expect(getAggregationOptions).toHaveBeenCalledWith(
          SearchIndex.TABLE,
          'database.name',
          'test',
          expect.any(String),
          false,
          false,
          undefined,
          false,
          '',
          undefined
        );
      });
    });

    it('should call getAggregationOptions for tier field on search', async () => {
      mockGetAggregationOptions.mockResolvedValue({
        data: {
          aggregations: {
            'sterms#tier.tagFQN': {
              buckets: [{ key: 'Tier.Tier1', doc_count: 5 }],
            },
          },
        },
      });

      const tierFields: ExploreQuickFilterField[] = [
        { label: 'Tier', key: 'tier.tagFQN', value: undefined },
      ];

      render(<ExploreQuickFilters {...mockProps} fields={tierFields} />);

      const searchButton = screen.getByTestId('onSearch-tier.tagFQN');

      await act(async () => {
        userEvent.click(searchButton);
      });

      await waitFor(() => {
        expect(getAggregationOptions).toHaveBeenCalledWith(
          SearchIndex.TABLE,
          'tier.tagFQN',
          'test',
          expect.any(String),
          false,
          false,
          undefined,
          false,
          '',
          'tier.tagFQN'
        );
      });
    });

    it('should derive sourceFields from the shared map for a field that omits it', async () => {
      mockGetAggregationOptions.mockResolvedValue(
        mockAdvancedFieldDefaultOptions
      );

      const glossaryFields: ExploreQuickFilterField[] = [
        { label: 'Glossary Term', key: 'glossaryTags', value: undefined },
      ];

      render(
        <ExploreQuickFilters
          {...mockProps}
          aggregations={undefined}
          fields={glossaryFields}
        />
      );

      await act(async () => {
        userEvent.click(screen.getByTestId('onGetInitialOptions-glossaryTags'));
      });

      await waitFor(() => {
        expect(getAggregationOptions).toHaveBeenCalledWith(
          SearchIndex.TABLE,
          'glossaryTags',
          '',
          expect.any(String),
          false,
          false,
          undefined,
          false,
          '',
          'glossaryTags'
        );
      });
    });

    it('should prefer the sourceFields pinned on the field over the shared map', async () => {
      mockGetAggregationOptions.mockResolvedValue(
        mockAdvancedFieldDefaultOptions
      );

      const pinnedFields: ExploreQuickFilterField[] = [
        {
          label: 'Owner',
          key: 'ownerDisplayName',
          sourceFields: 'owners.displayName',
          value: undefined,
        },
      ];

      render(
        <ExploreQuickFilters
          {...mockProps}
          aggregations={undefined}
          fields={pinnedFields}
        />
      );

      await act(async () => {
        userEvent.click(
          screen.getByTestId('onGetInitialOptions-ownerDisplayName')
        );
      });

      await waitFor(() => {
        expect(getAggregationOptions).toHaveBeenCalledWith(
          SearchIndex.TABLE,
          'ownerDisplayName',
          '',
          expect.any(String),
          false,
          false,
          undefined,
          false,
          '',
          'owners.displayName'
        );
      });
    });

    it('should call getInitialOptions when search value is empty', async () => {
      mockGetAggregationOptions.mockResolvedValue(
        mockAdvancedFieldDefaultOptions
      );

      render(<ExploreQuickFilters {...mockProps} aggregations={{}} />);

      const initialButton = screen.getByTestId(
        'onGetInitialOptions-database.name'
      );

      await act(async () => {
        userEvent.click(initialButton);
      });

      await waitFor(() => {
        expect(getAggregationOptions).toHaveBeenCalled();
      });
    });

    it('should pass independent flag to API call', async () => {
      mockGetAggregationOptions.mockResolvedValue(
        mockAdvancedFieldDefaultOptions
      );

      render(<ExploreQuickFilters {...mockProps} independent />);

      const searchButton = screen.getByTestId('onSearch-database.name');

      await act(async () => {
        userEvent.click(searchButton);
      });

      await waitFor(() => {
        expect(getAggregationOptions).toHaveBeenCalledWith(
          SearchIndex.TABLE,
          'database.name',
          'test',
          expect.any(String),
          true,
          false,
          undefined,
          false,
          '',
          undefined
        );
      });
    });

    it('should call NLQ aggregate endpoint when NLP is active', async () => {
      mockUseSearchStore.mockReturnValue({ isNLPActive: true });
      mockGetAggregationOptions.mockResolvedValue(
        mockAdvancedFieldDefaultOptions
      );

      render(<ExploreQuickFilters {...mockProps} aggregations={undefined} />);

      const searchButton = screen.getByTestId('onSearch-database.name');

      await act(async () => {
        userEvent.click(searchButton);
      });

      await waitFor(() => {
        expect(getAggregationOptions).toHaveBeenCalledWith(
          SearchIndex.TABLE,
          'database.name',
          'test',
          expect.any(String),
          false,
          false,
          undefined,
          true,
          '',
          undefined
        );
      });
    });
  });

  describe('Debounce cancellation', () => {
    it('should cancel a pending debounced search when the dropdown closes', async () => {
      render(<ExploreQuickFilters {...mockProps} />);

      await act(async () => {
        screen.getByTestId('onClose-database.name').click();
      });

      expect(mockDebounceCancel).toHaveBeenCalled();
    });
  });

  describe('onChange handling', () => {
    it('should call onFieldValueSelect when filter value changes', async () => {
      render(
        <ExploreQuickFilters
          {...mockProps}
          onFieldValueSelect={mockOnFieldValueSelect}
        />
      );

      const changeButton = screen.getByTestId('onChange-database.name');

      await act(async () => {
        changeButton.click();
      });

      expect(mockOnFieldValueSelect).toHaveBeenCalledWith({
        label: 'Database',
        key: 'database.name',
        value: [{ key: 'test-key', label: 'test-key' }],
      });
    });

    it('should update with new values', async () => {
      const { rerender } = render(<ExploreQuickFilters {...mockProps} />);

      const changeButton = screen.getByTestId('onChange-database.name');

      await act(async () => {
        userEvent.click(changeButton);
      });

      const updatedFields = mockFields.map((f) =>
        f.key === 'database.name'
          ? { ...f, value: [{ key: 'test-key', label: 'test-key' }] }
          : f
      );

      rerender(<ExploreQuickFilters {...mockProps} fields={updatedFields} />);

      expect(
        screen.getByTestId('selected-count-database.name')
      ).toHaveTextContent('1');
    });
  });

  describe('Error handling', () => {
    it('should not report an error for a request that was superseded', async () => {
      const { showErrorToast } = require('../../utils/ToastUtils');
      let rejectStale = (_reason?: unknown): void => undefined;
      mockGetAggregationOptions
        .mockImplementationOnce(
          () =>
            new Promise((_resolve, reject) => {
              rejectStale = reject;
            })
        )
        .mockResolvedValueOnce({
          data: {
            aggregations: {
              'sterms#service.name': {
                buckets: [{ key: 'fresh-option', doc_count: 1 }],
              },
            },
          },
        });

      render(<ExploreQuickFilters {...mockProps} />);

      fireEvent.click(screen.getByTestId('onSearch-columns.name'));

      await act(async () => {
        fireEvent.click(screen.getByTestId('onSearch-service.name'));
      });

      await act(async () => {
        rejectStale(new Error('Stale Error'));
      });

      expect(showErrorToast).not.toHaveBeenCalled();

      expect(screen.getByTestId('option-service.name-0')).toHaveTextContent(
        'fresh-option'
      );
    });

    it('should handle API errors gracefully when fetching initial options', async () => {
      const { showErrorToast } = require('../../utils/ToastUtils');
      mockGetAggregationOptions.mockRejectedValue(new Error('API Error'));

      render(<ExploreQuickFilters {...mockProps} aggregations={undefined} />);

      const initialButton = screen.getByTestId(
        'onGetInitialOptions-database.name'
      );

      await act(async () => {
        userEvent.click(initialButton);
      });

      await waitFor(() => {
        expect(showErrorToast).toHaveBeenCalled();
      });
    });

    it('should handle API errors gracefully when searching', async () => {
      const { showErrorToast } = require('../../utils/ToastUtils');
      mockGetAggregationOptions.mockRejectedValue(new Error('Search Error'));

      render(<ExploreQuickFilters {...mockProps} />);

      const searchButton = screen.getByTestId('onSearch-database.name');

      await act(async () => {
        userEvent.click(searchButton);
      });

      await waitFor(() => {
        expect(showErrorToast).toHaveBeenCalled();
      });
    });
  });

  describe('Facet query filter (own field excluded)', () => {
    const tierField: ExploreQuickFilterField = {
      label: 'Tier',
      key: 'tier.tagFQN',
      value: [
        { key: 'Tier.Tier1', label: 'Tier.Tier1' },
        { key: 'Tier.Tier2', label: 'Tier.Tier2' },
      ],
    };
    const tagField: ExploreQuickFilterField = {
      label: 'Tag',
      key: 'tags.tagFQN',
      value: undefined,
    };

    it('keeps sibling-field selections when fetching options for another facet', async () => {
      mockUseCustomLocation.mockReturnValue({ search: '' });
      mockGetAggregationOptions.mockResolvedValue(
        mockAdvancedFieldDefaultOptions
      );

      render(
        <ExploreQuickFilters {...mockProps} fields={[tierField, tagField]} />
      );

      await act(async () => {
        fireEvent.click(screen.getByTestId('onGetInitialOptions-tags.tagFQN'));
      });

      const filterArg = (getAggregationOptions as jest.Mock).mock.calls.at(
        -1
      )[3] as string;

      expect(filterArg).toContain('Tier.Tier1');
      expect(filterArg).toContain('Tier.Tier2');
    });

    it('excludes the facet own selections so the full option list stays visible', async () => {
      mockUseCustomLocation.mockReturnValue({ search: '' });
      mockGetAggregationOptions.mockResolvedValue(
        mockAdvancedFieldDefaultOptions
      );

      render(
        <ExploreQuickFilters {...mockProps} fields={[tierField, tagField]} />
      );

      await act(async () => {
        fireEvent.click(screen.getByTestId('onGetInitialOptions-tier.tagFQN'));
      });

      const filterArg = (getAggregationOptions as jest.Mock).mock.calls.at(
        -1
      )[3] as string;

      expect(filterArg).not.toContain('Tier.Tier1');
      expect(filterArg).not.toContain('Tier.Tier2');
    });
  });

  describe('staged label preservation', () => {
    it('keeps the option label for a staged key repainted away by a later search', async () => {
      mockUseCustomLocation.mockReturnValue({ search: '' });
      const tierField = {
        label: 'Tier',
        key: 'tier.tagFQN',
        value: undefined,
        sourceFields: 'tier.tagFQN',
      };
      mockGetAggregationOptions.mockResolvedValue({
        data: {
          aggregations: {
            'sterms#tier.tagFQN': {
              buckets: [{ key: 'tier.tier1', doc_count: 3 }],
            },
          },
        },
      });

      render(
        <ExploreQuickFilters
          {...mockProps}
          fields={[tierField]}
          onFieldValueSelect={mockOnFieldValueSelect}
        />
      );

      await act(async () => {
        fireEvent.click(screen.getByTestId('onGetInitialOptions-tier.tagFQN'));
      });
      const publishedLabel = screen
        .getByTestId('option-tier.tagFQN-0')
        .textContent?.replace(/ - \d+$/, '');

      // A later search repaints the shared options list without the staged key.
      mockGetAggregationOptions.mockResolvedValue({
        data: { aggregations: { 'sterms#tier.tagFQN': { buckets: [] } } },
      });
      await act(async () => {
        fireEvent.click(screen.getByTestId('onSearch-tier.tagFQN'));
      });

      expect(screen.queryByTestId('option-tier.tagFQN-0')).toBeNull();

      // Apply commits the staged key: its label must come from the seen-options
      // record, not fall back to the raw key.
      await act(async () => {
        fireEvent.click(screen.getByTestId('onChangeStagedTier-tier.tagFQN'));
      });

      expect(mockOnFieldValueSelect).toHaveBeenCalledWith({
        ...tierField,
        value: [
          expect.objectContaining({ key: 'tier.tier1', label: publishedLabel }),
        ],
      });

      expect(publishedLabel).not.toBe('tier.tier1');
    });

    it('evicts oldest seen options first instead of wiping the record', async () => {
      mockUseCustomLocation.mockReturnValue({ search: '' });
      const tierField = {
        label: 'Tier',
        key: 'tier.tagFQN',
        value: undefined,
        sourceFields: 'tier.tagFQN',
      };
      mockGetAggregationOptions.mockResolvedValue({
        data: {
          aggregations: {
            'sterms#tier.tagFQN': {
              buckets: [{ key: 'tier.tier1', doc_count: 3 }],
            },
          },
        },
      });

      render(
        <ExploreQuickFilters
          {...mockProps}
          fields={[tierField]}
          onFieldValueSelect={mockOnFieldValueSelect}
        />
      );

      await act(async () => {
        fireEvent.click(screen.getByTestId('onGetInitialOptions-tier.tagFQN'));
      });
      const publishedLabel = screen
        .getByTestId('option-tier.tagFQN-0')
        .textContent?.replace(/ - \d+$/, '');

      // Re-publish the staged option once mid-stream (refreshing its recency),
      // then flood well past the 500-entry cap with distinct keys.
      const flood = (from: number, count: number) => ({
        data: {
          aggregations: {
            'sterms#tier.tagFQN': {
              buckets: Array.from({ length: count }, (_, i) => ({
                key: `flood.${from + i}`,
                doc_count: 1,
              })),
            },
          },
        },
      });
      mockGetAggregationOptions.mockResolvedValueOnce(flood(0, 300));
      await act(async () => {
        fireEvent.click(screen.getByTestId('onSearch-tier.tagFQN'));
      });
      mockGetAggregationOptions.mockResolvedValueOnce({
        data: {
          aggregations: {
            'sterms#tier.tagFQN': {
              buckets: [{ key: 'tier.tier1', doc_count: 3 }],
            },
          },
        },
      });
      await act(async () => {
        fireEvent.click(screen.getByTestId('onSearch-tier.tagFQN'));
      });
      mockGetAggregationOptions.mockResolvedValueOnce(flood(300, 400));
      await act(async () => {
        fireEvent.click(screen.getByTestId('onSearch-tier.tagFQN'));
      });

      // 701 published keys total: a full-wipe strategy would have dropped the
      // staged key; oldest-first eviction keeps it (refreshed at ~position 301).
      await act(async () => {
        fireEvent.click(screen.getByTestId('onChangeStagedTier-tier.tagFQN'));
      });

      expect(mockOnFieldValueSelect).toHaveBeenCalledWith({
        ...tierField,
        value: [
          expect.objectContaining({ key: 'tier.tier1', label: publishedLabel }),
        ],
      });
    });
  });

  describe('Initial options cache', () => {
    const tierField = {
      label: 'Tier',
      key: 'tier.tagFQN',
      value: undefined,
      sourceFields: 'tier.tagFQN',
    };

    const tierBucketsResponse = {
      data: {
        aggregations: {
          'sterms#tier.tagFQN': {
            buckets: [{ key: 'tier.tier1', doc_count: 3 }],
          },
        },
      },
    };

    it('answers a reopen from the cache instead of re-fetching', async () => {
      mockUseCustomLocation.mockReturnValue({ search: '' });
      mockGetAggregationOptions.mockResolvedValue(tierBucketsResponse);

      render(<ExploreQuickFilters {...mockProps} fields={[tierField]} />);

      await act(async () => {
        fireEvent.click(screen.getByTestId('onGetInitialOptions-tier.tagFQN'));
      });
      await act(async () => {
        fireEvent.click(screen.getByTestId('onGetInitialOptions-tier.tagFQN'));
      });

      expect(getAggregationOptions).toHaveBeenCalledTimes(1);
    });

    it('re-fetches when NLP mode toggles, since it changes the endpoint', async () => {
      mockUseCustomLocation.mockReturnValue({ search: '' });
      mockUseSearchStore.mockReturnValue({ isNLPActive: false });
      mockGetAggregationOptions.mockResolvedValue(tierBucketsResponse);

      const { rerender } = render(
        <ExploreQuickFilters {...mockProps} fields={[tierField]} />
      );

      await act(async () => {
        fireEvent.click(screen.getByTestId('onGetInitialOptions-tier.tagFQN'));
      });

      mockUseSearchStore.mockReturnValue({ isNLPActive: true });
      rerender(<ExploreQuickFilters {...mockProps} fields={[tierField]} />);

      await act(async () => {
        fireEvent.click(screen.getByTestId('onGetInitialOptions-tier.tagFQN'));
      });

      expect(getAggregationOptions).toHaveBeenCalledTimes(2);
    });

    it('does not cache an empty response, so a late-indexed value appears on reopen', async () => {
      mockUseCustomLocation.mockReturnValue({ search: '' });
      mockGetAggregationOptions
        .mockResolvedValueOnce({
          data: { aggregations: { 'sterms#tier.tagFQN': { buckets: [] } } },
        })
        .mockResolvedValue(tierBucketsResponse);

      render(<ExploreQuickFilters {...mockProps} fields={[tierField]} />);

      await act(async () => {
        fireEvent.click(screen.getByTestId('onGetInitialOptions-tier.tagFQN'));
      });
      await act(async () => {
        fireEvent.click(screen.getByTestId('onGetInitialOptions-tier.tagFQN'));
      });

      // The empty first answer is not cached — the reopen fetches again and
      // sees the now-indexed values.
      expect(getAggregationOptions).toHaveBeenCalledTimes(2);
    });

    it('re-fetches when the facet context changes', async () => {
      mockUseCustomLocation.mockReturnValue({ search: '' });
      mockGetAggregationOptions.mockResolvedValue(tierBucketsResponse);

      const { rerender } = render(
        <ExploreQuickFilters {...mockProps} fields={[tierField]} />
      );

      await act(async () => {
        fireEvent.click(screen.getByTestId('onGetInitialOptions-tier.tagFQN'));
      });

      // Another field gaining a selection changes this facet's query filter,
      // so the cached entry must not be served for the new context.
      rerender(
        <ExploreQuickFilters
          {...mockProps}
          fields={[
            tierField,
            {
              label: 'Tag',
              key: 'tags.tagFQN',
              value: [{ key: 'PII.None', label: 'PII.None' }],
            },
          ]}
        />
      );
      await act(async () => {
        fireEvent.click(screen.getByTestId('onGetInitialOptions-tier.tagFQN'));
      });

      expect(getAggregationOptions).toHaveBeenCalledTimes(2);
    });
  });

  describe('Combined query filter', () => {
    it('should combine quickFilter, queryFilter, and defaultQueryFilter', async () => {
      mockUseCustomLocation.mockReturnValue({
        search: '?quickFilter=test',
      });
      mockUseAdvanceSearch.mockReturnValue({
        queryFilter: { must: [{ term: { 'service.name': 'test' } }] },
      });

      const defaultQueryFilter = { must: [{ term: { deleted: false } }] };

      mockGetAggregationOptions.mockResolvedValue(
        mockAdvancedFieldDefaultOptions
      );

      render(
        <ExploreQuickFilters
          {...mockProps}
          defaultQueryFilter={defaultQueryFilter}
        />
      );

      const searchButton = screen.getByTestId('onSearch-database.name');

      await act(async () => {
        userEvent.click(searchButton);
      });

      await waitFor(() => {
        expect(getAggregationOptions).toHaveBeenCalledWith(
          expect.anything(),
          expect.anything(),
          expect.anything(),
          expect.any(String),
          expect.anything(),
          expect.anything(),
          undefined,
          expect.anything(),
          expect.any(String),
          undefined
        );
      });
    });
  });

  describe('Multiple indexes', () => {
    it('should handle array of search indexes', async () => {
      mockGetAggregationOptions.mockResolvedValue(
        mockAdvancedFieldDefaultOptions
      );

      const multiIndexProps = {
        ...mockProps,
        index: [SearchIndex.TABLE, SearchIndex.TOPIC] as unknown as SearchIndex,
      };

      render(<ExploreQuickFilters {...multiIndexProps} />);

      const searchButton = screen.getByTestId('onSearch-database.name');

      await act(async () => {
        userEvent.click(searchButton);
      });

      await waitFor(() => {
        expect(getAggregationOptions).toHaveBeenCalledWith(
          [SearchIndex.TABLE, SearchIndex.TOPIC],
          'database.name',
          'test',
          expect.any(String),
          false,
          false,
          undefined,
          false,
          '',
          undefined
        );
      });
    });
  });

  describe('Selected keys', () => {
    it('should reflect selected values for any field', () => {
      const fieldsWithValues: ExploreQuickFilterField[] = [
        {
          label: 'Database',
          key: 'database.name',
          value: [{ key: 'db1', label: 'Database 1' }],
        },
      ];

      render(<ExploreQuickFilters {...mockProps} fields={fieldsWithValues} />);

      expect(
        screen.getByTestId('selected-count-database.name')
      ).toHaveTextContent('1');
    });

    it('should reflect selected values for tier field', () => {
      const tierFields: ExploreQuickFilterField[] = [
        {
          label: 'Tier',
          key: 'tier.tagFQN',
          value: [{ key: 'Tier.Tier1', label: 'Tier1' }],
        },
      ];

      render(<ExploreQuickFilters {...mockProps} fields={tierFields} />);

      expect(
        screen.getByTestId('selected-count-tier.tagFQN')
      ).toHaveTextContent('1');
    });
  });

  describe('Static options (field.options)', () => {
    it('should use static field options without calling API on initial open', async () => {
      const staticFields: ExploreQuickFilterField[] = [
        {
          label: 'Status',
          key: 'status',
          value: undefined,
          options: [
            { key: 'active', label: 'Active' },
            { key: 'inactive', label: 'Inactive' },
          ],
        },
      ];

      render(<ExploreQuickFilters {...mockProps} fields={staticFields} />);

      const initialButton = screen.getByTestId('onGetInitialOptions-status');

      await act(async () => {
        userEvent.click(initialButton);
      });

      expect(getAggregationOptions).not.toHaveBeenCalled();
    });

    it('should filter static options by search value (case-insensitive)', async () => {
      const staticFields: ExploreQuickFilterField[] = [
        {
          label: 'Status',
          key: 'status',
          value: undefined,
          options: [
            { key: 'active', label: 'Active' },
            { key: 'inactive', label: 'Inactive' },
          ],
        },
      ];

      render(<ExploreQuickFilters {...mockProps} fields={staticFields} />);

      const searchButton = screen.getByTestId('onSearch-status');

      await act(async () => {
        userEvent.click(searchButton);
      });

      expect(getAggregationOptions).not.toHaveBeenCalled();
    });
  });

  describe('Field-specific searchIndex and searchKey', () => {
    it('should use field.searchIndex and field.searchKey when provided', async () => {
      mockGetAggregationOptions.mockResolvedValue(
        mockAdvancedFieldDefaultOptions
      );

      const customFields: ExploreQuickFilterField[] = [
        {
          label: 'Custom',
          key: 'custom.key',
          value: undefined,
          searchIndex: SearchIndex.TOPIC,
          searchKey: 'remapped.key',
        },
      ];

      render(<ExploreQuickFilters {...mockProps} fields={customFields} />);

      const searchButton = screen.getByTestId('onSearch-custom.key');

      await act(async () => {
        userEvent.click(searchButton);
      });

      await waitFor(() => {
        expect(getAggregationOptions).toHaveBeenCalledWith(
          SearchIndex.TOPIC,
          'remapped.key',
          'test',
          expect.any(String),
          false,
          false,
          undefined,
          false,
          '',
          undefined
        );
      });
    });

    it('should fall back to default index/key when field-specific not provided', async () => {
      mockGetAggregationOptions.mockResolvedValue(
        mockAdvancedFieldDefaultOptions
      );

      render(<ExploreQuickFilters {...mockProps} aggregations={undefined} />);

      const initialButton = screen.getByTestId(
        'onGetInitialOptions-database.name'
      );

      await act(async () => {
        userEvent.click(initialButton);
      });

      await waitFor(() => {
        expect(getAggregationOptions).toHaveBeenCalledWith(
          SearchIndex.TABLE,
          'database.name',
          expect.any(String),
          expect.any(String),
          false,
          false,
          undefined,
          false,
          '',
          undefined
        );
      });
    });
  });

  describe('showDeleted URL flag', () => {
    it('should pass showDeleted=true to getAggregationOptions when set in URL', async () => {
      mockUseCustomLocation.mockReturnValue({ search: '?showDeleted=true' });
      mockGetAggregationOptions.mockResolvedValue(
        mockAdvancedFieldDefaultOptions
      );

      render(<ExploreQuickFilters {...mockProps} />);

      const searchButton = screen.getByTestId('onSearch-database.name');

      await act(async () => {
        userEvent.click(searchButton);
      });

      await waitFor(() => {
        expect(getAggregationOptions).toHaveBeenCalledWith(
          SearchIndex.TABLE,
          'database.name',
          'test',
          expect.any(String),
          false,
          true,
          undefined,
          false,
          '',
          undefined
        );
      });
    });
  });

  describe('singleSelect propagation', () => {
    it('should pass singleSelect flag from field config to SearchDropdown', () => {
      const singleSelectFields: ExploreQuickFilterField[] = [
        {
          label: 'Database',
          key: 'database.name',
          value: undefined,
          singleSelect: true,
        },
      ];

      render(
        <ExploreQuickFilters {...mockProps} fields={singleSelectFields} />
      );

      expect(
        screen.getByTestId('single-select-database.name')
      ).toHaveTextContent('true');
    });
  });

  describe('additionalActions', () => {
    it('should render additionalActions content', () => {
      render(
        <ExploreQuickFilters
          {...mockProps}
          additionalActions={
            <button data-testid="extra-action">Extra Action</button>
          }
        />
      );

      expect(screen.getByTestId('extra-action')).toBeInTheDocument();
    });
  });

  describe('Stale responses', () => {
    const aggregationResponse = (key: string, bucketKey: string) => ({
      data: {
        aggregations: {
          [`sterms#${key}`]: {
            buckets: [{ key: bucketKey, doc_count: 1 }],
          },
        },
      },
    });

    it('should ignore a response that resolves after another dropdown searched', async () => {
      let resolveStale = (_value: unknown): void => undefined;
      mockGetAggregationOptions
        .mockImplementationOnce(
          () =>
            new Promise((resolve) => {
              resolveStale = resolve;
            })
        )
        .mockResolvedValueOnce(
          aggregationResponse('service.name', 'fresh-option')
        );

      render(<ExploreQuickFilters {...mockProps} />);

      fireEvent.click(screen.getByTestId('onSearch-columns.name'));

      await act(async () => {
        fireEvent.click(screen.getByTestId('onSearch-service.name'));
      });

      expect(screen.getByTestId('option-service.name-0')).toHaveTextContent(
        'fresh-option'
      );

      await act(async () => {
        resolveStale(aggregationResponse('columns.name', 'stale-option'));
      });

      expect(screen.getByTestId('option-service.name-0')).toHaveTextContent(
        'fresh-option'
      );

      expect(
        screen.queryByTestId('option-service.name-1')
      ).not.toBeInTheDocument();
    });

    it('should not strand the loader when a static field supersedes a pending fetch', async () => {
      let resolveStale = (_value: unknown): void => undefined;
      mockGetAggregationOptions.mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            resolveStale = resolve;
          })
      );

      const staticField: ExploreQuickFilterField = {
        label: 'Tier',
        key: 'tier.tagFQN',
        value: undefined,
        options: [{ key: 'Tier.Tier1', label: 'Tier1' }],
      };

      render(
        <ExploreQuickFilters
          {...mockProps}
          fields={[...mockFields, staticField]}
        />
      );

      fireEvent.click(screen.getByTestId('onSearch-columns.name'));

      expect(
        screen.getByTestId('suggestions-loading-tier.tagFQN')
      ).toHaveTextContent('true');

      await act(async () => {
        fireEvent.click(screen.getByTestId('onGetInitialOptions-tier.tagFQN'));
      });

      await act(async () => {
        resolveStale(aggregationResponse('columns.name', 'stale-option'));
      });

      expect(
        screen.getByTestId('suggestions-loading-tier.tagFQN')
      ).toHaveTextContent('false');

      expect(screen.getByTestId('option-tier.tagFQN-0')).toHaveTextContent(
        'Tier1'
      );
    });
  });

  describe('entity status filter', () => {
    const statusField: ExploreQuickFilterField = {
      label: 'Status',
      key: EntityFields.ENTITY_STATUS,
      value: undefined,
    };

    const statusResponse = (...statuses: string[]) => ({
      data: {
        aggregations: {
          [`sterms#${EntityFields.ENTITY_STATUS}`]: {
            buckets: statuses.map((key) => ({ key, doc_count: 1 })),
          },
        },
      },
    });

    const renderStatusFilter = (field = statusField) =>
      render(
        <ExploreQuickFilters
          {...mockProps}
          aggregations={{}}
          fields={[...mockFields, field]}
        />
      );

    it('hides the filter when every entity is still unprocessed', async () => {
      mockGetAggregationOptions.mockResolvedValue(
        statusResponse('unprocessed')
      );

      renderStatusFilter();

      await waitFor(() =>
        expect(mockGetAggregationOptions).toHaveBeenCalledWith(
          index,
          EntityFields.ENTITY_STATUS,
          '',
          undefined,
          false,
          false
        )
      );

      expect(
        screen.queryByTestId(`search-dropdown-${EntityFields.ENTITY_STATUS}`)
      ).not.toBeInTheDocument();
      expect(screen.getByTestId('search-dropdown-columns.name')).toBeVisible();
    });

    it('shows every status, unprocessed included, once another status exists', async () => {
      mockGetAggregationOptions.mockResolvedValue(
        statusResponse('unprocessed', 'approved')
      );

      renderStatusFilter();

      const dropdown = await screen.findByTestId(
        `search-dropdown-${EntityFields.ENTITY_STATUS}`
      );

      await act(async () => {
        fireEvent.click(
          screen.getByTestId(
            `onGetInitialOptions-${EntityFields.ENTITY_STATUS}`
          )
        );
      });

      expect(dropdown).toHaveTextContent('approved');
      expect(dropdown).toHaveTextContent('unprocessed');
    });

    it('checks statuses only within the listing scope', async () => {
      mockGetAggregationOptions.mockResolvedValue(
        statusResponse('unprocessed')
      );
      const parentScope = {
        query: {
          bool: {
            must: [
              { term: { 'parent.fullyQualifiedName.keyword': 'Finance' } },
            ],
          },
        },
      };

      render(
        <ExploreQuickFilters
          {...mockProps}
          aggregations={{}}
          defaultQueryFilter={parentScope}
          fields={[...mockFields, statusField]}
        />
      );

      await waitFor(() =>
        expect(mockGetAggregationOptions).toHaveBeenCalledWith(
          index,
          EntityFields.ENTITY_STATUS,
          '',
          expect.stringContaining(
            '"parent.fullyQualifiedName.keyword":"Finance"'
          ),
          false,
          false
        )
      );
    });

    it('keeps a filter that already has a selected value visible', async () => {
      mockGetAggregationOptions.mockResolvedValue(
        statusResponse('unprocessed')
      );

      renderStatusFilter({
        ...statusField,
        value: [{ key: 'approved', label: 'approved' }],
      });

      expect(
        await screen.findByTestId(
          `search-dropdown-${EntityFields.ENTITY_STATUS}`
        )
      ).toBeVisible();
    });

    it('does not fetch status values when no status filter is configured', () => {
      render(<ExploreQuickFilters {...mockProps} />);

      expect(mockGetAggregationOptions).not.toHaveBeenCalled();
    });
  });

  describe('More filters', () => {
    const cappedProps = { ...mockProps, maxVisibleFields: 4 };

    it('shows only the capped filters and lists the rest under More filters', async () => {
      render(<ExploreQuickFilters {...cappedProps} />);

      expect(
        screen.getByTestId('search-dropdown-owner.displayName')
      ).toBeInTheDocument();
      expect(
        screen.queryByTestId('search-dropdown-tags.tagFQN')
      ).not.toBeInTheDocument();
      expect(screen.getByTestId('explore-more-filters')).toHaveTextContent('2');

      fireEvent.click(screen.getByTestId('explore-more-filters'));

      expect(
        await screen.findByTestId('more-filters-item-tags.tagFQN')
      ).toHaveTextContent('Tag');
      expect(
        screen.getByTestId('more-filters-item-service.name')
      ).toBeInTheDocument();
    });

    it('opens a filter picked from the menu on the bar and fetches its options', async () => {
      render(<ExploreQuickFilters {...cappedProps} />);

      fireEvent.click(screen.getByTestId('explore-more-filters'));
      fireEvent.click(
        await screen.findByTestId('more-filters-item-tags.tagFQN')
      );

      expect(screen.getByTestId('is-open-tags.tagFQN')).toHaveTextContent(
        'true'
      );
      expect(screen.getByTestId('is-open-owner.displayName')).toHaveTextContent(
        'undefined'
      );
      expect(screen.getByTestId('explore-more-filters')).toHaveTextContent('1');

      await waitFor(() => expect(getAggregationOptions).toHaveBeenCalled());
    });

    it('moves focus to a filter picked from the menu', async () => {
      render(<ExploreQuickFilters {...cappedProps} />);

      fireEvent.click(screen.getByTestId('explore-more-filters'));
      fireEvent.click(
        await screen.findByTestId('more-filters-item-tags.tagFQN')
      );

      await waitFor(() =>
        expect(screen.getByTestId('search-dropdown-tags.tagFQN')).toHaveFocus()
      );
    });

    it('returns a filter closed without a value to the menu', async () => {
      render(<ExploreQuickFilters {...cappedProps} />);

      fireEvent.click(screen.getByTestId('explore-more-filters'));
      fireEvent.click(
        await screen.findByTestId('more-filters-item-tags.tagFQN')
      );
      fireEvent.click(screen.getByTestId('onClose-tags.tagFQN'));

      expect(
        screen.queryByTestId('search-dropdown-tags.tagFQN')
      ).not.toBeInTheDocument();
      expect(screen.getByTestId('explore-more-filters')).toHaveTextContent('2');
    });

    it('keeps a filter past the cap on the bar while it has a value', () => {
      render(
        <ExploreQuickFilters
          {...cappedProps}
          fields={mockFields.map((field) =>
            field.key === 'tags.tagFQN'
              ? { ...field, value: [{ key: 'PII.Sensitive', label: 'PII' }] }
              : field
          )}
        />
      );

      expect(
        screen.getByTestId('search-dropdown-tags.tagFQN')
      ).toBeInTheDocument();
      expect(screen.getByTestId('explore-more-filters')).toHaveTextContent('1');
    });

    it('lists extra menu items and runs their action', async () => {
      const onSelect = jest.fn();

      render(
        <ExploreQuickFilters
          {...mockProps}
          moreFilterItems={[
            { key: 'extension', label: 'Custom Properties', onSelect },
          ]}
        />
      );

      fireEvent.click(screen.getByTestId('explore-more-filters'));
      fireEvent.click(await screen.findByTestId('more-filters-item-extension'));

      expect(onSelect).toHaveBeenCalledTimes(1);
    });

    it('renders no More filters menu without a cap or extra items', () => {
      render(<ExploreQuickFilters {...mockProps} />);

      expect(
        screen.queryByTestId('explore-more-filters')
      ).not.toBeInTheDocument();
    });
  });
});
