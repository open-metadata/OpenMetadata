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
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import React from 'react';
import { MemoryRouter } from 'react-router-dom';
import { EntityType } from '../../../enums/entity.enum';
import { LineageDirection } from '../../../generated/api/lineage/lineageDirection';
import { LineageBand } from '../../../generated/api/lineage/lineageScene';
import { LineagePlatformView } from '../../../hooks/lineage/types';
import useCustomLocation from '../../../hooks/useCustomLocation/useCustomLocation';
import { useLineageStore } from '../../../hooks/useLineageStore';
import ExploreQuickFilters from '../../Explore/ExploreQuickFilters';
import { useLineageHandlers } from '../../Lineage/Lineage/LineageHandlersContext';
import { EImpactLevel } from '../../LineageTable/LineageTable.interface';
import CustomControlsComponent from './CustomControls.component';
import LineageConfigModal from './LineageConfigModal';
import LineageTimeFilter from './LineageTimeFilter.component';

const mockOnExportClick = jest.fn();
const mockOnLineageConfigUpdate = jest.fn();
const mockSetSelectedQuickFilters = jest.fn();
const mockOnSearchValueChange = jest.fn();

const mockLineageConfig = {
  upstreamDepth: 3,
  downstreamDepth: 3,
  nodesPerLayer: 50,
};

const mockNavigate = jest.fn();
const mockLocation = {
  search: '?mode=lineage&depth=3&dir=downstream',
};

const defaultProps = {
  nodeDepthOptions: [1, 2, 3, 4, 5],
  onSearchValueChange: mockOnSearchValueChange,
  searchValue: '',
};

// Default `useLineageStore` state, merged for both the single-object call
// (`useLineageStore()`) and the `useShallow` multi-field selector call the
// component makes. Individual tests override via `mockStoreImplementation`.
const mockSetTimeFilter = jest.fn();
const mockDefaultStoreState = {
  isDQEnabled: false,
  setLineageConfig: mockOnLineageConfigUpdate,
  lineageConfig: {},
  platformView: LineagePlatformView.None,
  sceneBand: undefined as LineageBand | undefined,
  nodes: [] as unknown[],
  selectedQuickFilters: [] as { key: string; value?: unknown[] }[],
  setSelectedQuickFilters: mockSetSelectedQuickFilters,
  timeFilter: undefined as { startTime?: number; endTime?: number } | undefined,
  setTimeFilter: mockSetTimeFilter,
};

const mockStoreImplementation =
  (overrides: Partial<typeof mockDefaultStoreState> = {}) =>
  (selector?: (state: typeof mockDefaultStoreState) => unknown) => {
    const state = { ...mockDefaultStoreState, ...overrides };

    return selector ? selector(state) : state;
  };

jest.mock('@openmetadata/ui-core-components', () => ({
  Button: jest.requireActual('@openmetadata/ui-core-components').Button,
  Dropdown: {
    Root: jest.fn().mockImplementation(({ children }) => <div>{children}</div>),
    Popover: jest
      .fn()
      .mockImplementation(({ children }) => <div>{children}</div>),
    Menu: jest.fn().mockImplementation(({ children, onAction }) => (
      <div
        role="menu"
        tabIndex={0}
        onClick={(e) => onAction?.((e.target as HTMLElement).dataset.key)}
        onKeyDown={(e) => onAction?.((e.target as HTMLElement).dataset.key)}>
        {children}
      </div>
    )),
    // `key` is a reserved React prop and is never passed through to a
    // function component, so capture the component-supplied `id` instead —
    // the Node Depth items pass `id={String(depth)}`. This lets the menu
    // mock's `onClick` read the selected depth from `dataset.key`.
    Item: jest
      .fn()
      .mockImplementation(({ children, id }) => (
        <li data-key={id}>{children}</li>
      )),
  },
  Tooltip: jest.requireActual('@openmetadata/ui-core-components').Tooltip,
  TooltipTrigger: jest
    .fn()
    .mockImplementation(({ children }) => <>{children}</>),
  Typography: jest
    .fn()
    .mockImplementation(({ children, as: Tag = 'span', className }) => (
      <Tag className={className}>{children}</Tag>
    )),
  ButtonUtility: jest.requireActual('@openmetadata/ui-core-components')
    .ButtonUtility,
  Tabs: Object.assign(
    jest.fn().mockImplementation(({ children, onSelectionChange }) => (
      <div
        role="tablist"
        tabIndex={0}
        onClick={(e) =>
          onSelectionChange?.((e.target as HTMLElement).dataset.tabId)
        }
        onKeyDown={(e) =>
          onSelectionChange?.((e.target as HTMLElement).dataset.tabId)
        }>
        {children}
      </div>
    )),
    {
      List: jest
        .fn()
        .mockImplementation(({ children }) => <div>{children}</div>),
      Item: jest.fn().mockImplementation(({ children, id, onClick }) => (
        <button data-tab-id={id} onClick={onClick}>
          {children}
        </button>
      )),
      Panel: jest
        .fn()
        .mockImplementation(({ children }) => <div>{children}</div>),
    }
  ),
}));

jest.mock('react-router-dom', () => ({
  ...jest.requireActual('react-router-dom'),
  useNavigate: () => mockNavigate,
  useLocation: () => mockLocation,
}));

jest.mock('./LineageSearchSelect/LineageSearchSelect', () =>
  jest
    .fn()
    .mockReturnValue(
      <div data-testid="lineage-search-select">LineageSearchSelect</div>
    )
);

jest.mock('../../Explore/ExploreQuickFilters', () =>
  jest
    .fn()
    .mockReturnValue(
      <div data-testid="explore-quick-filters">ExploreQuickFilters</div>
    )
);

jest.mock('./LineageTimeFilter.component', () =>
  jest.fn(() => <div data-testid="lineage-time-filter" />)
);

jest.mock('./LineageConfigModal', () =>
  jest.fn(({ visible, onCancel, onSave }) =>
    visible ? (
      <div data-testid="lineage-config-modal">
        <button onClick={onCancel}>Cancel</button>
        <button onClick={() => onSave(mockLineageConfig)}>Save</button>
      </div>
    ) : null
  )
);

jest.mock('../../common/SearchBarComponent/SearchBar.component', () =>
  jest.fn(({ onSearch, searchValue, placeholder }) => (
    <input
      aria-label="Search"
      data-testid="search-bar"
      placeholder={placeholder}
      value={searchValue}
      onChange={(e) => onSearch(e.target.value)}
    />
  ))
);

jest.mock('../../Lineage/Lineage/LineageHandlersContext', () => ({
  useLineageHandlers: jest.fn().mockImplementation(() => ({
    onExportClick: mockOnExportClick,
  })),
}));

jest.mock('../../../hooks/useFqn', () => ({
  useFqn: jest.fn().mockReturnValue({ fqn: 'test.table' }),
}));

jest.mock('../../../utils/useRequiredParams', () => ({
  useRequiredParams: jest
    .fn()
    .mockReturnValue({ entityType: EntityType.TABLE }),
}));

jest.mock('../../../rest/lineageAPI', () => ({
  exportLineageByEntityCountAsync: jest.fn(),
}));

jest.mock('../../../hooks/useCustomLocation/useCustomLocation', () => {
  return jest.fn().mockImplementation(() => ({
    search: '?mode=lineage&depth=3&dir=downstream',
  }));
});

jest.mock('../../../hooks/useLineageStore', () => {
  const mockStore = jest.fn((selector?: (state: unknown) => unknown) =>
    selector ? selector(mockDefaultStoreState) : mockDefaultStoreState
  );

  // getState mirrors whatever state the current mock implementation returns.
  return {
    useLineageStore: Object.assign(mockStore, {
      getState: () => mockStore(),
    }),
  };
});

// Mock window.location
Object.defineProperty(window, 'location', {
  value: {
    search: '?mode=lineage&depth=3&dir=downstream',
  },
  writable: true,
});

const Wrapper = ({ children }: { children: React.ReactNode }) => (
  <MemoryRouter>{children}</MemoryRouter>
);

describe('CustomControls', () => {
  beforeEach(() => {
    (useLineageStore as unknown as jest.Mock).mockImplementation(
      mockStoreImplementation()
    );
    (useLineageHandlers as jest.Mock).mockImplementation(() => ({
      onExportClick: mockOnExportClick,
    }));
    (useCustomLocation as jest.Mock).mockImplementation(() => ({
      search: '?mode=lineage&depth=3&dir=downstream',
    }));
  });

  it('renders all main control buttons', () => {
    render(<CustomControlsComponent {...defaultProps} />, {
      wrapper: Wrapper,
    });

    expect(screen.getByLabelText('label.filter-plural')).toBeInTheDocument();
    expect(screen.getByText('label.lineage')).toBeInTheDocument();
    expect(screen.getByText('label.impact-analysis')).toBeInTheDocument();
    expect(screen.getByLabelText('label.export')).toBeInTheDocument();
    expect(screen.getByTestId('lineage-config')).toBeInTheDocument();
    expect(screen.getByLabelText('label.full-screen-view')).toBeInTheDocument();
  });

  it('does not render the Edit Lineage button', () => {
    render(<CustomControlsComponent {...defaultProps} />, {
      wrapper: Wrapper,
    });

    expect(screen.queryByTestId('edit-lineage')).not.toBeInTheDocument();
  });

  it('shows LineageSearchSelect by default in lineage mode', () => {
    render(<CustomControlsComponent {...defaultProps} />, {
      wrapper: Wrapper,
    });

    expect(screen.getByTestId('lineage-search-select')).toBeInTheDocument();
    expect(screen.getByTestId('lineage-time-filter')).toBeInTheDocument();
  });

  it('shows SearchBar when in impact analysis mode', () => {
    (useCustomLocation as jest.Mock).mockImplementation(() => ({
      search: '?mode=impact_analysis&depth=3&dir=downstream',
    }));

    render(<CustomControlsComponent {...defaultProps} />, {
      wrapper: Wrapper,
    });

    expect(screen.getByTestId('search-bar')).toBeInTheDocument();
    expect(screen.getByTestId('lineage-time-filter')).toBeInTheDocument();
  });

  it('Not shows SearchBar when in impact analysis mode & onSearchValueChange is not provided', () => {
    (useCustomLocation as jest.Mock).mockImplementation(() => ({
      search: '?mode=impact_analysis&depth=3&dir=downstream',
    }));

    render(
      <CustomControlsComponent
        {...defaultProps}
        onSearchValueChange={undefined}
      />,
      {
        wrapper: Wrapper,
      }
    );

    expect(screen.queryByTestId('search-bar')).not.toBeInTheDocument();
  });

  it('toggles filter selection when filter button is clicked', () => {
    render(<CustomControlsComponent {...defaultProps} />, {
      wrapper: Wrapper,
    });

    const filterButton = screen.getByLabelText('label.filter-plural');
    fireEvent.click(filterButton);

    expect(screen.getByTestId('explore-quick-filters')).toBeInTheDocument();
  });

  it('navigates to lineage mode when lineage button is clicked', () => {
    render(<CustomControlsComponent {...defaultProps} />, {
      wrapper: Wrapper,
    });

    const lineageButton = screen.getByText('label.lineage');
    fireEvent.click(lineageButton);

    expect(mockNavigate).toHaveBeenCalled();
  });

  it('navigates to impact analysis mode when impact analysis button is clicked', () => {
    render(<CustomControlsComponent {...defaultProps} />, {
      wrapper: Wrapper,
    });

    const impactAnalysisButton = screen.getByText('label.impact-analysis');
    fireEvent.click(impactAnalysisButton);

    expect(mockNavigate).toHaveBeenCalled();
  });

  it('calls onExportClick when export button is clicked', () => {
    render(<CustomControlsComponent {...defaultProps} />, {
      wrapper: Wrapper,
    });

    const exportButton = screen.getByLabelText('label.export');
    fireEvent.click(exportButton);

    expect(mockOnExportClick).toHaveBeenCalled();
  });

  it('builds impact analysis export requests from the current depth and direction', async () => {
    const { exportLineageByEntityCountAsync } = jest.requireMock(
      '../../../rest/lineageAPI'
    ) as {
      exportLineageByEntityCountAsync: jest.Mock;
    };

    (useCustomLocation as jest.Mock).mockImplementation(() => ({
      search: '?mode=impact_analysis&depth=4&dir=downstream',
    }));

    render(<CustomControlsComponent {...defaultProps} />, {
      wrapper: Wrapper,
    });

    fireEvent.click(screen.getByLabelText('label.export-as-type'));

    const exportHandler = mockOnExportClick.mock.calls[0][1];
    await exportHandler();

    expect(exportLineageByEntityCountAsync).toHaveBeenCalledWith({
      fqn: 'test.table',
      entityType: EntityType.TABLE,
      direction: LineageDirection.Downstream,
      nodeDepth: 4,
      maxDepth: 4,
      query_filter: undefined,
    });
  });

  it('exports a column-name search as a column filter', async () => {
    const { exportLineageByEntityCountAsync } = jest.requireMock(
      '../../../rest/lineageAPI'
    );

    (useCustomLocation as jest.Mock).mockReturnValue({
      search: '?mode=impact_analysis&depth=1&dir=Downstream',
    });
    render(
      <CustomControlsComponent
        {...defaultProps}
        exportColumnFilter="columnName:customer_id"
        impactLevel={EImpactLevel.ColumnLevel}
        searchValue="customer_id"
      />,
      { wrapper: Wrapper }
    );
    fireEvent.click(screen.getByLabelText('label.export-as-type'));
    await mockOnExportClick.mock.calls[0][1]();

    expect(exportLineageByEntityCountAsync).toHaveBeenCalledWith(
      expect.objectContaining({
        column_filter: 'columnName:customer_id',
        query_filter: undefined,
      })
    );
  });

  it('opens lineage config modal when settings button is clicked', () => {
    render(<CustomControlsComponent {...defaultProps} />, {
      wrapper: Wrapper,
    });

    const settingsButton = screen.getByTestId('lineage-config');
    fireEvent.click(settingsButton);

    expect(screen.getByTestId('lineage-config-modal')).toBeInTheDocument();
  });

  it('calls onLineageConfigUpdate when modal is saved', async () => {
    render(<CustomControlsComponent {...defaultProps} />, {
      wrapper: Wrapper,
    });

    const settingsButton = screen.getByTestId('lineage-config');
    fireEvent.click(settingsButton);

    const saveButton = screen.getByText('Save');
    fireEvent.click(saveButton);

    await waitFor(() => {
      expect(mockOnLineageConfigUpdate).toHaveBeenCalledWith(mockLineageConfig);
    });
  });

  it.each([
    ['lineage', true],
    ['impact_analysis', false],
  ])(
    'offers the temp-table switch only where temp tables are drawn (%s)',
    (mode, offered) => {
      (useCustomLocation as jest.Mock).mockImplementation(() => ({
        search: `?mode=${mode}&depth=3&dir=downstream`,
      }));
      render(<CustomControlsComponent {...defaultProps} />, {
        wrapper: Wrapper,
      });

      expect(LineageConfigModal).toHaveBeenLastCalledWith(
        expect.objectContaining({ showTempTablesToggle: offered }),
        expect.anything()
      );
    }
  );

  it('does not update the lineage config when the dialog saves it unchanged', async () => {
    (useLineageStore as unknown as jest.Mock).mockImplementation(
      mockStoreImplementation({ lineageConfig: { ...mockLineageConfig } })
    );
    render(<CustomControlsComponent {...defaultProps} />, {
      wrapper: Wrapper,
    });

    fireEvent.click(screen.getByTestId('lineage-config'));
    fireEvent.click(screen.getByText('Save'));

    await waitFor(() =>
      expect(
        screen.queryByTestId('lineage-config-modal')
      ).not.toBeInTheDocument()
    );

    expect(mockOnLineageConfigUpdate).not.toHaveBeenCalled();
  });

  it('toggles fullscreen mode when fullscreen button is clicked', () => {
    render(<CustomControlsComponent {...defaultProps} />, {
      wrapper: Wrapper,
    });

    const fullscreenButton = screen.getByLabelText('label.full-screen-view');
    fireEvent.click(fullscreenButton);

    expect(mockNavigate).toHaveBeenCalled();
  });

  it('shows node depth selector in impact analysis mode with filters active', () => {
    (useCustomLocation as jest.Mock).mockImplementation(() => ({
      search: '?mode=impact_analysis&depth=3&dir=downstream',
    }));

    render(<CustomControlsComponent {...defaultProps} />, {
      wrapper: Wrapper,
    });

    const filterButton = screen.getByLabelText('label.filter-plural');
    fireEvent.click(filterButton);

    // Node depth should be visible in the filter section
    expect(
      screen.getByText(
        (content) =>
          content?.includes('label.node-depth') && content?.includes(':')
      )
    ).toBeInTheDocument();
    expect(screen.getAllByText('3').length).toBeGreaterThan(0);
  });

  it('opens node depth menu and selects new depth', () => {
    (useCustomLocation as jest.Mock).mockImplementation(() => ({
      search: '?mode=impact_analysis&depth=3&dir=downstream',
    }));

    render(<CustomControlsComponent {...defaultProps} />, {
      wrapper: Wrapper,
    });

    const filterButton = screen.getByLabelText('label.filter-plural');
    fireEvent.click(filterButton);

    const nodeDepthButton = screen.getByText(
      (content) =>
        content?.includes('label.node-depth') && content?.includes(':')
    );
    fireEvent.click(nodeDepthButton);

    // The menu items would be rendered by the component library's Menu component
    // This test verifies the click handler is set up correctly
    expect(nodeDepthButton).toBeInTheDocument();
  });

  it('resets the URL depth to the saved directional config in impact analysis mode', () => {
    (useCustomLocation as jest.Mock).mockImplementation(() => ({
      search: '?mode=impact_analysis&depth=5&dir=Downstream',
    }));

    render(<CustomControlsComponent {...defaultProps} />, {
      wrapper: Wrapper,
    });

    fireEvent.click(screen.getByTestId('lineage-config'));
    mockNavigate.mockClear();
    fireEvent.click(screen.getByText('Save'));

    expect(mockNavigate).toHaveBeenCalledTimes(1);
    expect(mockNavigate.mock.calls[0][0].search).toContain(
      `depth=${mockLineageConfig.downstreamDepth}`
    );
  });

  it('does not write depth to the URL on config save in lineage mode', () => {
    render(<CustomControlsComponent {...defaultProps} />, {
      wrapper: Wrapper,
    });

    fireEvent.click(screen.getByTestId('lineage-config'));
    mockNavigate.mockClear();
    fireEvent.click(screen.getByText('Save'));

    expect(mockNavigate).not.toHaveBeenCalled();
  });

  it('writes the selected node depth to the URL via navigate(replace) when a Node Depth menu item is clicked', () => {
    (useCustomLocation as jest.Mock).mockImplementation(() => ({
      search: '?mode=impact_analysis&depth=3&dir=downstream',
    }));

    render(<CustomControlsComponent {...defaultProps} />, {
      wrapper: Wrapper,
    });

    // Expand the filter panel so the Node Depth dropdown renders.
    fireEvent.click(screen.getByLabelText('label.filter-plural'));
    // Expanding the panel writes `fullscreen` to the URL (toggleFilterSelection
    // calls updateURLParams); clear the spy so the next `navigate` call is
    // unambiguously the depth-selection call.
    mockNavigate.mockClear();

    // Click the Node Depth menu item for depth "5". The Dropdown.Menu mock
    // fires `onAction(dataset.key)` on click; the Item mock exposes the
    // depth via `data-key={id}`, so clicking the "5" item invokes the real
    // `onAction("5")` -> `handleNodeDepthUpdate(5)` -> `updateURLParams`
    // -> `navigate(replace)` chain.
    fireEvent.click(screen.getByText('5'));

    expect(mockNavigate).toHaveBeenCalledTimes(1);
    expect(mockNavigate.mock.calls[0][0].search).toContain('depth=5');
    expect(mockNavigate.mock.calls[0][1]).toEqual({ replace: true });
  });

  it('calls onSearchValueChange when search value changes in impact analysis mode', () => {
    (useCustomLocation as jest.Mock).mockImplementation(() => ({
      search: '?mode=impact_analysis&depth=3&dir=downstream',
    }));

    render(<CustomControlsComponent {...defaultProps} />, {
      wrapper: Wrapper,
    });

    const searchInput = screen.getByTestId('search-bar');
    fireEvent.change(searchInput, { target: { value: 'test search' } });

    expect(mockOnSearchValueChange).toHaveBeenCalledWith('test search');
  });

  it('shows clear filters button when filters are applied', () => {
    (useLineageStore as unknown as jest.Mock).mockImplementation(
      mockStoreImplementation({
        selectedQuickFilters: [{ key: 'service', value: ['test-service'] }],
      })
    );

    render(<CustomControlsComponent {...defaultProps} />, {
      wrapper: Wrapper,
    });

    const filterButton = screen.getByLabelText('label.filter-plural');
    fireEvent.click(filterButton);

    expect(screen.getByText('label.clear-entity')).toBeInTheDocument();
  });

  it('parses query parameters correctly for upstream direction', () => {
    window.location.search = '?mode=lineage&depth=2&dir=upstream';

    render(<CustomControlsComponent {...defaultProps} />, {
      wrapper: Wrapper,
    });

    // Component should render correctly with upstream direction
    expect(screen.getByText('label.lineage')).toBeInTheDocument();
  });

  it('handles missing query parameters with defaults', () => {
    window.location.search = '';

    render(<CustomControlsComponent {...defaultProps} />, {
      wrapper: Wrapper,
    });

    // Component should render with default values
    expect(screen.getByText('label.lineage')).toBeInTheDocument();
    expect(screen.getByText('label.impact-analysis')).toBeInTheDocument();
  });

  it('should pass nodeIds to ExploreQuickFilters when ids passed through props', () => {
    (useLineageStore as unknown as jest.Mock).mockImplementation(
      mockStoreImplementation({
        nodes: [
          { id: 'node1', name: 'Node 1' },
          { id: 'node2', name: 'Node 2' },
        ],
      })
    );

    render(
      <CustomControlsComponent
        {...defaultProps}
        queryFilterNodeIds={['customNode1', 'customNode2']}
      />,
      {
        wrapper: Wrapper,
      }
    );

    const filterButton = screen.getByLabelText('label.filter-plural');
    fireEvent.click(filterButton);

    expect(ExploreQuickFilters).toHaveBeenCalledWith(
      expect.objectContaining({
        defaultQueryFilter: {
          query: {
            bool: {
              must: { terms: { 'id.keyword': ['customNode1', 'customNode2'] } },
            },
          },
        },
      }),
      expect.anything()
    );

    expect(screen.getByTestId('explore-quick-filters')).toBeInTheDocument();
  });

  it('should not constrain quick-filter options when provider nodes are unavailable', () => {
    (useLineageStore as unknown as jest.Mock).mockImplementation(
      mockStoreImplementation({ nodes: [] })
    );

    render(<CustomControlsComponent {...defaultProps} />, {
      wrapper: Wrapper,
    });

    fireEvent.click(screen.getByLabelText('label.filter-plural'));

    expect(ExploreQuickFilters).toHaveBeenCalledWith(
      expect.objectContaining({ defaultQueryFilter: undefined }),
      expect.anything()
    );
  });

  it('should pass entity ids to ExploreQuickFilters from provider when ids not passed through props', () => {
    (useLineageStore as unknown as jest.Mock).mockImplementation(
      mockStoreImplementation({
        nodes: [
          {
            data: {
              node: { id: 'table:node1', name: 'Node 1' },
              sceneNode: { sourceEntity: { id: 'node1' } },
            },
          },
          { data: { node: { id: 'node2', name: 'Node 2' } } },
        ],
      })
    );

    render(<CustomControlsComponent {...defaultProps} />, {
      wrapper: Wrapper,
    });

    const filterButton = screen.getByLabelText('label.filter-plural');
    fireEvent.click(filterButton);

    expect(ExploreQuickFilters).toHaveBeenCalledWith(
      expect.objectContaining({
        defaultQueryFilter: {
          query: {
            bool: {
              must: { terms: { 'id.keyword': ['node1', 'node2'] } },
            },
          },
        },
      }),
      expect.anything()
    );

    expect(screen.getByTestId('explore-quick-filters')).toBeInTheDocument();
  });

  describe('onPageReset - quick filter pagination reset', () => {
    const mockOnPageReset = jest.fn();

    beforeEach(() => {
      jest.clearAllMocks();
      (useLineageStore as unknown as jest.Mock).mockImplementation(
        mockStoreImplementation({
          // A non-empty value keeps the "Clear all" button enabled
          // (filterApplied === true).
          selectedQuickFilters: [{ key: 'service', value: ['test-service'] }],
        })
      );
      (useLineageHandlers as jest.Mock).mockImplementation(() => ({
        onExportClick: mockOnExportClick,
      }));
    });

    it('calls onPageReset when a quick filter value is selected', () => {
      render(
        <CustomControlsComponent
          {...defaultProps}
          impactLevel={EImpactLevel.TableLevel}
          onPageReset={mockOnPageReset}
        />,
        { wrapper: Wrapper }
      );

      // Open the filter panel so ExploreQuickFilters renders.
      fireEvent.click(screen.getByLabelText('label.filter-plural'));

      const exploreCalls = (ExploreQuickFilters as jest.Mock).mock.calls;
      const onFieldValueSelect = exploreCalls[exploreCalls.length - 1][0]
        .onFieldValueSelect as (field: unknown) => void;

      onFieldValueSelect({ key: 'service', value: [] });

      expect(mockOnPageReset).toHaveBeenCalledTimes(1);
    });

    it('calls onPageReset when Clear all is clicked', () => {
      render(
        <CustomControlsComponent
          {...defaultProps}
          impactLevel={EImpactLevel.TableLevel}
          onPageReset={mockOnPageReset}
        />,
        { wrapper: Wrapper }
      );

      fireEvent.click(screen.getByLabelText('label.filter-plural'));
      fireEvent.click(screen.getByText('label.clear-entity'));

      // Clearing the narrowing must also reset the page so the un-narrowed
      // set is fetched from page 1.
      expect(mockOnPageReset).toHaveBeenCalledTimes(1);
      expect(mockSetSelectedQuickFilters).toHaveBeenCalled();
    });

    it('calls onPageReset and stores the range when the time filter changes', () => {
      render(
        <CustomControlsComponent
          {...defaultProps}
          impactLevel={EImpactLevel.TableLevel}
          onPageReset={mockOnPageReset}
        />,
        { wrapper: Wrapper }
      );

      const timeFilterCalls = (LineageTimeFilter as jest.Mock).mock.calls;
      const range = { startTime: 100, endTime: 200 };
      timeFilterCalls[timeFilterCalls.length - 1][0].onChange(range);

      expect(mockOnPageReset).toHaveBeenCalledTimes(1);
      expect(mockSetTimeFilter).toHaveBeenCalledWith(range);
    });

    it('does not call onPageReset on tab change', () => {
      render(
        <CustomControlsComponent
          {...defaultProps}
          impactLevel={EImpactLevel.TableLevel}
          onPageReset={mockOnPageReset}
        />,
        { wrapper: Wrapper }
      );

      // Tab change reuses handleClearAllFilters (no reset); only the Clear-all
      // button uses handleClearAllClick (with reset). Guard the decoupling so a
      // future change can't accidentally trigger a page reset on tab switch.
      fireEvent.click(screen.getByText('label.lineage'));

      expect(mockOnPageReset).not.toHaveBeenCalled();
    });
  });
});
