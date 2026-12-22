/*
 *  Copyright 2025 Collate.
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
  fireEvent,
  render,
  RenderResult,
  screen,
  waitFor,
} from '@testing-library/react';
import { AxiosError, AxiosResponse } from 'axios';
import { MemoryRouter, useNavigate } from 'react-router-dom';

import { noop } from 'lodash';
import { act, ReactNode } from 'react';
import { NextPreviousProps } from '../../components/common/NextPrevious/NextPrevious.interface';
import { TabsLabelProps } from '../../components/common/TabsLabel/TabsLabel.interface';
import { TestConnectionProps } from '../../components/common/TestConnection/TestConnection.interface';
import { DataAssetsHeaderProps } from '../../components/DataAssets/DataAssetsHeader/DataAssetsHeader.interface';
import PageLayoutV1 from '../../components/PageLayoutV1/PageLayoutV1';
import { ServiceInsightsTabProps } from '../../components/ServiceInsights/ServiceInsightsTab.interface';
import { LEGACY_INGESTIONS_TAB, ROUTES } from '../../constants/constants';
import { OPEN_METADATA } from '../../constants/Services.constant';
import { useAirflowStatus } from '../../context/AirflowStatusProvider/AirflowStatusProvider';
import { usePermissionProvider } from '../../context/PermissionProvider/PermissionProvider';
import { ClientErrors } from '../../enums/Axios.enum';
import { EntityTabs } from '../../enums/entity.enum';
import { CursorType } from '../../enums/pagination.enum';
import { ServiceAgentSubTabs, ServiceCategory } from '../../enums/service.enum';
import { WorkflowStatus } from '../../generated/governance/workflows/workflowInstanceState';
import { Include } from '../../generated/type/include';
import { useApplicationStore } from '../../hooks/useApplicationStore';
import { useFqn } from '../../hooks/useFqn';
import { useTableFilters } from '../../hooks/useTableFilters';
import { ServicesType } from '../../interface/service.interface';
import { getAiAutomationsByService } from '../../rest/applicationAPI';
import { getDashboards, getDataModels } from '../../rest/dashboardAPI';
import { getDatabases } from '../../rest/databaseAPI';
import {
  getAllIngestionPipelines,
  getPipelineServiceHostIp,
} from '../../rest/ingestionPipelineAPI';
import { searchQuery } from '../../rest/searchAPI';
import {
  addServiceFollower,
  getServiceByFQN,
  patchService,
  removeServiceFollower,
  restoreService,
} from '../../rest/serviceAPI';
import { getTopics } from '../../rest/topicsAPI';
import {
  getWorkflowInstancesForApplication,
  getWorkflowInstanceStateById,
} from '../../rest/workflowAPI';
import {
  useEnUsTranslations,
  useKeyEchoTranslations,
} from '../../test/unit/enUsTranslation';
import entityUtilClassBase from '../../utils/EntityUtilClassBase';
import { getPrioritizedViewPermission } from '../../utils/PermissionsUtils';
import { getServiceDetailsPath } from '../../utils/RouterUtils';
import {
  getCountLabel,
  getEntityTypeFromServiceCategory,
  shouldTestConnection,
} from '../../utils/ServicePureUtils';
import serviceUtilClassBase from '../../utils/ServiceUtilClassBase';
import { showErrorToast } from '../../utils/ToastUtils';
import { useRequiredParams } from '../../utils/useRequiredParams';
import ServiceDetailsPage from './ServiceDetailsPage';

// Mock data
const mockServiceDetails = {
  id: 'test-service-id',
  name: 'test-service',
  displayName: 'Test Service',
  description: 'Test service description',
  serviceType: 'Mysql',
  fullyQualifiedName: 'test-service',
  deleted: false,
  version: 1,
  followers: [],
  owners: [],
  tags: [],
  connection: {
    config: {
      hostPort: 'localhost:3306',
      username: 'test',
    },
  },
};

const mockShowModal = jest.fn();

// A real context read stands in for the provider, so a call that moves back
// inside a memo (or a menu helper it runs) trips React's hook-order checks.
jest.mock(
  '../../components/Entity/EntityExportModalProvider/EntityExportModalProvider.component',
  () => {
    const { createContext, useContext } = jest.requireActual('react');
    const context = createContext({
      showModal: (data: unknown) => mockShowModal(data),
    });

    return { useEntityExportModalProvider: () => useContext(context) };
  }
);

// Mock all the API calls
jest.mock('../../rest/serviceAPI', () => ({
  getServiceByFQN: jest
    .fn()
    .mockImplementation(() => Promise.resolve(mockServiceDetails)),
  patchService: jest
    .fn()
    .mockImplementation(() => Promise.resolve(mockServiceDetails)),
  addServiceFollower: jest.fn().mockImplementation(() =>
    Promise.resolve({
      changeDescription: {
        fieldsAdded: [{ newValue: [{ id: 'test-user-id' }] }],
      },
    })
  ),
  removeServiceFollower: jest.fn().mockImplementation(() =>
    Promise.resolve({
      changeDescription: {
        fieldsDeleted: [{ oldValue: [{ id: 'test-user-id' }] }],
      },
    })
  ),
  restoreService: jest
    .fn()
    .mockImplementation(() => Promise.resolve({ version: 2 })),
}));

jest.mock(
  '../../components/Settings/Applications/ApplicationsProvider/ApplicationsProvider',
  () => ({
    useApplicationsProvider: () => ({
      extensionRegistry: { getContributions: jest.fn().mockReturnValue([]) },
    }),
  })
);

jest.mock('../../rest/ingestionPipelineAPI', () => ({
  ALL_INGESTION_PIPELINES_PAGE_SIZE: 100,
  getAllIngestionPipelines: jest
    .fn()
    .mockImplementation(() => Promise.resolve([])),
  getPipelineServiceHostIp: jest
    .fn()
    .mockImplementation(() => Promise.resolve({})),
}));
jest.mock('../../rest/databaseAPI', () => ({
  getDatabases: jest.fn().mockImplementation(() =>
    Promise.resolve({
      paging: {
        total: 0,
      },
    })
  ),
}));
jest.mock('../../rest/topicsAPI', () => ({
  getTopics: jest.fn().mockImplementation(() =>
    Promise.resolve({
      paging: {
        total: 0,
      },
    })
  ),
}));
jest.mock('../../rest/dashboardAPI', () => ({
  getDashboards: jest.fn().mockImplementation(() =>
    Promise.resolve({
      paging: {
        total: 0,
      },
    })
  ),
  getDataModels: jest.fn().mockImplementation(() =>
    Promise.resolve({
      paging: {
        total: 0,
      },
    })
  ),
}));
jest.mock('../../rest/pipelineAPI', () => ({
  getPipelines: jest.fn().mockImplementation(() =>
    Promise.resolve({
      paging: {
        total: 0,
      },
    })
  ),
}));
jest.mock('../../rest/mlModelAPI', () => ({
  getMlModels: jest.fn().mockImplementation(() =>
    Promise.resolve({
      paging: {
        total: 0,
      },
    })
  ),
}));
jest.mock('../../rest/storageAPI', () => ({
  getContainers: jest.fn().mockImplementation(() =>
    Promise.resolve({
      paging: {
        total: 0,
      },
    })
  ),
}));
jest.mock('../../rest/SearchIndexAPI', () => ({
  getSearchIndexes: jest.fn().mockImplementation(() =>
    Promise.resolve({
      paging: {
        total: 0,
      },
    })
  ),
}));
jest.mock('../../rest/apiCollectionsAPI', () => ({
  getApiCollections: jest.fn().mockImplementation(() =>
    Promise.resolve({
      paging: {
        total: 0,
      },
    })
  ),
}));
jest.mock('../../rest/applicationAPI', () => ({
  getApplicationList: jest.fn().mockImplementation(() =>
    Promise.resolve({
      data: [],
      paging: {
        total: 0,
      },
    })
  ),
  getAiAutomationsByService: jest.fn().mockImplementation(() =>
    Promise.resolve({
      data: [],
      paging: {
        total: 0,
      },
    })
  ),
}));
jest.mock('../../rest/searchAPI', () => ({
  // The agents search reads `hits.hits`/`hits.total`, so the stub has to carry that shape.
  searchQuery: jest.fn().mockImplementation(() =>
    Promise.resolve({
      hits: { hits: [], total: { value: 0 } },
      paging: {
        total: 0,
      },
    })
  ),
}));

jest.mock('../../rest/workflowAPI', () => ({
  getWorkflowInstancesForApplication: jest
    .fn()
    .mockImplementation(() => Promise.resolve({})),
  getWorkflowInstanceStateById: jest
    .fn()
    .mockImplementation(() => Promise.resolve({})),
}));

// Mock hooks
jest.mock('../../hooks/useApplicationStore', () => ({
  useApplicationStore: jest.fn().mockImplementation(() => ({
    currentUser: {
      id: 'test-user-id',
      name: 'Test User',
      teams: [],
    },
  })),
}));

jest.mock('react-router-dom', () => ({
  useNavigate: jest.fn().mockImplementation(() => jest.fn()),
  useLocation: () => ({
    pathname: '/mock-path',
    search: '',
    state: undefined,
    key: '',
    hash: '',
  }),
  MemoryRouter: ({ children }: { children: ReactNode }) => (
    <div data-testid="memory-router">{children}</div>
  ),
}));

jest.mock('../../hooks/useFqn', () => ({
  useFqn: jest.fn().mockImplementation(() => ({
    fqn: 'test-service',
  })),
}));

const mockHandlePageChange = jest.fn();

jest.mock('../../hooks/paging/usePaging', () => {
  const mockPaging = { total: 10 };
  const mockPagingCursor = {
    cursorType: undefined,
    cursorValue: undefined,
    currentPage: '1',
    pageSize: 10,
  };

  return {
    usePaging: jest.fn().mockImplementation(() => ({
      paging: mockPaging,
      pageSize: 10,
      currentPage: 1,
      pagingCursor: mockPagingCursor,
      showPagination: true,
      handlePageChange: mockHandlePageChange,
      handlePagingChange: jest.fn(),
      handlePageSizeChange: jest.fn(),
    })),
  };
});

jest.mock('../../hooks/authHooks', () => ({
  useAuth: jest.fn().mockImplementation(() => ({ isAdminUser: true })),
}));

jest.mock('../../context/AirflowStatusProvider/AirflowStatusProvider', () => ({
  useAirflowStatus: jest.fn().mockImplementation(() => ({
    isAirflowAvailable: true,
    platform: 'airflow',
  })),
}));

jest.mock('../../context/PermissionProvider/PermissionProvider', () => ({
  usePermissionProvider: jest.fn().mockImplementation(() => ({
    getEntityPermissionByFqn: jest
      .fn()
      .mockImplementation(() =>
        Promise.resolve({ ViewAll: true, EditAll: true, Create: true })
      ),
    permissions: {
      database: { ViewAll: true, EditAll: true },
      dashboard: { ViewAll: true, EditAll: true },
      pipeline: { ViewAll: true, EditAll: true },
    },
  })),
}));

// Mock components
jest.mock('../../components/PageLayoutV1/PageLayoutV1', () =>
  jest
    .fn()
    .mockImplementation(
      ({ children, pageTitle }: { children: ReactNode; pageTitle: string }) => (
        <div data-testid="page-layout" title={pageTitle}>
          {children}
        </div>
      )
    )
);

jest.mock(
  '../../components/DataAssets/DataAssetsHeader/DataAssetsHeader.component',
  () => ({
    DataAssetsHeader: ({
      dataAsset,
      onFollowClick,
      onDisplayNameUpdate,
      onRestoreDataAsset,
      onStyleUpdate,
      disableRunAgentsButton,
      disableRunAgentsButtonMessage,
      extraDropdownContent,
    }: DataAssetsHeaderProps) => (
      <div data-testid="data-assets-header">
        {extraDropdownContent?.map((item) => {
          const { key, onClick } = item as {
            key: string;
            onClick: () => void;
          };

          return (
            <button
              data-testid={`extra-option-${key}`}
              key={key}
              onClick={onClick}>
              {key}
            </button>
          );
        })}
        {onFollowClick && (
          <button data-testid="follow-button" onClick={onFollowClick}>
            Follow
          </button>
        )}
        <span data-testid="follower-count">
          {(dataAsset as ServicesType)?.followers?.length}
        </span>
        <button
          data-testid="update-name-button"
          onClick={() =>
            onDisplayNameUpdate({ name: 'name', displayName: 'Updated Name' })
          }>
          Update Name
        </button>
        <button data-testid="restore-button" onClick={onRestoreDataAsset}>
          Restore
        </button>
        <button
          data-testid="clear-style-button"
          onClick={() => {
            void onStyleUpdate?.(null);
          }}>
          Clear Style
        </button>
        <button
          data-testid="run-agents"
          disabled={disableRunAgentsButton}
          title={disableRunAgentsButtonMessage}>
          Run Agents
        </button>
      </div>
    ),
  })
);

jest.mock(
  '../../components/Settings/Services/Ingestion/Ingestion.component',
  () =>
    jest
      .fn()
      .mockImplementation(
        ({
          handleSearchChange,
          handleStatusFilterChange,
          refreshAgentsList,
        }: {
          handleSearchChange: (value: string) => void;
          handleStatusFilterChange: (
            status: Array<{ key: string; label: string }>
          ) => void;
          refreshAgentsList: (agentListType: ServiceAgentSubTabs) => void;
        }) => (
          <div data-testid="ingestion-component">
            Ingestion
            <button
              data-testid="trigger-agents-search"
              onClick={() => handleSearchChange('agent')}>
              search
            </button>
            <button
              data-testid="trigger-agents-status-filter"
              onClick={() =>
                handleStatusFilterChange([{ key: 'failed', label: 'Failed' }])
              }>
              filter
            </button>
            <button
              data-testid="trigger-metadata-refresh"
              onClick={() => refreshAgentsList(ServiceAgentSubTabs.METADATA)}>
              refresh metadata
            </button>
          </div>
        )
      )
);

// The hook owns the SSE connection; mock it so jsdom never opens a stream.
jest.mock('../../components/ServiceAgents/hooks/useMetadataAgents', () => ({
  useMetadataAgents: jest
    .fn()
    .mockReturnValue({ agents: [], discoveredCount: 0 }),
}));

jest.mock(
  '../../components/Settings/Services/ServiceConnectionDetails/ServiceConnectionDetails.component',
  () =>
    jest
      .fn()
      .mockImplementation(() => (
        <div data-testid="service-connection-details">
          ServiceConnectionDetails
        </div>
      ))
);

jest.mock('../../components/ServiceInsights/ServiceInsightsTab', () =>
  jest
    .fn()
    .mockImplementation(
      ({ serviceDetails, workflowStatesData }: ServiceInsightsTabProps) => (
        <div data-testid="service-insights-tab">
          <span data-testid="insights-service-id">{serviceDetails?.id}</span>
          <span data-testid="insights-workflow-states">
            {workflowStatesData
              ? JSON.stringify(workflowStatesData)
              : 'undefined'}
          </span>
        </div>
      )
    )
);

jest.mock('./ServiceMainTabContent', () =>
  jest.fn().mockImplementation(({ isServiceLoading }) => (
    <div
      data-service-loading={String(isServiceLoading)}
      data-testid="service-main-tab-content">
      ServiceMainTabContent
    </div>
  ))
);

jest.mock(
  '../../components/Dashboard/DataModel/DataModels/DataModelsTable',
  () =>
    jest
      .fn()
      .mockImplementation(() => (
        <div data-testid="data-model-table">Data Model Table</div>
      ))
);

jest.mock('../../components/common/TestConnection/TestConnection', () =>
  jest
    .fn()
    .mockImplementation(
      ({
        serviceCategory,
        extraInfo,
        isTestingDisabled,
      }: TestConnectionProps) => (
        <div data-testid="test-connection">
          <span data-testid="test-connection-category">{serviceCategory}</span>
          <span data-testid="test-connection-extra-info">{extraInfo}</span>
          <span data-testid="test-connection-disabled">
            {String(isTestingDisabled)}
          </span>
        </div>
      )
    )
);

jest.mock('../../components/common/Loader/Loader', () => ({
  __esModule: true,
  default: jest
    .fn()
    .mockImplementation(() => <div data-testid="loader">Loader</div>),
  PageLoader: jest
    .fn()
    .mockImplementation(() => <div data-testid="loader">Loader</div>),
}));

// Additional missing component mocks
jest.mock(
  '../../components/common/AirflowMessageBanner/AirflowMessageBanner',
  () =>
    jest
      .fn()
      .mockImplementation(() => (
        <div data-testid="airflow-message-banner">Airflow Message Banner</div>
      ))
);

jest.mock('../../components/common/TabsLabel/TabsLabel.component', () =>
  jest
    .fn()
    .mockImplementation(({ name }: TabsLabelProps) => (
      <div data-testid="tabs-label">{name}</div>
    ))
);

jest.mock('../../components/common/NextPrevious/NextPrevious', () =>
  jest.fn().mockImplementation(({ pagingHandler }: NextPreviousProps) => (
    <div data-testid="next-previous">
      <button
        onClick={() =>
          pagingHandler({ cursorType: CursorType.BEFORE, currentPage: 1 })
        }>
        Previous
      </button>
      <button
        onClick={() =>
          pagingHandler({ cursorType: CursorType.AFTER, currentPage: 2 })
        }>
        Next
      </button>
    </div>
  ))
);

// Mock utils
jest.mock('../../utils/ServicePureUtils', () => ({
  getCountLabel: jest.fn().mockReturnValue('Databases'),
  getEntityTypeFromServiceCategory: jest.fn().mockReturnValue('database'),
  getResourceEntityFromServiceCategory: jest
    .fn()
    .mockReturnValue('databaseService'),
  // Shape matters: searchPipelines spreads `query.bool.must` out of this filter.
  getServiceDisplayNameQueryFilter: jest
    .fn()
    .mockReturnValue({ query: { bool: { must: [] } } }),
  getServiceRouteFromServiceType: jest.fn().mockReturnValue('database'),
  shouldTestConnection: jest.fn().mockReturnValue(true),
}));

jest.mock('../../utils/ServiceUtilClassBase', () => ({
  getAgentsTabWidgets: jest.fn().mockImplementation(() => ({
    CollateAIAgentsWidget: jest
      .fn()
      .mockImplementation(() => <div>CollateAIAgentsWidget</div>),
  })),
  getServiceExtraInfo: jest.fn().mockReturnValue({}),
  getExtraInfo: jest.fn().mockImplementation(() => Promise.resolve()),
}));

jest.mock('../../utils/EntityUtilClassBase', () => ({
  getManageExtraOptions: jest.fn().mockReturnValue([]),
}));

jest.mock('../../utils/EntityDisplayPureUtils', () => ({
  getEntityMissingError: jest.fn().mockReturnValue('Entity not found'),
}));

jest.mock('../../utils/RouterUtils', () => ({
  getEditConnectionPath: jest.fn().mockReturnValue('/edit-connection'),
  getServiceDetailsPath: jest.fn().mockReturnValue('/service-details'),
  getServiceVersionPath: jest.fn().mockReturnValue('/service-version'),
  getSettingPath: jest.fn().mockReturnValue('/settings'),
}));

jest.mock('../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));

jest.mock('../../utils/SwTokenStorageUtils', () => ({
  removeAutoPilotStatus: jest.fn(),
}));

jest.mock('../../utils/TagsUtils', () => ({
  updateTierTag: jest.fn(),
}));

jest.mock('../../utils/useRequiredParams', () => ({
  useRequiredParams: jest.fn().mockImplementation(() => ({
    serviceCategory: ServiceCategory.DATABASE_SERVICES,
    tab: EntityTabs.INSIGHTS,
  })),
}));

// Additional utility mocks for project-local modules
jest.mock('../../utils/DatasetDetailsUtils', () => ({
  commonTableFields: 'mockedFields',
}));

jest.mock('../../utils/date-time/DateTimeUtils', () => ({
  getCurrentMillis: jest.fn().mockImplementation(() => 1715404800000),
  getDayAgoStartGMTinMillis: jest.fn().mockImplementation(() => 1715318400000),
  getEpochMillisForPastDays: jest
    .fn()
    .mockImplementation((days) => 1715404800000 - days * 24 * 60 * 60 * 1000),
  getStartOfDayInMillis: jest.fn().mockImplementation((val) => val),
  getEndOfDayInMillis: jest.fn().mockImplementation((val) => val),
}));

jest.mock('../../utils/PermissionsUtils', () => ({
  ...jest.requireActual('../../utils/PermissionsUtils'),
  DEFAULT_ENTITY_PERMISSION: { ViewAll: false, EditAll: false },
  getPrioritizedViewPermission: jest.fn().mockReturnValue(true),
}));

// Additional utility mocks
jest.mock('../../utils/StringUtils', () => ({
  escapeESReservedCharacters: jest.fn().mockImplementation((text) => text),
  getEncodedFqn: jest.fn().mockImplementation((text) => text),
}));

const mockSetFilters = jest.fn();
jest.mock('../../hooks/useTableFilters', () => ({
  useTableFilters: jest.fn().mockImplementation(() => ({
    filters: {},
    setFilters: mockSetFilters,
  })),
}));

describe('ServiceDetailsPage', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    (useAirflowStatus as jest.Mock).mockImplementation(() => ({
      isAirflowAvailable: true,
      isFetchingStatus: false,
      platform: 'airflow',
    }));
  });

  const renderComponent = async (props = {}) => {
    return await act(async () => {
      render(
        <MemoryRouter>
          <ServiceDetailsPage {...props} />
        </MemoryRouter>
      );
    });
  };

  describe('Legacy ingestions tab', () => {
    afterEach(() => {
      (useRequiredParams as jest.Mock).mockReturnValue({
        serviceCategory: ServiceCategory.DATABASE_SERVICES,
        tab: EntityTabs.INSIGHTS,
      });
    });

    it('replaces an /ingestions link with the agents metadata tab', async () => {
      const mockNavigate = jest.fn();
      (useNavigate as jest.Mock).mockReturnValue(mockNavigate);
      (useRequiredParams as jest.Mock).mockReturnValue({
        serviceCategory: ServiceCategory.DATABASE_SERVICES,
        tab: LEGACY_INGESTIONS_TAB,
      });

      await renderComponent();

      expect(getServiceDetailsPath).toHaveBeenCalledWith(
        'test-service',
        ServiceCategory.DATABASE_SERVICES,
        EntityTabs.AGENTS,
        ServiceAgentSubTabs.METADATA
      );
      expect(mockNavigate).toHaveBeenCalledWith('/service-details', {
        replace: true,
      });
    });

    it('does not redirect a current tab', async () => {
      const mockNavigate = jest.fn();
      (useNavigate as jest.Mock).mockReturnValue(mockNavigate);
      (useRequiredParams as jest.Mock).mockReturnValue({
        serviceCategory: ServiceCategory.DATABASE_SERVICES,
        tab: EntityTabs.INSIGHTS,
      });

      await renderComponent();

      expect(mockNavigate).not.toHaveBeenCalledWith(expect.anything(), {
        replace: true,
      });
    });
  });

  describe('Agents refresh', () => {
    beforeEach(() => {
      (useRequiredParams as jest.Mock).mockReturnValue({
        serviceCategory: ServiceCategory.DATABASE_SERVICES,
        tab: EntityTabs.AGENTS,
      });
    });

    it('should refetch the metadata list once per refresh', async () => {
      await renderComponent();

      (getAllIngestionPipelines as jest.Mock).mockClear();

      await act(async () => {
        fireEvent.click(screen.getByTestId('trigger-metadata-refresh'));
      });

      expect(getAllIngestionPipelines).toHaveBeenCalledTimes(1);
    });

    it('should re-run the active search instead of discarding it', async () => {
      await renderComponent();

      await act(async () => {
        fireEvent.click(screen.getByTestId('trigger-agents-search'));
      });

      (getAllIngestionPipelines as jest.Mock).mockClear();
      (searchQuery as jest.Mock).mockClear();

      await act(async () => {
        fireEvent.click(screen.getByTestId('trigger-metadata-refresh'));
      });

      // Exactly one request, and it is the filtered read — a refresh must neither wipe the user's
      // search nor fall back to the unfiltered list.
      expect(searchQuery).toHaveBeenCalledTimes(1);
      expect(getAllIngestionPipelines).not.toHaveBeenCalled();
    });

    it('should read every match of a search, 100 per request', async () => {
      const hit = (i: number) => ({
        _source: { id: `p-${i}`, name: `p-${i}` },
      });
      await renderComponent();
      (searchQuery as jest.Mock).mockClear();
      (searchQuery as jest.Mock)
        .mockResolvedValueOnce({
          hits: {
            hits: Array.from({ length: 100 }, (_, i) => hit(i)),
            total: { value: 120 },
          },
        })
        .mockResolvedValueOnce({
          hits: {
            hits: Array.from({ length: 20 }, (_, i) => hit(100 + i)),
            total: { value: 120 },
          },
        });

      await act(async () => {
        fireEvent.click(screen.getByTestId('trigger-agents-search'));
      });

      // The cards are paged on screen, so a search must not stop at one server page.
      expect(
        (searchQuery as jest.Mock).mock.calls.map(([req]) => [
          req.pageNumber,
          req.pageSize,
        ])
      ).toEqual([
        [1, 100],
        [2, 100],
      ]);
    });

    it('should stop reading a search at an empty page', async () => {
      await renderComponent();
      (searchQuery as jest.Mock).mockClear();
      (searchQuery as jest.Mock).mockResolvedValueOnce({
        hits: { hits: [], total: { value: 50 } },
      });

      await act(async () => {
        fireEvent.click(screen.getByTestId('trigger-agents-search'));
      });

      expect(searchQuery).toHaveBeenCalledTimes(1);
    });

    it('should send the pager back to the first page when a filter changes', async () => {
      await renderComponent();
      mockHandlePageChange.mockClear();

      await act(async () => {
        fireEvent.click(screen.getByTestId('trigger-agents-status-filter'));
      });

      expect(mockHandlePageChange).toHaveBeenCalledWith(1);
    });

    it('should fetch the metadata list even when the pipeline service is unreachable', async () => {
      (useAirflowStatus as jest.Mock).mockImplementation(() => ({
        isAirflowAvailable: false,
        isFetchingStatus: false,
        platform: 'airflow',
      }));
      (getAllIngestionPipelines as jest.Mock).mockClear();

      await renderComponent();

      // Pipelines are OpenMetadata entities; only the actions on them need that service.
      expect(getAllIngestionPipelines).toHaveBeenCalled();
    });
  });

  describe('Component Rendering', () => {
    it('should render loading state initially', async () => {
      render(
        <MemoryRouter>
          <ServiceDetailsPage />
        </MemoryRouter>
      );

      expect(screen.getByTestId('loader')).toBeInTheDocument();
    });

    it('should pass service name as pageTitle to PageLayoutV1', async () => {
      await renderComponent();

      expect(PageLayoutV1).toHaveBeenCalledWith(
        expect.objectContaining({
          pageTitle: 'Test Service',
        }),
        expect.anything()
      );
    });

    it('should render service details when loaded', async () => {
      await renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('service-page')).toBeInTheDocument();
      });

      expect(screen.getByTestId('data-assets-header')).toBeInTheDocument();
      expect(screen.getByTestId('tabs')).toBeInTheDocument();
    });

    it('should build the manage menu without hooks and export through showModal', async () => {
      const consoleErrorSpy = jest.spyOn(console, 'error');
      (
        entityUtilClassBase.getManageExtraOptions as jest.Mock
      ).mockImplementation((...args) =>
        jest
          .requireActual('../../utils/EntityUtilClassBase')
          .default.getManageExtraOptions(...args)
      );

      const { rerender } = render(<ServiceDetailsPage />);
      await screen.findByTestId('extra-option-export-button');

      (useRequiredParams as jest.Mock).mockReturnValue({
        serviceCategory: ServiceCategory.DATABASE_SERVICES,
        tab: EntityTabs.CONNECTION,
      });
      rerender(<ServiceDetailsPage />);

      expect(
        (entityUtilClassBase.getManageExtraOptions as jest.Mock).mock.calls
          .at(-1)
          ?.at(-1)
      ).toBe(EntityTabs.CONNECTION);

      fireEvent.click(screen.getByTestId('extra-option-export-button'));

      expect(mockShowModal).toHaveBeenCalledWith(
        expect.objectContaining({ name: 'test-service' })
      );
      expect(
        consoleErrorSpy.mock.calls.filter(([message]) =>
          /Do not call Hooks|change in the order of Hooks|Rendered (more|fewer) hooks/.test(
            String(message)
          )
        )
      ).toEqual([]);

      consoleErrorSpy.mockRestore();
      (entityUtilClassBase.getManageExtraOptions as jest.Mock).mockReturnValue(
        []
      );
    });

    it('should render error placeholder when service is not found', async () => {
      (getServiceByFQN as jest.Mock).mockImplementationOnce(() =>
        Promise.reject(new Error('Not found'))
      );

      await renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('no-data-placeholder')).toBeInTheDocument();
      });
    });

    it('should render the permission placeholder when access is denied', async () => {
      const mockNavigate = jest.fn();
      (useNavigate as jest.Mock).mockReturnValue(mockNavigate);

      const error = new Error('Forbidden') as AxiosError;
      error.response = { status: ClientErrors.FORBIDDEN } as AxiosResponse;
      (getServiceByFQN as jest.Mock).mockImplementationOnce(() =>
        Promise.reject(error)
      );

      await renderComponent();

      await waitFor(() => {
        expect(
          screen.getByTestId('permission-error-placeholder')
        ).toBeInTheDocument();
      });

      expect(
        screen.queryByTestId('no-data-placeholder')
      ).not.toBeInTheDocument();
      expect(mockNavigate).not.toHaveBeenCalledWith(ROUTES.FORBIDDEN, {
        replace: true,
      });
    });
  });

  describe('Permission message', () => {
    it('names the requested service, not the one viewed before', async () => {
      const error = new Error('Forbidden') as AxiosError;
      error.response = { status: ClientErrors.FORBIDDEN } as AxiosResponse;
      const page = () => (
        <MemoryRouter>
          <ServiceDetailsPage />
        </MemoryRouter>
      );
      useEnUsTranslations();
      try {
        const view = render(page());
        await act(async () => undefined);

        (useFqn as jest.Mock).mockImplementation(() => ({
          fqn: 'other-service',
        }));
        (getServiceByFQN as jest.Mock).mockImplementationOnce(() =>
          Promise.reject(error)
        );
        await act(async () => {
          view.rerender(page());
        });

        const placeholder = await screen.findByTestId(
          'permission-error-placeholder'
        );

        expect(placeholder).toHaveTextContent('other-service');
        expect(placeholder).not.toHaveTextContent('Test Service');
      } finally {
        useKeyEchoTranslations();
        (useFqn as jest.Mock).mockImplementation(() => ({
          fqn: 'test-service',
        }));
        (getServiceByFQN as jest.Mock)
          .mockReset()
          .mockImplementation(() => Promise.resolve(mockServiceDetails));
      }
    });
  });

  describe('Service Details Management', () => {
    it('should fetch service details on mount', async () => {
      await renderComponent();

      await waitFor(() => {
        expect(getServiceByFQN).toHaveBeenCalledWith(
          ServiceCategory.DATABASE_SERVICES,
          'test-service',
          {
            fields: 'owners,tags,followers,dataProducts,domains',
            include: 'all',
          }
        );
      });
    });

    it('should fetch service permissions on mount', async () => {
      const mockGetEntityPermissionByFqn = jest
        .fn()
        .mockImplementation(() =>
          Promise.resolve({ ViewAll: true, EditAll: true, Create: true })
        );

      (usePermissionProvider as jest.Mock).mockImplementation(() => ({
        getEntityPermissionByFqn: mockGetEntityPermissionByFqn,
        permissions: {
          database: { ViewAll: true, EditAll: true },
          dashboard: { ViewAll: true, EditAll: true },
          pipeline: { ViewAll: true, EditAll: true },
        },
      }));

      await renderComponent();

      await waitFor(() => {
        expect(mockGetEntityPermissionByFqn).toHaveBeenCalledWith(
          'databaseService',
          'test-service'
        );
      });
    });

    it('should update service display name', async () => {
      await renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('service-page')).toBeInTheDocument();
      });

      const updateNameButton = screen.getByTestId('update-name-button');
      fireEvent.click(updateNameButton);

      await waitFor(() => {
        expect(patchService).toHaveBeenCalledWith(
          ServiceCategory.DATABASE_SERVICES,
          'test-service-id',
          expect.any(Array)
        );
      });
    });

    it('should clear service style with null patch value', async () => {
      (getServiceByFQN as jest.Mock).mockImplementationOnce(() =>
        Promise.resolve({
          ...mockServiceDetails,
          serviceType: 'CustomDatabase',
          style: {
            color: '#123456',
            iconURL: 'https://example.com/icon.svg',
          },
        })
      );

      await renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('service-page')).toBeInTheDocument();
      });

      fireEvent.click(screen.getByTestId('clear-style-button'));

      await waitFor(() => {
        expect(patchService).toHaveBeenCalledWith(
          ServiceCategory.DATABASE_SERVICES,
          'test-service-id',
          expect.arrayContaining([
            expect.objectContaining({
              op: 'replace',
              path: '/style',
              value: null,
            }),
          ])
        );
      });
    });

    it('should handle display name update error', async () => {
      (patchService as jest.Mock).mockImplementationOnce(() =>
        Promise.reject(new Error('Update failed'))
      );

      await renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('service-page')).toBeInTheDocument();
      });

      const updateNameButton = screen.getByTestId('update-name-button');
      fireEvent.click(updateNameButton);

      await waitFor(() => {
        expect(showErrorToast).toHaveBeenCalled();
      });
    });
  });

  describe('Follow/Unfollow Functionality', () => {
    afterEach(() => {
      (useRequiredParams as jest.Mock).mockReturnValue({
        serviceCategory: ServiceCategory.DATABASE_SERVICES,
        tab: EntityTabs.INSIGHTS,
      });
    });

    it('should follow service successfully', async () => {
      await renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('service-page')).toBeInTheDocument();
      });

      const followButton = screen.getByTestId('follow-button');
      fireEvent.click(followButton);

      await waitFor(() => {
        expect(addServiceFollower).toHaveBeenCalledWith(
          'test-service-id',
          'test-user-id',
          ServiceCategory.DATABASE_SERVICES
        );
      });
    });

    it('should follow a non-database service through its own category', async () => {
      (useRequiredParams as jest.Mock).mockReturnValue({
        serviceCategory: ServiceCategory.DASHBOARD_SERVICES,
        tab: EntityTabs.INSIGHTS,
      });

      await renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('service-page')).toBeInTheDocument();
      });

      fireEvent.click(screen.getByTestId('follow-button'));

      await waitFor(() => {
        expect(addServiceFollower).toHaveBeenCalledWith(
          'test-service-id',
          'test-user-id',
          ServiceCategory.DASHBOARD_SERVICES
        );
      });
    });

    it('should offer no follow on a metadata service', async () => {
      (useRequiredParams as jest.Mock).mockReturnValue({
        serviceCategory: ServiceCategory.METADATA_SERVICES,
        tab: EntityTabs.INSIGHTS,
      });

      await renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('service-page')).toBeInTheDocument();
      });

      expect(screen.queryByTestId('follow-button')).not.toBeInTheDocument();
    });

    it('should count the user once after unfollowing and following again', async () => {
      (getServiceByFQN as jest.Mock).mockImplementationOnce(() =>
        Promise.resolve({
          ...mockServiceDetails,
          followers: [{ id: 'other-user-id' }, { id: 'test-user-id' }],
        })
      );

      await renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('follower-count')).toHaveTextContent('2');
      });

      fireEvent.click(screen.getByTestId('follow-button'));

      await waitFor(() => {
        expect(screen.getByTestId('follower-count')).toHaveTextContent('1');
      });

      fireEvent.click(screen.getByTestId('follow-button'));

      await waitFor(() => {
        expect(screen.getByTestId('follower-count')).toHaveTextContent('2');
      });

      expect(addServiceFollower).toHaveBeenCalledTimes(1);
    });

    it('should unfollow service successfully', async () => {
      // Mock service with current user as follower
      const serviceWithFollower = {
        ...mockServiceDetails,
        followers: [{ id: 'test-user-id' }],
      };
      (getServiceByFQN as jest.Mock).mockImplementationOnce(() =>
        Promise.resolve(serviceWithFollower)
      );

      await renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('service-page')).toBeInTheDocument();
      });

      const followButton = screen.getByTestId('follow-button');
      fireEvent.click(followButton);

      await waitFor(() => {
        expect(removeServiceFollower).toHaveBeenCalledWith(
          'test-service-id',
          'test-user-id',
          ServiceCategory.DATABASE_SERVICES
        );
      });
    });

    it('should handle follow error', async () => {
      (addServiceFollower as jest.Mock).mockImplementationOnce(() =>
        Promise.reject(new Error('Follow failed'))
      );

      await renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('service-page')).toBeInTheDocument();
      });

      const followButton = screen.getByTestId('follow-button');
      fireEvent.click(followButton);

      await waitFor(() => {
        expect(showErrorToast).toHaveBeenCalledWith(
          new Error('Follow failed'),
          'server.entity-follow-error'
        );
      });
    });
  });

  describe('Service Restoration', () => {
    it('should restore service successfully', async () => {
      const deletedService = {
        ...mockServiceDetails,
        deleted: true,
      };
      (getServiceByFQN as jest.Mock).mockImplementationOnce(() =>
        Promise.resolve(deletedService)
      );

      await renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('service-page')).toBeInTheDocument();
      });

      const restoreButton = screen.getByTestId('restore-button');
      fireEvent.click(restoreButton);

      await waitFor(() => {
        expect(restoreService).toHaveBeenCalledWith(
          ServiceCategory.DATABASE_SERVICES,
          'test-service-id'
        );
      });
    });

    it('should handle restore error', async () => {
      (restoreService as jest.Mock).mockImplementationOnce(() =>
        Promise.reject(new Error('Restore failed'))
      );

      await renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('service-page')).toBeInTheDocument();
      });

      const restoreButton = screen.getByTestId('restore-button');
      fireEvent.click(restoreButton);

      await waitFor(() => {
        expect(showErrorToast).toHaveBeenCalledWith(
          new Error('Restore failed'),
          'message.restore-entities-error'
        );
      });
    });
  });

  describe('Data Fetching', () => {
    it('should fetch databases for database service', async () => {
      (getDatabases as jest.Mock).mockResolvedValue({
        data: [{ id: 'db1', name: 'Database 1' }],
        paging: { total: 1 },
      });

      await renderComponent();

      await waitFor(() => {
        expect(getDatabases).toHaveBeenCalled();
      });
    });

    it('pages the databases from REST in Name order while the Name sort is set', async () => {
      (getDatabases as jest.Mock).mockResolvedValue({
        data: [],
        paging: { total: 0 },
      });
      // The page reads the list's sort from the browser URL.
      window.history.pushState({}, '', '/service?nameSort=desc');

      try {
        await renderComponent();

        await waitFor(() =>
          expect(getDatabases).toHaveBeenCalledWith(
            expect.any(String),
            expect.any(String),
            expect.objectContaining({
              sortBy: 'displayName',
              sortOrder: 'desc',
            }),
            expect.anything()
          )
        );
      } finally {
        window.history.pushState({}, '', '/');
      }
    });

    it('should include usageSummary in database fields when ViewUsage is allowed', async () => {
      (getPrioritizedViewPermission as jest.Mock).mockReturnValue(true);
      (getDatabases as jest.Mock).mockResolvedValue({
        data: [{ id: 'db1', name: 'Database 1' }],
        paging: { total: 1 },
      });

      await renderComponent();

      await waitFor(() => {
        expect(getDatabases).toHaveBeenCalled();
      });

      const fields = (getDatabases as jest.Mock).mock.calls[0][1];

      expect(fields).toContain('usageSummary');
    });

    it('should exclude usageSummary from database fields when ViewUsage is denied', async () => {
      (getPrioritizedViewPermission as jest.Mock).mockReturnValue(false);
      (getDatabases as jest.Mock).mockResolvedValue({
        data: [{ id: 'db1', name: 'Database 1' }],
        paging: { total: 1 },
      });

      await renderComponent();

      await waitFor(() => {
        expect(getDatabases).toHaveBeenCalled();
      });

      const fields = (getDatabases as jest.Mock).mock.calls[0][1];

      expect(fields).not.toContain('usageSummary');
    });

    it('should fetch topics for messaging service', async () => {
      (getTopics as jest.Mock).mockResolvedValue({
        data: [{ id: 'topic1', name: 'Topic 1' }],
        paging: { total: 1 },
      });

      (useRequiredParams as jest.Mock).mockReturnValue({
        serviceCategory: ServiceCategory.MESSAGING_SERVICES,
        tab: EntityTabs.INSIGHTS,
      });

      await renderComponent();

      await waitFor(() => {
        expect(getTopics).toHaveBeenCalled();
      });
    });

    it('should fetch dashboards for dashboard service', async () => {
      (getDashboards as jest.Mock).mockResolvedValue({
        data: [{ id: 'dashboard1', name: 'Dashboard 1' }],
        paging: { total: 1 },
      });

      (useRequiredParams as jest.Mock).mockReturnValue({
        serviceCategory: ServiceCategory.DASHBOARD_SERVICES,
        tab: EntityTabs.INSIGHTS,
      });

      await renderComponent();

      await waitFor(() => {
        expect(getDashboards).toHaveBeenCalled();
      });
    });
  });

  describe('Data Model Tab Count', () => {
    beforeEach(() => {
      // Set up dashboard service context
      (useRequiredParams as jest.Mock).mockReturnValue({
        serviceCategory: ServiceCategory.DASHBOARD_SERVICES,
        tab: EntityTabs.DATA_Model,
      });
    });

    it('should fetch data model count with different values for deleted and non-deleted items', async () => {
      // Mock getDataModels to return different counts based on include parameter
      (getDataModels as jest.Mock).mockImplementation((params) => {
        const isDeleted = params.include === Include.Deleted;

        return Promise.resolve({
          paging: {
            total: isDeleted ? 5 : 10, // 5 deleted, 10 non-deleted
          },
        });
      });

      await renderComponent();

      // Wait for initial load with non-deleted items
      await waitFor(() => {
        expect(getDataModels).toHaveBeenCalledWith({
          service: 'test-service',
          fields: 'mockedFields, followers',
          include: Include.NonDeleted,
          limit: 0,
        });
      });

      // Verify initial count (non-deleted)
      expect(getDataModels).toHaveBeenCalledTimes(1);

      // Clear previous calls to track new ones
      jest.clearAllMocks();

      // Mock getServiceByFQN to return service with deleted: true to trigger showDeleted: true
      const deletedService = {
        ...mockServiceDetails,
        deleted: true,
      };
      (getServiceByFQN as jest.Mock).mockResolvedValue(deletedService);
      (useTableFilters as jest.Mock).mockReturnValue({
        filters: { showDeletedTables: true },
        setFilters: jest.fn(),
      });

      // Re-render component to trigger the showDeleted change
      await renderComponent();

      // Wait for data model fetch with deleted items
      await waitFor(() => {
        expect(getDataModels).toHaveBeenCalledWith({
          service: 'test-service',
          fields: 'mockedFields, followers',
          include: Include.Deleted,
          limit: 0,
        });
      });
    });

    it('should update data model count when toggling between deleted and non-deleted items', async () => {
      // Mock getDataModels to return different counts
      (getDataModels as jest.Mock).mockImplementation((params) => {
        const isDeleted = params.include === Include.Deleted;

        return Promise.resolve({
          paging: {
            total: isDeleted ? 3 : 7, // Different counts for deleted vs non-deleted
          },
        });
      });

      (useTableFilters as jest.Mock).mockReturnValue({
        filters: { showDeletedTables: false },
        setFilters: jest.fn(),
      });

      await renderComponent();

      // Wait for initial fetch (non-deleted by default)
      await waitFor(() => {
        expect(getDataModels).toHaveBeenCalledWith(
          expect.objectContaining({
            include: Include.NonDeleted,
            limit: 0,
          })
        );
      });

      // Verify initial calls were made (may be called multiple times during initial render)
      expect(getDataModels).toHaveBeenCalled();

      // Clear previous calls and simulate deleted service to trigger showDeleted: true
      jest.clearAllMocks();

      const deletedService = {
        ...mockServiceDetails,
        deleted: true,
      };
      (getServiceByFQN as jest.Mock).mockResolvedValue(deletedService);
      (useTableFilters as jest.Mock).mockReturnValue({
        filters: { showDeletedTables: true },
        setFilters: jest.fn(),
      });

      // Re-render component to trigger the showDeleted change
      await renderComponent();

      // Wait for fetch with deleted items
      await waitFor(() => {
        expect(getDataModels).toHaveBeenCalledWith(
          expect.objectContaining({
            include: Include.Deleted,
            limit: 0,
          })
        );
      });

      // Verify the deleted call was made
      expect(getDataModels).toHaveBeenCalled();
    });
  });

  // The data model count fetch owns `isServiceLoading` for dashboard services and
  // re-runs on every tab change, so failing to clear it leaves the previously
  // visited (still mounted) entity tab spinning forever.
  describe('Data Model Tab Count loading state', () => {
    beforeEach(() => {
      (getServiceByFQN as jest.Mock).mockResolvedValue(mockServiceDetails);
      (useTableFilters as jest.Mock).mockReturnValue({
        filters: {},
        setFilters: mockSetFilters,
      });
      // `getCountLabel` is mocked to 'Databases', so this is the tab key that
      // renders ServiceMainTabContent.
      (useRequiredParams as jest.Mock).mockReturnValue({
        serviceCategory: ServiceCategory.DASHBOARD_SERVICES,
        tab: 'databases',
      });
    });

    const expectEntityTabNotLoading = async () => {
      await waitFor(() => {
        expect(screen.getByTestId('service-main-tab-content')).toHaveAttribute(
          'data-service-loading',
          'false'
        );
      });
    };

    const switchToTab = async (view: RenderResult, tab: string) => {
      (useRequiredParams as jest.Mock).mockReturnValue({
        serviceCategory: ServiceCategory.DASHBOARD_SERVICES,
        tab,
      });

      await act(async () => {
        view.rerender(
          <MemoryRouter>
            <ServiceDetailsPage />
          </MemoryRouter>
        );
      });
    };

    // Only the selected tab panel is mounted, so come back to the entity tab
    // to observe the loading state it was left with.
    const moveOffAndBackToEntityTab = async (view: RenderResult) => {
      await switchToTab(view, EntityTabs.AGENTS);
      await switchToTab(view, 'databases');
    };

    it('should clear the loading state after moving off the entity tab', async () => {
      (getDataModels as jest.Mock).mockResolvedValue({ paging: { total: 3 } });

      let view!: RenderResult;
      await act(async () => {
        view = render(
          <MemoryRouter>
            <ServiceDetailsPage />
          </MemoryRouter>
        );
      });

      await expectEntityTabNotLoading();

      await moveOffAndBackToEntityTab(view);

      await expectEntityTabNotLoading();
    });

    it('should clear the loading state when the data model count fails', async () => {
      (getDataModels as jest.Mock).mockRejectedValue(
        new Error('Data model fetch failed')
      );

      let view!: RenderResult;
      await act(async () => {
        view = render(
          <MemoryRouter>
            <ServiceDetailsPage />
          </MemoryRouter>
        );
      });

      await moveOffAndBackToEntityTab(view);

      await expectEntityTabNotLoading();
    });
  });

  describe('Airflow Integration', () => {
    it('should fetch host IP when airflow is available', async () => {
      (getPipelineServiceHostIp as jest.Mock).mockResolvedValue({
        status: 200,
        data: { ip: '192.168.1.1' },
      });

      await renderComponent();

      await waitFor(() => {
        expect(getPipelineServiceHostIp).toHaveBeenCalled();
      });
    });

    it('should handle host IP fetch error gracefully', async () => {
      (getPipelineServiceHostIp as jest.Mock).mockRejectedValue(
        new Error('Host IP fetch failed')
      );

      await renderComponent();

      await waitFor(() => {
        expect(getPipelineServiceHostIp).toHaveBeenCalled();
      });
    });
  });

  describe('Service Category Specific Behavior', () => {
    it('should render data model tab for dashboard services', async () => {
      (useRequiredParams as jest.Mock).mockReturnValue({
        serviceCategory: ServiceCategory.DASHBOARD_SERVICES,
        tab: EntityTabs.DATA_Model,
      });

      await renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('data-model-table')).toBeInTheDocument();
      });

      expect(screen.getByText('label.data-model-plural')).toBeInTheDocument();
    });

    it('should render agents tab for metadata services', async () => {
      (useRequiredParams as jest.Mock).mockReturnValue({
        serviceCategory: ServiceCategory.METADATA_SERVICES,
        tab: EntityTabs.AGENTS,
      });

      await renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('ingestion-component')).toBeInTheDocument();
      });
    });
  });

  describe('Workflow Status Management', () => {
    it('should fetch workflow status for applications', async () => {
      (getWorkflowInstancesForApplication as jest.Mock).mockImplementation(() =>
        Promise.resolve({
          data: [{ id: 'workflow1', status: 'running' }],
        })
      );

      await renderComponent();

      await waitFor(() => {
        expect(getWorkflowInstancesForApplication).toHaveBeenCalled();
      });
    });

    it('should handle workflow status fetch error', async () => {
      (getWorkflowInstancesForApplication as jest.Mock).mockImplementation(() =>
        Promise.reject(new Error('Workflow fetch failed'))
      );

      await renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('service-page')).toBeInTheDocument();
      });
    });
  });

  describe('Edge Cases', () => {
    it('should handle empty service details', async () => {
      (getServiceByFQN as jest.Mock).mockImplementationOnce(() =>
        Promise.resolve({})
      );

      await renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('no-data-placeholder')).toBeInTheDocument();
      });
    });

    it('should handle undefined service category', async () => {
      (useRequiredParams as jest.Mock).mockReturnValue({
        serviceCategory: undefined,
        tab: EntityTabs.INSIGHTS,
      });

      await renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('service-page')).toBeInTheDocument();
      });
    });

    it('should handle missing current user', async () => {
      (useApplicationStore as unknown as jest.Mock).mockReturnValue({
        currentUser: null,
      });

      await renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('service-page')).toBeInTheDocument();
      });
    });
  });

  describe('AutoPilot Trigger', () => {
    it('Should disable the AutoPilot Trigger when the isWorkflowStatusLoading is true', async () => {
      (getWorkflowInstancesForApplication as jest.Mock).mockImplementation(
        () => new Promise(noop)
      );

      await renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('run-agents')).toBeDisabled();
      });
    });

    it('Should enable the AutoPilot Trigger when the isWorkflowStatusLoading is false and the workflow status is not available', async () => {
      (getWorkflowInstancesForApplication as jest.Mock).mockImplementation(() =>
        Promise.resolve({})
      );

      await renderComponent();

      expect(screen.getByTestId('run-agents')).toBeEnabled();
    });

    it('Should disable the AutoPilot Trigger when the isWorkflowStatusLoading is false and the workflow status is running', async () => {
      (getWorkflowInstancesForApplication as jest.Mock).mockImplementation(() =>
        Promise.resolve({
          data: [{ id: 'workflow1', status: WorkflowStatus.Running }],
        })
      );
      (getWorkflowInstanceStateById as jest.Mock).mockImplementation(() =>
        Promise.resolve({ data: [] })
      );

      await renderComponent();

      expect(screen.getByTestId('run-agents')).toBeDisabled();
    });

    it('Should enable the AutoPilot Trigger when the isWorkflowStatusLoading is false and the workflow status is not running', async () => {
      (getWorkflowInstancesForApplication as jest.Mock).mockImplementation(() =>
        Promise.resolve({
          data: [{ id: 'workflow1', status: WorkflowStatus.Failure }],
        })
      );

      await renderComponent();

      expect(screen.getByTestId('run-agents')).toBeEnabled();
    });

    it('Should return disableRunAgentsButton as true and disableRunAgentsButtonMessage as undefined when workflow is loading', async () => {
      (getWorkflowInstancesForApplication as jest.Mock).mockImplementation(
        () => new Promise(noop)
      );

      await renderComponent();

      await waitFor(() => {
        const runAgentsButton = screen.getByTestId('run-agents');

        expect(runAgentsButton).toBeDisabled();
        expect(runAgentsButton).not.toHaveAttribute('title');
      });
    });

    it('Should return disableRunAgentsButton as false and disableRunAgentsButtonMessage as undefined when workflow status is empty', async () => {
      (getWorkflowInstancesForApplication as jest.Mock).mockImplementation(() =>
        Promise.resolve({})
      );

      await renderComponent();

      await waitFor(() => {
        const runAgentsButton = screen.getByTestId('run-agents');

        expect(runAgentsButton).toBeEnabled();
        expect(runAgentsButton).not.toHaveAttribute('title');
      });
    });

    it('Should return disableRunAgentsButton as true and disableRunAgentsButtonMessage with message when workflow is running', async () => {
      (getWorkflowInstancesForApplication as jest.Mock).mockImplementation(() =>
        Promise.resolve({
          data: [{ id: 'workflow1', status: WorkflowStatus.Running }],
        })
      );
      (getWorkflowInstanceStateById as jest.Mock).mockImplementation(() =>
        Promise.resolve({
          mainInstanceState: { status: WorkflowStatus.Running },
        })
      );

      await renderComponent();

      await waitFor(() => {
        const runAgentsButton = screen.getByTestId('run-agents');

        expect(runAgentsButton).toBeDisabled();
        expect(runAgentsButton).toHaveAttribute(
          'title',
          'message.auto-pilot-already-running'
        );
      });
    });

    it('Should return disableRunAgentsButton as false and disableRunAgentsButtonMessage with message as undefined when workflow has failed', async () => {
      (getWorkflowInstancesForApplication as jest.Mock).mockImplementation(() =>
        Promise.resolve({
          data: [{ id: 'workflow1', status: WorkflowStatus.Failure }],
        })
      );
      (getWorkflowInstanceStateById as jest.Mock).mockImplementation(() =>
        Promise.resolve({
          mainInstanceState: { status: WorkflowStatus.Failure },
        })
      );

      await renderComponent();

      await waitFor(() => {
        const runAgentsButton = screen.getByTestId('run-agents');

        expect(runAgentsButton).toBeEnabled();
        expect(runAgentsButton).not.toHaveAttribute('title');
      });
    });

    it('Should return disableRunAgentsButton as false when workflow has completed', async () => {
      (getWorkflowInstancesForApplication as jest.Mock).mockImplementation(() =>
        Promise.resolve({
          data: [{ id: 'workflow1', status: WorkflowStatus.Finished }],
        })
      );
      (getWorkflowInstanceStateById as jest.Mock).mockImplementation(() =>
        Promise.resolve({
          mainInstanceState: { status: WorkflowStatus.Finished },
        })
      );

      await renderComponent();

      await waitFor(() => {
        const runAgentsButton = screen.getByTestId('run-agents');

        expect(runAgentsButton).toBeEnabled();
      });
    });
  });

  describe('workflowStatesData cross-service state leak', () => {
    const serviceA = {
      ...mockServiceDetails,
      id: 'service-a-id',
      name: 'service-a',
      fullyQualifiedName: 'service-a',
    };
    const serviceB = {
      ...mockServiceDetails,
      id: 'service-b-id',
      name: 'service-b',
      fullyQualifiedName: 'service-b',
    };
    const runningInstanceA = {
      id: 'workflow-instance-a',
      status: WorkflowStatus.Running,
      startedAt: 1715404800000,
    };
    const runningInstanceB = {
      id: 'workflow-instance-b',
      status: WorkflowStatus.Running,
      startedAt: 1715491200000,
    };

    const page = () => (
      <MemoryRouter>
        <ServiceDetailsPage />
      </MemoryRouter>
    );

    beforeEach(() => {
      (useRequiredParams as jest.Mock).mockReturnValue({
        serviceCategory: ServiceCategory.DATABASE_SERVICES,
        tab: EntityTabs.INSIGHTS,
      });
      (useFqn as jest.Mock).mockImplementation(() => ({ fqn: 'service-a' }));
      (getServiceByFQN as jest.Mock)
        .mockReset()
        .mockImplementation(() => Promise.resolve(serviceA));
      (getWorkflowInstancesForApplication as jest.Mock)
        .mockReset()
        .mockImplementation(() => Promise.resolve({}));
      (getWorkflowInstanceStateById as jest.Mock)
        .mockReset()
        .mockImplementation(() => Promise.resolve({ data: [] }));
    });

    afterEach(() => {
      (useFqn as jest.Mock).mockImplementation(() => ({
        fqn: 'test-service',
      }));
      (useRequiredParams as jest.Mock).mockReturnValue({
        serviceCategory: ServiceCategory.DATABASE_SERVICES,
        tab: EntityTabs.INSIGHTS,
      });
      (getServiceByFQN as jest.Mock)
        .mockReset()
        .mockImplementation(() => Promise.resolve(mockServiceDetails));
      (getWorkflowInstancesForApplication as jest.Mock)
        .mockReset()
        .mockImplementation(() => Promise.resolve({}));
      (getWorkflowInstanceStateById as jest.Mock)
        .mockReset()
        .mockImplementation(() => Promise.resolve({}));
    });

    it('should not keep service A workflow states when navigating to service B with no run', async () => {
      (getWorkflowInstancesForApplication as jest.Mock).mockImplementation(
        (args: { entityLink: string }) =>
          Promise.resolve(
            args.entityLink.includes('service-a')
              ? { data: [runningInstanceA] }
              : { data: [] }
          )
      );

      const view = render(page());
      await act(async () => undefined);

      await waitFor(() => {
        expect(screen.getByTestId('run-agents')).toBeDisabled();
      });

      expect(screen.getByTestId('run-agents')).toHaveAttribute(
        'title',
        'message.auto-pilot-already-running'
      );
      expect(screen.getByTestId('insights-workflow-states')).toHaveTextContent(
        'workflow-instance-a'
      );

      (useFqn as jest.Mock).mockImplementation(() => ({ fqn: 'service-b' }));
      (getServiceByFQN as jest.Mock).mockImplementation(
        (_category: string, fqn: string) =>
          Promise.resolve(fqn === 'service-b' ? serviceB : serviceA)
      );

      await act(async () => {
        view.rerender(page());
      });

      await waitFor(() => {
        expect(getWorkflowInstancesForApplication).toHaveBeenCalledWith(
          expect.objectContaining({
            entityLink: expect.stringContaining('service-b'),
          })
        );
      });

      await waitFor(() => {
        expect(
          screen.getByTestId('insights-workflow-states')
        ).toHaveTextContent('undefined');
      });

      expect(screen.getByTestId('run-agents')).toBeEnabled();
      expect(screen.getByTestId('run-agents')).not.toHaveAttribute('title');
    });

    it('should clear workflowStatesData when navigating to a service whose workflow fetch errors', async () => {
      (getWorkflowInstancesForApplication as jest.Mock).mockImplementation(
        (args: { entityLink: string }) =>
          args.entityLink.includes('service-a')
            ? Promise.resolve({ data: [runningInstanceA] })
            : Promise.reject(new Error('Workflow fetch failed'))
      );

      const view = render(page());
      await act(async () => undefined);

      await waitFor(() => {
        expect(screen.getByTestId('run-agents')).toBeDisabled();
      });

      (useFqn as jest.Mock).mockImplementation(() => ({ fqn: 'service-b' }));
      (getServiceByFQN as jest.Mock).mockImplementation(
        (_category: string, fqn: string) =>
          Promise.resolve(fqn === 'service-b' ? serviceB : serviceA)
      );

      await act(async () => {
        view.rerender(page());
      });

      await waitFor(() => {
        expect(getWorkflowInstancesForApplication).toHaveBeenCalledWith(
          expect.objectContaining({
            entityLink: expect.stringContaining('service-b'),
          })
        );
      });

      await waitFor(() => {
        expect(
          screen.getByTestId('insights-workflow-states')
        ).toHaveTextContent('undefined');
      });

      expect(screen.getByTestId('run-agents')).toBeEnabled();
    });

    it('should ignore a late workflow response from the previous service', async () => {
      let resolveAWorkflow: (value: {
        data: (typeof runningInstanceA)[];
      }) => void = noop;
      const pendingAWorkflow = new Promise<{
        data: (typeof runningInstanceA)[];
      }>((resolve) => {
        resolveAWorkflow = resolve;
      });
      (getWorkflowInstancesForApplication as jest.Mock).mockImplementation(
        (args: { entityLink: string }) =>
          args.entityLink.includes('service-a')
            ? pendingAWorkflow
            : Promise.resolve({ data: [] })
      );

      const view = render(page());
      await act(async () => undefined);

      (useFqn as jest.Mock).mockImplementation(() => ({ fqn: 'service-b' }));
      (getServiceByFQN as jest.Mock).mockImplementation(
        (_category: string, fqn: string) =>
          Promise.resolve(fqn === 'service-b' ? serviceB : serviceA)
      );

      await act(async () => {
        view.rerender(page());
      });

      await waitFor(() => {
        expect(getWorkflowInstancesForApplication).toHaveBeenCalledWith(
          expect.objectContaining({
            entityLink: expect.stringContaining('service-b'),
          })
        );
      });
      await waitFor(() => {
        expect(screen.getByTestId('run-agents')).toBeEnabled();
      });

      await act(async () => {
        resolveAWorkflow({ data: [runningInstanceA] });
        await Promise.resolve();
      });

      expect(screen.getByTestId('insights-workflow-states')).toHaveTextContent(
        'undefined'
      );
      expect(getWorkflowInstanceStateById).not.toHaveBeenCalled();
      expect(screen.getByTestId('run-agents')).toBeEnabled();
    });

    it('should overwrite service A states with service B states when service B also has a run', async () => {
      (getWorkflowInstancesForApplication as jest.Mock).mockImplementation(
        (args: { entityLink: string }) =>
          Promise.resolve(
            args.entityLink.includes('service-a')
              ? { data: [runningInstanceA] }
              : { data: [runningInstanceB] }
          )
      );

      const view = render(page());
      await act(async () => undefined);

      await waitFor(() => {
        expect(
          screen.getByTestId('insights-workflow-states')
        ).toHaveTextContent('workflow-instance-a');
      });

      (useFqn as jest.Mock).mockImplementation(() => ({ fqn: 'service-b' }));
      (getServiceByFQN as jest.Mock).mockImplementation(
        (_category: string, fqn: string) =>
          Promise.resolve(fqn === 'service-b' ? serviceB : serviceA)
      );

      await act(async () => {
        view.rerender(page());
      });

      await waitFor(() => {
        expect(getWorkflowInstancesForApplication).toHaveBeenCalledWith(
          expect.objectContaining({
            entityLink: expect.stringContaining('service-b'),
          })
        );
      });

      await waitFor(() => {
        expect(
          screen.getByTestId('insights-workflow-states')
        ).toHaveTextContent('workflow-instance-b');
      });

      expect(
        screen.getByTestId('insights-workflow-states')
      ).not.toHaveTextContent('workflow-instance-a');
      expect(screen.getByTestId('run-agents')).toBeDisabled();
    });
  });

  describe('Test connection tab', () => {
    const mockServiceUtil = serviceUtilClassBase as jest.Mocked<
      typeof serviceUtilClassBase
    >;

    it('should pass ingestion runner name to TestConnection component', async () => {
      const ingestionRunnerName = 'IngestionRunner1';
      (mockServiceUtil.getServiceExtraInfo as jest.Mock).mockReturnValue({
        name: ingestionRunnerName,
      });
      (useRequiredParams as jest.Mock).mockImplementation(() => ({
        serviceCategory: ServiceCategory.DATABASE_SERVICES,
        tab: EntityTabs.CONNECTION,
      }));
      (getServiceByFQN as jest.Mock).mockImplementationOnce(() =>
        Promise.resolve({
          ...mockServiceDetails,
          ingestionRunnerName,
        })
      );

      await renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('test-connection')).toBeInTheDocument();
        expect(
          screen.getByTestId('test-connection-extra-info')
        ).toHaveTextContent(ingestionRunnerName);
      });
    });

    it('should pass the ingestion runner when extra info loads after the service', async () => {
      const ingestionRunnerName = 'IngestionRunner1';
      let isExtraInfoLoaded = false;
      let finishExtraInfo: () => void = noop;
      (mockServiceUtil.getExtraInfo as jest.Mock).mockImplementationOnce(
        () =>
          new Promise<void>((resolve) => {
            finishExtraInfo = () => {
              isExtraInfoLoaded = true;
              resolve();
            };
          })
      );
      (mockServiceUtil.getServiceExtraInfo as jest.Mock).mockImplementation(
        () => (isExtraInfoLoaded ? { name: ingestionRunnerName } : null)
      );
      (useRequiredParams as jest.Mock).mockImplementation(() => ({
        serviceCategory: ServiceCategory.DATABASE_SERVICES,
        tab: EntityTabs.CONNECTION,
      }));

      await renderComponent();

      expect(screen.getByTestId('test-connection-disabled')).toHaveTextContent(
        'true'
      );

      await act(async () => finishExtraInfo());

      await waitFor(() => {
        expect(
          screen.getByTestId('test-connection-extra-info')
        ).toHaveTextContent(ingestionRunnerName);
        expect(
          screen.getByTestId('test-connection-disabled')
        ).toHaveTextContent('false');
      });
    });
  });

  describe('Utility Function Integration', () => {
    it('should use correct service utilities', async () => {
      (getPipelineServiceHostIp as jest.Mock).mockResolvedValue({});
      (useRequiredParams as jest.Mock).mockReturnValue({
        serviceCategory: ServiceCategory.DATABASE_SERVICES,
        tab: EntityTabs.INSIGHTS,
      });

      await renderComponent();

      await waitFor(() => {
        expect(getCountLabel).toHaveBeenCalledWith(
          ServiceCategory.DATABASE_SERVICES
        );
        expect(shouldTestConnection).toHaveBeenCalledWith(
          ServiceCategory.DATABASE_SERVICES
        );
      });
    });
  });

  describe('Error Handling', () => {
    it('should handle service fetch error', async () => {
      // Mock service fetch to fail with a generic error
      (getServiceByFQN as jest.Mock).mockImplementationOnce(() =>
        Promise.reject(new Error('Service not found'))
      );

      await renderComponent();

      // The component should show error placeholder when service fetch fails
      await waitFor(() => {
        expect(screen.getByTestId('no-data-placeholder')).toBeInTheDocument();
      });
    });
  });

  describe('OpenMetadata Service Handling', () => {
    it('should handle OpenMetadata service correctly', async () => {
      (useFqn as jest.Mock).mockImplementation(() => ({
        fqn: OPEN_METADATA,
      }));
      const mockGetEntityPermissionByFqn = jest
        .fn()
        .mockImplementation(() => Promise.resolve({}));

      (usePermissionProvider as jest.Mock).mockImplementation(() => ({
        getEntityPermissionByFqn: mockGetEntityPermissionByFqn,
        permissions: {
          database: {},
          dashboard: {},
          pipeline: {},
        },
      }));

      await renderComponent();

      await waitFor(() => {
        expect(
          screen.getByTestId('permission-error-placeholder')
        ).toBeInTheDocument();
      });

      // Should not fetch permissions for OpenMetadata service
      expect(mockGetEntityPermissionByFqn).not.toHaveBeenCalled();
    });
  });

  describe('Collate AI Agents Functionality', () => {
    beforeEach(() => {
      // Reset all mocks before each test
      jest.clearAllMocks();

      // Set up database service context (CollateAI widgets are only supported for DB services)
      (useRequiredParams as jest.Mock).mockReturnValue({
        serviceCategory: ServiceCategory.DATABASE_SERVICES,
        tab: EntityTabs.AGENTS,
      });
      // clearAllMocks keeps implementations, so reset the fqn an earlier test
      // pointed at the OpenMetadata service.
      (useFqn as jest.Mock).mockImplementation(() => ({
        fqn: 'test-service',
      }));
    });

    it('should fetch the service-scoped AI Automations', async () => {
      (getAiAutomationsByService as jest.Mock).mockResolvedValue({
        data: [
          { id: 'automation1', name: 'test-service_TierAutomation' },
          { id: 'automation2', name: 'test-service_DescriptionAutomation' },
        ],
        paging: { total: 2 },
      });

      await renderComponent();

      await waitFor(() => {
        expect(getAiAutomationsByService).toHaveBeenCalledWith(
          'test-service',
          'database'
        );
      });
    });

    it('fetches the bounded automation list without paging parameters', async () => {
      (getAiAutomationsByService as jest.Mock).mockResolvedValue({
        data: [],
        paging: { total: 0 },
      });

      await renderComponent();

      // AutoPilot creates at most one automation per template, so the list is
      // requested in a single unpaginated call scoped to the service.
      await waitFor(() => {
        expect(getAiAutomationsByService).toHaveBeenCalledWith(
          'test-service',
          'database'
        );
      });

      expect(getAiAutomationsByService).toHaveBeenCalledTimes(1);
    });

    it('should handle errors during agent list fetching', async () => {
      const mockError = new Error('Failed to fetch agents');
      (getAiAutomationsByService as jest.Mock).mockRejectedValue(mockError);

      await renderComponent();

      await waitFor(() => {
        expect(getAiAutomationsByService).toHaveBeenCalled();
      });

      await waitFor(() => {
        expect(showErrorToast).toHaveBeenCalledWith(mockError);
      });
    });

    it('should fetch agents for non-database services too', async () => {
      // AutoPilot creates AI Automations for services of every type, not only databases.
      (useRequiredParams as jest.Mock).mockReturnValue({
        serviceCategory: ServiceCategory.MESSAGING_SERVICES,
        tab: EntityTabs.INSIGHTS,
      });
      (getEntityTypeFromServiceCategory as jest.Mock).mockImplementation(
        (category: ServiceCategory) =>
          category === ServiceCategory.MESSAGING_SERVICES
            ? 'messagingService'
            : 'database'
      );

      await renderComponent();

      await waitFor(() => {
        expect(getAiAutomationsByService).toHaveBeenCalledWith(
          'test-service',
          'messagingService'
        );
      });
    });

    it('should properly handle CollateAI widget support check', async () => {
      const mockCollateAIWidget = jest
        .fn()
        .mockReturnValue(<div data-testid="collate-ai-widget" />);

      (serviceUtilClassBase.getAgentsTabWidgets as jest.Mock).mockReturnValue({
        CollateAIAgentsWidget: mockCollateAIWidget,
      });

      await renderComponent();

      await waitFor(() => {
        expect(getAiAutomationsByService).toHaveBeenCalled();
      });
    });

    it('should handle empty agent list response', async () => {
      (getAiAutomationsByService as jest.Mock).mockResolvedValue({
        data: [],
        paging: { total: 0 },
      });

      await renderComponent();

      await waitFor(() => {
        expect(getAiAutomationsByService).toHaveBeenCalledWith(
          'test-service',
          'database'
        );
      });
    });
  });

  describe('Permission-gated affordances', () => {
    it('hides the Connection tab (and its edit button) when EditAll is false', async () => {
      (useRequiredParams as jest.Mock).mockImplementation(() => ({
        serviceCategory: ServiceCategory.DATABASE_SERVICES,
        tab: EntityTabs.CONNECTION,
      }));
      (usePermissionProvider as jest.Mock).mockImplementation(() => ({
        getEntityPermissionByFqn: jest
          .fn()
          .mockImplementation(() =>
            Promise.resolve({ ViewAll: true, EditAll: false, Create: true })
          ),
        permissions: {
          database: { ViewAll: true, EditAll: true },
          dashboard: { ViewAll: true, EditAll: true },
          pipeline: { ViewAll: true, EditAll: true },
        },
      }));

      await renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('service-page')).toBeInTheDocument();
      });

      // The Connection tab is filtered out of `items` entirely when EditAll is
      // false, so neither its content nor the edit-connection button renders —
      // contrasts with the existing "Test connection tab" describe block, which
      // exercises the same tab with the default EditAll:true fixture.
      expect(
        screen.queryByTestId('edit-connection-button')
      ).not.toBeInTheDocument();
    });

    it('renders the permission error placeholder when neither ViewAll nor ViewBasic is granted', async () => {
      (usePermissionProvider as jest.Mock).mockImplementation(() => ({
        getEntityPermissionByFqn: jest.fn().mockImplementation(() =>
          Promise.resolve({
            ViewAll: false,
            ViewBasic: false,
            EditAll: false,
          })
        ),
        permissions: {
          database: { ViewAll: true, EditAll: true },
          dashboard: { ViewAll: true, EditAll: true },
          pipeline: { ViewAll: true, EditAll: true },
        },
      }));

      await renderComponent();

      await waitFor(() => {
        expect(
          screen.getByTestId('permission-error-placeholder')
        ).toBeInTheDocument();
      });

      expect(screen.queryByTestId('service-page')).not.toBeInTheDocument();
    });
  });
});
