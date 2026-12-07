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
  render,
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import React from 'react';
import { getDatabases } from '../../../rest/databaseAPI';
import { getServiceByFQN, restoreService } from '../../../rest/serviceAPI';
import { getTopics } from '../../../rest/topicsAPI';
import { EXTENSION_POINTS } from '../../../utils/ExtensionPointTypes';
import serviceUtilClassBase from '../../../utils/ServiceUtilClassBase';
import { showErrorToast, showSuccessToast } from '../../../utils/ToastUtils';
import ConnectionServiceDetailsPage from './ConnectionServiceDetailsPage';
import { DATA_ASSETS_TAB_KEY } from './useServiceAssetCounts';

// ── Mock Data ─────────────────────────────────────────────────────────────

const MOCK_SERVICE = {
  id: 'svc-1',
  name: 'test-service',
  fullyQualifiedName: 'test-service',
  serviceType: 'Mysql',
  connection: { config: {} },
};

// ── Mocks ────────────────────────────────────────────────────────────────

const mockNavigate = jest.fn();
let mockTabParam: string | undefined = undefined;
let mockServiceCategory = 'databaseServices';
let mockFqn = 'test-service';
const mockPermissions: { database: Record<string, boolean> } = { database: {} };
const FULL_SERVICE_PERMISSION = { EditAll: true, Delete: true, ViewAll: true };
let mockServicePermission: Record<string, boolean> = FULL_SERVICE_PERMISSION;
// Stable like the real provider's memoised getter: a fresh function per render would refetch forever.
const mockGetEntityPermissionByFqn = jest.fn(() =>
  Promise.resolve(mockServicePermission)
);
const mockTableFilters: { showDeletedTables: boolean; schema?: string } = {
  showDeletedTables: false,
};
const mockSetFilters = jest.fn();
const mockPagingCursor: { cursorType?: string; cursorValue?: string } = {};
const mockHandlePageChange = jest.fn();
// Stable like the real hook's `setPaging`: a fresh function per render would refetch forever.
const mockHandlePagingChange = jest.fn();

jest.mock('react-router-dom', () => ({
  useNavigate: () => mockNavigate,
  useParams: () => ({
    serviceCategory: mockServiceCategory,
    fqn: mockFqn,
    tab: mockTabParam,
  }),
}));

jest.mock('../../../context/PermissionProvider/PermissionProvider', () => ({
  usePermissionProvider: () => ({
    permissions: mockPermissions,
    getEntityPermissionByFqn: mockGetEntityPermissionByFqn,
  }),
}));

const contributionsByPoint: Record<string, unknown[]> = {};

const mockGetContributions = jest.fn(
  (extensionPointId: string) => contributionsByPoint[extensionPointId] ?? []
);

jest.mock(
  '../../Settings/Applications/ApplicationsProvider/ApplicationsProvider',
  () => ({
    useApplicationsProvider: () => ({
      extensionRegistry: { getContributions: mockGetContributions },
    }),
  })
);

// jest.mock factories are hoisted above module-scope const declarations, so the mock service
// object is inlined here rather than shared with the MOCK_SERVICE const used later in assertions.
jest.mock('../../../rest/serviceAPI', () => ({
  getServiceByFQN: jest.fn().mockResolvedValue({
    id: 'svc-1',
    name: 'test-service',
    fullyQualifiedName: 'test-service',
    serviceType: 'Mysql',
    connection: { config: {} },
    owners: [],
    tags: [],
  }),
  patchService: jest.fn().mockResolvedValue({
    id: 'svc-1',
    name: 'test-service',
    fullyQualifiedName: 'test-service',
    serviceType: 'Mysql',
    connection: { config: {} },
  }),
  restoreService: jest.fn().mockResolvedValue({
    jobId: 'restore-job-1',
    message: 'Restore initiated successfully.',
  }),
  exportDatabaseServiceDetailsInCSV: jest.fn(),
}));

jest.mock('../../../rest/databaseAPI', () => ({
  getDatabases: jest.fn().mockResolvedValue({ data: [], paging: {} }),
}));

jest.mock('../../../rest/topicsAPI', () => ({
  getTopics: jest.fn().mockResolvedValue({ data: [], paging: {} }),
}));

jest.mock('../../../rest/dashboardAPI', () => ({
  getDashboards: jest.fn().mockResolvedValue({ data: [], paging: {} }),
}));

jest.mock('../../../rest/pipelineAPI', () => ({
  getPipelines: jest.fn().mockResolvedValue({ data: [], paging: {} }),
}));

jest.mock('../../../rest/mlModelAPI', () => ({
  getMlModels: jest.fn().mockResolvedValue({ data: [], paging: {} }),
}));

jest.mock('../../../rest/storageAPI', () => ({
  getContainers: jest.fn().mockResolvedValue({ data: [], paging: {} }),
}));

jest.mock('../../../rest/SearchIndexAPI', () => ({
  getSearchIndexes: jest.fn().mockResolvedValue({ data: [], paging: {} }),
}));

jest.mock('../../../rest/apiCollectionsAPI', () => ({
  getApiCollections: jest.fn().mockResolvedValue({ data: [], paging: {} }),
}));

jest.mock('../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showInfoToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));

jest.mock('../../../utils/EntityDisplayUtils', () => ({
  getServiceLogo: jest.fn(() => null),
}));

jest.mock('../../../utils/ConnectionsRouterClassBase', () => ({
  __esModule: true,
  default: {
    getEditConnectionPath: jest.fn(() => '/edit-connection'),
  },
}));

jest.mock('../../../hooks/paging/usePaging', () => ({
  usePaging: () => ({
    paging: { total: 0 },
    pageSize: 15,
    currentPage: 1,
    handlePagingChange: mockHandlePagingChange,
    handlePageChange: mockHandlePageChange,
    pagingCursor: mockPagingCursor,
  }),
}));

jest.mock('../../../hooks/useTableFilters', () => ({
  useTableFilters: () => ({
    filters: mockTableFilters,
    setFilters: mockSetFilters,
  }),
}));

jest.mock('@openmetadata/ui-core-components', () => {
  const TabSelect = React.createContext<(key: string) => void>(() => undefined);

  const Tabs = Object.assign(
    ({
      children,
      onSelectionChange,
    }: {
      children: React.ReactNode;
      onSelectionChange?: (key: string) => void;
    }) => (
      <TabSelect.Provider value={onSelectionChange ?? (() => undefined)}>
        {children}
      </TabSelect.Provider>
    ),
    {
      List: ({ children }: { children: React.ReactNode }) => (
        <div role="tablist">{children}</div>
      ),
      Item: ({
        id,
        label,
        badge,
      }: {
        id: string;
        label: React.ReactNode;
        badge?: number;
      }) => {
        const onSelect = React.useContext(TabSelect);

        return (
          <button type="button" onClick={() => onSelect(id)}>
            {label}
            {badge === undefined ? null : (
              <span data-testid={`tab-badge-${id}`}>{badge}</span>
            )}
          </button>
        );
      },
      Panel: ({ children }: { children: React.ReactNode }) => <>{children}</>,
    }
  );

  return {
    Badge: ({
      children,
      'data-testid': testId,
    }: {
      children: React.ReactNode;
      'data-testid'?: string;
    }) => <span data-testid={testId}>{children}</span>,
    Button: ({
      children,
      isDisabled,
      onClick,
      onPress,
      'data-testid': testId,
    }: {
      children: React.ReactNode;
      isDisabled?: boolean;
      onClick?: () => void;
      onPress?: () => void;
      'data-testid'?: string;
    }) => (
      <button
        data-testid={testId}
        disabled={isDisabled}
        type="button"
        onClick={onClick ?? onPress}>
        {children}
      </button>
    ),
    Dropdown: {
      Root: ({ children }: { children: React.ReactNode }) => (
        <div>{children}</div>
      ),
      Popover: ({ children }: { children: React.ReactNode }) => (
        <div>{children}</div>
      ),
      Menu: ({ children }: { children: React.ReactNode }) => (
        <div>{children}</div>
      ),
      Item: ({
        label,
        isDisabled,
        onAction,
      }: {
        label: string;
        isDisabled?: boolean;
        onAction?: () => void;
      }) => (
        <button disabled={isDisabled} type="button" onClick={onAction}>
          {label}
        </button>
      ),
    },
    Box: ({ children }: { children: React.ReactNode }) => <div>{children}</div>,
    Typography: ({ children }: { children: React.ReactNode }) => (
      <span>{children}</span>
    ),
    // The lazy Test connection button's placeholder.
    Skeleton: ({ children }: { children?: React.ReactNode }) => (
      <span aria-hidden="true">{children}</span>
    ),
    FeaturedIcon: ({ icon }: { icon?: React.ReactNode }) => <div>{icon}</div>,
    Tabs,
    PageLayout: Object.assign(
      ({ children }: { children: React.ReactNode }) => <div>{children}</div>,
      {
        PageHeader: ({
          icon,
          title,
          badge,
          meta,
          actions,
          subtitle,
          footer,
        }: {
          icon?: React.ReactNode;
          title?: React.ReactNode;
          badge?: React.ReactNode;
          meta?: React.ReactNode;
          actions?: React.ReactNode;
          subtitle?: React.ReactNode;
          footer?: React.ReactNode;
        }) => (
          <div data-testid="service-header">
            {icon}
            {title}
            {badge}
            {meta}
            {actions}
            {subtitle}
            {footer}
          </div>
        ),
        Content: ({ children }: { children: React.ReactNode }) => (
          <div>{children}</div>
        ),
      }
    ),
  };
});

jest.mock('../../common/HeaderBreadcrumb/HeaderBreadcrumb.component', () => ({
  __esModule: true,
  default: () => <nav data-testid="breadcrumb" />,
}));

jest.mock('../../common/Loader/Loader', () => ({
  __esModule: true,
  default: () => <div data-testid="loader" />,
}));

const mockDeleteEntityModal = jest.fn();
jest.mock('../../common/DeleteWidget/DeleteEntityModal', () => ({
  __esModule: true,
  default: (props: { allowSoftDelete?: boolean }) => {
    mockDeleteEntityModal(props);

    return (
      <div data-testid="delete-modal">
        {props.allowSoftDelete ? 'soft-and-hard-delete' : 'hard-delete-only'}
      </div>
    );
  },
}));

const mockAnnouncementDrawer = jest.fn();
jest.mock(
  '../../common/EntityPageInfos/AnnouncementDrawer/AnnouncementDrawer',
  () => ({
    __esModule: true,
    default: (props: Record<string, unknown>) => {
      mockAnnouncementDrawer(props);

      return <div data-testid="announcement-drawer" />;
    },
  })
);

const mockAnnouncementsBanner = jest.fn();
jest.mock(
  '../../common/AnnouncementsWidget/AnnouncementsWidgetV3Body.component',
  () => ({
    __esModule: true,
    default: (props: Record<string, unknown>) => {
      mockAnnouncementsBanner(props);

      return <div data-testid="entity-header-announcements" />;
    },
  })
);

const mockAnnouncements = [{ id: 'announcement-1' }];
const mockRefetchAnnouncements = jest.fn();
const mockUseActiveAnnouncements = jest.fn((..._args: unknown[]) => ({
  announcements: mockAnnouncements,
  refetch: mockRefetchAnnouncements,
}));
jest.mock('../../../hooks/useActiveAnnouncements', () => ({
  useActiveAnnouncements: (...args: unknown[]) =>
    mockUseActiveAnnouncements(...args),
}));

jest.mock(
  '../../common/HeaderVersionButton/HeaderVersionButton.component',
  () => ({
    HeaderVersionButton: ({
      version,
      onClick,
    }: {
      version: string;
      onClick: () => void;
    }) => (
      <button data-testid="version-btn" type="button" onClick={onClick}>
        {version}
      </button>
    ),
  })
);

const mockServiceFollowButton = jest.fn();
jest.mock('./ServiceFollowButton', () => ({
  ServiceFollowButton: (props: Record<string, unknown>) => {
    mockServiceFollowButton(props);

    return <div data-testid="entity-follow-button" />;
  },
}));

jest.mock('../../common/TestConnection/TestConnection', () => ({
  __esModule: true,
  default: ({
    extraInfo,
    isTestingDisabled,
  }: {
    extraInfo?: string;
    isTestingDisabled?: boolean;
  }) => (
    <>
      <span data-testid="test-connection-extra-info">{extraInfo}</span>
      <span data-testid="test-connection-disabled">
        {String(isTestingDisabled)}
      </span>
    </>
  ),
}));

jest.mock('../../Modals/EntityNameModal/EntityNameModal.component', () => ({
  __esModule: true,
  default: () => null,
}));

const mockServiceConnectionDetails = jest.fn();

jest.mock(
  '../../Settings/Services/ServiceConnectionDetails/ServiceConnectionDetails.component',
  () => ({
    __esModule: true,
    default: (props: Record<string, unknown>) => {
      mockServiceConnectionDetails(props);

      return null;
    },
  })
);

const mockDataModelTable = jest.fn();
jest.mock('../../Dashboard/DataModel/DataModels/DataModelsTable', () => ({
  __esModule: true,
  default: (props: Record<string, unknown>) => {
    mockDataModelTable(props);

    return <div data-testid="data-model-table" />;
  },
}));

const mockServiceFilesTab = jest.fn();
const mockServiceSpreadsheetsTab = jest.fn();
jest.mock('./ServiceDriveAssetTabs', () => ({
  ServiceFilesTab: (props: Record<string, unknown>) => {
    mockServiceFilesTab(props);

    return <div data-testid="service-files-tab" />;
  },
  ServiceSpreadsheetsTab: (props: Record<string, unknown>) => {
    mockServiceSpreadsheetsTab(props);

    return <div data-testid="service-spreadsheets-tab" />;
  },
}));

let mockAssetCounts: Record<string, number> = {};
const mockUseServiceAssetCounts = jest.fn(
  (..._args: unknown[]) => mockAssetCounts
);
jest.mock('./useServiceAssetCounts', () => ({
  ...jest.requireActual('./useServiceAssetCounts'),
  useServiceAssetCounts: (...args: unknown[]) =>
    mockUseServiceAssetCounts(...args),
}));

let mockIsAdminUser = true;
jest.mock('../../../hooks/authHooks', () => ({
  useAuth: () => ({ isAdminUser: mockIsAdminUser }),
}));

let mockCurrentUser: { id: string; teams?: { id: string }[] } = {
  id: 'user-1',
};
jest.mock('../../../hooks/useApplicationStore', () => ({
  useApplicationStore: () => ({ currentUser: mockCurrentUser }),
}));

let mockAgentCounts = { metadata: 0, collateAI: 0 };
const mockUseServiceAgents = jest.fn();
jest.mock('./useServiceAgents', () => ({
  useServiceAgents: (...args: unknown[]) => {
    mockUseServiceAgents(...args);

    return {
      agentCounts: mockAgentCounts,
      autoPilotAction: { isDisabled: false, isLoading: false },
      collateAgentsList: [],
      ingestionPipelines: [],
      isCollateAgentLoading: false,
      isIngestionPipelineLoading: false,
    };
  },
}));

jest.mock('./ServiceAgentsTab', () => ({
  __esModule: true,
  default: () => <div data-testid="service-agents-tab" />,
}));

jest.mock('../../ServiceInsights/ServiceInsightsTab', () => ({
  __esModule: true,
  default: () => <div data-testid="service-insights-tab" />,
}));

jest.mock('./ServiceAutoPilotButton', () => ({
  __esModule: true,
  default: () => <div data-testid="service-auto-pilot-button" />,
}));

const mockDataAssetsTab = jest.fn();
jest.mock('./DataAssetsTab', () => ({
  __esModule: true,
  default: (props: {
    data: { name: string }[];
    onShowDeletedChange: (value: boolean) => void;
  }) => {
    mockDataAssetsTab(props);
    const { data, onShowDeletedChange } = props;

    return (
      <div data-testid="data-assets-tab">
        <button onClick={() => onShowDeletedChange(true)}>show-deleted</button>
        {data.map(({ name }) => (
          <span key={name}>{name}</span>
        ))}
      </div>
    );
  },
}));

// Exercises the owner/domain/tier editing UI on its own OSS primitives (DomainSelectableList,
// OwnerLabel, TierCard, UserTeamSelectableList) — out of scope for this frame test, and rendering
// it for real here would pull in every icon those primitives import.
jest.mock('./DataAssetHeaderDetailsRow/DataAssetHeaderDetailsRow', () => ({
  __esModule: true,
  default: ({
    canEditDomains,
    canEditOwners,
    canEditTier,
  }: Record<'canEditDomains' | 'canEditOwners' | 'canEditTier', boolean>) => (
    <div
      data-can-edit-domains={String(canEditDomains)}
      data-can-edit-owners={String(canEditOwners)}
      data-can-edit-tier={String(canEditTier)}
      data-testid="entity-meta-strip"
    />
  ),
}));

jest.mock('@openmetadata/ui-core-components/icons', () => ({
  Loading01: () => null,
  Settings01: () => null,
}));

jest.mock('../../../constants/constants', () => ({
  INITIAL_PAGING_VALUE: 1,
  INITIAL_TABLE_FILTERS: { showDeletedTables: false },
  pagingObject: {},
}));

jest.mock('fast-json-patch', () => ({ compare: jest.fn(() => []) }));

// ROUTES comes from the constants mocked above; the path itself is RouterUtils' to test.
jest.mock('../../../utils/RouterUtils', () => ({
  ...jest.requireActual('../../../utils/RouterUtils'),
  getServiceVersionPath: (category: string, fqn: string, version: string) =>
    `/service/${category}/${fqn}/versions/${version}`,
}));

// Holds each list request open until the test resolves it — by index, in request order — so a
// request can be made to resolve after the one that followed it.
type ResolveList = (names: string[]) => void;

const toListResponse = (names: string[]) => ({
  data: names.map((name) => ({ name })),
  paging: {},
});

const deferListResponses = (count: number): ResolveList[] => {
  const resolvers: ResolveList[] = [];
  const deferred = () =>
    new Promise((resolve) => {
      resolvers.push((names) => resolve(toListResponse(names)));
    });
  for (let i = 0; i < count; i++) {
    (getDatabases as jest.Mock).mockImplementationOnce(deferred);
  }

  return resolvers;
};

// ── Tests ─────────────────────────────────────────────────────────────────

const CONTRIBUTED_TAB = {
  key: 'sql-studio',
  label: 'SQL Studio',
  component: () => <div data-testid="sql-studio-tab" />,
  condition: () => true,
};

const tabLabels = () =>
  within(screen.getByRole('tablist'))
    .getAllByRole('button')
    .map((tab) => tab.textContent);

// The footer slot's measured height. jsdom lays nothing out, so the measuring itself is
// useSlotInset's own test; here it only feeds the page.
let mockFooterInset = 0;
jest.mock('../hooks/useSlotInset', () => ({
  useSlotInset: () => ({ ref: jest.fn(), inset: mockFooterInset }),
}));

describe('ConnectionServiceDetailsPage', () => {
  beforeEach(() => {
    mockFooterInset = 0;
    jest.clearAllMocks();
    mockTabParam = DATA_ASSETS_TAB_KEY;
    mockIsAdminUser = true;
    mockCurrentUser = { id: 'user-1' };
    mockServiceCategory = 'databaseServices';
    mockFqn = 'test-service';
    mockPermissions.database = {};
    mockServicePermission = FULL_SERVICE_PERMISSION;
    mockTableFilters.showDeletedTables = false;
    delete mockTableFilters.schema;
    delete mockPagingCursor.cursorType;
    delete mockPagingCursor.cursorValue;
    mockAssetCounts = {};
    Object.keys(contributionsByPoint).forEach(
      (key) => delete contributionsByPoint[key]
    );
  });

  const renderOnDataAssets = async () => {
    await act(async () => {
      render(<ConnectionServiceDetailsPage />);
    });
    await waitFor(() =>
      expect(screen.getByTestId('data-assets-tab')).toBeInTheDocument()
    );
  };

  it('resolves a soft-deleted service instead of 404ing on it', async () => {
    await act(async () => {
      render(<ConnectionServiceDetailsPage />);
    });

    // The default include is NonDeleted, which makes a deleted service unfetchable — the page
    // then renders nothing but an error toast, even though its description, owners, tags and
    // data assets all still exist. Classic service details fetches with All for the same reason.
    expect(getServiceByFQN).toHaveBeenCalledWith(
      expect.anything(),
      expect.anything(),
      expect.objectContaining({ include: 'all' })
    );
  });

  it('defaults to the data assets tab when nothing is contributed and there is no tab param', async () => {
    mockTabParam = undefined;

    await act(async () => {
      render(<ConnectionServiceDetailsPage />);
    });

    await waitFor(() => {
      expect(screen.getByTestId('data-assets-tab')).toBeInTheDocument();
    });

    expect(
      screen.queryByTestId('service-insights-tab')
    ).not.toBeInTheDocument();
  });

  it('falls back to the default tab for an invalid tab param', async () => {
    mockTabParam = 'nonexistent';

    await act(async () => {
      render(<ConnectionServiceDetailsPage />);
    });

    await waitFor(() => {
      expect(screen.getByTestId('data-assets-tab')).toBeInTheDocument();
    });
  });

  it('passes the service ingestion runner to the connection test', async () => {
    const extraInfoSpy = jest
      .spyOn(serviceUtilClassBase, 'getServiceExtraInfo')
      .mockReturnValue({ name: 'hybrid-runner' } as ReturnType<
        typeof serviceUtilClassBase.getServiceExtraInfo
      >);
    mockTabParam = 'connection';

    await act(async () => {
      render(<ConnectionServiceDetailsPage />);
    });

    await waitFor(() => {
      expect(
        screen.getByTestId('test-connection-extra-info')
      ).toHaveTextContent('hybrid-runner');
    });
    extraInfoSpy.mockRestore();
  });

  it('keeps the connection test disabled until the ingestion runners load', async () => {
    let finishExtraInfo: () => void = () => undefined;
    const loadSpy = jest
      .spyOn(serviceUtilClassBase, 'getExtraInfo')
      .mockReturnValue(
        new Promise<void>((resolve) => {
          finishExtraInfo = resolve;
        })
      );
    const extraInfoSpy = jest
      .spyOn(serviceUtilClassBase, 'getServiceExtraInfo')
      .mockReturnValue({ name: 'hybrid-runner' } as ReturnType<
        typeof serviceUtilClassBase.getServiceExtraInfo
      >);
    mockTabParam = 'connection';

    await act(async () => {
      render(<ConnectionServiceDetailsPage />);
    });

    expect(screen.getByTestId('test-connection-disabled')).toHaveTextContent(
      'true'
    );

    await act(async () => finishExtraInfo());

    await waitFor(() => {
      expect(
        screen.getByTestId('test-connection-extra-info')
      ).toHaveTextContent('hybrid-runner');
      expect(screen.getByTestId('test-connection-disabled')).toHaveTextContent(
        'false'
      );
    });
    loadSpy.mockRestore();
    extraInfoSpy.mockRestore();
  });

  it('switches to the connection tab and updates the URL', async () => {
    await act(async () => {
      render(<ConnectionServiceDetailsPage />);
    });

    await waitFor(() => {
      expect(screen.getByTestId('data-assets-tab')).toBeInTheDocument();
    });

    // i18n returns literal keys in test env — tab label is "label.connection"
    const connectionBtn = screen.getByRole('button', {
      name: /label\.connection/i,
    });

    fireEvent.click(connectionBtn);

    expect(mockNavigate).toHaveBeenCalledWith(
      '/connections/databaseServices/test-service/connection'
    );

    await waitFor(() => {
      expect(screen.getByTestId('edit-connection-button')).toBeInTheDocument();
    });
  });

  describe('secondary asset tabs', () => {
    const renderPage = async () => {
      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });
      await waitFor(() =>
        expect(screen.getByRole('tablist')).toBeInTheDocument()
      );
    };

    it('offers a dashboard service its data models, right after its dashboards', async () => {
      mockServiceCategory = 'dashboardServices';
      await renderPage();

      const labels = tabLabels();

      expect(labels.slice(1)).toEqual([
        'label.data-model-plural',
        'label.insight-plural',
        'label.agent-plural',
        'label.connection',
      ]);
    });

    it('offers a drive service its files and spreadsheets, right after its primary assets', async () => {
      mockServiceCategory = 'driveServices';
      await renderPage();

      const labels = tabLabels();

      expect(labels.slice(1)).toEqual([
        'label.file-plural',
        'label.spreadsheet-plural',
        'label.insight-plural',
        'label.agent-plural',
        'label.connection',
      ]);
    });

    it('offers neither to a service without such assets', async () => {
      await renderPage();

      expect(tabLabels()).not.toEqual(
        expect.arrayContaining(['label.data-model-plural'])
      );
      expect(tabLabels()).not.toEqual(
        expect.arrayContaining([
          'label.file-plural',
          'label.spreadsheet-plural',
        ])
      );
    });

    it("lists a dashboard service's data models, sharing the deleted switch", async () => {
      mockServiceCategory = 'dashboardServices';
      mockTabParam = 'data-model';
      mockTableFilters.showDeletedTables = true;
      await renderPage();

      expect(screen.getByTestId('data-model-table')).toBeInTheDocument();
      expect(mockDataModelTable).toHaveBeenLastCalledWith(
        expect.objectContaining({ showDeleted: true })
      );

      const { handleShowDeleted } = mockDataModelTable.mock.calls.at(-1)[0];
      act(() => handleShowDeleted(false));

      expect(mockSetFilters).toHaveBeenCalledWith({
        showDeletedTables: undefined,
      });
    });

    it.each([
      ['files', 'service-files-tab', mockServiceFilesTab],
      ['spreadsheets', 'service-spreadsheets-tab', mockServiceSpreadsheetsTab],
    ])("lists a drive service's %s", async (tabKey, testId, tabComponent) => {
      mockServiceCategory = 'driveServices';
      mockTabParam = tabKey;
      await renderPage();

      expect(screen.getByTestId(testId)).toBeInTheDocument();
      expect(tabComponent).toHaveBeenLastCalledWith(
        expect.objectContaining({
          serviceFqn: 'test-service',
          showDeleted: false,
        })
      );
    });

    // The tab param mounts content before the fallback runs; a tab the category lacks must
    // never mount, or it fetches assets the service cannot have.
    it.each([
      ['data-model', mockDataModelTable],
      ['files', mockServiceFilesTab],
      ['spreadsheets', mockServiceSpreadsheetsTab],
    ])(
      'never mounts %s for a service without it',
      async (tabKey, tabComponent) => {
        mockTabParam = tabKey;
        await act(async () => {
          render(<ConnectionServiceDetailsPage />);
        });

        await waitFor(() =>
          expect(screen.getByTestId('data-assets-tab')).toBeInTheDocument()
        );

        expect(tabComponent).not.toHaveBeenCalled();
      }
    );
  });

  describe('tab counts', () => {
    it('counts the assets of the loaded service, on the side of the deleted switch shown', async () => {
      mockTableFilters.showDeletedTables = true;
      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      expect(mockUseServiceAssetCounts).toHaveBeenLastCalledWith(
        'databaseServices',
        'test-service',
        'deleted'
      );
    });

    it('badges each asset tab with its count, zero included', async () => {
      mockServiceCategory = 'driveServices';
      mockAssetCounts = { dataAssets: 9, files: 3, spreadsheets: 0 };
      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      expect(screen.getByTestId('tab-badge-dataAssets')).toHaveTextContent('9');
      expect(screen.getByTestId('tab-badge-files')).toHaveTextContent('3');
      expect(screen.getByTestId('tab-badge-spreadsheets')).toHaveTextContent(
        '0'
      );
      expect(
        screen.queryByTestId('tab-badge-connection')
      ).not.toBeInTheDocument();
    });

    it('shows no badge for a count that has not loaded', async () => {
      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      expect(
        screen.queryByTestId('tab-badge-dataAssets')
      ).not.toBeInTheDocument();
    });
  });

  it('loads the other service when the route moves to it without remounting', async () => {
    const { rerender } = render(<ConnectionServiceDetailsPage />);
    await waitFor(() =>
      expect(getServiceByFQN).toHaveBeenCalledWith(
        'databaseServices',
        'test-service',
        expect.anything()
      )
    );

    mockFqn = 'other-service';
    rerender(<ConnectionServiceDetailsPage />);

    await waitFor(() =>
      expect(getServiceByFQN).toHaveBeenCalledWith(
        'databaseServices',
        'other-service',
        expect.anything()
      )
    );

    expect(mockGetEntityPermissionByFqn).toHaveBeenLastCalledWith(
      expect.anything(),
      'other-service'
    );
  });

  it("keeps the new service when the previous one's answers arrive after it", async () => {
    const pendingService: Array<(value: unknown) => void> = [];
    const pendingPermission: Array<(value: Record<string, boolean>) => void> =
      [];
    (getServiceByFQN as jest.Mock)
      .mockImplementationOnce(
        () => new Promise((resolve) => pendingService.push(resolve))
      )
      .mockResolvedValueOnce({
        ...MOCK_SERVICE,
        id: 'svc-2',
        name: 'other-service',
        fullyQualifiedName: 'other-service',
      });
    mockGetEntityPermissionByFqn
      .mockImplementationOnce(
        () => new Promise((resolve) => pendingPermission.push(resolve))
      )
      .mockResolvedValueOnce({ ViewAll: true, ViewBasic: true });
    const { rerender } = render(<ConnectionServiceDetailsPage />);
    await waitFor(() => expect(pendingService).toHaveLength(1));

    mockFqn = 'other-service';
    rerender(<ConnectionServiceDetailsPage />);
    const header = () => screen.getByTestId('service-header');
    await waitFor(() => expect(header()).toHaveTextContent('other-service'));

    await act(async () => {
      pendingService[0]({ ...MOCK_SERVICE, owners: [], tags: [] });
      pendingPermission[0](FULL_SERVICE_PERMISSION);
    });

    expect(header()).toHaveTextContent('other-service');
    expect(header()).not.toHaveTextContent('test-service');
    // The read-only answer for the new service stands; the old one's EditAll does not.
    expect(screen.getByTestId('entity-meta-strip')).toHaveAttribute(
      'data-can-edit-owners',
      'false'
    );
  });

  // As classic: metadata and security services have no child assets, so no data-assets or
  // insights tab; a security service has no agents either.
  describe.each([
    [
      'metadataServices',
      ['label.agent-plural', 'label.connection'],
      'service-agents-tab',
    ],
    ['securityServices', ['label.connection'], 'edit-connection-button'],
  ])('%s', (category, expectedTabs, defaultTabTestId) => {
    beforeEach(() => {
      mockServiceCategory = category;
      mockTabParam = undefined;
    });

    it('offers no data-assets or insights tab, as classic', async () => {
      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      await waitFor(() =>
        expect(screen.getByTestId(defaultTabTestId)).toBeInTheDocument()
      );

      expect(tabLabels()).toEqual(expectedTabs);
      expect(mockDataAssetsTab).not.toHaveBeenCalled();
      expect(getDatabases).not.toHaveBeenCalled();
    });

    it('lands a data-assets deep link on the default tab instead', async () => {
      mockTabParam = 'dataAssets';
      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      await waitFor(() =>
        expect(screen.getByTestId(defaultTabTestId)).toBeInTheDocument()
      );

      expect(mockDataAssetsTab).not.toHaveBeenCalled();
    });

    // Classic also hides the connection from those who may not edit it.
    it('offers a read-only user no connection tab, as classic', async () => {
      mockServicePermission = { ViewAll: true, ViewBasic: true };
      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      expect(
        within(screen.getByRole('tablist'))
          .queryAllByRole('button')
          .map((tab) => tab.textContent)
      ).toEqual(expectedTabs.filter((label) => label !== 'label.connection'));
      expect(mockDataAssetsTab).not.toHaveBeenCalled();
    });
  });

  describe('read-only user', () => {
    beforeEach(() => {
      mockServicePermission = { ViewAll: true, ViewBasic: true };
    });

    // The tab shows the connection config; classic keeps it to those who may edit it.
    it('does not offer the connection tab', async () => {
      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      await waitFor(() =>
        expect(screen.getByTestId('data-assets-tab')).toBeInTheDocument()
      );

      expect(
        screen.queryByRole('button', { name: /label\.connection/i })
      ).not.toBeInTheDocument();
    });

    it('lands a connection deep link on the default tab without showing the config', async () => {
      mockTabParam = 'connection';

      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      await waitFor(() =>
        expect(screen.getByTestId('data-assets-tab')).toBeInTheDocument()
      );

      expect(
        screen.queryByTestId('edit-connection-button')
      ).not.toBeInTheDocument();
    });
  });

  describe('header edits', () => {
    const renderHeader = async () => {
      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      return screen.findByTestId('entity-meta-strip');
    };

    it('lets a user who may edit the service change its domain, owners and tier', async () => {
      const header = await renderHeader();

      await waitFor(() =>
        expect(header).toHaveAttribute('data-can-edit-owners', 'true')
      );

      expect(header).toHaveAttribute('data-can-edit-domains', 'true');
      expect(header).toHaveAttribute('data-can-edit-tier', 'true');
    });

    it('gates each field on its own permission', async () => {
      mockServicePermission = { ViewAll: true, EditOwners: true };
      const header = await renderHeader();

      await waitFor(() =>
        expect(header).toHaveAttribute('data-can-edit-owners', 'true')
      );

      expect(header).toHaveAttribute('data-can-edit-domains', 'false');
      expect(header).toHaveAttribute('data-can-edit-tier', 'false');
    });

    it('allows no edits on a soft-deleted service', async () => {
      (getServiceByFQN as jest.Mock).mockResolvedValueOnce({
        ...MOCK_SERVICE,
        deleted: true,
      });
      const header = await renderHeader();

      await waitFor(() =>
        expect(screen.getByTestId('deleted-badge')).toBeInTheDocument()
      );

      expect(header).toHaveAttribute('data-can-edit-domains', 'false');
      expect(header).toHaveAttribute('data-can-edit-owners', 'false');
      expect(header).toHaveAttribute('data-can-edit-tier', 'false');
    });
  });

  it('identifies the connection schema by service type, not by FQN', async () => {
    mockTabParam = 'connection';

    await act(async () => {
      render(<ConnectionServiceDetailsPage />);
    });

    await waitFor(() => {
      expect(mockServiceConnectionDetails).toHaveBeenCalledWith(
        expect.objectContaining({ serviceFQN: MOCK_SERVICE.serviceType })
      );
    });

    // The prop is named serviceFQN but feeds the schema-type lookup, so passing the FQN silently
    // resolves no schema and leaves the tab blank.
    expect(mockServiceConnectionDetails).not.toHaveBeenCalledWith(
      expect.objectContaining({
        serviceFQN: MOCK_SERVICE.fullyQualifiedName,
      })
    );
  });

  it('offers delete and not restore on a live service', async () => {
    await act(async () => {
      render(<ConnectionServiceDetailsPage />);
    });

    expect(screen.getByText('label.delete')).toBeInTheDocument();
    expect(screen.queryByText('label.restore')).not.toBeInTheDocument();

    fireEvent.click(screen.getByText('label.delete'));

    expect(screen.getByTestId('delete-modal')).toHaveTextContent(
      'soft-and-hard-delete'
    );
  });

  describe('data assets fetch', () => {
    // The table renders owner, domain, data product, tag, tier and certification columns;
    // requesting no fields left every one of them empty.
    const ASSET_FIELDS = 'tags,owners,domains,dataProducts,certification';

    it('requests the fields the databases table renders', async () => {
      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      expect(getDatabases).toHaveBeenCalledWith(
        'test-service',
        ASSET_FIELDS,
        expect.anything(),
        'non-deleted'
      );
    });

    it('also requests usage when the user may view it', async () => {
      mockPermissions.database = { ViewUsage: true };

      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      expect(getDatabases).toHaveBeenCalledWith(
        'test-service',
        `${ASSET_FIELDS},usageSummary`,
        expect.anything(),
        'non-deleted'
      );
    });

    it('requests the same fields for other service categories', async () => {
      mockServiceCategory = 'messagingServices';

      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      expect(getTopics).toHaveBeenCalledWith(
        'test-service',
        ASSET_FIELDS,
        expect.anything(),
        'non-deleted'
      );
    });

    it('lists the soft-deleted children of a soft-deleted service', async () => {
      (getServiceByFQN as jest.Mock).mockResolvedValueOnce({
        ...MOCK_SERVICE,
        deleted: true,
      });

      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      expect(getDatabases).toHaveBeenCalledWith(
        'test-service',
        ASSET_FIELDS,
        expect.anything(),
        'deleted'
      );
    });

    it('lists deleted children of a live service when the deleted switch is on', async () => {
      mockTableFilters.showDeletedTables = true;

      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      expect(getDatabases).toHaveBeenCalledWith(
        'test-service',
        ASSET_FIELDS,
        expect.anything(),
        'deleted'
      );
    });

    it('returns to the first page when the deleted switch flips', async () => {
      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      fireEvent.click(await screen.findByText('show-deleted'));

      expect(mockSetFilters).toHaveBeenCalledWith({
        showDeletedTables: 'true',
      });
      expect(mockHandlePageChange).toHaveBeenCalledWith(1, {
        cursorType: null,
        cursorValue: undefined,
      });
    });

    it('fetches the page the URL cursor points at', async () => {
      mockPagingCursor.cursorType = 'after';
      mockPagingCursor.cursorValue = 'cursor-2';

      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      // Without this the pager advanced the page number while the rows stayed on page one.
      expect(getDatabases).toHaveBeenCalledWith(
        'test-service',
        ASSET_FIELDS,
        { after: 'cursor-2', limit: 15 },
        'non-deleted'
      );
    });

    it('leaves the list to the search while one is active', async () => {
      mockTableFilters.schema = 'sales';

      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      expect(getDatabases).not.toHaveBeenCalled();
    });

    it('keeps the latest page when an earlier request resolves after it', async () => {
      const pendingPages = deferListResponses(2);
      const { rerender } = render(<ConnectionServiceDetailsPage />);
      await waitFor(() => expect(getDatabases).toHaveBeenCalledTimes(1));

      mockPagingCursor.cursorType = 'after';
      mockPagingCursor.cursorValue = 'cursor-2';
      rerender(<ConnectionServiceDetailsPage />);
      await waitFor(() => expect(getDatabases).toHaveBeenCalledTimes(2));

      await act(async () => pendingPages[1](['page-two']));
      await act(async () => pendingPages[0](['page-one']));

      expect(screen.getByText('page-two')).toBeInTheDocument();
      expect(screen.queryByText('page-one')).not.toBeInTheDocument();
    });

    it('drops a list request still in flight once a search takes over', async () => {
      const pendingLists = deferListResponses(1);
      const { rerender } = render(<ConnectionServiceDetailsPage />);
      await waitFor(() => expect(getDatabases).toHaveBeenCalledTimes(1));

      mockTableFilters.schema = 'sales';
      rerender(<ConnectionServiceDetailsPage />);
      await act(async () => pendingLists[0](['unfiltered']));

      expect(screen.getByTestId('data-assets-tab')).toBeInTheDocument();
      expect(screen.queryByText('unfiltered')).not.toBeInTheDocument();
    });
  });

  describe('header actions', () => {
    it("opens the service's version history from its current version", async () => {
      (getServiceByFQN as jest.Mock).mockResolvedValueOnce({
        ...MOCK_SERVICE,
        version: 0.3,
      });
      await renderOnDataAssets();

      expect(screen.getByTestId('version-btn')).toHaveTextContent('0.3');

      fireEvent.click(screen.getByTestId('version-btn'));

      // The version route, as Context Center articles use: that version beside the history.
      expect(mockNavigate).toHaveBeenCalledWith(
        '/service/databaseServices/test-service/versions/0.3'
      );
    });

    it('lets a database service be followed, and keeps the followers it reports', async () => {
      const follower = { id: 'user-1', type: 'user' };
      await renderOnDataAssets();

      expect(mockServiceFollowButton).toHaveBeenLastCalledWith(
        expect.objectContaining({ serviceId: 'svc-1', followers: [] })
      );

      act(() =>
        mockServiceFollowButton.mock.calls
          .at(-1)[0]
          .onFollowersChange([follower])
      );

      expect(mockServiceFollowButton).toHaveBeenLastCalledWith(
        expect.objectContaining({ followers: [follower] })
      );
    });

    // As classic: the followers endpoint exists for database services only.
    it('offers no follow on another kind of service', async () => {
      mockServiceCategory = 'dashboardServices';
      (getServiceByFQN as jest.Mock).mockResolvedValueOnce({
        ...MOCK_SERVICE,
        version: 0.1,
      });
      await renderOnDataAssets();

      expect(
        screen.queryByTestId('entity-follow-button')
      ).not.toBeInTheDocument();
      expect(screen.getByTestId('version-btn')).toBeInTheDocument();
    });

    it('offers no follow on a soft-deleted service', async () => {
      (getServiceByFQN as jest.Mock).mockResolvedValueOnce({
        ...MOCK_SERVICE,
        deleted: true,
      });
      await renderOnDataAssets();

      expect(
        screen.queryByTestId('entity-follow-button')
      ).not.toBeInTheDocument();
    });

    it("lands on the service's list once it is deleted", async () => {
      await renderOnDataAssets();

      fireEvent.click(screen.getByText('label.delete'));
      act(() => mockDeleteEntityModal.mock.calls.at(-1)[0].afterDeleteAction());

      expect(mockNavigate).toHaveBeenCalledWith(
        '/connections?category=databaseServices'
      );
    });
  });

  describe('announcements', () => {
    it("shows the service's active announcements on every tab", async () => {
      await renderOnDataAssets();

      expect(mockUseActiveAnnouncements).toHaveBeenLastCalledWith(
        'databaseService',
        'test-service'
      );
      expect(mockAnnouncementsBanner).toHaveBeenLastCalledWith(
        expect.objectContaining({ announcements: mockAnnouncements })
      );

      fireEvent.click(
        screen.getByRole('button', { name: /label\.connection/i })
      );

      await waitFor(() =>
        expect(screen.getByTestId('edit-connection-button')).toBeInTheDocument()
      );

      expect(
        screen.getByTestId('entity-header-announcements')
      ).toBeInTheDocument();
    });

    it('opens an announcement in the drawer, and reloads them once it closes', async () => {
      await renderOnDataAssets();

      act(() => mockAnnouncementsBanner.mock.calls.at(-1)[0].onItemClick());

      expect(screen.getByTestId('announcement-drawer')).toBeInTheDocument();

      act(() => mockAnnouncementDrawer.mock.calls.at(-1)[0].onClose());

      expect(
        screen.queryByTestId('announcement-drawer')
      ).not.toBeInTheDocument();
      expect(mockRefetchAnnouncements).toHaveBeenCalled();
    });
  });

  describe('deleted service', () => {
    const renderDeleted = async () => {
      (getServiceByFQN as jest.Mock).mockResolvedValueOnce({
        ...MOCK_SERVICE,
        deleted: true,
        owners: [],
        tags: [],
      });

      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });
    };

    it('offers no AutoPilot trigger, which has no service to run on', async () => {
      await renderDeleted();

      await screen.findByTestId('service-header');

      expect(
        screen.queryByTestId('service-auto-pilot-button')
      ).not.toBeInTheDocument();
    });

    it('marks the service as deleted in the header', async () => {
      await renderDeleted();

      await waitFor(() =>
        expect(screen.getByTestId('deleted-badge')).toBeInTheDocument()
      );
    });

    it('offers restore alongside delete', async () => {
      await renderDeleted();

      await waitFor(() =>
        expect(screen.getByTestId('deleted-badge')).toBeInTheDocument()
      );

      // A soft delete is meant to be reversible; without restore the page is a dead end.
      expect(screen.getByText('label.restore')).toBeInTheDocument();
      expect(screen.getByText('label.delete')).toBeInTheDocument();
    });

    it('restores in the background, showing progress and blocking a second restore', async () => {
      await renderDeleted();

      await waitFor(() =>
        expect(screen.getByTestId('deleted-badge')).toBeInTheDocument()
      );

      await act(async () => {
        fireEvent.click(screen.getByText('label.restore'));
      });

      expect(restoreService).toHaveBeenCalledWith('databaseServices', 'svc-1', {
        async: true,
      });
      expect(screen.getByTestId('restoring-badge')).toBeInTheDocument();
      expect(screen.getByText('label.restore')).toBeDisabled();
      // Still deleted until the background restore reports its end.
      expect(screen.getByTestId('deleted-badge')).toBeInTheDocument();
    });

    it('treats a restore the server rejects as already done as restored', async () => {
      (restoreService as jest.Mock).mockRejectedValueOnce({
        isAxiosError: true,
        response: { status: 400, data: { message: 'not in deleted state' } },
      });
      await renderDeleted();

      await waitFor(() =>
        expect(screen.getByTestId('deleted-badge')).toBeInTheDocument()
      );

      await act(async () => {
        fireEvent.click(screen.getByText('label.restore'));
      });

      await waitFor(() =>
        expect(screen.queryByTestId('deleted-badge')).not.toBeInTheDocument()
      );

      expect(showSuccessToast).toHaveBeenCalledWith(
        'message.restore-entities-success'
      );
      expect(showErrorToast).not.toHaveBeenCalled();
    });

    it('offers only a permanent delete', async () => {
      await renderDeleted();

      await waitFor(() =>
        expect(screen.getByTestId('deleted-badge')).toBeInTheDocument()
      );

      fireEvent.click(screen.getByText('label.delete'));

      expect(screen.getByTestId('delete-modal')).toHaveTextContent(
        'hard-delete-only'
      );
    });

    it('has no deleted badge on a live service', async () => {
      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      expect(screen.queryByTestId('deleted-badge')).not.toBeInTheDocument();
    });
  });

  describe('SERVICE_DETAILS_TABS contributions', () => {
    it('renders a contributed tab from the registry', async () => {
      contributionsByPoint[EXTENSION_POINTS.SERVICE_DETAILS_TABS] = [
        CONTRIBUTED_TAB,
      ];

      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      await waitFor(() => {
        expect(
          screen.getByRole('button', { name: /SQL Studio/i })
        ).toBeInTheDocument();
      });
    });

    it('activates a deep-linked contributed tab whose condition depends on the loaded service', async () => {
      // Mirrors QueryRunner: the tab only qualifies once serviceDetails (and its
      // serviceType) have loaded. The deep-link must not get stranded on the default tab.
      contributionsByPoint[EXTENSION_POINTS.SERVICE_DETAILS_TABS] = [
        {
          ...CONTRIBUTED_TAB,
          condition: (ctx: { serviceDetails?: { serviceType?: string } }) =>
            ctx.serviceDetails?.serviceType === 'Mysql',
        },
      ];
      mockTabParam = 'sql-studio';

      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      await waitFor(() => {
        expect(screen.getByTestId('sql-studio-tab')).toBeInTheDocument();
      });

      expect(screen.queryByTestId('data-assets-tab')).not.toBeInTheDocument();
    });

    it('renders a single contributed tab when the registry returns duplicates', async () => {
      contributionsByPoint[EXTENSION_POINTS.SERVICE_DETAILS_TABS] = [
        CONTRIBUTED_TAB,
        CONTRIBUTED_TAB,
        CONTRIBUTED_TAB,
      ];

      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      await waitFor(() => {
        expect(
          screen.getAllByRole('button', { name: /SQL Studio/i })
        ).toHaveLength(1);
      });
    });

    it('does not render a contributed tab whose condition fails', async () => {
      contributionsByPoint[EXTENSION_POINTS.SERVICE_DETAILS_TABS] = [
        { ...CONTRIBUTED_TAB, condition: () => false },
      ];

      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      await waitFor(() => {
        expect(screen.getByTestId('data-assets-tab')).toBeInTheDocument();
      });

      expect(
        screen.queryByRole('button', { name: /SQL Studio/i })
      ).not.toBeInTheDocument();
    });

    it('sorts a low-order contribution ahead of the dataAssets built-in and makes it the default', async () => {
      // dataAssets is order 20; a contribution ordered 10 (as Collate's future summary tab will be)
      // must land first and become the tab shown when there is no tab param.
      contributionsByPoint[EXTENSION_POINTS.SERVICE_DETAILS_TABS] = [
        { ...CONTRIBUTED_TAB, order: 10 },
      ];
      mockTabParam = undefined;

      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      await waitFor(() => {
        expect(screen.getByTestId('sql-studio-tab')).toBeInTheDocument();
      });

      expect(screen.queryByTestId('data-assets-tab')).not.toBeInTheDocument();

      const buttons = screen.getAllByRole('button');
      const sqlStudioIndex = buttons.findIndex((button) =>
        /SQL Studio/i.test(button.textContent ?? '')
      );
      const dataAssetsIndex = buttons.findIndex((button) =>
        /label\.database-plural/i.test(button.textContent ?? '')
      );

      expect(sqlStudioIndex).toBeGreaterThanOrEqual(0);
      expect(dataAssetsIndex).toBeGreaterThan(sqlStudioIndex);
    });
  });

  describe('SERVICE_DETAILS_ACTIONS contributions', () => {
    it('renders a contributed action in the header and invokes it with the page context', async () => {
      const onClick = jest.fn();
      contributionsByPoint[EXTENSION_POINTS.SERVICE_DETAILS_ACTIONS] = [
        {
          key: 'trigger-autopilot',
          label: 'Trigger AutoPilot',
          onClick,
        },
      ];

      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      const actionButton = await screen.findByRole('button', {
        name: 'Trigger AutoPilot',
      });

      fireEvent.click(actionButton);

      expect(onClick).toHaveBeenCalledWith(
        expect.objectContaining({ serviceCategory: 'databaseServices' })
      );
    });

    it('renders a self-rendered action component (with the page context) instead of the default button', async () => {
      const onClick = jest.fn();
      contributionsByPoint[EXTENSION_POINTS.SERVICE_DETAILS_ACTIONS] = [
        {
          key: 'trigger-autopilot',
          label: 'Trigger AutoPilot',
          onClick,
          component: (context: { serviceCategory?: string }) => (
            <div data-testid="autopilot-action-slot">
              {context.serviceCategory}
            </div>
          ),
        },
      ];

      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      const slot = await screen.findByTestId('autopilot-action-slot');

      // The component renders with the page context…
      expect(slot).toHaveTextContent('databaseServices');
      // …and the default label/onClick button is not rendered alongside it.
      expect(
        screen.queryByRole('button', { name: 'Trigger AutoPilot' })
      ).not.toBeInTheDocument();
      expect(onClick).not.toHaveBeenCalled();
    });

    it('does not render a contributed action whose condition fails', async () => {
      contributionsByPoint[EXTENSION_POINTS.SERVICE_DETAILS_ACTIONS] = [
        {
          key: 'trigger-autopilot',
          label: 'Trigger AutoPilot',
          onClick: jest.fn(),
          condition: () => false,
        },
      ];

      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      await waitFor(() => {
        expect(screen.getByTestId('data-assets-tab')).toBeInTheDocument();
      });

      expect(
        screen.queryByRole('button', { name: 'Trigger AutoPilot' })
      ).not.toBeInTheDocument();
    });
  });

  describe('insights, agents and AutoPilot', () => {
    beforeEach(() => {
      mockTabParam = undefined;
      mockAgentCounts = { metadata: 0, collateAI: 0 };
    });

    it('leads with the data assets, then insights and agents, then the connection', async () => {
      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      await waitFor(() =>
        expect(screen.getByTestId('data-assets-tab')).toBeInTheDocument()
      );

      expect(tabLabels()).toEqual([
        'label.database-plural',
        'label.insight-plural',
        'label.agent-plural',
        'label.connection',
      ]);
    });

    it('offers the agents only to admins and the owners, as classic', async () => {
      mockIsAdminUser = false;

      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      await waitFor(() =>
        expect(screen.getByTestId('data-assets-tab')).toBeInTheDocument()
      );

      expect(tabLabels()).not.toContain('label.agent-plural');
    });

    it.each([
      ['owns the service', { id: 'owner-1' }],
      ['is in an owner team', { id: 'user-2', teams: [{ id: 'team-1' }] }],
    ])('offers the agents to a non-admin who %s', async (_, user) => {
      mockIsAdminUser = false;
      mockCurrentUser = user;
      (getServiceByFQN as jest.Mock).mockResolvedValueOnce({
        ...MOCK_SERVICE,
        owners: [
          { id: 'owner-1', type: 'user' },
          { id: 'team-1', type: 'team' },
        ],
      });

      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      await waitFor(() => expect(tabLabels()).toContain('label.agent-plural'));
    });

    it('badges the agents tab with the metadata and AI agents together', async () => {
      mockAgentCounts = { metadata: 4, collateAI: 2 };

      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      expect(screen.getByTestId('tab-badge-agents')).toHaveTextContent('6');
    });

    it('opens the agents tab from a deep link', async () => {
      mockTabParam = 'agents';

      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      await waitFor(() =>
        expect(screen.getByTestId('service-agents-tab')).toBeInTheDocument()
      );

      expect(
        screen.queryByTestId('service-insights-tab')
      ).not.toBeInTheDocument();
    });

    it('drops a plugin tab or action still registered under a built-in key', async () => {
      contributionsByPoint[EXTENSION_POINTS.SERVICE_DETAILS_TABS] = [
        { ...CONTRIBUTED_TAB, key: 'agents', label: 'Plugin Agents' },
        { ...CONTRIBUTED_TAB, key: 'insights', label: 'Plugin Insights' },
      ];
      contributionsByPoint[EXTENSION_POINTS.SERVICE_DETAILS_ACTIONS] = [
        {
          key: 'trigger-auto-pilot',
          label: 'Plugin AutoPilot',
          onClick: jest.fn(),
        },
      ];

      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      await waitFor(() =>
        expect(screen.getByTestId('data-assets-tab')).toBeInTheDocument()
      );

      expect(screen.queryByText('Plugin Agents')).not.toBeInTheDocument();
      expect(screen.queryByText('Plugin Insights')).not.toBeInTheDocument();
      expect(screen.queryByText('Plugin AutoPilot')).not.toBeInTheDocument();
      expect(screen.getAllByTestId('service-auto-pilot-button')).toHaveLength(
        1
      );
    });

    it('fetches the AI agents only when a plugin contributes the widget that lists them', async () => {
      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      expect(mockUseServiceAgents).toHaveBeenLastCalledWith(
        expect.objectContaining({ fetchAiAgents: false })
      );

      contributionsByPoint[EXTENSION_POINTS.SERVICE_DETAILS_AI_AGENTS_WIDGET] =
        [{ key: 'ai-agents', component: () => null }];

      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      expect(mockUseServiceAgents).toHaveBeenLastCalledWith(
        expect.objectContaining({ fetchAiAgents: true })
      );
    });
  });

  describe('SERVICE_DETAILS_FOOTER contributions', () => {
    it('renders nothing in the footer region when no plugin contributes one', async () => {
      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      expect(mockGetContributions).toHaveBeenCalledWith(
        EXTENSION_POINTS.SERVICE_DETAILS_FOOTER
      );
      expect(
        screen.queryByTestId('service-details-footer-slot')
      ).not.toBeInTheDocument();
    });

    it('renders a plugin-contributed footer in the reserved region', async () => {
      contributionsByPoint[EXTENSION_POINTS.SERVICE_DETAILS_FOOTER] = [
        {
          key: 'ai-composer',
          component: () => (
            <div data-testid="service-details-footer-slot">composer</div>
          ),
        },
      ];

      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      await waitFor(() => {
        expect(
          screen.getByTestId('service-details-footer-slot')
        ).toBeInTheDocument();
      });
    });

    // The footer (Collate's composer) overlays the bottom of the page, so the tab content reserves
    // its height to let the last rows scroll clear of it.
    it("reserves the footer's height at the bottom of the tab content", async () => {
      mockFooterInset = 149;

      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      expect(
        screen.getByTestId('service-details-scroll-container')
      ).toHaveStyle({ paddingBottom: '149px' });
    });

    it('reserves nothing when no footer is contributed', async () => {
      await act(async () => {
        render(<ConnectionServiceDetailsPage />);
      });

      expect(
        screen.getByTestId('service-details-scroll-container').style
          .paddingBottom
      ).toBe('');
    });
  });
});
