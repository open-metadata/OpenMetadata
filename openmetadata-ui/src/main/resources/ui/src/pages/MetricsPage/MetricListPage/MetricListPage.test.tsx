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
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import {
  createEvent,
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import type { ReactNode } from 'react';
import { MemoryRouter } from 'react-router-dom';
import { PAGE_SIZE_BASE } from '../../../constants/constants';
import { EntityType } from '../../../enums/entity.enum';
import {
  EntityStatus,
  Metric,
  MetricGranularity,
  MetricType,
} from '../../../generated/entity/data/metric';
import { User } from '../../../generated/entity/teams/user';
import { TagSource } from '../../../generated/type/tagLabel';
import { usePersistentStorage } from '../../../hooks/currentUserStore/useCurrentUserStore';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { useMetricHierarchy } from '../../../hooks/useMetricHierarchy';
import {
  deleteMetricAsync,
  exportMetricDetailsInCSV,
  getMetricObservabilitySummaries,
  getMetricParentIds,
} from '../../../rest/metricsAPI';
import { searchQuery } from '../../../rest/searchAPI';
import { getEntityBulkEditPath } from '../../../utils/EntityPureUtils';
import { getTermQuery } from '../../../utils/SearchPureUtils';
import MetricListPage from './MetricListPage';

const mockNavigate = jest.fn();
const mockGetResourcePermission = jest.fn();
const mockShowErrorToast = jest.fn();
const mockShowSuccessToast = jest.fn();
const mockDocumentTitle = jest.fn();

jest.mock('../../../components/common/DocumentTitle/DocumentTitle', () => ({
  __esModule: true,
  default: ({ title }: { title: string }) => {
    mockDocumentTitle(title);

    return null;
  },
}));

jest.mock(
  '../../../components/common/Table/ColumnCustomizeDropdown/ColumnCustomizeDropdown',
  () =>
    ({
      columnDropdownSelections,
      dropdownColumnList,
      onSelect,
    }: {
      columnDropdownSelections: string[];
      dropdownColumnList: Array<{ label: string; value: string }>;
      onSelect: (key: string, selected: boolean) => void;
    }) =>
      (
        <div data-testid="column-dropdown">
          {dropdownColumnList.map(({ label, value }) => (
            <button
              key={value}
              onClick={() =>
                onSelect(value, !columnDropdownSelections.includes(value))
              }>
              {label}
            </button>
          ))}
        </div>
      )
);

jest.mock('@openmetadata/ui-core-components', () => {
  const React = jest.requireActual('react');
  const SelectionContext = React.createContext({
    disabledKeys: new Set<string>(),
    selectedKeys: new Set<string>(),
    onRowAction: undefined as ((id: string) => void) | undefined,
    onSelectionChange: (_selection: Set<string>) => undefined,
  });
  const MenuContext = React.createContext(undefined) as React.Context<
    ((id: string) => void) | undefined
  >;
  const ButtonGroupContext = React.createContext(undefined) as React.Context<
    ((selection: Set<string>) => void) | undefined
  >;

  const Box = ({
    children,
    ...props
  }: React.HTMLAttributes<HTMLDivElement>) => {
    const {
      align: _align,
      direction: _direction,
      gap: _gap,
      justify: _justify,
      ...domProps
    } = props as Record<string, unknown>;

    return <div {...domProps}>{children}</div>;
  };
  const Button = ({
    children,
    isDisabled,
    isLoading,
    onPress,
    iconLeading: _iconLeading,
    iconTrailing: _iconTrailing,
    color: _color,
    ...props
  }: Record<string, unknown>) => (
    <button
      {...props}
      disabled={Boolean(isDisabled || isLoading)}
      onClick={onPress as React.MouseEventHandler<HTMLButtonElement>}>
      {children as React.ReactNode}
    </button>
  );
  const ButtonUtility = ({
    isDisabled,
    icon: _icon,
    size: _size,
    tooltip,
    ...props
  }: Record<string, unknown>) => (
    <button
      aria-label={tooltip as string | undefined}
      {...props}
      disabled={Boolean(isDisabled)}
    />
  );
  const Card = ({
    children,
    isSelected,
    ...props
  }: Record<string, unknown>) => (
    <section data-selected={Boolean(isSelected)} {...props}>
      {children as React.ReactNode}
    </section>
  );
  Card.Content = ({ children }: { children: React.ReactNode }) => (
    <div>{children}</div>
  );
  Card.Header = ({ title }: { title: string }) => <h2>{title}</h2>;
  Card.Footer = ({ children }: { children: React.ReactNode }) => (
    <footer>{children}</footer>
  );

  const Table = ({
    children,
    disabledKeys = [],
    selectedKeys = new Set(),
    onRowAction,
    onSelectionChange,
    'aria-label': ariaLabel,
  }: Record<string, unknown>) => {
    const selectionContextValue = React.useMemo(
      () => ({
        disabledKeys: new Set(disabledKeys as string[]),
        selectedKeys: selectedKeys as Set<string>,
        onRowAction: onRowAction as ((id: string) => void) | undefined,
        onSelectionChange: onSelectionChange as (
          selection: Set<string>
        ) => void,
      }),
      [disabledKeys, onRowAction, onSelectionChange, selectedKeys]
    );

    return (
      <SelectionContext.Provider value={selectionContextValue}>
        <table aria-label={ariaLabel as string} data-testid="core-metric-table">
          {children as React.ReactNode}
        </table>
      </SelectionContext.Provider>
    );
  };
  Table.Header = ({ children }: { children: React.ReactNode }) => (
    <thead>
      <tr>
        <th aria-label="selection" />
        {children}
      </tr>
    </thead>
  );
  Table.Head = ({
    children,
    label,
    ...props
  }: React.ThHTMLAttributes<HTMLTableCellElement> & { label?: string }) => (
    <th data-uses-label={Boolean(label)} {...props}>
      {label ?? children}
    </th>
  );
  Table.Body = ({
    children,
    renderEmptyState,
  }: {
    children: React.ReactNode[];
    renderEmptyState?: () => React.ReactNode;
  }) => (
    <tbody>
      {React.Children.count(children) === 0 && renderEmptyState ? (
        <tr>
          <td>{renderEmptyState()}</td>
        </tr>
      ) : (
        children
      )}
    </tbody>
  );
  const TableRow = ({
    children,
    hideSelectionCell,
    id,
    ...props
  }: {
    children: React.ReactNode;
    hideSelectionCell?: boolean;
    id: string;
  } & React.HTMLAttributes<HTMLTableRowElement>) => {
    const selection = React.useContext(SelectionContext);
    const isDisabled = selection.disabledKeys.has(id);
    const isSelected = selection.selectedKeys.has(id);

    return (
      <tr {...props}>
        {!hideSelectionCell && (
          <td>
            <button
              data-testid={`open-${id}`}
              disabled={isDisabled}
              onClick={() => selection.onRowAction?.(id)}>
              open
            </button>
            <button
              aria-pressed={isSelected}
              data-testid={`select-${id}`}
              disabled={isDisabled}
              onClick={() => {
                const next = new Set(selection.selectedKeys);
                isSelected ? next.delete(id) : next.add(id);
                selection.onSelectionChange(next);
              }}>
              select
            </button>
          </td>
        )}
        {children}
      </tr>
    );
  };
  Table.Row = TableRow;
  Table.Cell = ({
    children,
    ...props
  }: React.TdHTMLAttributes<HTMLTableCellElement>) => (
    <td {...props}>{children}</td>
  );

  const Dialog = ({
    children,
    title,
  }: {
    children: React.ReactNode;
    title: string;
  }) => (
    <div aria-label={title} role="dialog">
      {children}
    </div>
  );
  Dialog.Content = ({ children }: { children: React.ReactNode }) => (
    <div>{children}</div>
  );
  Dialog.Footer = ({ children }: { children: React.ReactNode }) => (
    <footer>{children}</footer>
  );

  const Menu = ({ children, onAction }: Record<string, unknown>) => (
    <MenuContext.Provider value={onAction as (id: string) => void}>
      <div>{children as React.ReactNode}</div>
    </MenuContext.Provider>
  );
  const MenuItem = ({ id, label, isDisabled }: Record<string, unknown>) => {
    const onAction = React.useContext(MenuContext);

    return (
      <button
        data-testid={`menu-item-${id}`}
        disabled={Boolean(isDisabled)}
        onClick={() => onAction?.(String(id))}>
        {label as string}
      </button>
    );
  };

  return {
    Avatar: ({ initials, size }: { initials: string; size: string }) => (
      <span data-avatar-size={size}>{initials}</span>
    ),
    Badge: ({
      children,
      className,
      color,
      size,
    }: {
      children: React.ReactNode;
      className?: string;
      color?: string;
      size?: string;
    }) => (
      <span
        className={className}
        data-badge-color={color}
        data-badge-size={size}>
        {children}
      </span>
    ),
    Box,
    Breadcrumbs: ({ items }: { items: Array<{ label: string }> }) => (
      <nav>{items.map(({ label }) => label).join(' / ')}</nav>
    ),
    Button,
    ButtonUtility,
    PageLayout: Object.assign(
      ({
        children,
        'data-testid': dataTestId,
      }: {
        children?: React.ReactNode;
        'data-testid'?: string;
      }) => <div data-testid={dataTestId}>{children}</div>,
      {
        PageHeader: ({
          title,
          subtitle,
          actions,
          variant,
          'data-testid': dataTestId,
        }: {
          title?: React.ReactNode;
          subtitle?: React.ReactNode;
          actions?: React.ReactNode;
          variant?: string;
          'data-testid'?: string;
        }) => (
          <div data-testid={dataTestId} data-variant={variant}>
            <h1>{title}</h1>
            <div>{subtitle}</div>
            <div>{actions}</div>
          </div>
        ),
        Content: ({ children }: { children?: React.ReactNode }) => (
          <div>{children}</div>
        ),
      }
    ),
    ButtonGroup: ({
      children,
      onSelectionChange,
      ...props
    }: Record<string, unknown>) => (
      <ButtonGroupContext.Provider
        value={onSelectionChange as (selection: Set<string>) => void}>
        <div {...props} role="group">
          {children as React.ReactNode}
        </div>
      </ButtonGroupContext.Provider>
    ),
    ButtonGroupItem: ({ id, ...props }: Record<string, unknown>) => {
      const onSelectionChange = React.useContext(ButtonGroupContext);

      return (
        <button {...props} onClick={() => onSelectionChange?.(new Set([id]))} />
      );
    },
    Card,
    Checkbox: ({
      'aria-label': ariaLabel,
      'data-testid': dataTestId,
      isDisabled,
      isSelected,
      onChange,
    }: Record<string, unknown>) => (
      <button
        aria-checked={Boolean(isSelected)}
        aria-label={ariaLabel as string}
        data-testid={dataTestId as string}
        disabled={Boolean(isDisabled)}
        role="checkbox"
        onClick={() =>
          (onChange as ((selected: boolean) => void) | undefined)?.(!isSelected)
        }
      />
    ),
    Dialog,
    Dropdown: {
      Root: ({ children }: { children: React.ReactNode }) => (
        <div>{children}</div>
      ),
      DotsButton: (props: React.ButtonHTMLAttributes<HTMLButtonElement>) => (
        <button {...props} />
      ),
      Popover: ({ children }: { children: React.ReactNode }) => (
        <div>{children}</div>
      ),
      Menu,
      Item: MenuItem,
    },
    EmptyPlaceholder: ({
      title,
      description,
    }: {
      title: string;
      description: string;
    }) => (
      <div data-testid="metric-empty-placeholder">
        <h2>{title}</h2>
        <p>{description}</p>
      </div>
    ),
    Input: ({
      onChange,
      ...props
    }: React.InputHTMLAttributes<HTMLInputElement>) => (
      <input aria-label="Search" {...props} onChange={onChange} />
    ),
    Modal: ({ children }: { children: React.ReactNode }) => <>{children}</>,
    ModalOverlay: ({
      children,
      isOpen,
    }: {
      children: React.ReactNode;
      isOpen: boolean;
    }) => (isOpen ? <>{children}</> : null),
    Skeleton: () => <div data-testid="skeleton" />,
    Dot: () => <span data-testid="dot" />,
    Divider: () => <div role="separator" />,
    Table,
    FeaturedIcon: ({
      children,
      'data-testid': dataTestId,
    }: {
      children: React.ReactNode;
      'data-testid'?: string;
    }) => <span data-testid={dataTestId}>{children}</span>,
    Typography: ({
      as: Component = 'span',
      children,
      size,
      weight,
      ...props
    }: {
      as?: React.ElementType;
      children: React.ReactNode;
      size?: string;
      weight?: string;
    } & React.HTMLAttributes<HTMLElement>) => (
      <Component data-size={size} data-weight={weight} {...props}>
        {children}
      </Component>
    ),
  };
});

jest.mock('../../../components/Explore/ExploreQuickFilters', () => ({
  __esModule: true,
  default: ({
    additionalActions,
    fields,
    onFieldValueSelect,
  }: {
    additionalActions?: ReactNode;
    fields: Array<{ key: string; label: string }>;
    onFieldValueSelect: (field: unknown) => void;
  }) => (
    <>
      {fields.map((field) => (
        <button
          data-testid={`quick-filter-${field.key}`}
          key={field.key}
          onClick={() =>
            onFieldValueSelect({
              ...field,
              value: [{ key: 'Tier.Tier1', label: 'Tier.Tier1' }],
            })
          }>
          {field.label}
        </button>
      ))}
      {additionalActions}
    </>
  ),
}));

jest.mock('react-router-dom', () => ({
  ...jest.requireActual('react-router-dom'),
  useNavigate: () => mockNavigate,
  useSearchParams: () => [new URLSearchParams(), jest.fn()],
}));

jest.mock('../../../context/PermissionProvider/PermissionProvider', () => ({
  usePermissionProvider: () => ({
    getResourcePermission: mockGetResourcePermission,
  }),
}));

jest.mock('../../../hooks/useMetricHierarchy');
const mockIsAiMode = jest.fn().mockReturnValue(false);
jest.mock('../../../hooks/useAppMode', () => ({
  useIsAiMode: () => mockIsAiMode(),
}));
jest.mock('../../../components/Metric/AddMetric/useMetricCreateDrawer', () => ({
  useMetricCreateDrawer: () => ({
    formDrawer: null,
    openDrawer: jest.fn(),
    closeDrawer: jest.fn(),
  }),
}));
jest.mock('../../../rest/searchAPI');
jest.mock('../../../rest/metricsAPI', () => ({
  deleteMetricAsync: jest.fn(),
  exportMetricDetailsInCSV: jest.fn(),
  getMetricObservabilitySummaries: jest.fn(),
  getMetricParentIds: jest.fn(),
}));
jest.mock('../../../utils/ToastUtils', () => ({
  showErrorToast: (...args: unknown[]) => mockShowErrorToast(...args),
  showSuccessToast: (...args: unknown[]) => mockShowSuccessToast(...args),
}));
jest.mock('../../../hoc/LimitWrapper', () => ({
  __esModule: true,
  default: ({ children }: { children: React.ReactNode }) => <>{children}</>,
}));
jest.mock(
  '../../../components/Metric/MetricListHealth/MetricListHealth',
  () => ({
    __esModule: true,
    default: ({
      metricId,
      healthState,
    }: {
      metricId: string;
      healthState?: { observability?: { health: string } };
    }) => (
      <span data-testid={`metric-health-${metricId}`}>
        {healthState?.observability?.health}
      </span>
    ),
  })
);

const mockUseMetricHierarchy = useMetricHierarchy as jest.Mock;
const mockSearchQuery = searchQuery as jest.Mock;
const mockDeleteMetric = deleteMetricAsync as jest.Mock;
const mockExportMetrics = exportMetricDetailsInCSV as jest.Mock;
const mockGetMetricObservabilitySummaries =
  getMetricObservabilitySummaries as jest.Mock;

const rootMetric: Metric = {
  id: 'metric-1',
  name: 'net_sales',
  fullyQualifiedName: 'net_sales',
  description: 'Net sales after returns',
  childrenCount: 2,
  entityStatus: EntityStatus.Approved,
  owners: [{ id: 'owner-1', name: 'alice', type: 'user' }],
};

const hierarchyActions = {
  toggleExpand: jest.fn(),
  toggleGroup: jest.fn(),
  loadMoreChildren: jest.fn(),
  loadMoreGroupMembers: jest.fn(),
  expandAll: jest.fn(),
  collapseAll: jest.fn(),
  reset: jest.fn(),
  refetch: jest.fn(),
};

const setHierarchy = ({
  rows = [rootMetric],
  total = rows.length,
  topLevelNodes = [{ row: rootMetric }],
  error,
  isPending = false,
  collapsedGroupIds = [],
}: {
  rows?: unknown[];
  total?: number;
  topLevelNodes?: unknown[];
  error?: Error;
  isPending?: boolean;
  collapsedGroupIds?: string[];
} = {}) => {
  mockUseMetricHierarchy.mockImplementation(() => ({
    topLevelNodes,
    buildRows: () => rows,
    paging: { total, offset: 0, limit: PAGE_SIZE_BASE },
    isPending,
    isFetching: isPending,
    error,
    expandedRowKeys: [],
    collapsedGroupIds,
    loadingParentIds: [],
    loadingGroupIds: [],
    ...hierarchyActions,
  }));
};

const buildSearchResponse = (metrics: Metric[], total = metrics.length) => ({
  hits: {
    hits: metrics.map((metric) => ({ _source: metric })),
    total: { value: total },
  },
});

jest.mock('../../../utils/ownerUtils', () => ({
  getOwnerPath: ({ name }: { name?: string }) => `/users/${name}`,
}));

let mockAsyncDeleteJob: { jobId?: string; status?: string } | undefined;

jest.mock('../../../context/AsyncDeleteProvider/AsyncDeleteProvider', () => ({
  useAsyncDeleteProvider: () => ({ asyncDeleteJob: mockAsyncDeleteJob }),
}));

const renderPage = () => {
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false, gcTime: 0 } },
  });
  const buildUi = () => (
    <QueryClientProvider client={client}>
      <MemoryRouter>
        <MetricListPage />
      </MemoryRouter>
    </QueryClientProvider>
  );
  const result = render(buildUi());

  return { ...result, rerender: () => result.rerender(buildUi()) };
};

describe('MetricListPage', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    localStorage.clear();
    // The Customize menu saves its choice per user.
    useApplicationStore.setState({ currentUser: { name: 'alice' } as User });
    usePersistentStorage.setState({ preferences: {} });
    window.matchMedia = jest.fn().mockReturnValue({ matches: false });
    mockGetResourcePermission.mockResolvedValue({
      ViewAll: true,
      ViewBasic: true,
      Create: true,
      Delete: true,
      EditAll: true,
    });
    mockSearchQuery.mockResolvedValue(buildSearchResponse([]));
    mockDeleteMetric.mockResolvedValue({});
    mockExportMetrics.mockResolvedValue({});
    mockGetMetricObservabilitySummaries.mockResolvedValue([
      { metric: { id: 'metric-1', type: 'metric' }, health: 'Healthy' },
    ]);
    setHierarchy();
  });

  it('renders the accessible core table with hierarchy, status, health, and no excluded content', async () => {
    renderPage();

    expect(
      await screen.findByRole('table', { name: 'label.metric-plural' })
    ).toBeInTheDocument();
    expect(screen.getByText('net_sales')).toBeInTheDocument();
    expect(
      await screen.findByText('Healthy', {
        selector: '[data-testid="metric-health-metric-1"]',
      })
    ).toBeInTheDocument();
    expect(mockGetMetricObservabilitySummaries).toHaveBeenCalledTimes(1);
    expect(mockGetMetricObservabilitySummaries).toHaveBeenCalledWith([
      'metric-1',
    ]);
    expect(
      screen.getByRole('status', { name: 'label.approved' })
    ).toBeInTheDocument();
    expect(
      screen.getByRole('columnheader', { name: 'label.metric' })
    ).toBeInTheDocument();
    expect(
      screen.getByRole('columnheader', {
        name: 'label.glossary-term-plural',
      })
    ).toBeInTheDocument();
    // Owners render through ProfilePicture, which shows the first letter like the entity header.
    expect(document.querySelector('[data-avatar-size="xs"]')).toHaveTextContent(
      /^A$/
    );
    expect(screen.getByTestId('metric-icon-metric-1')).toBeInTheDocument();
    expect(screen.queryByText(/preview/i)).not.toBeInTheDocument();
    expect(screen.queryByText(/value trend/i)).not.toBeInTheDocument();
    expect(
      screen.getByRole('heading', { level: 1, name: 'label.metric-plural' })
    ).toBeInTheDocument();
  });

  it('renders metric type colors and uppercase mono granularity consistently', async () => {
    const styledMetric = {
      ...rootMetric,
      childrenCount: 0,
      granularity: MetricGranularity.Day,
      metricType: MetricType.Sum,
    };
    setHierarchy({
      rows: [styledMetric],
      topLevelNodes: [{ row: styledMetric }],
    });

    renderPage();

    expect(await screen.findByText('label.sum')).toHaveAttribute(
      'data-badge-color',
      'blue'
    );
    expect(screen.getByText('label.sum')).toHaveAttribute(
      'data-badge-size',
      'xs'
    );
    expect(screen.getByText('label.sum')).toHaveClass(
      'tw:font-mono',
      'tw:uppercase',
      'tw:tracking-wide'
    );
    expect(screen.getByText('label.day')).toHaveClass(
      'tw:font-mono',
      'tw:uppercase',
      'tw:tracking-wide'
    );
    expect(screen.getByText('label.day')).toHaveAttribute(
      'data-size',
      'text-xs'
    );
    expect(screen.getByText('label.day')).toHaveAttribute(
      'data-weight',
      'semibold'
    );
  });

  it.each([
    [true, 'gradient'],
    [false, 'flat'],
  ])(
    'uses the gradient header only in AI mode (AI mode: %s)',
    async (isAiMode, variant) => {
      mockIsAiMode.mockReturnValue(isAiMode);
      renderPage();

      expect(await screen.findByTestId('metric-list-header')).toHaveAttribute(
        'data-variant',
        variant
      );

      mockIsAiMode.mockReturnValue(false);
    }
  );

  it('matches the prototype page heading and single-line toolbar structure', async () => {
    renderPage();

    expect(
      await screen.findByRole('heading', {
        level: 1,
        name: 'label.metric-plural',
      })
    ).toBeInTheDocument();

    expect(screen.queryByRole('navigation')).not.toBeInTheDocument();
    expect(await screen.findByTestId('metric-search')).toHaveClass(
      'tw:sm:max-w-84'
    );
    expect(screen.getByTestId('metric-list-toolbar')).toHaveClass(
      'tw:sm:flex-row'
    );
  });

  it('navigates through the metric row action while keeping checkbox selection separate', async () => {
    renderPage();

    expect(
      await screen.findByRole('link', { name: 'net_sales' })
    ).toHaveAttribute('href', '/metric/net_sales');

    fireEvent.click(screen.getByTestId('open-metric-1'));

    expect(mockNavigate).toHaveBeenCalledWith('/metric/net_sales');

    mockNavigate.mockClear();
    fireEvent.click(screen.getByTestId('select-metric-1'));

    expect(screen.getByText(/1 label.selected-lowercase/)).toBeInTheDocument();
    expect(mockNavigate).not.toHaveBeenCalled();
  });

  it('shows loading, empty, no-permission, and retryable error states', async () => {
    let resolvePermission: (value: unknown) => void = (_value) => undefined;
    mockGetResourcePermission.mockReturnValueOnce(
      new Promise((resolve) => {
        resolvePermission = resolve;
      })
    );
    const first = renderPage();

    expect(screen.getByTestId('metric-list-loading')).toBeInTheDocument();

    resolvePermission({ ViewAll: true, Create: true });
    await screen.findByText('net_sales');
    first.unmount();

    setHierarchy({ rows: [], total: 0, topLevelNodes: [] });
    const empty = renderPage();

    expect(
      await screen.findByTestId('metric-empty-placeholder')
    ).toHaveTextContent('message.metric-empty-state-title');

    empty.unmount();

    mockGetResourcePermission.mockResolvedValueOnce({});
    const denied = renderPage();

    expect(
      await screen.findByText('message.no-permission-to-view')
    ).toBeInTheDocument();

    denied.unmount();

    mockGetResourcePermission.mockRejectedValue(new Error('permission boom'));
    renderPage();

    expect(await screen.findByRole('alert')).toBeInTheDocument();

    const callsBeforeRetry = mockGetResourcePermission.mock.calls.length;
    fireEvent.click(screen.getByRole('button', { name: 'label.try-again' }));
    await waitFor(() =>
      expect(mockGetResourcePermission).toHaveBeenCalledTimes(
        callsBeforeRetry + 1
      )
    );

    expect(mockShowErrorToast).toHaveBeenCalled();
  });

  it('switches and persists card/table mode and defaults narrow screens to cards', async () => {
    const first = renderPage();
    await screen.findByRole('table');
    fireEvent.click(screen.getByTestId('metric-card-view-button'));

    expect(await screen.findByTestId('metric-card-view')).toBeInTheDocument();
    expect(localStorage.getItem('metricsList.viewMode.v1')).toBe('card');

    first.unmount();

    const persisted = renderPage();

    expect(await screen.findByTestId('metric-card-view')).toBeInTheDocument();

    persisted.unmount();

    localStorage.clear();
    window.matchMedia = jest.fn().mockReturnValue({ matches: true });
    renderPage();

    expect(await screen.findByTestId('metric-card-view')).toBeInTheDocument();
  });

  it('preserves hierarchy indentation in card view', async () => {
    const child = {
      id: 'child-1',
      name: 'net_sales_emea',
      fullyQualifiedName: 'net_sales.net_sales_emea',
    };
    const parent = { ...rootMetric, children: [child] };
    setHierarchy({
      rows: [parent],
      topLevelNodes: [{ row: parent }],
    });
    renderPage();

    await screen.findByRole('table');
    fireEvent.click(screen.getByTestId('metric-card-view-button'));

    const childCard = await screen.findByTestId('metric-card-child-1');
    const childLink = within(childCard).getByRole('link', {
      name: 'net_sales_emea',
    });

    expect(childLink.closest('[data-metric-fqn]')).toHaveClass('tw:pl-4');
  });

  it('selects metrics from card view so bulk actions stay reachable on narrow screens', async () => {
    renderPage();

    await screen.findByRole('table');
    fireEvent.click(screen.getByTestId('metric-card-view-button'));
    await screen.findByTestId('metric-card-view');

    const checkbox = screen.getByTestId('select-metric-card-metric-1');

    expect(checkbox).toHaveAttribute('aria-checked', 'false');

    fireEvent.click(checkbox);

    expect(await screen.findByTestId('bulk-edit-metric')).toBeInTheDocument();
    expect(screen.getByTestId('clear-metric-selection')).toBeInTheDocument();
    expect(screen.getByTestId('select-metric-card-metric-1')).toHaveAttribute(
      'aria-checked',
      'true'
    );
  });

  it('marks an expanded empty group as empty so the next metric is not read as a member', async () => {
    const emptyGroupRow = {
      id: 'group:group-empty',
      isGroupRow: true,
      group: { id: 'group-empty', name: 'empty_group' },
      memberCount: 0,
    };
    mockUseMetricHierarchy.mockReturnValue({
      topLevelNodes: [
        { row: emptyGroupRow, groupId: 'group-empty', members: [] },
        { row: rootMetric },
      ],
      buildRows: () => [emptyGroupRow, rootMetric],
      paging: { total: 1, offset: 0, limit: 20 },
      isPending: false,
      isFetching: false,
      expandedRowKeys: [],
      collapsedGroupIds: [],
      loadingParentIds: [],
      loadingGroupIds: [],
      ...hierarchyActions,
    });
    renderPage();

    expect(
      await screen.findByTestId('metric-group-empty-empty_group')
    ).toHaveTextContent('label.no-entity-found');
  });

  it('keeps group context when hierarchy search matches a group or descendant', async () => {
    const groupRow = {
      id: 'group:group-1',
      isGroupRow: true,
      group: {
        id: 'group-1',
        name: 'profitability',
        displayName: 'Profitability',
      },
      memberCount: 1,
    };
    const descendant = {
      id: 'child-1',
      name: 'net_sales_emea',
      fullyQualifiedName: 'net_sales.net_sales_emea',
      parent: { id: 'metric-1', type: 'metric' },
      metricGroup: { id: 'group-1', type: 'metricGroup' },
    };
    mockUseMetricHierarchy.mockImplementation(
      ({ query }: { query?: string }) => {
        const isMatchingHierarchy = Boolean(query);
        const topLevelNodes = isMatchingHierarchy
          ? [{ row: groupRow, groupId: 'group-1', members: [descendant] }]
          : [{ row: rootMetric }];

        return {
          topLevelNodes,
          buildRows: () =>
            isMatchingHierarchy ? [groupRow, descendant] : [rootMetric],
          paging: { total: 1, offset: 0, limit: 20 },
          isPending: false,
          isFetching: false,
          expandedRowKeys: [],
          collapsedGroupIds: [],
          loadingParentIds: [],
          loadingGroupIds: [],
          ...hierarchyActions,
        };
      }
    );
    renderPage();
    const input = await screen.findByTestId('metric-search');
    fireEvent.change(input, { target: { value: 'profitability' } });

    expect(
      await screen.findByText('net_sales_emea', {}, { timeout: 2000 })
    ).toBeInTheDocument();
    expect(
      screen.getByTestId('metric-group-profitability')
    ).toBeInTheDocument();
    expect(mockUseMetricHierarchy).toHaveBeenLastCalledWith(
      expect.objectContaining({
        enabled: true,
        page: 1,
        query: 'profitability',
      })
    );

    fireEvent.change(input, { target: { value: 'emea' } });

    await waitFor(() =>
      expect(mockUseMetricHierarchy).toHaveBeenLastCalledWith(
        expect.objectContaining({ query: 'emea' })
      )
    );

    expect(mockSearchQuery).not.toHaveBeenCalled();
  });

  it('offers and applies every metric status through server-side filtering', async () => {
    mockSearchQuery.mockResolvedValue(
      buildSearchResponse([
        {
          id: 'rejected-1',
          name: 'rejected_metric',
          fullyQualifiedName: 'rejected_metric',
          entityStatus: EntityStatus.Rejected,
        },
      ])
    );
    renderPage();
    await screen.findByText('net_sales');

    for (const status of Object.values(EntityStatus).filter(
      (stage) => !['Superseded', 'Invalidated'].includes(stage)
    )) {
      expect(screen.getByTestId(`menu-item-${status}`)).toBeInTheDocument();
    }

    expect(
      screen.queryByTestId('menu-item-Superseded')
    ).not.toBeInTheDocument();
    expect(
      screen.queryByTestId('menu-item-Invalidated')
    ).not.toBeInTheDocument();

    fireEvent.click(screen.getByTestId(`menu-item-${EntityStatus.Rejected}`));

    expect(await screen.findByText('rejected_metric')).toBeInTheDocument();
    expect(mockSearchQuery).toHaveBeenLastCalledWith(
      expect.objectContaining({
        queryFilter: getTermQuery({ entityStatus: EntityStatus.Rejected }),
      })
    );
  });

  it('filters through the quick filters in the flat view and lists the applied filter', async () => {
    mockSearchQuery.mockResolvedValue(
      buildSearchResponse([
        {
          id: 'tier-1',
          name: 'tier_metric',
          fullyQualifiedName: 'tier_metric',
        },
      ])
    );
    renderPage();
    await screen.findByText('net_sales');

    expect(screen.getByTestId('bulk-edit-metric')).toBeInTheDocument();

    fireEvent.click(screen.getByTestId('quick-filter-tier.tagFQN'));

    expect(await screen.findByText('tier_metric')).toBeInTheDocument();
    expect(mockSearchQuery).toHaveBeenLastCalledWith(
      expect.objectContaining({
        queryFilter: {
          query: {
            bool: { must: [{ term: { 'tier.tagFQN': 'Tier.Tier1' } }] },
          },
        },
      })
    );
    expect(screen.getByTestId('filter-chip-tier.tagFQN')).toBeInTheDocument();
    expect(screen.queryByTestId('bulk-edit-metric')).not.toBeInTheDocument();

    fireEvent.click(screen.getByTestId(`menu-item-${EntityStatus.Rejected}`));

    await waitFor(() =>
      expect(mockSearchQuery).toHaveBeenLastCalledWith(
        expect.objectContaining({
          queryFilter: {
            query: {
              bool: {
                must: [
                  { term: { entityStatus: EntityStatus.Rejected } },
                  { term: { 'tier.tagFQN': 'Tier.Tier1' } },
                ],
              },
            },
          },
        })
      )
    );
  });

  it('renders full-width group banners, variant controls, and group paging', async () => {
    const groupRow = {
      id: 'group:group-1',
      isGroupRow: true,
      group: {
        id: 'group-1',
        name: 'profitability',
        displayName: 'Profitability',
        description: 'Margin, profit, and revenue-quality metrics',
      },
      memberCount: 3,
    };
    const groupedMetric = {
      ...rootMetric,
      metricGroup: { id: 'group-1', type: 'metricGroup' },
    };
    const loadMoreRow = {
      id: 'load-more:group:group-1',
      isLoadMoreRow: true,
      scope: 'group',
      parentId: 'group-1',
      parentFqn: '',
      remaining: 2,
    };
    setHierarchy({
      rows: [groupRow, groupedMetric, loadMoreRow],
      total: 1,
      topLevelNodes: [
        { row: groupRow, groupId: 'group-1', members: [groupedMetric] },
      ],
    });
    renderPage();

    const groupToggle = await screen.findByTestId('metric-group-profitability');
    const groupRowElement = groupToggle.closest('tr');
    const groupCell = groupToggle.closest('td');

    expect(groupRowElement).toHaveAttribute('data-row-key', 'group:group-1');
    expect(groupRowElement?.querySelectorAll('td')).toHaveLength(1);
    expect(groupCell).toHaveAttribute('colspan', '7');
    expect(groupCell).toHaveTextContent(
      'Margin, profit, and revenue-quality metrics'
    );
    expect(
      screen.queryByTestId('select-group:group-1')
    ).not.toBeInTheDocument();

    fireEvent.click(groupToggle);

    expect(hierarchyActions.toggleGroup).toHaveBeenCalledWith('group:group-1');

    fireEvent.click(screen.getByTestId('expand-metric-1'));

    expect(hierarchyActions.toggleExpand).toHaveBeenCalledWith(
      true,
      groupedMetric
    );

    fireEvent.click(screen.getByTestId('load-more-group-group-1'));

    expect(hierarchyActions.loadMoreGroupMembers).toHaveBeenCalledWith(
      'group-1'
    );

    expect(
      screen.queryByTestId('add-variant-metric-1')
    ).not.toBeInTheDocument();
  });

  it('expands group banners once per page scope without expanding metric variants or overriding collapse', async () => {
    const groupRow = {
      id: 'group:group-1',
      isGroupRow: true,
      group: {
        id: 'group-1',
        name: 'profitability',
        displayName: 'Profitability',
      },
      memberCount: 1,
    };
    const groupedMetric = {
      ...rootMetric,
      metricGroup: { id: 'group-1', type: 'metricGroup' },
    };
    setHierarchy({
      rows: [groupRow, groupedMetric],
      total: 1,
      topLevelNodes: [
        { row: groupRow, groupId: 'group-1', members: [groupedMetric] },
      ],
    });
    const { rerender } = renderPage();

    await waitFor(() =>
      expect(hierarchyActions.expandAll).toHaveBeenCalledTimes(1)
    );

    const cardViewButton = await screen.findByTestId('metric-card-view-button');

    expect(hierarchyActions.toggleExpand).not.toHaveBeenCalled();
    expect(screen.getByTestId('expand-metric-1')).toHaveAttribute(
      'aria-expanded',
      'false'
    );

    fireEvent.click(screen.getByTestId('metric-group-profitability'));

    expect(hierarchyActions.toggleGroup).toHaveBeenCalledWith('group:group-1');

    setHierarchy({
      collapsedGroupIds: ['group:group-1'],
      rows: [groupRow],
      total: 1,
      topLevelNodes: [
        { row: groupRow, groupId: 'group-1', members: [groupedMetric] },
      ],
    });
    rerender();

    expect(hierarchyActions.expandAll).toHaveBeenCalledTimes(1);
    expect(screen.getByTestId('metric-group-profitability')).toHaveAttribute(
      'aria-expanded',
      'false'
    );

    // Card view pages at a different size, and useMetricHierarchy clears expansion when the size
    // changes, so the default expansion is applied again for the new scope.
    fireEvent.click(cardViewButton);

    await waitFor(() =>
      expect(hierarchyActions.expandAll).toHaveBeenCalledTimes(2)
    );
  });

  it('does not mount health queries for roots hidden inside collapsed groups', async () => {
    const groupRow = {
      id: 'group:group-1',
      isGroupRow: true,
      group: {
        id: 'group-1',
        name: 'profitability',
        displayName: 'Profitability',
      },
      memberCount: 1,
    };
    setHierarchy({
      collapsedGroupIds: [groupRow.id],
      rows: [groupRow],
      total: 1,
      topLevelNodes: [{ row: groupRow, groupId: 'group-1' }],
    });

    renderPage();

    expect(
      await screen.findByTestId('metric-group-profitability')
    ).toHaveAttribute('aria-expanded', 'false');
    expect(
      screen.queryByTestId('metric-health-metric-1')
    ).not.toBeInTheDocument();
  });

  it('hides a column from the TableV2 customize menu in the metrics toolbar', async () => {
    renderPage();
    await screen.findByText('net_sales');

    expect(
      within(screen.getByTestId('metric-list-toolbar')).getByTestId(
        'column-dropdown'
      )
    ).toBeInTheDocument();
    expect(
      screen.getByRole('columnheader', { name: 'label.health' })
    ).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'label.health' }));

    expect(
      screen.queryByRole('columnheader', { name: 'label.health' })
    ).not.toBeInTheDocument();
    expect(
      screen.queryByTestId('metric-health-metric-1')
    ).not.toBeInTheDocument();
  });

  it('uses normal top-level pagination and keeps selection between pages', async () => {
    const pageTwoMetric = {
      id: 'metric-2',
      name: 'gross_margin',
      fullyQualifiedName: 'gross_margin',
    };
    setHierarchy({ total: 41 });
    renderPage();
    fireEvent.click(await screen.findByTestId('select-metric-1'));

    expect(screen.getByText(/1 label.selected-lowercase/)).toBeInTheDocument();

    setHierarchy({
      rows: [pageTwoMetric],
      topLevelNodes: [{ row: pageTwoMetric }],
      total: 41,
    });
    fireEvent.click(screen.getByTestId('metric-page-next'));

    await waitFor(() =>
      expect(mockUseMetricHierarchy).toHaveBeenLastCalledWith(
        expect.objectContaining({
          page: 2,
          pageSize: PAGE_SIZE_BASE,
          query: '',
        })
      )
    );

    expect(await screen.findByTestId('select-metric-2')).toBeInTheDocument();
    expect(screen.getByText(/1 label.selected-lowercase/)).toBeInTheDocument();

    fireEvent.click(screen.getByTestId('select-metric-2'));

    expect(screen.getByText(/2 label.selected-lowercase/)).toBeInTheDocument();

    (getMetricParentIds as jest.Mock).mockResolvedValueOnce(new Map());
    fireEvent.click(screen.getByTestId('bulk-delete-metric'));

    expect(screen.getAllByText(/2 label.selected-lowercase/)).toHaveLength(2);

    fireEvent.click(screen.getByTestId('confirm-button'));

    await waitFor(() => expect(hierarchyActions.reset).toHaveBeenCalled());

    expect(getMetricParentIds).toHaveBeenCalledWith(['metric-1']);
    expect(mockDeleteMetric).toHaveBeenCalledTimes(2);
    expect(mockDeleteMetric).toHaveBeenCalledWith('metric-1', true);
    expect(mockDeleteMetric).toHaveBeenCalledWith('metric-2', true);
  });

  it.each([
    ['table', 'select-metric-1'],
    ['card', 'select-metric-card-metric-1'],
  ])(
    'does not let stale rows be ticked in %s view while a filtered search is still loading',
    async (viewMode, checkboxTestId) => {
      mockSearchQuery.mockResolvedValue(buildSearchResponse([rootMetric]));
      renderPage();
      await screen.findByText('net_sales');
      if (viewMode === 'card') {
        fireEvent.click(screen.getByTestId('metric-card-view-button'));
      }
      fireEvent.click(screen.getByTestId(`menu-item-${EntityStatus.Rejected}`));

      expect(await screen.findByTestId(checkboxTestId)).toBeEnabled();

      mockSearchQuery.mockReturnValue(new Promise(() => undefined));
      fireEvent.change(screen.getByTestId('metric-search'), {
        target: { value: 'sales' },
      });

      await waitFor(() =>
        expect(mockSearchQuery).toHaveBeenLastCalledWith(
          expect.objectContaining({ query: 'sales' })
        )
      );

      expect(await screen.findByTestId(checkboxTestId)).toBeDisabled();
    }
  );

  it('keeps hidden child selections when their group is collapsed', async () => {
    const groupRow = {
      id: 'group:group-1',
      isGroupRow: true,
      group: { id: 'group-1', name: 'profitability' },
      memberCount: 2,
    };
    const child = {
      id: 'child-1',
      name: 'emea_margin',
      fullyQualifiedName: 'emea_margin',
    };
    const parent = {
      ...rootMetric,
      metricGroup: { id: 'group-1', type: 'metricGroup' },
      children: [child],
    };
    setHierarchy({
      rows: [groupRow, parent],
      total: 1,
      topLevelNodes: [{ row: groupRow, groupId: 'group-1', members: [parent] }],
    });
    renderPage();

    fireEvent.click(await screen.findByTestId('select-child-1'));

    expect(screen.getByText(/1 label.selected-lowercase/)).toBeInTheDocument();

    setHierarchy({
      rows: [groupRow],
      total: 1,
      topLevelNodes: [{ row: groupRow, groupId: 'group-1', members: [] }],
      collapsedGroupIds: ['group:group-1'],
    });
    fireEvent.click(screen.getByTestId('metric-card-view-button'));

    await waitFor(() =>
      expect(mockUseMetricHierarchy).toHaveBeenLastCalledWith(
        expect.objectContaining({ page: 1 })
      )
    );

    expect(screen.getByText(/1 label.selected-lowercase/)).toBeInTheDocument();
    expect(screen.getByTestId('bulk-delete-metric')).toBeInTheDocument();
  });

  it('passes filtered and selected scopes to bulk edit', async () => {
    const filtered = renderPage();
    const input = await screen.findByTestId('metric-search');
    fireEvent.change(input, { target: { value: 'sales' } });
    fireEvent.click(screen.getByTestId('bulk-edit-metric'));

    expect(mockNavigate).toHaveBeenLastCalledWith(
      getEntityBulkEditPath(EntityType.METRIC, '*'),
      {
        state: {
          metricBulkEditScope: {
            mode: 'filtered',
            filters: { searchText: 'sales', statusFilter: undefined },
          },
        },
      }
    );

    filtered.unmount();

    renderPage();
    fireEvent.click(await screen.findByTestId('select-metric-1'));
    fireEvent.click(screen.getByTestId('bulk-edit-metric'));

    expect(mockNavigate).toHaveBeenLastCalledWith(
      getEntityBulkEditPath(EntityType.METRIC, '*'),
      expect.objectContaining({
        state: expect.objectContaining({
          metricBulkEditScope: expect.objectContaining({
            mode: 'selected',
            metricIds: ['metric-1'],
            metricNames: ['net_sales'],
          }),
        }),
      })
    );
  });

  it('confirms bulk deletion, refreshes hierarchy, and exposes mutation progress', async () => {
    let resolveDelete: () => void = () => undefined;
    mockDeleteMetric.mockReturnValueOnce(
      new Promise<void>((resolve) => {
        resolveDelete = resolve;
      })
    );
    renderPage();
    fireEvent.click(await screen.findByTestId('select-metric-1'));
    fireEvent.click(screen.getByTestId('bulk-delete-metric'));
    fireEvent.click(screen.getByTestId('confirm-button'));

    expect(screen.getByTestId('confirm-button')).toBeDisabled();
    expect(mockDeleteMetric).toHaveBeenCalledWith('metric-1', true);

    resolveDelete();
    await waitFor(() => expect(hierarchyActions.reset).toHaveBeenCalled());

    expect(mockShowSuccessToast).toHaveBeenCalled();
  });

  it('skips a selected variant whose parent is also selected, since the recursive delete covers it', async () => {
    const child = {
      id: 'child-1',
      name: 'net_sales_emea',
      fullyQualifiedName: 'net_sales.net_sales_emea',
    };
    const parent = { ...rootMetric, children: [child] };
    setHierarchy({ rows: [parent], topLevelNodes: [{ row: parent }] });
    renderPage();

    fireEvent.click(await screen.findByTestId('select-child-1'));
    fireEvent.click(screen.getByTestId('select-metric-1'));
    fireEvent.click(screen.getByTestId('bulk-delete-metric'));
    fireEvent.click(screen.getByTestId('confirm-button'));

    await waitFor(() => expect(hierarchyActions.reset).toHaveBeenCalled());

    expect(mockDeleteMetric).toHaveBeenCalledTimes(1);
    expect(mockDeleteMetric).toHaveBeenCalledWith('metric-1', true);
  });

  it('looks up a parent that is not on the page before skipping its selected descendant', async () => {
    const grandchild = {
      id: 'grandchild-1',
      name: 'net_sales_emea_uk',
      fullyQualifiedName: 'net_sales_emea_uk',
      parent: { id: 'hidden-parent', type: 'metric' },
    };
    setHierarchy({
      rows: [rootMetric, grandchild],
      topLevelNodes: [{ row: rootMetric }, { row: grandchild }],
    });
    (getMetricParentIds as jest.Mock).mockResolvedValueOnce(
      new Map([['hidden-parent', 'metric-1']])
    );
    renderPage();

    fireEvent.click(await screen.findByTestId('select-grandchild-1'));
    fireEvent.click(screen.getByTestId('select-metric-1'));
    fireEvent.click(screen.getByTestId('bulk-delete-metric'));
    fireEvent.click(screen.getByTestId('confirm-button'));

    await waitFor(() => expect(hierarchyActions.reset).toHaveBeenCalled());

    expect(getMetricParentIds).toHaveBeenCalledWith(['hidden-parent']);
    expect(mockDeleteMetric).toHaveBeenCalledTimes(1);
    expect(mockDeleteMetric).toHaveBeenCalledWith('metric-1', true);
  });

  it('refreshes the list when its own delete job completes, not for jobs started elsewhere', async () => {
    mockAsyncDeleteJob = undefined;
    mockDeleteMetric.mockResolvedValueOnce({ jobId: 'job-1', message: '' });
    const { rerender } = renderPage();
    fireEvent.click(await screen.findByTestId('select-metric-1'));
    fireEvent.click(screen.getByTestId('bulk-delete-metric'));
    fireEvent.click(screen.getByTestId('confirm-button'));
    await waitFor(() =>
      expect(hierarchyActions.reset).toHaveBeenCalledTimes(1)
    );

    mockAsyncDeleteJob = { jobId: 'other-job', status: 'COMPLETED' };
    rerender();

    expect(hierarchyActions.reset).toHaveBeenCalledTimes(1);

    mockAsyncDeleteJob = { jobId: 'job-1', status: 'COMPLETED' };
    rerender();

    await waitFor(() =>
      expect(hierarchyActions.reset).toHaveBeenCalledTimes(2)
    );

    mockAsyncDeleteJob = undefined;
  });

  it('refreshes when its job finished before the delete request resolved', async () => {
    mockAsyncDeleteJob = { jobId: 'job-early', status: 'COMPLETED' };
    mockDeleteMetric.mockResolvedValueOnce({ jobId: 'job-early', message: '' });
    renderPage();
    fireEvent.click(await screen.findByTestId('select-metric-1'));
    fireEvent.click(screen.getByTestId('bulk-delete-metric'));
    fireEvent.click(screen.getByTestId('confirm-button'));

    // Once from handleBulkDelete, once when the already-stored message matches the new job id.
    await waitFor(() =>
      expect(hierarchyActions.reset).toHaveBeenCalledTimes(2)
    );

    mockAsyncDeleteJob = undefined;
  });

  it('links glossary terms and owners to their own pages without opening the metric', async () => {
    const taggedMetric = {
      ...rootMetric,
      tags: [
        {
          tagFQN: 'Finance.Revenue',
          name: 'Revenue',
          source: TagSource.Glossary,
        },
      ],
    };
    mockUseMetricHierarchy.mockReturnValue({
      topLevelNodes: [{ row: taggedMetric }],
      buildRows: () => [taggedMetric],
      paging: { total: 1, offset: 0, limit: 20 },
      isPending: false,
      isFetching: false,
      expandedRowKeys: [],
      collapsedGroupIds: [],
      loadingParentIds: [],
      loadingGroupIds: [],
      ...hierarchyActions,
    });
    renderPage();

    const glossaryLink = await screen.findByTestId(
      'metric-tag-link-Finance.Revenue'
    );

    expect(glossaryLink).toHaveAttribute('href', '/glossary/Finance.Revenue');
    expect(screen.getByTestId('metric-owner-link-owner-1')).toHaveAttribute(
      'href',
      '/users/alice'
    );

    // The real table starts its row press on pointerdown; the link must keep that from bubbling.
    const pointerDown = createEvent.pointerDown(glossaryLink);
    const stopPropagation = jest.spyOn(pointerDown, 'stopPropagation');
    fireEvent(glossaryLink, pointerDown);

    expect(stopPropagation).toHaveBeenCalled();
  });

  it('exports metrics from the core action menu', async () => {
    const dispatchSpy = jest.spyOn(window, 'dispatchEvent');
    renderPage();
    fireEvent.click(await screen.findByTestId('menu-item-export'));

    await waitFor(() => expect(mockExportMetrics).toHaveBeenCalledWith('*'));

    expect(dispatchSpy).toHaveBeenCalledWith(
      expect.objectContaining({ type: 'csv-jobs-refresh' })
    );

    dispatchSpy.mockRestore();
  });
});
