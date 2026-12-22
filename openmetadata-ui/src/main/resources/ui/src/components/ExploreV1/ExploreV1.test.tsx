/*
 *  Copyright 2023 Collate.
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
import {
  act,
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import { SearchIndex } from '../../enums/search.enum';
import { exportSearchResultsAsync, searchQuery } from '../../rest/searchAPI';

import useCustomLocation from '../../hooks/useCustomLocation/useCustomLocation';
import { ExploreSearchIndex } from '../../interface/discovery/explore.interface';
import { getDropDownItems } from '../../utils/AdvancedSearchUtils';
import { useAdvanceSearch } from '../Explore/AdvanceSearchProvider/AdvanceSearchProvider.component';
import {
  MOCK_EXPLORE_SEARCH_RESULTS,
  MOCK_EXPLORE_TAB_ITEMS,
} from '../Explore/Explore.mock';
import ExploreTree from '../Explore/ExploreTree/ExploreTree';
import ExploreV1 from './ExploreV1.component';

jest.mock(
  '../discovery/explore/CustomPropertyQuickFilter/CustomPropertyQuickFilter',
  () => ({
    __esModule: true,
    default: () => <div data-testid="custom-property-quick-filter-trigger" />,
  })
);

jest.mock('@openmetadata/ui-core-components', () => {
  const Button = ({
    children,
    hideFocusOutline,
    iconLeading,
    iconTrailing,
    isDisabled,
    isLoading: _isLoading,
    onClick,
    onPress,
    size,
    ...rest
  }: {
    children?: import('react').ReactNode;
    hideFocusOutline?: boolean;
    iconLeading?: import('react').ReactNode;
    iconTrailing?: import('react').ReactNode;
    isDisabled?: boolean;
    isLoading?: boolean;
    onClick?: () => void;
    onPress?: () => void;
    size?: string;
  } & Record<string, unknown>) => (
    <button
      data-hide-focus-outline={hideFocusOutline}
      data-size={size}
      disabled={isDisabled}
      type="button"
      onClick={onPress ?? onClick}
      {...rest}>
      {iconLeading}
      {children}
      {iconTrailing}
    </button>
  );

  const Typography = ({
    children,
    ...rest
  }: {
    children?: import('react').ReactNode;
  } & Record<string, unknown>) => <span {...rest}>{children}</span>;

  const Card = ({
    children,
    isSelected,
    isClickable,
    onClick,
    ...rest
  }: {
    children?: import('react').ReactNode;
    isSelected?: boolean;
    isClickable?: boolean;
    onClick?: () => void;
  } & Record<string, unknown>) => (
    <div
      data-clickable={Boolean(isClickable)}
      data-selected={Boolean(isSelected)}
      role="button"
      tabIndex={0}
      onClick={onClick}
      onKeyDown={(e) => {
        if (e.key === 'Enter' || e.key === ' ') {
          onClick?.();
        }
      }}
      {...rest}>
      {children}
    </div>
  );

  const Alert = ({
    title,
    ...rest
  }: {
    title?: import('react').ReactNode;
  } & Record<string, unknown>) => <span {...rest}>{title}</span>;

  const Box = ({
    children,
    ...rest
  }: {
    children?: import('react').ReactNode;
  } & Record<string, unknown>) => <div {...rest}>{children}</div>;

  const Dropdown = {
    Root: ({
      children,
      ...props
    }: {
      children?: import('react').ReactNode;
    } & Record<string, unknown>) => <div {...props}>{children}</div>,
    Popover: ({ children }: { children?: import('react').ReactNode }) => (
      <div>{children}</div>
    ),
    Menu: ({
      children,
      ...props
    }: {
      children?: import('react').ReactNode;
    } & Record<string, unknown>) => (
      <div role="menu" {...props}>
        {children}
      </div>
    ),
    Item: ({
      children,
      label,
      onClick,
      onPress,
      ...props
    }: {
      children?: import('react').ReactNode;
      label?: string;
      onClick?: () => void;
      onPress?: () => void;
    } & Record<string, unknown>) => (
      <div
        role="menuitem"
        tabIndex={0}
        onClick={onPress ?? onClick}
        onKeyDown={onPress ?? onClick}
        {...props}>
        {label ?? children}
      </div>
    ),
  };

  const Divider = () => <hr />;

  const Toggle = ({
    excludeFromTabOrder,
    isSelected,
    isReadOnly,
    onChange,
    ...props
  }: {
    excludeFromTabOrder?: boolean;
    isSelected?: boolean;
    isReadOnly?: boolean;
    onChange?: (value: boolean) => void;
  } & Record<string, unknown>) => (
    <input
      checked={isSelected}
      readOnly={isReadOnly}
      tabIndex={excludeFromTabOrder ? -1 : undefined}
      type="checkbox"
      onChange={(e) => onChange?.(e.target.checked)}
      {...props}
    />
  );

  const PaginationCardWithControls = () => (
    <div data-testid="explore-pagination" />
  );

  const { Badge, Tabs } = jest.requireActual(
    '@openmetadata/ui-core-components'
  );

  const actual = jest.requireActual('@openmetadata/ui-core-components');

  Card.Content = ({ children }: { children?: import('react').ReactNode }) => (
    <div>{children}</div>
  );

  return {
    Alert,
    Badge,
    BadgeWithButton: actual.BadgeWithButton,
    Box,
    Button,
    ButtonUtility: actual.ButtonUtility,
    Card,
    Dialog: actual.Dialog,
    Divider,
    Dropdown,
    FilterSelect: actual.FilterSelect,
    Modal: actual.Modal,
    ModalOverlay: actual.ModalOverlay,
    PaginationCardWithControls,
    RadioButton: actual.RadioButton,
    RadioGroup: actual.RadioGroup,
    Skeleton: actual.Skeleton,
    Tabs,
    Toggle,
    TriggerButton: actual.TriggerButton,
    Typography,
  };
});

jest.mock('@openmetadata/ui-core-components/icons', () => ({
  ...jest.requireActual('@openmetadata/ui-core-components/icons'),
  ChevronDown: () => <span>ChevronDown</span>,
  Download01: () => <span data-testid="download-01-icon" />,
  Edit01: () => <span data-testid="edit-01-icon" />,
  AdvancedSearch: () => <span data-testid="advanced-search-icon" />,
  Trash01: () => <span data-testid="trash-icon" />,
  XCircle: () => <span data-testid="x-circle-icon" />,
  XClose: () => <span data-testid="x-close-icon" />,
}));

jest.mock('../../rest/searchAPI', () => ({
  exportSearchResultsAsync: jest
    .fn()
    .mockResolvedValue({ jobId: '1', message: 'Export initiated' }),
  searchQuery: jest.fn().mockResolvedValue({
    hits: { total: { value: 100 }, hits: [] },
  }),
}));

jest.mock('../../hooks/useCustomLocation/useCustomLocation', () => {
  return jest.fn().mockImplementation(() => ({ search: '' }));
});

jest.mock('react-router-dom', () => ({
  ...jest.requireActual('react-router-dom'),
  useParams: jest.fn().mockReturnValue({
    tab: 'tables',
  }),
  useNavigate: jest.fn().mockImplementation(() => jest.fn()),
  Link: ({
    children,
    to,
    ...props
  }: {
    children: React.ReactNode;
    to: string;
    [key: string]: unknown;
  }) => (
    <a href={to} {...props}>
      {children}
    </a>
  ),
}));

jest.mock('../common/DomainFilterChip/DomainFilterChip.component', () => ({
  DomainFilterChip: () => <div data-testid="domain-filter-chip" />,
}));

const mockIsAiMode = jest.fn().mockReturnValue(false);

jest.mock('../Explore/ExploreSortDropdown/ExploreSortDropdown', () =>
  jest.fn(
    ({
      onChange,
    }: {
      onChange: (sortField: string, sortOrder: string) => void;
    }) => (
      <button
        data-testid="sorting-dropdown-label"
        type="button"
        onClick={() => onChange('displayName.keyword', 'desc')}>
        ExploreSortDropdown
      </button>
    )
  )
);

jest.mock('../../hooks/useAppMode', () => ({
  ...jest.requireActual('../../hooks/useAppMode'),
  useIsAiMode: () => mockIsAiMode(),
}));

jest.mock('../Explore/ExploreTree/ExploreTree', () => {
  return jest.fn().mockImplementation(() => <div>ExploreTree</div>);
});

jest.mock('../common/ResizablePanels/ResizablePanels', () => {
  return jest.fn().mockImplementation(({ firstPanel, secondPanel }) => (
    <div>
      <div>{firstPanel.children}</div>
      <div>{secondPanel.children}</div>
    </div>
  ));
});

jest.mock('../common/ResizablePanels/ResizableLeftPanels', () => {
  return jest.fn().mockImplementation(({ firstPanel, secondPanel }) => (
    <div>
      <div className={firstPanel.className} data-testid="resizable-left-panel">
        <div
          className={firstPanel.cardClassName}
          data-testid="resizable-left-panel-card">
          <div
            className={firstPanel.titleContainerClassName}
            data-testid="resizable-left-panel-title">
            <span
              className={firstPanel.titleClassName}
              data-testid="resizable-left-panel-title-text"
              data-title-strong={String(firstPanel.titleStrong)}>
              {firstPanel.title}
            </span>
          </div>
        </div>
        {firstPanel.children}
      </div>
      <div>{secondPanel.children}</div>
    </div>
  ));
});

jest.mock('./ExploreSearchCard/ExploreSearchCard', () => {
  return jest.fn().mockReturnValue(<p>ExploreSearchCard</p>);
});

jest.mock('../../hooks/useApplicationStore', () => ({
  useApplicationStore: jest.fn().mockImplementation(() => ({
    searchCriteria: '',
    theme: {
      primaryColor: '#000000',
      errorColor: '#000000',
    },
  })),
}));

jest.mock(
  '../../components/Explore/AdvanceSearchProvider/AdvanceSearchProvider.component',
  () => ({
    useAdvanceSearch: jest.fn().mockImplementation(() => ({
      config: { fields: {} },
      toggleModal: jest.fn(),
      sqlQuery: '',
      queryFilter: undefined,
      onResetQueryFilter: jest.fn(),
      onResetAllFilters: jest.fn(),
    })),
  })
);

jest.mock('../SearchedData/SearchedData', () =>
  jest.fn().mockReturnValue(<div>SearchedData</div>)
);

jest.mock('../Explore/EntitySummaryPanel/EntitySummaryPanel.component', () =>
  jest
    .fn()
    .mockReturnValue(
      <div data-testid="entity-summary-panel">EntitySummaryPanel</div>
    )
);

jest.mock('react-i18next', () => ({
  useTranslation: jest.fn().mockReturnValue({
    t: (key: string) => key,
    i18n: { language: 'en-US', dir: jest.fn().mockReturnValue('ltr') },
  }),
  Trans: ({ children }: { children: React.ReactNode }) => <>{children}</>,
}));

jest.mock('../../utils/AdvancedSearchUtils', () => ({
  getDropDownItems: jest.fn().mockReturnValue([]),
}));

jest.mock('../../utils/EntitySearchUtils', () => ({
  highlightEntityNameAndDescription: jest
    .fn()
    .mockImplementation((entity) => entity),
  renderHighlightedText: jest.fn((text) => text ?? ''),
}));

jest.mock('../../utils/RouterUtils', () => ({
  getApplicationDetailsPath: jest.fn().mockReturnValue('/settings'),
}));

jest.mock('../../utils/SearchClassBase', () => ({
  __esModule: true,
  default: {
    getTabsInfo: jest.fn(() => ({
      table: {
        sortingFields: [],
      },
    })),
    getEntityLink: jest.fn().mockReturnValue('/test-entity'),
    getEntityIcon: jest.fn().mockReturnValue(<span>Icon</span>),
    getEntitySummaryComponent: jest.fn().mockReturnValue(null),
  },
}));

// Mock window.location
Object.defineProperty(window, 'location', {
  value: {
    search: '',
  },
  writable: true,
});

const onChangeAdvancedSearchQuickFilters = jest.fn();
const onChangeSearchIndex = jest.fn();
const onChangeSort = jest.fn();
const onChangeShowDeleted = jest.fn();
const onChangePage = jest.fn();
const onChangePageSize = jest.fn();

const props = {
  aggregations: {},
  searchResults: MOCK_EXPLORE_SEARCH_RESULTS,
  tabItems: MOCK_EXPLORE_TAB_ITEMS,
  activeTabKey: SearchIndex.TABLE,
  tabCounts: {
    dataProduct: 0,
    table: 20,
    topic: 10,
    dashboard: 14,
    database: 1,
    databaseSchema: 1,
    pipeline: 0,
    mlmodel: 0,
    container: 0,
    storedProcedure: 0,
    dashboardDataModel: 0,
    glossaryTerm: 0,
    tag: 10,
    searchIndex: 9,
  },
  onChangeAdvancedSearchQuickFilters: onChangeAdvancedSearchQuickFilters,
  searchIndex: SearchIndex.TABLE as ExploreSearchIndex,
  onChangeSearchIndex: onChangeSearchIndex,
  sortOrder: '',
  sortValue: '',
  onChangeSort: onChangeSort,
  onChangeShowDeleted: onChangeShowDeleted,
  onChangeCustomPropertyFilter: jest.fn(),
  showDeleted: false,
  onChangePage: onChangePage,
  onChangePageSize: onChangePageSize,
  loading: false,
  quickFilters: {
    query: {
      bool: {},
    },
  },
};

const Wrapper = ({ children }: { children: React.ReactNode }) => (
  <>{children}</>
);

describe('ExploreV1', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockIsAiMode.mockReturnValue(false);
    window.location.search = '';
    (useCustomLocation as jest.Mock).mockImplementation(() => ({
      search: '',
    }));
    (useAdvanceSearch as jest.Mock).mockImplementation(() => ({
      config: { fields: {} },
      toggleModal: jest.fn(),
      sqlQuery: '',
      queryFilter: undefined,
      onResetQueryFilter: jest.fn(),
      onResetAllFilters: jest.fn(),
    }));
    (searchQuery as jest.Mock).mockResolvedValue({
      hits: { total: { value: 100 }, hits: [] },
    });
    (exportSearchResultsAsync as jest.Mock).mockResolvedValue({
      jobId: '1',
      message: 'Export initiated',
    });
    (getDropDownItems as jest.Mock).mockReturnValue([]);
  });

  it('renders component without errors', async () => {
    render(<ExploreV1 {...props} />, { wrapper: Wrapper });

    expect(screen.getByText('ExploreTree')).toBeInTheDocument();
  });

  it('keeps the Custom Properties filter on the bar in classic mode, with no More filters menu', () => {
    (useAdvanceSearch as jest.Mock).mockImplementation(() => ({
      config: { fields: { extension: { subfields: { owner_note: {} } } } },
      toggleModal: jest.fn(),
      sqlQuery: '',
      queryFilter: undefined,
      onResetQueryFilter: jest.fn(),
      onResetAllFilters: jest.fn(),
    }));

    render(<ExploreV1 {...props} />, { wrapper: Wrapper });

    expect(
      screen.getByTestId('custom-property-quick-filter-trigger')
    ).toBeInTheDocument();
    expect(
      screen.queryByTestId('more-filters-item-extension')
    ).not.toBeInTheDocument();
  });

  it('keeps the Custom Properties filter off the AI-mode bar until it is applied', () => {
    mockIsAiMode.mockReturnValue(true);
    render(<ExploreV1 {...props} />, { wrapper: Wrapper });

    expect(
      screen.queryByTestId('custom-property-quick-filter-trigger')
    ).not.toBeInTheDocument();
  });

  it('shows the Custom Properties filter on the AI-mode bar once it is applied', () => {
    mockIsAiMode.mockReturnValue(true);
    (useCustomLocation as jest.Mock).mockImplementation(() => ({
      search: `?customPropertyFilter=${encodeURIComponent(
        JSON.stringify({ query: { term: { entityType: 'table' } } })
      )}`,
    }));

    render(<ExploreV1 {...props} />, { wrapper: Wrapper });

    expect(
      screen.getByTestId('custom-property-quick-filter-trigger')
    ).toBeInTheDocument();
  });

  it('lists Custom Properties under AI-mode More filters when properties exist', () => {
    mockIsAiMode.mockReturnValue(true);
    (useAdvanceSearch as jest.Mock).mockImplementation(() => ({
      config: { fields: { extension: { subfields: { owner_note: {} } } } },
      toggleModal: jest.fn(),
      sqlQuery: '',
      queryFilter: undefined,
      onResetQueryFilter: jest.fn(),
      onResetAllFilters: jest.fn(),
    }));

    render(<ExploreV1 {...props} />, { wrapper: Wrapper });

    expect(screen.getByTestId('more-filters-item-extension')).toHaveTextContent(
      'label.custom-property-plural'
    );
    expect(
      screen.queryByTestId('custom-property-quick-filter-trigger')
    ).not.toBeInTheDocument();
  });

  it('lists entity types as selectable tabs while searching', () => {
    (useCustomLocation as jest.Mock).mockImplementation(() => ({
      search: '?search=customer',
    }));

    render(<ExploreV1 {...props} />, { wrapper: Wrapper });

    const leftPanel = screen.getByTestId('explore-left-panel');
    const tablesTab = within(leftPanel).getByTestId('tables-tab');

    expect(leftPanel).toHaveAttribute('role', 'tablist');
    expect(tablesTab).toHaveAttribute('aria-selected', 'true');
    expect(within(tablesTab).getByTestId('filter-count')).toHaveTextContent(
      '60'
    );

    fireEvent.click(tablesTab);

    expect(onChangeSearchIndex).not.toHaveBeenCalled();

    fireEvent.click(within(leftPanel).getByTestId('databases-tab'));

    expect(onChangeSearchIndex).toHaveBeenCalledWith('database');
  });

  it('normalizes out-of-range current page to the last available page', async () => {
    render(<ExploreV1 {...props} currentPage={999} pageSize={10} />, {
      wrapper: Wrapper,
    });

    await waitFor(() => {
      expect(onChangePage).toHaveBeenCalledWith(2);
    });
  });

  it('does not render the toolbar Clear All when no filters are active', () => {
    render(<ExploreV1 {...props} />, { wrapper: Wrapper });

    expect(screen.queryByTestId('clear-filters')).not.toBeInTheDocument();
    expect(
      screen.getByTestId('explore-query-filter-chips')
    ).toBeInTheDocument();
    expect(screen.getByTestId('query-bar-empty-text')).toBeInTheDocument();
  });

  // AI mode shows the chip in its search header instead.
  it.each([
    [false, 1],
    [true, 0],
  ])(
    'with AI mode %s, renders %i domain chips under the filters',
    (isAiMode, count) => {
      mockIsAiMode.mockReturnValue(isAiMode);

      render(<ExploreV1 {...props} />, { wrapper: Wrapper });

      expect(screen.queryAllByTestId('domain-filter-chip')).toHaveLength(count);
    }
  );

  it('uses the query-panel Clear action when a browse filter is active', () => {
    render(
      <ExploreV1
        {...props}
        browseFields={[
          {
            key: 'serviceType',
            label: 'Service Type',
            value: [{ key: 'Mysql', label: 'Mysql' }],
          },
        ]}
      />,
      { wrapper: Wrapper }
    );

    expect(screen.queryByTestId('clear-filters')).not.toBeInTheDocument();
    expect(screen.getByTestId('clear-all-chips')).toBeInTheDocument();
  });

  it('shows query-panel empty text for an advanced-search-only filter', () => {
    const onResetAllFilters = jest.fn();
    (useAdvanceSearch as jest.Mock).mockImplementation(() => ({
      config: { fields: {} },
      toggleModal: jest.fn(),
      sqlQuery: 'serviceType = BigQuery',
      queryFilter: { query: { bool: { must: [] } } },
      onResetQueryFilter: jest.fn(),
      onResetAllFilters,
    }));

    render(<ExploreV1 {...props} />, { wrapper: Wrapper });

    expect(
      screen.getByTestId('explore-query-filter-chips')
    ).toBeInTheDocument();
    expect(screen.getByTestId('query-bar-empty-text')).toBeInTheDocument();
    expect(screen.queryByTestId('clear-filters')).not.toBeInTheDocument();
    expect(onResetAllFilters).not.toHaveBeenCalled();
  });

  it('clears only advanced search when advanced search filter is cleared', () => {
    const onResetQueryFilter = jest.fn();
    const onResetAllFilters = jest.fn();
    (useAdvanceSearch as jest.Mock).mockImplementation(() => ({
      config: { fields: {} },
      toggleModal: jest.fn(),
      sqlQuery: 'serviceType = BigQuery',
      queryFilter: { query: { bool: { must: [] } } },
      onResetQueryFilter,
      onResetAllFilters,
    }));

    render(<ExploreV1 {...props} />, { wrapper: Wrapper });

    fireEvent.click(screen.getByTestId('advance-search-clear-btn'));

    expect(onResetQueryFilter).toHaveBeenCalledTimes(1);
    expect(onResetAllFilters).not.toHaveBeenCalled();
  });

  it('passes the combined sort choice straight to onChangeSort', () => {
    render(<ExploreV1 {...props} />, { wrapper: Wrapper });

    fireEvent.click(screen.getByTestId('sorting-dropdown-label'));

    expect(onChangeSort).toHaveBeenCalledWith('displayName.keyword', 'desc');
  });

  it('uses parent header spacing and actions without persistent focus styles', () => {
    render(<ExploreV1 {...props} />, { wrapper: Wrapper });

    expect(screen.getByTestId('resizable-left-panel-title')).toHaveClass(
      'tw:items-center',
      'tw:pb-2'
    );
    expect(screen.getByTestId('resizable-left-panel-title-text')).toHaveClass(
      'tw:capitalize',
      'tw:font-medium'
    );
    expect(
      screen.getByTestId('resizable-left-panel-title-text')
    ).toHaveAttribute('data-title-strong', 'false');
    expect(
      screen.getByText('label.tool-plural').closest('button')
    ).toHaveAttribute('data-size', 'sm');
    expect(
      screen.getByText('label.tool-plural').closest('button')
    ).toHaveAttribute('data-hide-focus-outline', 'true');
    expect(
      screen.getByText('label.tool-plural').closest('button')
    ).not.toHaveClass('quick-filter-dropdown-trigger-btn');
  });

  it('should show the index not found alert, if get isElasticSearchIssue true in prop', () => {
    render(<ExploreV1 {...props} isElasticSearchIssue />, { wrapper: Wrapper });

    expect(screen.getByText('server.indexing-error')).toBeInTheDocument();

    expect(screen.queryByText('SearchedData')).not.toBeInTheDocument();
  });

  it('shows inline export error in modal and keeps modal open on export failure', async () => {
    const errorMessage = 'Export failed due to a server error.';
    (exportSearchResultsAsync as jest.Mock).mockRejectedValueOnce({
      response: {
        data: errorMessage,
      },
    });

    render(<ExploreV1 {...props} />, { wrapper: Wrapper });

    const toolsButton = screen.getByText('label.tool-plural');
    fireEvent.click(toolsButton);

    const exportMenuItem = screen.getByText('label.export');
    fireEvent.click(exportMenuItem);

    const modal = await screen.findByTestId('export-scope-modal');

    const exportButton = within(modal).getByRole('button', {
      name: 'label.export',
    });
    await waitFor(() => expect(exportButton).toBeEnabled());
    fireEvent.click(exportButton);

    expect(await within(modal).findByText(errorMessage)).toBeInTheDocument();
    expect(modal).toBeVisible();
  });

  it('disables export button while count is loading when modal opens', async () => {
    let resolveCountRequest:
      | ((value: { hits: { total: { value: number } } }) => void)
      | undefined;
    (searchQuery as jest.Mock).mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          resolveCountRequest = resolve;
        })
    );

    render(<ExploreV1 {...props} />, { wrapper: Wrapper });

    const toolsButton = screen.getByText('label.tool-plural');
    fireEvent.click(toolsButton);

    const exportMenuItem = screen.getByText('label.export');
    fireEvent.click(exportMenuItem);

    const modal = await screen.findByTestId('export-scope-modal');
    const exportButton = within(modal).getByRole('button', {
      name: 'label.export',
    });

    expect(exportButton).toBeDisabled();

    if (!resolveCountRequest) {
      throw new Error('Expected searchQuery resolver to be initialized');
    }

    resolveCountRequest({ hits: { total: { value: 100 } } });
    await waitFor(() => expect(exportButton).toBeEnabled());
  });

  describe('quickFilter clauses no chip represents', () => {
    const typeClause = {
      bool: { should: [{ term: { 'entityType.keyword': 'table' } }] },
    };
    const noTestSuite = { exists: { field: 'testSuite.id' } };

    beforeEach(() => {
      (getDropDownItems as jest.Mock).mockReturnValue([
        { key: 'entityType.keyword', label: 'label.data-asset-plural' },
        { key: 'tier.tagFQN', label: 'label.tier' },
      ]);
    });

    it('keeps them when a chip is removed', () => {
      render(
        <ExploreV1
          {...props}
          quickFilters={{
            query: {
              bool: {
                must: [
                  typeClause,
                  {
                    bool: {
                      should: [{ term: { 'tier.tagFQN': 'Tier.Tier1' } }],
                      minimum_should_match: 1,
                    },
                  },
                ],
                must_not: [noTestSuite],
              },
            },
          }}
        />,
        { wrapper: Wrapper }
      );

      fireEvent.click(screen.getByTestId('remove-chip-tier.tagFQN-Tier.Tier1'));

      expect(onChangeAdvancedSearchQuickFilters).toHaveBeenCalledWith({
        query: { bool: { must: [typeClause], must_not: [noTestSuite] } },
      });
    });

    it('shows a plain term on a dropdown field as a chip the user can remove', () => {
      render(
        <ExploreV1
          {...props}
          quickFilters={{
            query: {
              bool: { must: [{ term: { 'tier.tagFQN': 'Tier.Tier1' } }] },
            },
          }}
        />,
        { wrapper: Wrapper }
      );

      expect(
        screen.queryByTestId('query-chip-non-chip-filter')
      ).not.toBeInTheDocument();

      fireEvent.click(screen.getByTestId('remove-chip-tier.tagFQN-Tier.Tier1'));

      expect(onChangeAdvancedSearchQuickFilters).toHaveBeenCalledWith(
        undefined
      );
    });

    it('keeps them when a tree selection replaces the chips', () => {
      render(
        <ExploreV1
          {...props}
          quickFilters={{ query: { bool: { must_not: [noTestSuite] } } }}
        />,
        { wrapper: Wrapper }
      );

      const { onFieldValueSelect } = (ExploreTree as jest.Mock).mock.calls.at(
        -1
      )[0];
      onFieldValueSelect([
        {
          key: 'entityType.keyword',
          label: 'label.data-asset-plural',
          value: [{ key: 'table', label: 'table' }],
        },
      ]);

      expect(onChangeAdvancedSearchQuickFilters).toHaveBeenCalledWith({
        query: { bool: { must: [typeClause], must_not: [noTestSuite] } },
      });
    });

    it('keeps them when a tree leaf sets the type and the browse path', () => {
      const onTreeSelect = jest.fn();
      const browseFields = [
        {
          key: 'service.displayName.keyword',
          label: 'label.service',
          value: [{ key: 'sample_data', label: 'sample_data' }],
        },
      ];
      render(
        <ExploreV1
          {...props}
          quickFilters={{ query: { bool: { must_not: [noTestSuite] } } }}
          onTreeSelect={onTreeSelect}
        />,
        { wrapper: Wrapper }
      );

      const { onTreeSelect: onLeafSelect } = (
        ExploreTree as jest.Mock
      ).mock.calls.at(-1)[0];
      act(() => {
        onLeafSelect({
          browseFields,
          typeField: {
            key: 'entityType.keyword',
            label: 'label.data-asset-plural',
            value: [{ key: 'Table', label: 'Table' }],
          },
        });
      });

      expect(onTreeSelect).toHaveBeenCalledWith({
        browseFields,
        quickFilter: {
          query: { bool: { must: [typeClause], must_not: [noTestSuite] } },
        },
      });
    });

    it('shows them as a read-only chip with Clear All', () => {
      const onResetAllFilters = jest.fn();
      (useAdvanceSearch as jest.Mock).mockImplementation(() => ({
        config: { fields: {} },
        toggleModal: jest.fn(),
        sqlQuery: '',
        queryFilter: undefined,
        onResetQueryFilter: jest.fn(),
        onResetAllFilters,
      }));

      render(
        <ExploreV1
          {...props}
          quickFilters={{ query: { bool: { must_not: [noTestSuite] } } }}
        />,
        { wrapper: Wrapper }
      );

      expect(
        screen.getByTestId('query-chip-non-chip-filter')
      ).toBeInTheDocument();

      fireEvent.click(screen.getByTestId('clear-all-chips'));

      expect(onResetAllFilters).toHaveBeenCalledTimes(1);
    });
  });

  it('passes updated onFieldValueSelect to ExploreTree when onChangeAdvancedSearchQuickFilters prop changes', () => {
    const callbackV1 = jest.fn();
    const callbackV2 = jest.fn();
    const ExploreTreeMock = ExploreTree as jest.Mock;

    const { rerender } = render(
      <ExploreV1 {...props} onChangeAdvancedSearchQuickFilters={callbackV1} />,
      { wrapper: Wrapper }
    );

    rerender(
      <ExploreV1 {...props} onChangeAdvancedSearchQuickFilters={callbackV2} />
    );

    const lastCallProps =
      ExploreTreeMock.mock.calls[ExploreTreeMock.mock.calls.length - 1][0];
    lastCallProps.onFieldValueSelect([]);

    expect(callbackV2).toHaveBeenCalledTimes(1);
    expect(callbackV1).not.toHaveBeenCalled();
  });

  it('disables export and shows alert when all matching assets exceed export limit', async () => {
    (searchQuery as jest.Mock).mockResolvedValueOnce({
      hits: { total: { value: 200001 }, hits: [] },
    });

    render(<ExploreV1 {...props} />, { wrapper: Wrapper });

    const toolsButton = screen.getByText('label.tool-plural');
    fireEvent.click(toolsButton);

    const exportMenuItem = screen.getByText('label.export');
    fireEvent.click(exportMenuItem);

    const modal = await screen.findByTestId('export-scope-modal');
    const exportButton = within(modal).getByRole('button', {
      name: 'label.export',
    });

    expect(
      await within(modal).findByText('message.export-assets-limit-exceeded')
    ).toBeInTheDocument();
    expect(exportButton).toBeDisabled();
  });

  it('shows the result count in the query row when quickFilters is active', () => {
    render(<ExploreV1 {...props} />, { wrapper: Wrapper });

    expect(screen.getByTestId('search-results-count')).toHaveTextContent(
      'label.count-result'
    );
  });

  it('hides the result count when no filters are active', () => {
    (useAdvanceSearch as jest.Mock).mockReturnValueOnce({
      config: { fields: {} },
      toggleModal: jest.fn(),
      sqlQuery: '',
      queryFilter: undefined,
      onResetQueryFilter: jest.fn(),
      onResetAllFilters: jest.fn(),
    });

    render(<ExploreV1 {...props} quickFilters={undefined} />, {
      wrapper: Wrapper,
    });

    expect(
      screen.queryByTestId('search-results-count')
    ).not.toBeInTheDocument();
  });

  it('shows the result count in the query row when advanced search queryFilter is active', () => {
    (useAdvanceSearch as jest.Mock).mockImplementation(() => ({
      config: { fields: {} },
      toggleModal: jest.fn(),
      sqlQuery: '',
      queryFilter: {
        query: { bool: { must: [{ term: { 'owner.name': 'alice' } }] } },
      },
      onResetQueryFilter: jest.fn(),
      onResetAllFilters: jest.fn(),
    }));

    render(<ExploreV1 {...props} quickFilters={undefined} />, {
      wrapper: Wrapper,
    });

    expect(screen.getByTestId('search-results-count')).toHaveTextContent(
      'label.count-result'
    );
  });

  it('shows the result count in the query row when only the custom property filter is active', () => {
    (useAdvanceSearch as jest.Mock).mockImplementation(() => ({
      config: { fields: {} },
      toggleModal: jest.fn(),
      sqlQuery: '',
      queryFilter: undefined,
      onResetQueryFilter: jest.fn(),
      onResetAllFilters: jest.fn(),
    }));
    (useCustomLocation as jest.Mock).mockImplementation(() => ({
      search: `?customPropertyFilter=${encodeURIComponent(
        JSON.stringify({ query: { term: { entityType: 'table' } } })
      )}`,
    }));

    render(<ExploreV1 {...props} quickFilters={undefined} />, {
      wrapper: Wrapper,
    });

    expect(screen.getByTestId('search-results-count')).toHaveTextContent(
      'label.count-result'
    );
  });
});
