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

import {
  act,
  fireEvent,
  getByText,
  render,
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import { omit } from 'lodash';
import { ReactNode } from 'react';
import { MemoryRouter } from 'react-router-dom';
import { EntityType } from '../../../enums/entity.enum';
import {
  EntityStatus,
  ProviderType,
} from '../../../generated/entity/data/glossaryTerm';
import {
  mockedGlossaryTerms,
  MOCK_PERMISSIONS,
} from '../../../mocks/Glossary.mock';
import {
  findExpandableKeysForArray,
  getGlossaryEntityLink,
} from '../../../utils/GlossaryPureUtils';
import GlossaryTermTab from './GlossaryTermTab.component';
import { ModifiedGlossaryTerm } from './GlossaryTermTab.interface';
const mockOnAddGlossaryTerm = jest.fn();
const mockRefreshGlossaryTerms = jest.fn();
const mockOnEditGlossaryTerm = jest.fn();
const mockSetGlossaryChildTerms = jest.fn();
const mockGetFirstLevelGlossaryTermsPaginated = jest.fn();
const mockGetGlossaryTermChildrenLazy = jest.fn();
const mockSearchGlossaryTermsPaginated = jest.fn();
const mockResolveTask = jest.fn();
const mockPermissionForApproveOrReject = jest.fn();
const mockShowSuccessToast = jest.fn();

const mockGetGlossaryTermsByIds = jest.fn();
const mockInvalidateQueries = jest.fn();

jest.mock('../../../rest/glossaryAPI', () => ({
  getGlossaryTerms: jest
    .fn()
    .mockImplementation(() => Promise.resolve({ data: mockedGlossaryTerms })),
  patchGlossaryTerm: jest.fn().mockImplementation(() => Promise.resolve()),
  getFirstLevelGlossaryTermsPaginated: jest
    .fn()
    .mockImplementation((...args) =>
      mockGetFirstLevelGlossaryTermsPaginated(...args)
    ),
  getGlossaryTermChildrenLazy: jest
    .fn()
    .mockImplementation((...args) => mockGetGlossaryTermChildrenLazy(...args)),
  searchGlossaryTermsPaginated: jest
    .fn()
    .mockImplementation((...args) => mockSearchGlossaryTermsPaginated(...args)),
  getGlossaryTermsByIds: jest
    .fn()
    .mockImplementation((...args) => mockGetGlossaryTermsByIds(...args)),
}));

let mockApprovalTasks: Record<string, unknown>[] = [];
let mockApprovalTasksError: Error | null = null;
let mockIsFetchingApprovalTasks = false;
const mockUseTermApprovalTasks = jest.fn();
const mockSetQueriesData = jest.fn();

jest.mock('../../../hooks/governance/glossary/useGlossaryProposals', () => ({
  APPROVAL_TASKS_QUERY_KEY: [
    'governance',
    'glossaryProposals',
    'approvalTasks',
  ],
  GLOSSARY_PROPOSALS_QUERY_KEY: ['governance', 'glossaryProposals'],
  isApprovalTasksQuery: jest.requireActual(
    '../../../hooks/governance/glossary/useGlossaryProposals'
  ).isApprovalTasksQuery,
  useTermDerivations: jest.fn(() => []),
  useTermApprovalTasks: jest.fn((pages: string[][]) => {
    mockUseTermApprovalTasks(pages);

    return {
      tasks: mockApprovalTasks,
      error: mockApprovalTasksError,
      isPlaceholderData: false,
      isFetching: mockIsFetchingApprovalTasks,
    };
  }),
}));

jest.mock('@tanstack/react-query', () => ({
  ...jest.requireActual('@tanstack/react-query'),
  useQueryClient: jest.fn(() => ({
    invalidateQueries: mockInvalidateQueries,
    setQueriesData: mockSetQueriesData,
  })),
}));

jest.mock('../../../rest/tasksAPI', () => ({
  resolveTask: jest
    .fn()
    .mockImplementation((...args) => mockResolveTask(...args)),
  TaskCategory: { Approval: 'Approval' },
  TaskEntityStatus: {
    Open: 'Open',
    Approved: 'Approved',
    Rejected: 'Rejected',
  },
  TaskEntityType: {
    GlossaryApproval: 'GlossaryApproval',
    RequestApproval: 'RequestApproval',
  },
  TaskResolutionType: { Approved: 'Approved', Rejected: 'Rejected' },
}));

jest.mock('../../common/RichTextEditor/RichTextEditorPreviewNew', () =>
  jest
    .fn()
    .mockImplementation(({ markdown }) => (
      <p data-testid="description">{markdown}</p>
    ))
);

jest.mock('../../../utils/TableUtils', () => ({
  getTableExpandableConfig: jest.fn(),
  getTableColumnConfigSelections: jest
    .fn()
    .mockReturnValue(['name', 'description', 'owners']),
  handleUpdateTableColumnSelections: jest.fn(),
  findExpandableKeysForArray: jest.fn().mockReturnValue([]),
}));

// Mock where the component actually imports this util
jest.mock('../../../utils/GlossaryPureUtils', () => ({
  ...jest.requireActual('../../../utils/GlossaryPureUtils'),
  buildTree: jest.fn((data) => data),
  findExpandableKeysForArray: jest.fn().mockReturnValue([]),
  glossaryTermTableColumnsWidth: jest.fn().mockReturnValue({
    name: 250,
    displayName: 200,
    description: 400,
    synonyms: 150,
    references: 150,
    relatedTerms: 150,
    tags: 150,
    glossary: 150,
    status: 100,
    owners: 180,
    reviewers: 180,
    actions: 100,
  }),
  permissionForApproveOrReject: jest
    .fn()
    .mockImplementation((...args) => mockPermissionForApproveOrReject(...args)),
}));

jest.mock('../../../utils/EntityStatusUtils', () => ({
  EntityStatusClass: {
    Draft: 'warning',
    InReview: 'info',
    Rejected: 'error',
    Approved: 'success',
    Deprecated: 'warning',
  },
  getEntityStatusClass: jest.fn((status: EntityStatus) => {
    const statusMap: Partial<Record<EntityStatus, string>> = {
      [EntityStatus.Draft]: 'warning',
      [EntityStatus.InReview]: 'info',
      [EntityStatus.Rejected]: 'error',
      [EntityStatus.Approved]: 'success',
      [EntityStatus.Deprecated]: 'warning',
    };

    return statusMap[status] || 'warning';
  }),
}));

jest.mock('@openmetadata/ui-core-components', () => ({
  ...jest.requireActual('@openmetadata/ui-core-components'),
  Owner: jest.fn().mockImplementation(() => <div>Owner</div>),
  EmptyPlaceholder: jest
    .fn()
    .mockImplementation(
      ({ footer }: { footer?: { props?: { onPress?: () => void } } }) => (
        <div
          data-testid="empty-placeholder"
          role="button"
          tabIndex={0}
          onClick={() => footer?.props?.onPress?.()}
          onKeyDown={(e) => {
            if (e.key === 'Enter' || e.key === ' ') {
              footer?.props?.onPress?.();
            }
          }}>
          EmptyPlaceholder
        </div>
      )
    ),
}));

// The real wrapper div in GlossaryTermTab.component.tsx now carries these
// same testids (for Playwright), so the mocks render plain content instead
// of duplicating them — a duplicate testid makes screen.getByTestId ambiguous.
jest.mock('../../common/EmptyPlaceholder/NoFilteredResultsPlaceholder', () => ({
  __esModule: true,
  default: jest
    .fn()
    .mockImplementation(({ description }: { description?: ReactNode }) => (
      <div>{description}</div>
    )),
}));

jest.mock('../../common/Loader/Loader', () =>
  jest.fn().mockImplementation(() => <div>Loader</div>)
);

jest.mock('../../../utils/TableColumn.util', () => ({
  ownerTableObject: jest.fn().mockReturnValue([
    {
      title: 'label.owner-plural',
      dataIndex: 'owners',
      key: 'owners',
      width: 180,
      render: () => <div>Owner</div>,
    },
  ]),
  descriptionTableObject: jest.fn().mockImplementation(() => []),
}));

jest.mock(
  '../../governance/glossary/GlossaryTermProperties/GlossaryTermPropertyCounts',
  () =>
    jest.fn().mockImplementation(() => <span data-testid="property-counts" />)
);

const mockUseGlossaryStore = {
  activeGlossary: mockedGlossaryTerms[0],
  glossaryChildTerms: [] as ModifiedGlossaryTerm[],
  updateActiveGlossary: jest.fn(),
  onAddGlossaryTerm: mockOnAddGlossaryTerm,
  onEditGlossaryTerm: mockOnEditGlossaryTerm,
  refreshGlossaryTerms: mockRefreshGlossaryTerms,
  setGlossaryChildTerms: mockSetGlossaryChildTerms,
};

jest.mock('../useGlossary.store', () => {
  const storeHook = jest
    .fn()
    .mockImplementation((selector?: unknown) =>
      typeof selector === 'function'
        ? (selector as (state: typeof mockUseGlossaryStore) => unknown)(
            mockUseGlossaryStore
          )
        : mockUseGlossaryStore
    );

  return {
    useGlossaryStore: Object.assign(storeHook, {
      getState: () => mockUseGlossaryStore,
    }),
  };
});

jest.mock('../../Customization/GenericProvider/GenericContext', () => ({
  useGenericContext: jest.fn().mockImplementation(() => ({
    permissions: MOCK_PERMISSIONS,
    type: 'glossary',
  })),
}));

jest.mock('react-intersection-observer', () => {
  const mockUseInView = jest.fn().mockReturnValue({
    ref: jest.fn(),
    inView: false,
  });

  return {
    useInView: mockUseInView,
  };
});

jest.mock('../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest
    .fn()
    .mockImplementation((...args) => mockShowSuccessToast(...args)),
}));

interface MockTableColumn {
  key?: string;
  dataIndex?: string;
  render?: (value: unknown, record: unknown, index: number) => ReactNode;
}

interface MockTableProps {
  columns?: MockTableColumn[];
  dataSource?: Record<string, unknown>[];
  loading?: boolean;
  locale?: { emptyText?: ReactNode };
  expandable?: {
    expandedRowKeys?: string[];
    expandIcon?: (props: {
      expanded: boolean;
      onExpand: (record: unknown) => void;
      record: unknown;
    }) => ReactNode;
    onExpand?: (expanded: boolean, record: unknown) => void;
  };
  extraTableFilters?: ReactNode;
  rowClassName?: (record: Record<string, unknown>, index: number) => string;
  'data-testid'?: string;
}

jest.mock('../../common/Table/TableV2', () =>
  jest.fn().mockImplementation((props: MockTableProps) => {
    const {
      columns = [],
      dataSource = [],
      loading,
      locale,
      expandable,
      extraTableFilters,
      rowClassName,
    } = props;
    const expandedSet = new Set(expandable?.expandedRowKeys ?? []);

    const renderRows = (
      rows: Record<string, unknown>[],
      depth = 0,
      parentKey = 'root'
    ): ReactNode[] =>
      rows.flatMap((record, index) => {
        const rowKey = String(record.fullyQualifiedName ?? record.id ?? index);
        const isExpanded = expandedSet.has(rowKey);
        const children = Array.isArray(record.children)
          ? (record.children as Record<string, unknown>[])
          : [];

        return [
          <div
            className={rowClassName?.(record, index)}
            data-level={depth}
            data-row-key={rowKey}
            data-testid={
              depth === 0
                ? `glossary-row-${index}`
                : `glossary-child-row-${depth}-${index}`
            }
            key={`${parentKey}::${rowKey}`}>
            {expandable?.expandIcon?.({
              expanded: isExpanded,
              onExpand: (rec) => expandable?.onExpand?.(!isExpanded, rec),
              record,
            })}
            {columns.map((col, colIndex) =>
              col.render ? (
                <span key={String(col.key ?? col.dataIndex ?? colIndex)}>
                  {col.render(
                    col.dataIndex ? record[col.dataIndex] : undefined,
                    record,
                    index
                  )}
                </span>
              ) : null
            )}
          </div>,
          ...(isExpanded && children.length > 0
            ? renderRows(children, depth + 1, rowKey)
            : []),
        ];
      });

    return (
      <div data-testid={props['data-testid']}>
        {extraTableFilters}
        {loading && <div data-testid="table-loading">Loading...</div>}
        {dataSource.length === 0
          ? !loading && locale?.emptyText
          : renderRows(dataSource)}
      </div>
    );
  })
);

jest.mock('../../../utils/EntityBulkEdit/EntityBulkEditUtils', () => ({
  getBulkEditButton: jest.fn().mockReturnValue(null),
}));

jest.mock('../../../constants/docs.constants', () => ({
  GLOSSARY_TERMS_STATUS_DOCS: 'https://docs.example.com',
}));

// Mock IntersectionObserver
global.IntersectionObserver = jest.fn().mockImplementation(() => ({
  observe: jest.fn(),
  unobserve: jest.fn(),
  disconnect: jest.fn(),
}));

// Mock MutationObserver
global.MutationObserver = jest.fn().mockImplementation(() => ({
  observe: jest.fn(),
  disconnect: jest.fn(),
}));

describe('Test GlossaryTermTab component', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockGetFirstLevelGlossaryTermsPaginated.mockResolvedValue({
      data: mockedGlossaryTerms,
      paging: { after: null },
    });
    mockSearchGlossaryTermsPaginated.mockResolvedValue({
      data: mockedGlossaryTerms,
      paging: { after: null },
    });
    mockGetGlossaryTermChildrenLazy.mockResolvedValue({
      data: [
        {
          name: 'Child Term 1',
          fullyQualifiedName: 'glossary.term.child1',
          childrenCount: 0,
        },
        {
          name: 'Child Term 2',
          fullyQualifiedName: 'glossary.term.child2',
          childrenCount: 0,
        },
      ],
    });
    mockApprovalTasks = [];
    mockApprovalTasksError = null;
    mockIsFetchingApprovalTasks = false;
    mockGetGlossaryTermsByIds.mockResolvedValue([]);
    mockResolveTask.mockResolvedValue({});
    mockPermissionForApproveOrReject.mockReturnValue({
      permission: false,
      taskId: '',
    });

    // Reset store to default state
    Object.assign(mockUseGlossaryStore, {
      activeGlossary: mockedGlossaryTerms[0],
      glossaryChildTerms: [] as ModifiedGlossaryTerm[],
      updateActiveGlossary: jest.fn(),
      onAddGlossaryTerm: mockOnAddGlossaryTerm,
      onEditGlossaryTerm: mockOnEditGlossaryTerm,
      refreshGlossaryTerms: mockRefreshGlossaryTerms,
      setGlossaryChildTerms: mockSetGlossaryChildTerms,
    });
  });

  describe('Empty State', () => {
    it('should show the EmptyPlaceholder component when no glossary terms are present', async () => {
      // Make sure the API returns empty data
      mockGetFirstLevelGlossaryTermsPaginated.mockResolvedValue({
        data: [],
        paging: { after: null },
      });

      const { container } = render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        expect(getByText(container, 'EmptyPlaceholder')).toBeInTheDocument();
      });
    });

    it('should call the onAddGlossaryTerm function when clicking add button in EmptyPlaceholder', async () => {
      // Make sure the API returns empty data
      mockGetFirstLevelGlossaryTermsPaginated.mockResolvedValue({
        data: [],
        paging: { after: null },
      });

      // The add action only renders for an approved glossary term
      mockUseGlossaryStore.activeGlossary = {
        ...mockedGlossaryTerms[0],
        entityStatus: EntityStatus.Approved,
      };

      const { container } = render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        expect(getByText(container, 'EmptyPlaceholder')).toBeInTheDocument();
      });

      fireEvent.click(getByText(container, 'EmptyPlaceholder'));

      expect(mockOnAddGlossaryTerm).toHaveBeenCalled();
    });

    it('should show the add term action for a glossary regardless of term status', async () => {
      mockGetFirstLevelGlossaryTermsPaginated.mockResolvedValue({
        data: [],
        paging: { after: null },
      });

      // A non-approved active entity should still allow adding terms to a glossary
      mockUseGlossaryStore.activeGlossary = {
        ...mockedGlossaryTerms[0],
        entityStatus: EntityStatus.Draft,
      };

      const { container } = render(<GlossaryTermTab isGlossary />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        expect(getByText(container, 'EmptyPlaceholder')).toBeInTheDocument();
      });

      fireEvent.click(getByText(container, 'EmptyPlaceholder'));

      expect(mockOnAddGlossaryTerm).toHaveBeenCalled();
    });
  });

  describe('Table Rendering with Data', () => {
    beforeEach(() => {
      mockUseGlossaryStore.glossaryChildTerms = mockedGlossaryTerms;
    });

    it('should render the table when glossary terms are present', async () => {
      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        expect(screen.getByTestId('glossary-terms-table')).toBeInTheDocument();
      });
    });

    it('should display glossary term names as links', async () => {
      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        expect(screen.getByTestId('Clothing')).toBeInTheDocument();
        expect(screen.getByTestId('Sales')).toBeInTheDocument();
      });
    });

    it('should render description column with rich text preview', async () => {
      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        const descriptions = screen.getAllByTestId('description');

        expect(descriptions).toHaveLength(2);
        expect(descriptions[0]).toHaveTextContent(
          'description of Business Glossary.Clothing'
        );
      });
    });

    it('highlights a term an AI agent created until it is approved', async () => {
      const [aiDraft, curated]: ModifiedGlossaryTerm[] =
        mockedGlossaryTerms.map((term) => omit(term, 'children'));
      mockUseGlossaryStore.glossaryChildTerms = [
        {
          ...aiDraft,
          provider: ProviderType.Automation,
          entityStatus: EntityStatus.Draft,
        },
        curated,
      ];

      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      const marks = await screen.findAllByTestId('proposal-source-ai');

      expect(marks).toHaveLength(1);
      expect(screen.getByTestId('glossary-row-0')).toHaveClass(
        'glossary-ai-draft-row'
      );
      expect(screen.getByTestId('glossary-row-1')).not.toHaveClass(
        'glossary-ai-draft-row'
      );
      expect(
        within(screen.getByTestId('glossary-row-0')).getByTestId(
          'proposal-status-badge'
        )
      ).toHaveTextContent('label.ai-agent');
      expect(
        within(screen.getByTestId('glossary-row-0')).queryByTestId(
          `${aiDraft.fullyQualifiedName}-status`
        )
      ).not.toBeInTheDocument();
    });

    it('should render status badges for each term', async () => {
      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        expect(
          screen.getByTestId('Business Glossary.Sales-status')
        ).toBeInTheDocument();
      });

      const proposedRow = screen.getByTestId('glossary-row-0');

      expect(proposedRow).toHaveClass('glossary-person-proposal-row');

      const workflowTrigger = within(proposedRow).getByRole('button', {
        name: /label\.proposed-by-proposer/,
      });

      expect(
        within(workflowTrigger).getByTestId('proposal-status-badge')
      ).toHaveTextContent('label.proposed-by-proposer');
      expect(
        within(proposedRow).queryByText('Draft', { exact: true })
      ).not.toBeInTheDocument();
    });

    it('should render owner labels', async () => {
      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        const ownerLabels = screen.getAllByText('Owner');

        expect(ownerLabels.length).toBeGreaterThan(0);
      });

      expect(
        jest.requireMock('@openmetadata/ui-core-components').Owner
      ).toHaveBeenCalledWith(
        expect.objectContaining({ labelVariant: 'cell' }),
        expect.anything()
      );
    });

    it('should render action buttons when user has create permissions', async () => {
      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        const editButtons = screen.getAllByTestId('edit-button');

        expect(editButtons).toHaveLength(2);
      });
    });
  });

  describe('Search Functionality', () => {
    beforeEach(() => {
      mockUseGlossaryStore.glossaryChildTerms = mockedGlossaryTerms;
    });

    it('should render search input field', async () => {
      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        const searchInput = screen.getByPlaceholderText('label.search-entity');

        expect(searchInput).toBeInTheDocument();
      });
    });

    it('should filter terms based on search input', async () => {
      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        const searchInput = screen.getByPlaceholderText('label.search-entity');
        fireEvent.change(searchInput, { target: { value: 'Clothing' } });
      });

      // Note: Due to debounce, we might need to wait for the filtering to take effect
      await waitFor(() => {
        expect(screen.getByTestId('Clothing')).toBeInTheDocument();
      });
    });
  });

  describe('Status Filtering', () => {
    beforeEach(() => {
      mockUseGlossaryStore.glossaryChildTerms = mockedGlossaryTerms;
    });

    it('should render status dropdown button', async () => {
      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        expect(
          screen.getByTestId('glossary-status-dropdown')
        ).toBeInTheDocument();
      });
    });

    it('should open status dropdown when clicked', async () => {
      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        const statusDropdown = screen.getByTestId('glossary-status-dropdown');
        fireEvent.click(statusDropdown);

        expect(statusDropdown).toBeInTheDocument();
      });
    });
  });

  describe('Filter/Search Empty State', () => {
    beforeEach(() => {
      // Unlike the sibling blocks above, this one needs the table's own
      // zero-rows branch (`glossaryTerms.length > 0` in renderTableSection),
      // which reads the store's glossaryChildTerms directly — not the
      // mocked API response, since setGlossaryChildTerms is a no-op mock
      // here. A prior describe block's beforeEach leaves this non-empty, so
      // it's reset here rather than copying the sibling pattern verbatim.
      mockUseGlossaryStore.glossaryChildTerms = [];
    });

    it('should render NoSearchResultsPlaceholder for the empty-terms + active-search branch', async () => {
      // The table's own zero-rows state comes from the store's
      // glossaryChildTerms (reset to [] above), not this response — so this
      // covers the isSearchActive placeholder-selection branch, not a real
      // API-driven zero-result search flow.
      mockSearchGlossaryTermsPaginated.mockResolvedValue({
        data: [],
        paging: { total: 0, after: null },
      });

      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      const searchInput = await screen.findByPlaceholderText(
        'label.search-entity'
      );
      fireEvent.change(searchInput, { target: { value: 'doesnotexist' } });

      await waitFor(() => {
        expect(
          screen.getByTestId('no-search-results-placeholder')
        ).toBeInTheDocument();
      });

      expect(
        screen.queryByTestId('no-filtered-results-placeholder')
      ).not.toBeInTheDocument();
    });

    it('should render NoFilteredResultsPlaceholder with the translated description for the empty-terms + no-search branch', async () => {
      // As above, the store's glossaryChildTerms (not this response's
      // `data`) is what makes the table show zero rows; `paging.total: 5`
      // only exists to keep totalTermsCount non-zero so the render reaches
      // this branch instead of the "Add first term" onboarding placeholder.
      mockGetFirstLevelGlossaryTermsPaginated.mockResolvedValue({
        data: [],
        paging: { total: 5, after: null },
      });

      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        const placeholder = screen.getByTestId(
          'no-filtered-results-placeholder'
        );

        expect(placeholder).toBeInTheDocument();
        expect(placeholder).toHaveTextContent(
          'message.filter-no-matching-terms'
        );
      });

      expect(
        screen.queryByTestId('no-search-results-placeholder')
      ).not.toBeInTheDocument();
    });
  });

  describe('Expand/Collapse Functionality', () => {
    beforeEach(() => {
      const termsWithChildren = [
        {
          ...mockedGlossaryTerms[0],
          childrenCount: 2,
          children: [],
        },
      ];
      mockUseGlossaryStore.glossaryChildTerms = termsWithChildren;
    });

    it('should render expand/collapse all button', async () => {
      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        expect(
          screen.getByTestId('expand-collapse-all-button')
        ).toBeInTheDocument();
      });
    });

    it('should show expand icon for terms with children', async () => {
      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        expect(screen.getByTestId('expand-icon')).toBeInTheDocument();
      });
    });

    it('should call fetchChildTerms when expanding a term with children', async () => {
      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        const expandIcon = screen.getByTestId('expand-icon');
        fireEvent.click(expandIcon);
      });

      expect(mockGetGlossaryTermChildrenLazy).toHaveBeenCalledWith(
        'Business Glossary.Clothing',
        50,
        undefined
      );
    });

    it('should not let a first-level page in flight overwrite the expanded tree', async () => {
      let resolveFirstLevel!: (value: unknown) => void;
      mockGetFirstLevelGlossaryTermsPaginated.mockReturnValue(
        new Promise((resolve) => {
          resolveFirstLevel = resolve;
        })
      );
      const staleFirstLevelPage = [mockedGlossaryTerms[1]];

      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() =>
        expect(mockGetFirstLevelGlossaryTermsPaginated).toHaveBeenCalled()
      );

      fireEvent.click(screen.getByTestId('expand-collapse-all-button'));

      await waitFor(() =>
        expect(mockSetGlossaryChildTerms).toHaveBeenLastCalledWith(
          mockedGlossaryTerms
        )
      );

      await act(async () => {
        resolveFirstLevel({ data: staleFirstLevelPage, paging: {} });
      });

      expect(mockSetGlossaryChildTerms).not.toHaveBeenCalledWith(
        staleFirstLevelPage
      );
      expect(
        screen.getByTestId('expand-collapse-all-button')
      ).toHaveTextContent('label.collapse-all');
    });
  });

  describe('Actions', () => {
    beforeEach(() => {
      mockUseGlossaryStore.glossaryChildTerms = mockedGlossaryTerms;
    });

    it('should call onEditGlossaryTerm when edit button is clicked', async () => {
      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        const editButtons = screen.getAllByTestId('edit-button');
        fireEvent.click(editButtons[0]);
      });

      expect(mockOnEditGlossaryTerm).toHaveBeenCalledWith(
        expect.objectContaining({
          id: mockedGlossaryTerms[0].id,
          name: mockedGlossaryTerms[0].name,
          fullyQualifiedName: mockedGlossaryTerms[0].fullyQualifiedName,
          level: expect.any(Number),
        })
      );
    });

    it('should call onAddGlossaryTerm when add term button is clicked', async () => {
      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        const addButtons = screen.getAllByTestId('add-classification');
        fireEvent.click(addButtons[0]);
      });

      expect(mockOnAddGlossaryTerm).toHaveBeenCalledWith(
        expect.objectContaining({
          id: mockedGlossaryTerms[1].id,
          name: mockedGlossaryTerms[1].name,
          fullyQualifiedName: mockedGlossaryTerms[1].fullyQualifiedName,
          level: expect.any(Number),
        })
      );
    });
  });

  describe('Permissions', () => {
    it('should not show action buttons when user lacks create permissions', async () => {
      const mockGenericContext = jest.fn().mockReturnValue({
        permissions: { ...MOCK_PERMISSIONS, Create: false },
        type: 'glossary',
      });

      const { useGenericContext } = jest.requireMock(
        '../../Customization/GenericProvider/GenericContext'
      );
      useGenericContext.mockImplementation(mockGenericContext);

      mockUseGlossaryStore.glossaryChildTerms = mockedGlossaryTerms;

      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        expect(screen.queryByTestId('edit-button')).not.toBeInTheDocument();
        expect(
          screen.queryByTestId('add-classification')
        ).not.toBeInTheDocument();
      });
    });
  });

  describe('Loading States', () => {
    it('should show loader when table is loading', async () => {
      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      // Initially loading state might be triggered
      const loader = screen.queryByText('Loader');

      expect(loader).toBeDefined();
    });
  });

  describe('Infinite Scroll', () => {
    beforeEach(() => {
      mockUseGlossaryStore.glossaryChildTerms = mockedGlossaryTerms;
    });

    it('should call fetchAllTerms when scroll trigger is in view', async () => {
      mockGetFirstLevelGlossaryTermsPaginated.mockResolvedValue({
        data: mockedGlossaryTerms,
        paging: { after: 'next-cursor' },
      });

      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        expect(mockGetFirstLevelGlossaryTermsPaginated).toHaveBeenCalled();
      });
    });
  });

  describe('Drag and Drop', () => {
    beforeEach(() => {
      mockUseGlossaryStore.glossaryChildTerms = mockedGlossaryTerms;
    });

    it('should render drag icons for each row', async () => {
      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      const dragIcons = document.querySelectorAll('.drag-icon');

      expect(dragIcons).toHaveLength(mockedGlossaryTerms.length);
    });
  });

  describe('Modal Functionality', () => {
    it('should not show modal initially', () => {
      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      expect(
        screen.queryByTestId('confirmation-modal')
      ).not.toBeInTheDocument();
    });
  });

  describe('Approval requests of the loaded rows', () => {
    it('asks only for the terms awaiting review, nested ones included', async () => {
      const [first, second] = mockedGlossaryTerms;
      const third = {
        ...first,
        id: 'approved-term-id',
        name: 'ApprovedTerm',
        fullyQualifiedName: 'Business Glossary.ApprovedTerm',
        children: undefined,
      };
      mockUseGlossaryStore.glossaryChildTerms = [
        {
          ...first,
          entityStatus: EntityStatus.InReview,
          children: [
            { ...second, entityStatus: EntityStatus.Draft, children: [] },
          ],
        },
        { ...third, entityStatus: EntityStatus.Approved },
      ] as ModifiedGlossaryTerm[];

      render(<GlossaryTermTab isGlossary />, { wrapper: MemoryRouter });

      await waitFor(() =>
        expect(mockUseTermApprovalTasks).toHaveBeenLastCalledWith([
          [first.id],
          [second.id],
        ])
      );
    });

    it('offers approve and reject on a term whose approval request arrives', async () => {
      const term = {
        ...mockedGlossaryTerms[0],
        name: 'OldestPending',
        displayName: 'OldestPending',
        fullyQualifiedName: 'Business Glossary.OldestPending',
        entityStatus: EntityStatus.InReview,
        childrenCount: 0,
        children: undefined,
      };
      mockUseGlossaryStore.glossaryChildTerms = [term as ModifiedGlossaryTerm];
      mockApprovalTasks = [
        {
          id: 'task-50',
          about: {
            type: EntityType.GLOSSARY_TERM,
            fullyQualifiedName: term.fullyQualifiedName,
          },
          assignees: [{ id: 'user-1' }],
        },
      ];
      mockPermissionForApproveOrReject.mockImplementation(
        (record, _user, threads) => {
          const task =
            threads[
              getGlossaryEntityLink(record.fullyQualifiedName ?? '')
            ]?.[0];

          return { permission: Boolean(task), taskId: task?.id ?? '' };
        }
      );

      render(<GlossaryTermTab isGlossary={false} />, { wrapper: MemoryRouter });

      expect(
        await screen.findByTestId('OldestPending-approve-btn')
      ).toBeInTheDocument();
      expect(
        screen.getByTestId('OldestPending-reject-btn')
      ).toBeInTheDocument();
    });

    it('drops a decided request from the cached list', async () => {
      const term = {
        ...mockedGlossaryTerms[0],
        entityStatus: EntityStatus.InReview,
      };
      mockUseGlossaryStore.glossaryChildTerms = [term];
      mockApprovalTasks = [
        {
          id: 'task-1',
          about: {
            type: EntityType.GLOSSARY_TERM,
            fullyQualifiedName: term.fullyQualifiedName,
          },
        },
      ];
      mockPermissionForApproveOrReject.mockReturnValue({
        permission: true,
        taskId: 'task-1',
      });
      mockResolveTask.mockResolvedValue({ id: 'task-1', status: 'Approved' });

      render(<GlossaryTermTab isGlossary={false} />, { wrapper: MemoryRouter });

      fireEvent.click(await screen.findByTestId(`${term.name}-approve-btn`));

      await waitFor(() => expect(mockSetQueriesData).toHaveBeenCalled());
      const update = mockSetQueriesData.mock.calls.at(-1)?.[1];

      expect(
        update([{ id: 'task-1' }, { id: 'task-2' }, { id: 'task-3' }])
      ).toEqual([{ id: 'task-2' }, { id: 'task-3' }]);

      const { predicate } = mockInvalidateQueries.mock.calls.at(-1)?.[0] ?? {};

      expect(
        predicate({
          queryKey: ['governance', 'glossaryProposals', 'approvalTasks', ['x']],
        })
      ).toBe(false);
      expect(
        predicate({
          queryKey: ['governance', 'glossaryProposals', 'proposal', 'x'],
        })
      ).toBe(true);
    });

    it('re-reads the status of a row whose request was decided elsewhere', async () => {
      const term = {
        ...mockedGlossaryTerms[0],
        entityStatus: EntityStatus.InReview,
      };
      mockUseGlossaryStore.glossaryChildTerms = [term];
      mockApprovalTasks = [
        {
          id: 'task-1',
          about: {
            type: EntityType.GLOSSARY_TERM,
            fullyQualifiedName: term.fullyQualifiedName,
          },
        },
      ];
      mockGetGlossaryTermsByIds.mockResolvedValue([
        { ...term, entityStatus: EntityStatus.Approved },
      ]);
      const { rerender } = render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });
      await waitFor(() => expect(mockUseTermApprovalTasks).toHaveBeenCalled());

      expect(mockGetGlossaryTermsByIds).not.toHaveBeenCalled();

      mockApprovalTasks = [];
      rerender(<GlossaryTermTab isGlossary={false} />);

      await waitFor(() =>
        expect(mockGetGlossaryTermsByIds).toHaveBeenCalledWith([term.id])
      );
      await waitFor(() =>
        expect(mockSetGlossaryChildTerms).toHaveBeenCalledWith([
          expect.objectContaining({
            fullyQualifiedName: term.fullyQualifiedName,
            entityStatus: EntityStatus.Approved,
          }),
        ])
      );
    });
  });

  describe('Error Handling', () => {
    it('shows a failing read once, not again on every failed refetch', async () => {
      const { showErrorToast } = jest.requireMock('../../../utils/ToastUtils');
      mockApprovalTasksError = new Error('Tasks error');
      const { rerender } = render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });
      await waitFor(() => expect(showErrorToast).toHaveBeenCalledTimes(1));

      // A refocus refetch of a query that never had data clears its error while it runs.
      for (let refocus = 0; refocus < 2; refocus += 1) {
        mockApprovalTasksError = null;
        mockIsFetchingApprovalTasks = true;
        rerender(<GlossaryTermTab isGlossary={false} />);
        mockApprovalTasksError = new Error('Tasks error');
        mockIsFetchingApprovalTasks = false;
        rerender(<GlossaryTermTab isGlossary={false} />);
      }

      expect(showErrorToast).toHaveBeenCalledTimes(1);

      mockApprovalTasksError = null;
      rerender(<GlossaryTermTab isGlossary={false} />);
      mockApprovalTasksError = new Error('Tasks error again');
      rerender(<GlossaryTermTab isGlossary={false} />);

      await waitFor(() => expect(showErrorToast).toHaveBeenCalledTimes(2));
    });

    it('tells the user when the approval requests cannot be loaded', async () => {
      const { showErrorToast } = jest.requireMock('../../../utils/ToastUtils');
      mockApprovalTasksError = new Error('Tasks error');

      render(<GlossaryTermTab isGlossary={false} />, { wrapper: MemoryRouter });

      await waitFor(() =>
        expect(showErrorToast).toHaveBeenCalledWith(mockApprovalTasksError)
      );
    });

    it('should handle API errors gracefully when fetching terms', async () => {
      mockGetFirstLevelGlossaryTermsPaginated.mockRejectedValue(
        new Error('API Error')
      );

      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        expect(mockGetFirstLevelGlossaryTermsPaginated).toHaveBeenCalled();
      });
    });

    it('should handle errors when fetching child terms', async () => {
      const termsWithChildren = [
        {
          ...mockedGlossaryTerms[0],
          childrenCount: 2,
          children: [],
        },
      ];
      mockUseGlossaryStore.glossaryChildTerms = termsWithChildren;
      mockGetGlossaryTermChildrenLazy.mockRejectedValue(
        new Error('Child fetch error')
      );

      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        const expandIcon = screen.getByTestId('expand-icon');
        fireEvent.click(expandIcon);
      });

      await waitFor(() => {
        expect(mockGetGlossaryTermChildrenLazy).toHaveBeenCalled();
      });
    });
  });

  describe('Task Management and Status Actions', () => {
    beforeEach(() => {
      const termWithInReviewStatus = [
        {
          ...mockedGlossaryTerms[0],
          entityStatus: EntityStatus.InReview,
        },
      ];
      mockUseGlossaryStore.glossaryChildTerms = termWithInReviewStatus;
    });

    it('should render status action buttons for terms in review', async () => {
      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        // Status actions would be rendered based on permissions and status
        const table = screen.getByTestId('glossary-terms-table');

        expect(table).toBeInTheDocument();
      });
    });

    it('should keep the term in review when an approval vote is recorded but the task stays open', async () => {
      const term = {
        ...mockedGlossaryTerms[0],
        entityStatus: EntityStatus.InReview,
      };

      mockUseGlossaryStore.glossaryChildTerms = [term];
      mockApprovalTasks = [
        {
          id: 'task-1',
          about: {
            fullyQualifiedName: term.fullyQualifiedName,
          },
          assignees: [{ id: 'user-1' }],
        },
      ];
      mockPermissionForApproveOrReject.mockReturnValue({
        permission: true,
        taskId: 'task-1',
      });
      mockResolveTask.mockResolvedValue({
        id: 'task-1',
        status: 'Open',
        assignees: [{ id: 'user-2' }],
      });

      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        expect(
          screen.getByTestId(`${term.name}-approve-btn`)
        ).toBeInTheDocument();
      });

      mockSetGlossaryChildTerms.mockClear();
      mockShowSuccessToast.mockClear();

      fireEvent.click(screen.getByTestId(`${term.name}-approve-btn`));

      await waitFor(() => {
        expect(mockResolveTask).toHaveBeenCalledWith(
          'task-1',
          expect.objectContaining({
            resolutionType: 'Approved',
            newValue: 'approved',
          })
        );
      });

      expect(mockShowSuccessToast).toHaveBeenCalledWith(
        'message.vote-recorded'
      );
      expect(mockSetGlossaryChildTerms).not.toHaveBeenCalled();

      const update = mockSetQueriesData.mock.calls.at(-1)?.[1];

      expect(update([{ id: 'task-1' }, { id: 'task-2' }])).toEqual([
        { id: 'task-1', status: 'Open', assignees: [{ id: 'user-2' }] },
        { id: 'task-2' },
      ]);
    });

    it('should require and submit a comment when rejecting from the glossary list', async () => {
      const term = {
        ...mockedGlossaryTerms[0],
        entityStatus: EntityStatus.InReview,
      };
      mockUseGlossaryStore.glossaryChildTerms = [term];
      mockApprovalTasks = [
        {
          id: 'task-1',
          about: { fullyQualifiedName: term.fullyQualifiedName },
          assignees: [{ id: 'user-1' }],
        },
      ];
      mockPermissionForApproveOrReject.mockReturnValue({
        permission: true,
        taskId: 'task-1',
      });
      mockResolveTask.mockResolvedValue({ id: 'task-1', status: 'Rejected' });

      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      const rejectButton = await screen.findByTestId(`${term.name}-reject-btn`);
      fireEvent.click(rejectButton);

      const confirmButton = screen.getByTestId('confirm-reject-glossary-term');

      expect(confirmButton).toBeDisabled();

      fireEvent.change(
        within(screen.getByTestId('glossary-term-reject-comment')).getByRole(
          'textbox'
        ),
        { target: { value: 'Duplicate glossary term' } }
      );
      fireEvent.click(confirmButton);

      await waitFor(() => {
        expect(mockResolveTask).toHaveBeenCalledWith('task-1', {
          comment: 'Duplicate glossary term',
          newValue: 'rejected',
          resolutionType: 'Rejected',
        });
      });
    });
  });

  describe('Advanced Pagination', () => {
    it('should handle pagination with cursor-based loading', async () => {
      mockGetFirstLevelGlossaryTermsPaginated
        .mockResolvedValueOnce({
          data: mockedGlossaryTerms.slice(0, 1),
          paging: { after: 'cursor-1' },
        })
        .mockResolvedValueOnce({
          data: mockedGlossaryTerms.slice(1, 2),
          paging: { after: null },
        });

      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        expect(mockGetFirstLevelGlossaryTermsPaginated).toHaveBeenCalled();
      });
    });

    it('reloads the terms with the page size picked in the pager', async () => {
      mockUseGlossaryStore.glossaryChildTerms = mockedGlossaryTerms;
      mockGetFirstLevelGlossaryTermsPaginated.mockResolvedValue({
        data: mockedGlossaryTerms,
        paging: { after: null },
      });

      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      const pageSizeButton = await screen.findByTestId(
        'page-size-selection-dropdown'
      );
      fireEvent.keyDown(pageSizeButton, { key: 'Enter' });
      fireEvent.keyUp(pageSizeButton, { key: 'Enter' });
      fireEvent.click(
        await screen.findByRole('menuitem', { name: '50 / label.page' })
      );

      await waitFor(() => {
        expect(
          mockGetFirstLevelGlossaryTermsPaginated
        ).toHaveBeenLastCalledWith(
          expect.anything(),
          50,
          undefined,
          expect.anything(),
          undefined
        );
      });
    });

    it('should stop loading when no more terms are available', async () => {
      mockGetFirstLevelGlossaryTermsPaginated.mockResolvedValue({
        data: mockedGlossaryTerms,
        paging: { after: null },
      });

      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        expect(mockGetFirstLevelGlossaryTermsPaginated).toHaveBeenCalled();
      });
    });
  });

  describe('Status Dropdown Advanced Functionality', () => {
    beforeEach(() => {
      mockUseGlossaryStore.glossaryChildTerms = mockedGlossaryTerms;
    });

    const reopenStatusFilter = () => {
      fireEvent.click(screen.getByTestId('glossary-status-dropdown'));

      return screen.findByTestId('glossary-status-dropdown-menu');
    };

    const openStatusFilter = async () => {
      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        expect(mockGetFirstLevelGlossaryTermsPaginated).toHaveBeenCalled();
      });

      return reopenStatusFilter();
    };

    const getStatusCheckbox = (value: string) =>
      within(screen.getByTestId(`glossary-status-option-${value}`)).getByRole(
        'checkbox'
      );

    it('should reflect the default status selection in the filter popover', async () => {
      await openStatusFilter();

      expect(getStatusCheckbox(EntityStatus.Approved)).toBeChecked();
      expect(getStatusCheckbox(EntityStatus.Draft)).toBeChecked();
      expect(getStatusCheckbox(EntityStatus.InReview)).toBeChecked();
      expect(getStatusCheckbox(EntityStatus.Rejected)).not.toBeChecked();
      expect(getStatusCheckbox('all')).not.toBeChecked();
    });

    it('should refetch with the saved status selection', async () => {
      await openStatusFilter();
      mockGetFirstLevelGlossaryTermsPaginated.mockClear();

      fireEvent.click(getStatusCheckbox(EntityStatus.Draft));
      fireEvent.click(screen.getByTestId('glossary-status-save-btn'));

      await waitFor(() => {
        expect(mockGetFirstLevelGlossaryTermsPaginated).toHaveBeenCalledWith(
          mockedGlossaryTerms[0].fullyQualifiedName,
          expect.any(Number),
          undefined,
          `${EntityStatus.Approved},${EntityStatus.InReview}`,
          undefined
        );
      });

      await waitFor(() => {
        expect(
          screen.queryByTestId('glossary-status-dropdown-menu')
        ).not.toBeInTheDocument();
      });
    });

    it('should discard unsaved status changes on cancel', async () => {
      await openStatusFilter();
      mockGetFirstLevelGlossaryTermsPaginated.mockClear();

      fireEvent.click(getStatusCheckbox(EntityStatus.Draft));
      fireEvent.click(screen.getByTestId('glossary-status-cancel-btn'));

      await waitFor(() => {
        expect(
          screen.queryByTestId('glossary-status-dropdown-menu')
        ).not.toBeInTheDocument();
      });

      expect(mockGetFirstLevelGlossaryTermsPaginated).not.toHaveBeenCalled();

      await reopenStatusFilter();

      expect(getStatusCheckbox(EntityStatus.Draft)).toBeChecked();
    });

    it('should select every general status when "all" is checked', async () => {
      await openStatusFilter();

      expect(screen.queryByText('Superseded')).not.toBeInTheDocument();
      expect(screen.queryByText('Invalidated')).not.toBeInTheDocument();

      fireEvent.click(getStatusCheckbox('all'));

      Object.values(EntityStatus)
        .filter((status) => !['Superseded', 'Invalidated'].includes(status))
        .forEach((status) => {
          expect(getStatusCheckbox(status)).toBeChecked();
        });
    });
  });

  describe('Table Column Rendering', () => {
    beforeEach(() => {
      mockUseGlossaryStore.glossaryChildTerms = mockedGlossaryTerms;
    });

    it('should not render the properties column when no term has properties', async () => {
      mockUseGlossaryStore.glossaryChildTerms = mockedGlossaryTerms.map(
        (term) => ({ ...term, effectiveProperties: [] })
      );

      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      expect(await screen.findByTestId('glossary-row-0')).toBeInTheDocument();
      expect(screen.queryByTestId('property-counts')).not.toBeInTheDocument();
    });

    it('should render the properties column when a term has properties', async () => {
      mockUseGlossaryStore.glossaryChildTerms = mockedGlossaryTerms.map(
        (term) => ({
          ...term,
          effectiveProperties: [{ property: { name: 'steward' }, values: [] }],
        })
      ) as unknown as ModifiedGlossaryTerm[];

      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      expect(
        (await screen.findAllByTestId('property-counts')).length
      ).toBeGreaterThan(0);
    });

    it('should render synonyms column correctly', async () => {
      const termWithSynonyms = [
        {
          ...mockedGlossaryTerms[0],
          synonyms: ['synonym1', 'synonym2'],
        },
      ];
      mockUseGlossaryStore.glossaryChildTerms = termWithSynonyms;

      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        const table = screen.getByTestId('glossary-terms-table');

        expect(table).toBeInTheDocument();
      });
    });

    it('should render terms with icons when available', async () => {
      const termWithIcon = [
        {
          ...mockedGlossaryTerms[0],
          style: {
            iconURL: 'https://example.com/icon.png',
            color: '#FF0000',
          },
        },
      ];
      mockUseGlossaryStore.glossaryChildTerms = termWithIcon;

      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        expect(screen.getByTestId('icon-image')).toHaveAttribute(
          'src',
          'https://example.com/icon.png'
        );
      });
    });

    it('should render empty description placeholder', async () => {
      const termWithoutDescription = [
        {
          ...mockedGlossaryTerms[0],
          description: '',
        },
      ];
      mockUseGlossaryStore.glossaryChildTerms = termWithoutDescription;

      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        const table = screen.getByTestId('glossary-terms-table');

        expect(table).toBeInTheDocument();
      });
    });
  });

  describe('Expand All Functionality', () => {
    beforeEach(() => {
      // Use the actual mock data which has proper nested structure
      // Only reset the children arrays to test loading behavior
      const termsWithChildren = mockedGlossaryTerms.map((term) => ({
        ...term,
        children: [], // Clear children to test loading
        childrenCount: term.childrenCount || 0,
      }));
      mockUseGlossaryStore.glossaryChildTerms = termsWithChildren;

      // Mock findExpandableKeysForArray to return keys for terms with children
      const expandableKeys = termsWithChildren
        .filter((term) => term.childrenCount && term.childrenCount > 0)
        .map((term) => term.fullyQualifiedName);

      (findExpandableKeysForArray as jest.Mock).mockReturnValue(expandableKeys);

      // Reset mock to ensure clean state
      mockGetGlossaryTermChildrenLazy.mockClear();
    });

    it('should expand all button exists and is clickable', async () => {
      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      // Wait for initial render
      await waitFor(() => {
        expect(screen.getByTestId('glossary-terms-table')).toBeInTheDocument();
      });

      const expandAllButton = screen.getByTestId('expand-collapse-all-button');

      expect(expandAllButton).toBeInTheDocument();

      // Button text can be either expand-all or collapse-all depending on state
      expect(
        expandAllButton.textContent === 'label.expand-all' ||
          expandAllButton.textContent === 'label.collapse-all'
      ).toBe(true);

      // The button should be clickable
      expect(expandAllButton).not.toBeDisabled();

      // Simply verify the button can be clicked without errors
      fireEvent.click(expandAllButton);
    });

    it('should have expand/collapse button with proper text', async () => {
      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        expect(screen.getByTestId('glossary-terms-table')).toBeInTheDocument();
      });

      const expandAllButton = screen.getByTestId('expand-collapse-all-button');

      // Button should have either expand or collapse text
      expect(
        expandAllButton.textContent === 'label.expand-all' ||
          expandAllButton.textContent === 'label.collapse-all'
      ).toBe(true);

      // Note: Since the actual expansion is complex and involves async operations,
      // we're just testing that the button exists and has proper text
      // The full integration test would require more complex setup
    });
  });

  describe('Drag and Drop Modal', () => {
    it('should show confirmation modal when terms are moved', async () => {
      const termsWithChildren = [
        {
          ...mockedGlossaryTerms[0],
          childrenCount: 0,
        },
        {
          ...mockedGlossaryTerms[1],
          childrenCount: 0,
        },
      ];
      mockUseGlossaryStore.glossaryChildTerms = termsWithChildren;

      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        const table = screen.getByTestId('glossary-terms-table');

        expect(table).toBeInTheDocument();
      });

      // The modal would be triggered through drag and drop actions
      // which are complex to simulate in tests
    });
  });

  describe('Edge Cases', () => {
    it('should handle terms with missing required fields gracefully', async () => {
      const incompleteTerms = [
        {
          id: 'test-id',
          name: 'Test Term',
          // Missing other required fields
        },
      ];
      Object.assign(mockUseGlossaryStore, {
        glossaryChildTerms: incompleteTerms,
      });

      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        const table = screen.getByTestId('glossary-terms-table');

        expect(table).toBeInTheDocument();
      });
    });

    it('should handle terms with undefined description gracefully', async () => {
      const termsWithUndefinedDescription = [
        {
          ...mockedGlossaryTerms[0],
          description: undefined,
        },
      ];
      Object.assign(mockUseGlossaryStore, {
        glossaryChildTerms: termsWithUndefinedDescription,
      });

      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        const table = screen.getByTestId('glossary-terms-table');

        expect(table).toBeInTheDocument();
      });

      // Should show no-description placeholder instead of crashing
      expect(screen.getByText('label.no-description')).toBeInTheDocument();
    });

    it('should handle terms with null description gracefully', async () => {
      const termsWithNullDescription = [
        {
          ...mockedGlossaryTerms[0],
          description: null,
        },
      ];
      Object.assign(mockUseGlossaryStore, {
        glossaryChildTerms: termsWithNullDescription,
      });

      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        const table = screen.getByTestId('glossary-terms-table');

        expect(table).toBeInTheDocument();
      });

      // Should show no-description placeholder instead of crashing
      expect(screen.getByText('label.no-description')).toBeInTheDocument();
    });

    it('should handle non-array glossaryChildTerms gracefully', async () => {
      mockUseGlossaryStore.glossaryChildTerms =
        null as unknown as ModifiedGlossaryTerm[];

      render(<GlossaryTermTab isGlossary={false} />, {
        wrapper: MemoryRouter,
      });

      // Should show the table even when glossaryChildTerms is not an array
      // The component handles this by returning an empty array for glossaryTerms
      await waitFor(() => {
        expect(screen.getByTestId('glossary-terms-table')).toBeInTheDocument();
      });
    });
  });

  describe('Search & Hierarchy Reconciliation (#37909)', () => {
    const parentFqn = 'Business Glossary.AcmeParent';
    const childFqn = 'Business Glossary.AcmeParent.AcmeChild';
    const siblingFqn = 'Business Glossary.AcmeParent.AcmeSibling';

    const parentTerm: ModifiedGlossaryTerm = {
      ...mockedGlossaryTerms[0],
      id: 'acme-parent-id',
      name: 'AcmeParent',
      displayName: 'Acme Platform',
      fullyQualifiedName: parentFqn,
      childrenCount: 2,
      children: undefined,
    };

    const childTerm: ModifiedGlossaryTerm = {
      ...mockedGlossaryTerms[1],
      id: 'acme-child-id',
      name: 'AcmeChild',
      displayName: 'ACME:Platform data',
      fullyQualifiedName: childFqn,
      childrenCount: 0,
      children: undefined,
    };

    const siblingTerm: ModifiedGlossaryTerm = {
      ...mockedGlossaryTerms[1],
      id: 'acme-sibling-id',
      name: 'AcmeSibling',
      displayName: 'Platform Metrics',
      fullyQualifiedName: siblingFqn,
      childrenCount: 0,
      children: undefined,
    };

    beforeEach(() => {
      mockSetGlossaryChildTerms.mockImplementation((terms) => {
        mockUseGlossaryStore.glossaryChildTerms = terms;
      });
    });

    afterEach(() => {
      mockSetGlossaryChildTerms.mockReset();
      jest.clearAllTimers();
    });

    it('deduplicates an expanded child term in search results and restores it at root on collapse', async () => {
      mockGetFirstLevelGlossaryTermsPaginated.mockResolvedValue({
        data: [parentTerm],
        paging: { total: 1, after: null },
      });
      mockSearchGlossaryTermsPaginated.mockResolvedValue({
        data: [parentTerm, childTerm],
        paging: { total: 2, after: null },
      });
      mockGetGlossaryTermChildrenLazy.mockResolvedValue({
        data: [childTerm, siblingTerm],
        paging: { after: null },
      });

      const { container } = render(<GlossaryTermTab isGlossary />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        expect(screen.getByTestId('Acme Platform')).toBeInTheDocument();
      });

      const searchInput = screen.getByPlaceholderText('label.search-entity');
      fireEvent.change(searchInput, { target: { value: 'acme' } });

      await waitFor(() => {
        expect(mockSearchGlossaryTermsPaginated).toHaveBeenCalledWith(
          expect.objectContaining({
            q: 'acme',
            fields:
              'relatedTerms,reviewers,owners,tags,usageCount,domains,extension,childrenCount,effectiveProperties',
          })
        );
        expect(screen.getByTestId('ACME:Platform data')).toBeInTheDocument();
      });

      const rootChildRowsBeforeExpand = container.querySelectorAll(
        `[data-row-key="${childFqn}"]`
      );

      expect(rootChildRowsBeforeExpand).toHaveLength(1);
      expect(rootChildRowsBeforeExpand[0]).toHaveAttribute('data-level', '0');

      const parentRow = container.querySelector(
        `[data-row-key="${parentFqn}"]`
      ) as HTMLElement;
      fireEvent.click(within(parentRow).getByTestId('expand-icon'));

      await waitFor(() => {
        expect(screen.getByTestId('Platform Metrics')).toBeInTheDocument();
      });

      expect(screen.getAllByTestId('ACME:Platform data')).toHaveLength(1);

      const childRowsWhileExpanded = container.querySelectorAll(
        `[data-row-key="${childFqn}"]`
      );

      expect(childRowsWhileExpanded).toHaveLength(1);
      expect(childRowsWhileExpanded[0]).toHaveAttribute('data-level', '1');

      // Collapsing Parent while search is still active restores Parent.Child at root
      const expandedParentRow = container.querySelector(
        `[data-row-key="${parentFqn}"]`
      ) as HTMLElement;
      fireEvent.click(within(expandedParentRow).getByTestId('expand-icon'));

      await waitFor(() => {
        expect(
          screen.queryByTestId('Platform Metrics')
        ).not.toBeInTheDocument();
      });

      const childRowsAfterCollapse = container.querySelectorAll(
        `[data-row-key="${childFqn}"]`
      );

      expect(childRowsAfterCollapse).toHaveLength(1);
      expect(childRowsAfterCollapse[0]).toHaveAttribute('data-level', '0');
    });

    it('preserves loaded children on both parents when two terms are expanded concurrently', async () => {
      const parentOneFqn = 'Business Glossary.ParentOne';
      const parentTwoFqn = 'Business Glossary.ParentTwo';
      const parentOne: ModifiedGlossaryTerm = {
        ...parentTerm,
        id: 'p1-id',
        name: 'ParentOne',
        displayName: 'Parent One',
        fullyQualifiedName: parentOneFqn,
        childrenCount: 1,
      };
      const parentTwo: ModifiedGlossaryTerm = {
        ...parentTerm,
        id: 'p2-id',
        name: 'ParentTwo',
        displayName: 'Parent Two',
        fullyQualifiedName: parentTwoFqn,
        childrenCount: 1,
      };
      const childOne: ModifiedGlossaryTerm = {
        ...childTerm,
        id: 'c1-id',
        name: 'ChildOne',
        displayName: 'Child One',
        fullyQualifiedName: `${parentOneFqn}.ChildOne`,
      };
      const childTwo: ModifiedGlossaryTerm = {
        ...childTerm,
        id: 'c2-id',
        name: 'ChildTwo',
        displayName: 'Child Two',
        fullyQualifiedName: `${parentTwoFqn}.ChildTwo`,
      };

      mockGetFirstLevelGlossaryTermsPaginated.mockResolvedValue({
        data: [parentOne, parentTwo],
        paging: { total: 2, after: null },
      });

      let resolveFirstExpand!: (value: unknown) => void;
      let resolveSecondExpand!: (value: unknown) => void;

      mockGetGlossaryTermChildrenLazy.mockImplementation((fqn: string) => {
        if (fqn === parentOneFqn) {
          return new Promise((resolve) => {
            resolveFirstExpand = resolve;
          });
        }

        return new Promise((resolve) => {
          resolveSecondExpand = resolve;
        });
      });

      const { container } = render(<GlossaryTermTab isGlossary />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        expect(screen.getByTestId('Parent One')).toBeInTheDocument();
        expect(screen.getByTestId('Parent Two')).toBeInTheDocument();
      });

      const rowOne = container.querySelector(
        `[data-row-key="${parentOneFqn}"]`
      ) as HTMLElement;
      const rowTwo = container.querySelector(
        `[data-row-key="${parentTwoFqn}"]`
      ) as HTMLElement;

      // Trigger both expansions before either lazy request resolves
      fireEvent.click(within(rowOne).getByTestId('expand-icon'));
      fireEvent.click(within(rowTwo).getByTestId('expand-icon'));

      await waitFor(() => {
        expect(mockGetGlossaryTermChildrenLazy).toHaveBeenCalledTimes(2);
      });

      await act(async () => {
        resolveFirstExpand({ data: [childOne], paging: { after: null } });
        resolveSecondExpand({ data: [childTwo], paging: { after: null } });
      });

      await waitFor(() => {
        expect(screen.getByTestId('Child One')).toBeInTheDocument();
        expect(screen.getByTestId('Child Two')).toBeInTheDocument();
      });
    });

    it('discards stale fetchChildTerms responses after search query changes', async () => {
      const otherTerm: ModifiedGlossaryTerm = {
        ...childTerm,
        id: 'other-id',
        name: 'OtherTerm',
        displayName: 'Other Search Hit',
        fullyQualifiedName: 'Business Glossary.OtherTerm',
      };

      mockGetFirstLevelGlossaryTermsPaginated.mockResolvedValue({
        data: [parentTerm],
        paging: { total: 1, after: null },
      });
      // Include parentTerm in the superseding search page so an unguarded
      // fetchChildTerms would still find parentFqn and attach stale children.
      mockSearchGlossaryTermsPaginated.mockResolvedValue({
        data: [parentTerm, otherTerm],
        paging: { total: 2, after: null },
      });

      let resolveStaleChildFetch!: (value: unknown) => void;
      mockGetGlossaryTermChildrenLazy.mockReturnValueOnce(
        new Promise((resolve) => {
          resolveStaleChildFetch = resolve;
        })
      );

      const { container } = render(<GlossaryTermTab isGlossary />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        expect(screen.getByTestId('Acme Platform')).toBeInTheDocument();
      });

      const parentRow = container.querySelector(
        `[data-row-key="${parentFqn}"]`
      ) as HTMLElement;
      fireEvent.click(within(parentRow).getByTestId('expand-icon'));

      await waitFor(() => {
        expect(mockGetGlossaryTermChildrenLazy).toHaveBeenCalledWith(
          parentFqn,
          50,
          undefined
        );
      });

      // Change search query before the child fetch settles
      const searchInput = screen.getByPlaceholderText('label.search-entity');
      fireEvent.change(searchInput, { target: { value: 'other' } });

      await waitFor(() => {
        expect(screen.getByTestId('Other Search Hit')).toBeInTheDocument();
        expect(screen.getByTestId('Acme Platform')).toBeInTheDocument();
      });

      mockSetGlossaryChildTerms.mockClear();

      await act(async () => {
        resolveStaleChildFetch({
          data: [childTerm, siblingTerm],
          paging: { after: null },
        });
      });

      expect(mockSetGlossaryChildTerms).not.toHaveBeenCalled();
      expect(screen.queryByTestId('Platform Metrics')).not.toBeInTheDocument();
    });

    it('keeps loadingChildren active when an earlier fetchChildTerms for the same parent is superseded', async () => {
      mockGetFirstLevelGlossaryTermsPaginated.mockResolvedValue({
        data: [parentTerm],
        paging: { total: 1, after: null },
      });

      let resolveFirstChildFetch!: (value: unknown) => void;
      let resolveSecondChildFetch!: (value: unknown) => void;
      mockGetGlossaryTermChildrenLazy
        .mockReturnValueOnce(
          new Promise((resolve) => {
            resolveFirstChildFetch = resolve;
          })
        )
        .mockReturnValueOnce(
          new Promise((resolve) => {
            resolveSecondChildFetch = resolve;
          })
        );

      const { container } = render(<GlossaryTermTab isGlossary />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        expect(screen.getByTestId('Acme Platform')).toBeInTheDocument();
      });

      const parentRow = container.querySelector(
        `[data-row-key="${parentFqn}"]`
      ) as HTMLElement;
      const expandButton = within(parentRow).getByTestId(
        'expand-icon'
      ) as HTMLButtonElement;

      // Two rapid clicks in one frame trigger two overlapping fetchChildTerms
      // calls for the same parentFQN before React commits setLoadingChildren.
      act(() => {
        expandButton.click();
        expandButton.click();
      });

      await waitFor(() => {
        expect(mockGetGlossaryTermChildrenLazy).toHaveBeenCalledTimes(2);
      });

      const activeParentRow = () =>
        container.querySelector(`[data-row-key="${parentFqn}"]`) as HTMLElement;

      expect(within(activeParentRow()).getByText('Loader')).toBeInTheDocument();

      mockSetGlossaryChildTerms.mockClear();

      // Resolving the superseded first request must neither write children nor
      // clear loadingChildren[parentFqn] while the second request is in flight.
      await act(async () => {
        resolveFirstChildFetch({
          data: [childTerm],
          paging: { after: null },
        });
      });

      expect(mockSetGlossaryChildTerms).not.toHaveBeenCalled();
      expect(within(activeParentRow()).getByText('Loader')).toBeInTheDocument();

      await act(async () => {
        resolveSecondChildFetch({
          data: [childTerm, siblingTerm],
          paging: { after: null },
        });
      });

      await waitFor(() => {
        expect(
          within(activeParentRow()).queryByText('Loader')
        ).not.toBeInTheDocument();
        expect(screen.getByTestId('Platform Metrics')).toBeInTheDocument();
      });
    });

    it('discards stale fetchChildTerms responses when only activeGlossary changes during active search', async () => {
      mockGetFirstLevelGlossaryTermsPaginated.mockResolvedValue({
        data: [parentTerm],
        paging: { total: 1, after: null },
      });
      mockSearchGlossaryTermsPaginated.mockResolvedValue({
        data: [parentTerm],
        paging: { total: 1, after: null },
      });

      let resolveStaleChildFetch!: (value: unknown) => void;
      mockGetGlossaryTermChildrenLazy.mockReturnValueOnce(
        new Promise((resolve) => {
          resolveStaleChildFetch = resolve;
        })
      );

      const { container, rerender } = render(<GlossaryTermTab isGlossary />, {
        wrapper: MemoryRouter,
      });

      await waitFor(() => {
        expect(screen.getByTestId('Acme Platform')).toBeInTheDocument();
      });

      const searchInput = screen.getByPlaceholderText('label.search-entity');
      fireEvent.change(searchInput, { target: { value: 'acme' } });

      await waitFor(() => {
        expect(mockSearchGlossaryTermsPaginated).toHaveBeenCalled();
      });

      const parentRow = container.querySelector(
        `[data-row-key="${parentFqn}"]`
      ) as HTMLElement;
      fireEvent.click(within(parentRow).getByTestId('expand-icon'));

      await waitFor(() => {
        expect(mockGetGlossaryTermChildrenLazy).toHaveBeenCalledWith(
          parentFqn,
          50,
          undefined
        );
      });

      mockSetGlossaryChildTerms.mockClear();

      // When searchTerm is non-empty, switching activeGlossary does not trigger
      // the non-search mount effect, isolating the activeGlossary FQN guard.
      mockUseGlossaryStore.activeGlossary = {
        ...mockedGlossaryTerms[1],
        fullyQualifiedName: 'Switched Glossary',
      };
      rerender(<GlossaryTermTab isGlossary />);

      await act(async () => {
        resolveStaleChildFetch({
          data: [childTerm, siblingTerm],
          paging: { after: null },
        });
      });

      expect(mockSetGlossaryChildTerms).not.toHaveBeenCalled();
    });
  });
});
