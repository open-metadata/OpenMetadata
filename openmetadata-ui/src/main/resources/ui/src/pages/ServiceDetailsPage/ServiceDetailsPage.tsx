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

import { Box, Button, Tabs, Tooltip } from '@openmetadata/ui-core-components';

import { AxiosError } from 'axios';
import { compare, Operation } from 'fast-json-patch';
import { isEmpty, isUndefined, startCase, toString } from 'lodash';
import {
  PagingWithoutTotal,
  ServicesUpdateRequest,
  ServiceTypes,
} from 'Models';
import QueryString from 'qs';
import {
  FunctionComponent,
  lazy,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import withSuspenseFallback, {
  TAB_CONTENT_FALLBACK,
} from '../../components/AppRouter/withSuspenseFallback';
import AirflowMessageBanner from '../../components/common/AirflowMessageBanner/AirflowMessageBanner';
import { PagingHandlerParams } from '../../components/common/NextPrevious/NextPrevious.interface';
import TabsLabel from '../../components/common/TabsLabel/TabsLabel.component';
import TestConnection from '../../components/common/TestConnection/TestConnection.lazy';
import DataModelTable from '../../components/Dashboard/DataModel/DataModels/DataModelsTable.lazy';
import { DataAssetsHeader } from '../../components/DataAssets/DataAssetsHeader/DataAssetsHeader.component';
import { DataAssetWithDomains } from '../../components/DataAssets/DataAssetsHeader/DataAssetsHeader.interface';
import EntityDetailsPageSkeleton from '../../components/Entity/EntityDetailsPageSkeleton/EntityDetailsPageSkeleton';
import { useEntityExportModalProvider } from '../../components/Entity/EntityExportModalProvider/EntityExportModalProvider.component';
import { EntityName } from '../../components/Modals/EntityNameModal/EntityNameModal.interface';
import PageLayoutV1 from '../../components/PageLayoutV1/PageLayoutV1';
import { useMetadataAgents } from '../../components/ServiceAgents/hooks/useMetadataAgents';
import ServiceInsightsTab from '../../components/ServiceInsights/ServiceInsightsTab';
import { WorkflowStatesData } from '../../components/ServiceInsights/ServiceInsightsTab.interface';
import { useApplicationsProvider } from '../../components/Settings/Applications/ApplicationsProvider/ApplicationsProvider';
import ServiceAttributesCard from '../../components/Settings/Services/ServiceAttributes/ServiceAttributesCard';
import ServiceConnectionDetails from '../../components/Settings/Services/ServiceConnectionDetails/ServiceConnectionDetails.component';
import ServiceSectionCard from '../../components/Settings/Services/ServiceSectionCard/ServiceSectionCard';
import {
  INITIAL_PAGING_VALUE,
  INITIAL_TABLE_FILTERS,
  LEGACY_INGESTIONS_TAB,
  pagingObject,
} from '../../constants/constants';
import { SERVICE_INSIGHTS_WORKFLOW_DEFINITION_NAME } from '../../constants/ServiceInsightsTab.constants';
import {
  OPEN_METADATA,
  SERVICE_INGESTION_PIPELINE_TYPES,
} from '../../constants/Services.constant';
import { useAirflowStatus } from '../../context/AirflowStatusProvider/AirflowStatusProvider';
import { usePermissionProvider } from '../../context/PermissionProvider/PermissionProvider';
import { OperationPermission } from '../../context/PermissionProvider/PermissionProvider.interface';
import { ClientErrors } from '../../enums/Axios.enum';
import {
  EntityTabs,
  EntityType,
  TabSpecificField,
} from '../../enums/entity.enum';
import { SearchIndex } from '../../enums/search.enum';
import { ServiceAgentSubTabs, ServiceCategory } from '../../enums/service.enum';
import { ServiceAttributes } from '../../generated/entity/services/serviceAttributes';

import NoDataPlaceholder from '../../components/common/EmptyPlaceholder/NoDataPlaceholder';
import PermissionPlaceholder from '../../components/common/EmptyPlaceholder/PermissionPlaceholder';
import { Tag } from '../../generated/entity/classification/tag';
import { Directory } from '../../generated/entity/data/directory';
import { File } from '../../generated/entity/data/file';
import { Spreadsheet } from '../../generated/entity/data/spreadsheet';
import { DataProduct } from '../../generated/entity/domains/dataProduct';
import {
  DashboardConnection,
  DashboardServiceType,
} from '../../generated/entity/services/dashboardService';
import { DatabaseServiceType } from '../../generated/entity/services/databaseService';
import { DriveServiceType } from '../../generated/entity/services/driveService';
import { AgentType } from '../../generated/entity/services/ingestionPipelines/agentType';
import { IngestionPipeline } from '../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import { MessagingServiceType } from '../../generated/entity/services/messagingService';
import { MlModelServiceType } from '../../generated/entity/services/mlmodelService';
import { PipelineServiceType } from '../../generated/entity/services/pipelineService';
import { SearchServiceType } from '../../generated/entity/services/searchService';
import { StorageServiceType } from '../../generated/entity/services/storageService';
import { WorkflowStatus } from '../../generated/governance/workflows/workflowInstance';
import { Include } from '../../generated/type/include';
import { Paging } from '../../generated/type/paging';
import { Style } from '../../generated/type/schema';
import { useAuth } from '../../hooks/authHooks';
import { usePaging } from '../../hooks/paging/usePaging';
import { useApplicationStore } from '../../hooks/useApplicationStore';
import { useFqn } from '../../hooks/useFqn';
import { useTableFilters } from '../../hooks/useTableFilters';
import { useVisitedTabs } from '../../hooks/useVisitedTabs';
import { ServicePageData } from '../../interface/platform/service.interface';
import { ConfigData, ServicesType } from '../../interface/service.interface';
import { getApiCollections } from '../../rest/apiCollectionsAPI';
import {
  CollateAgentAutomation,
  getAiAutomationsByService,
} from '../../rest/applicationAPI';
import {
  getDashboards,
  getDataModels,
  ListDataModelParams,
} from '../../rest/dashboardAPI';
import { getDatabases } from '../../rest/databaseAPI';
import { getDriveAssets } from '../../rest/driveAPI';
import {
  ALL_INGESTION_PIPELINES_PAGE_SIZE,
  getAllIngestionPipelines,
  getPipelineServiceHostIp,
} from '../../rest/ingestionPipelineAPI';
import { getMlModels } from '../../rest/mlModelAPI';
import { getPipelines } from '../../rest/pipelineAPI';
import { searchQuery } from '../../rest/searchAPI';
import { getSearchIndexes } from '../../rest/SearchIndexAPI';
import {
  addServiceFollower,
  getServiceByFQN,
  patchService,
  removeServiceFollower,
  restoreService,
} from '../../rest/serviceAPI';
import { getContainers } from '../../rest/storageAPI';
import { getTopics } from '../../rest/topicsAPI';
import {
  getWorkflowInstancesForApplication,
  getWorkflowInstanceStateById,
} from '../../rest/workflowAPI';
import connectionsRouterClassBase from '../../utils/ConnectionsRouterClassBase';
import {
  DetailsTabItem,
  getRenderedActiveTab,
} from '../../utils/CustomizePage/CustomizePageEntityTabUtils';
import { commonTableFields } from '../../utils/DatasetDetailsUtils';
import {
  getCurrentMillis,
  getDayAgoStartGMTinMillis,
} from '../../utils/date-time/DateTimeUtils';
import { getEntityMissingError } from '../../utils/EntityDisplayPureUtils';
import { getEntityName } from '../../utils/EntityNameUtils';
import { getEntityFeedLink } from '../../utils/EntityPureUtils';
import { getEntityReferenceFromEntity } from '../../utils/EntityReferenceUtils';
import {
  FILE_SORT_URL_KEY,
  getNameSortParams,
  NameSortParams,
  NAME_SORT_URL_KEY,
  parseNameSortOrder,
  SPREADSHEET_SORT_URL_KEY,
} from '../../utils/EntitySortUtils';
import entityUtilClassBase from '../../utils/EntityUtilClassBase';
import {
  EXTENSION_POINTS,
  PluginEntityDetailsContext,
  TabContribution,
} from '../../utils/ExtensionPointTypes';
import { getDerivedPermissionFlags } from '../../utils/PermissionDerivation';
import { DEFAULT_ENTITY_PERMISSION } from '../../utils/PermissionsUtils';
import {
  getEditConnectionPath,
  getServiceDetailsPath,
  getServiceVersionPath,
} from '../../utils/RouterUtils';
import {
  getCountLabel,
  getEntityTypeFromServiceCategory,
  getResourceEntityFromServiceCategory,
  getServiceDisplayNameQueryFilter,
  shouldTestConnection,
} from '../../utils/ServicePureUtils';
import serviceUtilClassBase from '../../utils/ServiceUtilClassBase';
import {
  escapeESReservedCharacters,
  getEncodedFqn,
} from '../../utils/StringUtils';
import { updateTierTag } from '../../utils/TagsPureUtils';
import { showErrorToast, showSuccessToast } from '../../utils/ToastUtils';
import { useRequiredParams } from '../../utils/useRequiredParams';
import './service-details-page.less';

const ServiceMainTabContent = withSuspenseFallback(
  lazy(() => import('./ServiceMainTabContent')),
  TAB_CONTENT_FALLBACK
);

const FilesTable = withSuspenseFallback(
  lazy(
    () => import('../../components/DriveService/File/FilesTable/FilesTable')
  ),
  TAB_CONTENT_FALLBACK
);

const SpreadsheetsTable = withSuspenseFallback(
  lazy(
    () =>
      import(
        '../../components/DriveService/Spreadsheet/SpreadsheetsTable/SpreadsheetsTable'
      )
  ),
  TAB_CONTENT_FALLBACK
);

const Ingestion = withSuspenseFallback(
  lazy(
    () =>
      import('../../components/Settings/Services/Ingestion/Ingestion.component')
  ),
  TAB_CONTENT_FALLBACK
);

const CUSTOM_SERVICE_TYPES = new Set<string>([
  DashboardServiceType.CustomDashboard,
  DatabaseServiceType.CustomDatabase,
  DriveServiceType.CustomDrive,
  MessagingServiceType.CustomMessaging,
  MlModelServiceType.CustomMlModel,
  PipelineServiceType.CustomPipeline,
  SearchServiceType.CustomSearch,
  StorageServiceType.CustomStorage,
]);

const ServiceDetailsPage: FunctionComponent = () => {
  const { t } = useTranslation();
  const { currentUser } = useApplicationStore();
  const { extensionRegistry } = useApplicationsProvider();
  const airflowInformation = useAirflowStatus();
  const { isAirflowAvailable } = useMemo(
    () => airflowInformation,
    [airflowInformation]
  );
  const { serviceCategory, tab } = useRequiredParams<{
    serviceCategory: ServiceTypes;
    tab: string;
  }>();
  const { fqn: decodedServiceFQN } = useFqn();
  const { isMetadataService, isSecurityService } = useMemo(
    () => ({
      isMetadataService: serviceCategory === ServiceCategory.METADATA_SERVICES,
      isSecurityService: serviceCategory === ServiceCategory.SECURITY_SERVICES,
    }),
    [serviceCategory]
  );
  const isOpenMetadataService = useMemo(
    () => decodedServiceFQN === OPEN_METADATA,
    [decodedServiceFQN]
  );
  const { getEntityPermissionByFqn, permissions } = usePermissionProvider();
  const navigate = useNavigate();
  const { showModal } = useEntityExportModalProvider();
  const { isAdminUser } = useAuth();
  const ingestionPagingInfo = usePaging();
  const collateAgentPagingInfo = usePaging();
  const filesPagingInfo = usePaging();
  const spreadsheetsPagingInfo = usePaging();
  const pagingInfo = usePaging();
  const [workflowStatesData, setWorkflowStatesData] =
    useState<WorkflowStatesData>();
  const [isWorkflowStatusLoading, setIsWorkflowStatusLoading] = useState(true);
  const [hostIp, setHostIp] = useState<string>();

  const fetchHostIp = async () => {
    try {
      const { status, data } = await getPipelineServiceHostIp();
      if (status === 200) {
        setHostIp(data?.ip);
      }
    } catch {
      setHostIp(undefined);
    }
  };

  useEffect(() => {
    if (isAirflowAvailable) {
      fetchHostIp();
    }
  }, [isAirflowAvailable]);

  useEffect(() => {
    if (tab === LEGACY_INGESTIONS_TAB) {
      navigate(
        getServiceDetailsPath(
          decodedServiceFQN,
          serviceCategory,
          EntityTabs.AGENTS,
          ServiceAgentSubTabs.METADATA
        ),
        { replace: true }
      );
    }
  }, [tab, decodedServiceFQN, serviceCategory]);

  const USERId = currentUser?.id ?? '';
  const {
    paging: collateAgentPaging,
    pageSize: collateAgentPageSize,
    pagingCursor: collateAgentPagingCursor,
    handlePageChange: handleCollateAgentPageChange,
    handlePagingChange: handleCollateAgentPagingChange,
  } = collateAgentPagingInfo;

  const {
    paging: ingestionPaging,
    handlePageChange: handleIngestionPageChange,
    handlePagingChange: handleIngestionPagingChange,
  } = ingestionPagingInfo;

  const {
    paging,
    pageSize,
    currentPage,
    handlePageChange,
    handlePagingChange,
  } = pagingInfo;

  const {
    paging: filesPaging,
    pageSize: filesPageSize,
    handlePageChange: handleFilesPageChange,
    handlePagingChange: handleFilesPagingChange,
  } = filesPagingInfo;

  const {
    paging: spreadsheetsPaging,
    pageSize: spreadsheetsPageSize,
    handlePageChange: handleSpreadsheetsPageChange,
    handlePagingChange: handleSpreadsheetsPagingChange,
  } = spreadsheetsPagingInfo;

  const [serviceDetails, setServiceDetails] = useState<ServicesType>(
    {} as ServicesType
  );
  const [data, setData] = useState<Array<ServicePageData>>([]);
  const [files, setFiles] = useState<Array<File>>([]);
  const [spreadsheets, setSpreadsheets] = useState<Array<Spreadsheet>>([]);
  const [isLoading, setIsLoading] = useState(!isOpenMetadataService);
  const [isForbidden, setIsForbidden] = useState(false);
  // Seeded to match `isLoading` above: the fetch is kicked off from an effect that waits on the
  // airflow status, so a `false` seed lets the agents tab read an empty list as "no agents".
  const [isIngestionPipelineLoading, setIsIngestionPipelineLoading] = useState(
    !isOpenMetadataService
  );
  const [isServiceLoading, setIsServiceLoading] = useState(true);
  const [isFilesLoading, setIsFilesLoading] = useState(true);
  const [isSpreadsheetsLoading, setIsSpreadsheetsLoading] = useState(true);
  const [dataModelPaging, setDataModelPaging] = useState<Paging>(pagingObject);
  const [ingestionPipelines, setIngestionPipelines] = useState<
    IngestionPipeline[]
  >([]);
  // Lives at page level so the discovery stream stays connected on every tab;
  // agents created while another tab is active still reach the list and counts.
  const { agents: metadataAgents, discoveredCount } = useMetadataAgents(
    ingestionPipelines,
    serviceCategory as ServiceCategory,
    decodedServiceFQN
  );
  const [connectionDetails, setConnectionDetails] = useState<ConfigData>();
  const [servicePermission, setServicePermission] =
    useState<OperationPermission>(DEFAULT_ENTITY_PERMISSION);
  const [searchText, setSearchText] = useState('');
  const [typeFilter, setTypeFilter] = useState<
    Array<{ key: string; label: string }>
  >([]);
  const [statusFilter, setStatusFilter] = useState<
    Array<{ key: string; label: string }>
  >([]);
  // Seeded true for the same reason as `isIngestionPipelineLoading`: the list is fetched from an
  // effect, and a `false` seed shows the widget's "no agents" placeholder before the first fetch.
  const [isCollateAgentLoading, setIsCollateAgentLoading] = useState(true);
  const [collateAgentsList, setCollateAgentsList] = useState<
    CollateAgentAutomation[]
  >([]);
  const { filters: tableFilters, setFilters } = useTableFilters(
    INITIAL_TABLE_FILTERS
  );
  const { showDeletedTables: showDeleted } = tableFilters;

  const isInitialLoadRef = useRef(true);
  const isInitialPaginationLoadRef = useRef(true);

  const isFollowing = useMemo(
    () => serviceDetails?.followers?.some(({ id }) => id === currentUser?.id),
    [serviceDetails, currentUser]
  );
  const { CollateAIAgentsWidget } = useMemo(
    () => serviceUtilClassBase.getAgentsTabWidgets(),
    []
  );
  // AutoPilot creates AI Automations for services of every type, so the widget is not limited
  // to database services.
  const isCollateAIWidgetSupported = useMemo(
    () => !isUndefined(CollateAIAgentsWidget),
    [CollateAIAgentsWidget]
  );

  // The tabs' tables own their Name sort in the URL; this page fetches their REST pages in it.
  const {
    searchValue,
    nameSort,
    fileSearchValue,
    fileSort,
    spreadSheetSearchValue,
    spreadsheetSort,
  } = useMemo(() => {
    const param = location.search;
    const searchData = QueryString.parse(
      param.startsWith('?') ? param.substring(1) : param
    );

    return {
      searchValue: searchData.schema,
      nameSort: parseNameSortOrder(searchData[NAME_SORT_URL_KEY]),
      fileSearchValue: searchData.file,
      fileSort: parseNameSortOrder(searchData[FILE_SORT_URL_KEY]),
      spreadSheetSearchValue: searchData.spreadsheet,
      spreadsheetSort: parseNameSortOrder(searchData[SPREADSHEET_SORT_URL_KEY]),
    };
  }, [location.search]);

  // A new filter is a new list, so the on-screen pager starts over, as it does for a new search.
  const handleTypeFilterChange = useCallback(
    (type: Array<{ key: string; label: string }>) => {
      handleIngestionPageChange(INITIAL_PAGING_VALUE);
      setTypeFilter(type);
    },
    [handleIngestionPageChange]
  );

  const handleStatusFilterChange = useCallback(
    (status: Array<{ key: string; label: string }>) => {
      handleIngestionPageChange(INITIAL_PAGING_VALUE);
      setStatusFilter(status);
    },
    [handleIngestionPageChange]
  );

  const activeTab = useMemo(() => {
    if (tab) {
      return tab;
    }
    if (isMetadataService) {
      return EntityTabs.AGENTS;
    }

    if (isSecurityService) {
      return EntityTabs.CONNECTION;
    }

    return EntityTabs.INSIGHTS;
  }, [tab, serviceCategory, isMetadataService, isSecurityService]);

  const handleSearchChange = useCallback(
    (searchValue: string) => {
      handleIngestionPageChange(INITIAL_PAGING_VALUE);
      setSearchText(searchValue);
    },
    [handleIngestionPageChange]
  );

  const handleIngestionListUpdate = useCallback(
    (ingestionList: React.SetStateAction<IngestionPipeline[]>) => {
      setIngestionPipelines(ingestionList);
    },
    []
  );

  const extraDropdownContent = useMemo(
    () =>
      entityUtilClassBase.getManageExtraOptions(
        getEntityTypeFromServiceCategory(serviceCategory),
        decodedServiceFQN,
        servicePermission,
        serviceDetails,
        navigate,
        showModal,
        tab
      ),
    [
      servicePermission,
      decodedServiceFQN,
      serviceCategory,
      serviceDetails,
      tab,
      showModal,
    ]
  );

  const handleShowDeleted = useCallback(
    (value: boolean) => {
      setFilters({ showDeletedTables: value });
      handlePageChange(INITIAL_PAGING_VALUE, {
        cursorType: null,
        cursorValue: undefined,
      });
    },
    [handlePageChange]
  );

  const allowTestConn = useMemo(() => {
    return shouldTestConnection(serviceCategory);
  }, [serviceCategory]);

  const {
    version: currentVersion,
    deleted,
    id: serviceId,
  } = useMemo(() => serviceDetails, [serviceDetails]);

  const fetchServicePermission = useCallback(async () => {
    setIsLoading(true);
    try {
      const response = await getEntityPermissionByFqn(
        getResourceEntityFromServiceCategory(serviceCategory),
        decodedServiceFQN
      );
      setServicePermission(response);
    } finally {
      setIsLoading(false);
    }
  }, [serviceCategory, decodedServiceFQN]);

  // Fetch mechanism intentionally left untouched (Task 8 documented-deferral precedent,
  // GlossaryV1.component.tsx): the resource type is chosen dynamically per service category
  // (getResourceEntityFromServiceCategory) and `isLoading` is shared with the entity fetch, so
  // folding this into useEntityPermissions would be an architecture change, not a mechanical
  // one. Only the local raw `.EditAll`/`.ViewAll`/`.ViewBasic` reads convert to named flags. No
  // `deleted` argument: none of the raw reads below were ever gated on the service's own
  // `deleted` field in the old code, so getDerivedPermissionFlags defaults to `deleted = false`
  // — a pure rename, not a semantic change.
  const flags = useMemo(
    () => getDerivedPermissionFlags(servicePermission),
    [servicePermission]
  );

  const goToEditConnection = useCallback(() => {
    navigate(
      getEditConnectionPath(serviceCategory ?? '', decodedServiceFQN ?? '')
    );
  }, [serviceCategory, decodedServiceFQN]);

  const activeTabHandler = useCallback(
    (key: string) => {
      if (key !== activeTab) {
        let subTab = undefined;
        const isAgentTab = key === EntityTabs.AGENTS;

        if (isAgentTab) {
          subTab = ServiceAgentSubTabs.METADATA;
        }
        if (key === getCountLabel(serviceCategory).toLowerCase()) {
          handlePageChange(INITIAL_PAGING_VALUE, {
            cursorType: null,
            cursorValue: undefined,
          });
          setFilters({ showDeletedTables: false });
        }
        if (key === EntityTabs.FILES) {
          handleFilesPageChange(INITIAL_PAGING_VALUE, {
            cursorType: null,
            cursorValue: undefined,
          });
        }
        if (key === EntityTabs.SPREADSHEETS) {
          handleSpreadsheetsPageChange(INITIAL_PAGING_VALUE, {
            cursorType: null,
            cursorValue: undefined,
          });
        }
        navigate({
          pathname: getServiceDetailsPath(
            decodedServiceFQN,
            serviceCategory,
            key,
            subTab
          ),
        });
      }
    },
    [
      activeTab,
      decodedServiceFQN,
      serviceCategory,
      handleFilesPageChange,
      handleSpreadsheetsPageChange,
    ]
  );

  const currentServiceFqnRef = useRef(serviceDetails.fullyQualifiedName);
  currentServiceFqnRef.current = serviceDetails.fullyQualifiedName;

  const fetchWorkflowInstanceStates = useCallback(async () => {
    const serviceFqn = serviceDetails.fullyQualifiedName;
    try {
      setIsWorkflowStatusLoading(true);
      const startTs = getDayAgoStartGMTinMillis(6);
      const endTs = getCurrentMillis();
      const entityType = getEntityTypeFromServiceCategory(serviceCategory);
      const workflowInstances = await getWorkflowInstancesForApplication({
        startTs,
        endTs,
        workflowDefinitionName: SERVICE_INSIGHTS_WORKFLOW_DEFINITION_NAME,
        entityLink: getEntityFeedLink(entityType, serviceFqn),
      });

      if (currentServiceFqnRef.current !== serviceFqn) {
        return;
      }

      const workflowInstanceId = workflowInstances.data[0]?.id;

      if (workflowInstanceId) {
        const workflowInstanceStates = await getWorkflowInstanceStateById(
          SERVICE_INSIGHTS_WORKFLOW_DEFINITION_NAME,
          workflowInstanceId,
          {
            startTs,
            endTs,
          }
        );
        if (currentServiceFqnRef.current !== serviceFqn) {
          return;
        }
        setWorkflowStatesData({
          mainInstanceState: workflowInstances.data[0],
          subInstanceStates: workflowInstanceStates.data,
        });
      } else {
        setWorkflowStatesData(undefined);
      }
    } catch (error) {
      if (currentServiceFqnRef.current === serviceFqn) {
        setWorkflowStatesData(undefined);
        showErrorToast(error as AxiosError);
      }
    } finally {
      if (currentServiceFqnRef.current === serviceFqn) {
        setIsWorkflowStatusLoading(false);
      }
    }
  }, [serviceDetails.fullyQualifiedName, serviceCategory]);

  const fetchCollateAgentsList = useCallback(
    async (_paging?: Omit<Paging, 'total'>) => {
      // A deleted service has no live automations and the endpoint 404s on it, so asking only
      // produces an error toast on a page the user opened deliberately.
      if (deleted) {
        setCollateAgentsList([]);
        handleCollateAgentPagingChange({ total: 0 });
        // Nothing will be fetched, so release the seeded loading flag rather than
        // leaving the widget on placeholder cards forever.
        setIsCollateAgentLoading(false);

        return;
      }
      try {
        setIsCollateAgentLoading(true);
        // AutoPilot creates at most one automation per template, so the list is
        // bounded; the helper follows the cursor so it is read whole.
        const { data } = await getAiAutomationsByService(
          decodedServiceFQN,
          getEntityTypeFromServiceCategory(serviceCategory)
        );

        setCollateAgentsList(data);
        handleCollateAgentPagingChange({ total: data.length });
      } catch (error) {
        showErrorToast(error as AxiosError);
      } finally {
        setIsCollateAgentLoading(false);
      }
    },
    [
      decodedServiceFQN,
      serviceCategory,
      handleCollateAgentPagingChange,
      deleted,
    ]
  );

  // The whole list is read and the Metadata view pages it on screen, so the summary card and the
  // badge count every agent.
  const getAllIngestionWorkflows = useCallback(async () => {
    try {
      setIsIngestionPipelineLoading(true);
      const pipelines = await getAllIngestionPipelines({
        arrQueryFields: [
          TabSpecificField.OWNERS,
          TabSpecificField.PIPELINE_STATUSES,
        ],
        serviceFilter: decodedServiceFQN,
        serviceType: getEntityTypeFromServiceCategory(serviceCategory),
        agentType: AgentType.Metadata,
      });

      setIngestionPipelines(pipelines);
      handleIngestionPagingChange({ total: pipelines.length });
    } finally {
      setIsIngestionPipelineLoading(false);
    }
  }, [decodedServiceFQN, serviceCategory, handleIngestionPagingChange]);

  // Reads every match, like the unfiltered list, so a search pages on screen too and never stops at
  // one server page.
  const searchPipelines = useCallback(
    async (searchText: string) => {
      try {
        setIsIngestionPipelineLoading(true);
        const typeFilterArray = isEmpty(typeFilter)
          ? SERVICE_INGESTION_PIPELINE_TYPES.map((type) => ({
              key: type,
              label: startCase(type),
            }))
          : typeFilter;

        // Build queryFilter with proper structure instead of using filters with AND/OR
        const baseQueryFilter = getServiceDisplayNameQueryFilter(
          getEntityName(serviceDetails)
        );

        // Build filters array for the must clause
        const filterClauses = [];

        // Add pipeline type filter (OR condition)
        if (typeFilterArray.length > 0) {
          filterClauses.push({
            bool: {
              should: typeFilterArray.map((type) => ({
                term: { pipelineType: type.key },
              })),
              minimum_should_match: 1,
            },
          });
        }

        // Add status filter (OR condition)
        if (!isEmpty(statusFilter)) {
          filterClauses.push({
            bool: {
              should: statusFilter.map((status) => ({
                term: { 'pipelineStatuses.pipelineState': status.key },
              })),
              minimum_should_match: 1,
            },
          });
        }

        // Combine all filters with the base query filter
        const combinedQueryFilter =
          filterClauses.length > 0
            ? {
                query: {
                  bool: {
                    must: [
                      ...(baseQueryFilter.query.bool.must || []),
                      ...filterClauses,
                    ],
                  },
                },
              }
            : baseQueryFilter;

        const query = `*${getEncodedFqn(
          escapeESReservedCharacters(searchText ?? '')
        )}*`;
        const pipelines: IngestionPipeline[] = [];
        let total = 0;
        let pageNumber = 1;
        let pageHits = 0;
        do {
          const res = await searchQuery({
            pageNumber,
            pageSize: ALL_INGESTION_PIPELINES_PAGE_SIZE,
            searchIndex: SearchIndex.INGESTION_PIPELINE,
            query,
            queryFilter: combinedQueryFilter,
          });
          pageHits = res.hits.hits.length;
          total = res.hits.total.value ?? 0;
          pipelines.push(...res.hits.hits.map((hit) => hit._source));
          pageNumber++;
          // An empty page ends the read even if the total says more, so a shrinking index cannot loop.
        } while (pageHits > 0 && pipelines.length < total);

        setIngestionPipelines(pipelines);
        handleIngestionPagingChange({ total: pipelines.length });
      } finally {
        setIsIngestionPipelineLoading(false);
      }
    },
    [handleIngestionPagingChange, serviceDetails, typeFilter, statusFilter]
  );

  const include = useMemo(
    () => (showDeleted ? Include.Deleted : Include.NonDeleted),
    [showDeleted]
  );

  const fetchDatabases = useCallback(
    async (paging?: PagingWithoutTotal & NameSortParams) => {
      const databaseUsagePermission = getDerivedPermissionFlags(
        permissions.database
      ).canViewUsage;
      const { data, paging: resPaging } = await getDatabases(
        decodedServiceFQN,
        databaseUsagePermission
          ? `${TabSpecificField.USAGE_SUMMARY},${commonTableFields}`
          : commonTableFields,
        paging,
        include
      );

      setData(data);
      handlePagingChange(resPaging);
    },
    [decodedServiceFQN, include, permissions.database]
  );

  const fetchTopics = useCallback(
    async (paging?: PagingWithoutTotal & NameSortParams) => {
      const { data, paging: resPaging } = await getTopics(
        decodedServiceFQN,
        commonTableFields,
        paging,
        include
      );
      setData(data);
      handlePagingChange(resPaging);
    },
    [decodedServiceFQN, include]
  );

  const fetchDashboards = useCallback(
    async (paging?: PagingWithoutTotal & NameSortParams) => {
      const dashboardUsagePermission = getDerivedPermissionFlags(
        permissions.dashboard
      ).canViewUsage;
      const { data, paging: resPaging } = await getDashboards(
        decodedServiceFQN,
        dashboardUsagePermission
          ? `${commonTableFields},${TabSpecificField.USAGE_SUMMARY}`
          : commonTableFields,
        paging,
        include
      );
      setData(data);
      handlePagingChange(resPaging);
    },
    [decodedServiceFQN, include, permissions.dashboard]
  );

  // Fetch Data Model count to show it in tab label. This owns `dataModelPaging`
  // only — `isServiceLoading` and the entity paging belong to `getOtherDetails`,
  // and driving them from here left the entity tab's table spinning forever
  // because this effect re-runs on every tab change.
  const fetchDashboardsDataModel = useCallback(
    async (params?: ListDataModelParams) => {
      try {
        const { paging: resPaging } = await getDataModels({
          service: decodedServiceFQN,
          fields: `${commonTableFields}, ${TabSpecificField.FOLLOWERS}`,
          include,
          ...params,
        });
        setDataModelPaging(resPaging);
      } catch (error) {
        showErrorToast(error as AxiosError);
        setDataModelPaging(pagingObject);
      }
    },
    [decodedServiceFQN, include]
  );

  const fetchPipeLines = useCallback(
    async (paging?: PagingWithoutTotal & NameSortParams) => {
      const pipelineUsagePermission = getDerivedPermissionFlags(
        permissions.pipeline
      ).canViewUsage;
      const { data, paging: resPaging } = await getPipelines(
        decodedServiceFQN,
        pipelineUsagePermission
          ? `${commonTableFields},${TabSpecificField.STATE},${TabSpecificField.USAGE_SUMMARY}`
          : `${commonTableFields},${TabSpecificField.STATE}`,
        paging,
        include
      );
      setData(data);
      handlePagingChange(resPaging);
    },
    [decodedServiceFQN, include, permissions.pipeline]
  );

  const fetchMlModal = useCallback(
    async (paging?: PagingWithoutTotal & NameSortParams) => {
      const { data, paging: resPaging } = await getMlModels(
        decodedServiceFQN,
        commonTableFields,
        paging,
        include
      );
      setData(data);
      handlePagingChange(resPaging);
    },
    [decodedServiceFQN, include]
  );

  const fetchContainers = useCallback(
    async (paging?: PagingWithoutTotal & NameSortParams) => {
      const response = await getContainers({
        service: decodedServiceFQN,
        fields: commonTableFields,
        paging,
        root: true,
        include,
      });

      setData(response.data);
      handlePagingChange(response.paging);
    },
    [decodedServiceFQN, include]
  );

  const fetchSearchIndexes = useCallback(
    async (paging?: PagingWithoutTotal & NameSortParams) => {
      const response = await getSearchIndexes({
        service: decodedServiceFQN,
        fields: commonTableFields,
        paging,
        root: true,
        include,
      });

      setData(response.data);
      handlePagingChange(response.paging);
    },
    [decodedServiceFQN, include]
  );
  const fetchCollections = useCallback(
    async (paging?: PagingWithoutTotal & NameSortParams) => {
      const response = await getApiCollections({
        service: decodedServiceFQN,
        fields: commonTableFields,
        paging,
        include,
      });

      setData(response.data);
      handlePagingChange(response.paging);
    },
    [decodedServiceFQN, include]
  );
  const fetchDirectories = useCallback(
    async (paging?: PagingWithoutTotal & NameSortParams) => {
      const response = await getDriveAssets<Directory>(EntityType.DIRECTORY, {
        service: decodedServiceFQN,
        fields: commonTableFields,
        root: true,
        paging,
        include,
      });

      setData(response.data);
      handlePagingChange(response.paging);
    },
    [decodedServiceFQN, include]
  );
  const fetchFiles = useCallback(
    async (paging?: PagingWithoutTotal & NameSortParams) => {
      try {
        setIsFilesLoading(true);
        const response = await getDriveAssets<File>(EntityType.FILE, {
          service: decodedServiceFQN,
          fields: commonTableFields,
          root: true,
          paging,
          include,
        });

        setFiles(response.data);
        handleFilesPagingChange(response.paging);
      } catch (error) {
        showErrorToast(error as AxiosError);
      } finally {
        setIsFilesLoading(false);
      }
    },
    [decodedServiceFQN, include]
  );
  const fetchSpreadsheets = useCallback(
    async (paging?: PagingWithoutTotal & NameSortParams) => {
      try {
        setIsSpreadsheetsLoading(true);
        const response = await getDriveAssets<Spreadsheet>(
          EntityType.SPREADSHEET,
          {
            service: decodedServiceFQN,
            fields: commonTableFields,
            root: true,
            paging,
            include,
          }
        );

        setSpreadsheets(response.data);
        handleSpreadsheetsPagingChange(response.paging);
      } catch (error) {
        showErrorToast(error as AxiosError);
      } finally {
        setIsSpreadsheetsLoading(false);
      }
    },
    [decodedServiceFQN, include]
  );

  const getOtherDetails = useCallback(
    async (paging?: PagingWithoutTotal) => {
      try {
        setIsServiceLoading(true);
        const pagingParams = {
          ...paging,
          limit: pageSize,
          ...getNameSortParams(nameSort),
        };
        switch (serviceCategory) {
          case ServiceCategory.DATABASE_SERVICES: {
            await fetchDatabases(pagingParams);

            break;
          }
          case ServiceCategory.MESSAGING_SERVICES: {
            await fetchTopics(pagingParams);

            break;
          }
          case ServiceCategory.DASHBOARD_SERVICES: {
            await fetchDashboards(pagingParams);

            break;
          }
          case ServiceCategory.PIPELINE_SERVICES: {
            await fetchPipeLines(pagingParams);

            break;
          }
          case ServiceCategory.ML_MODEL_SERVICES: {
            await fetchMlModal(pagingParams);

            break;
          }
          case ServiceCategory.STORAGE_SERVICES: {
            await fetchContainers(pagingParams);

            break;
          }
          case ServiceCategory.SEARCH_SERVICES: {
            await fetchSearchIndexes(pagingParams);

            break;
          }
          case ServiceCategory.API_SERVICES: {
            await fetchCollections(pagingParams);

            break;
          }
          case ServiceCategory.DRIVE_SERVICES: {
            await fetchDirectories(pagingParams);

            break;
          }
          default:
            break;
        }
      } catch {
        setData([]);
        handlePagingChange(pagingObject);
      } finally {
        setIsServiceLoading(false);
      }
    },
    [
      tab,
      serviceCategory,
      fetchDatabases,
      fetchTopics,
      fetchDashboards,
      fetchPipeLines,
      fetchMlModal,
      fetchContainers,
      fetchSearchIndexes,
      fetchCollections,
      fetchDirectories,
      pageSize,
      nameSort,
    ]
  );

  const fetchServiceDetails = useCallback(async () => {
    try {
      setIsLoading(true);
      const response = await getServiceByFQN(
        serviceCategory,
        decodedServiceFQN,
        {
          fields: `${TabSpecificField.OWNERS},${TabSpecificField.TAGS},${
            TabSpecificField.FOLLOWERS
          },${isMetadataService ? '' : TabSpecificField.DATA_PRODUCTS},${
            isMetadataService ? '' : TabSpecificField.DOMAINS
          }`,
          include: Include.All,
        }
      );
      setServiceDetails(response);
      setIsForbidden(false);
      setConnectionDetails(response.connection?.config as DashboardConnection);
      // show deleted child entities if service is deleted
      setFilters({ showDeletedTables: response.deleted ?? false });
    } catch (error) {
      // 403 renders the permission placeholder in place, e.g. another domain's service
      setIsForbidden(
        (error as AxiosError)?.response?.status === ClientErrors.FORBIDDEN
      );
    } finally {
      setIsLoading(false);
    }
  }, [serviceCategory, decodedServiceFQN, isMetadataService]);

  const followService = useCallback(async () => {
    try {
      const res = await addServiceFollower(
        serviceId,
        USERId ?? '',
        serviceCategory
      );
      const { newValue } = res.changeDescription.fieldsAdded[0];
      setServiceDetails((prev) => {
        if (!prev) {
          return prev;
        }

        return {
          ...prev,
          followers: [...(prev.followers ?? []), ...newValue],
        };
      });
    } catch (error) {
      showErrorToast(
        error as AxiosError,
        t('server.entity-follow-error', {
          entity: getEntityName(serviceDetails),
        })
      );
    }
  }, [USERId, serviceId, serviceCategory]);
  const unFollowService = useCallback(async () => {
    try {
      const res = await removeServiceFollower(
        serviceId,
        USERId,
        serviceCategory
      );
      const { oldValue } = res.changeDescription.fieldsDeleted[0];
      setServiceDetails((pre) => {
        if (!pre) {
          return pre;
        }

        return {
          ...pre,
          followers: pre.followers?.filter(
            (follower) => follower.id !== oldValue[0].id
          ),
        };
      });
    } catch (error) {
      showErrorToast(
        error as AxiosError,
        t('server.entity-unfollow-error', {
          entity: getEntityName(serviceDetails),
        })
      );
    }
  }, [USERId, serviceId, serviceCategory]);
  const handleFollowClick = useCallback(async () => {
    isFollowing ? await unFollowService() : await followService();
  }, [isFollowing, unFollowService, followService]);
  const handleUpdateDisplayName = useCallback(
    async (data: EntityName) => {
      if (isEmpty(serviceDetails)) {
        return;
      }

      const updatedData: ServicesType = {
        ...serviceDetails,
        displayName: data.displayName,
      };
      const jsonPatch = compare(serviceDetails, updatedData);

      try {
        const response = await patchService(
          serviceCategory,
          serviceDetails.id,
          jsonPatch
        );
        setServiceDetails((pre) => ({
          ...pre,
          displayName: response.displayName,
        }));
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    },
    [serviceDetails, serviceCategory]
  );

  const handleUpdateServiceAttributes = useCallback(
    async (serviceAttributes: ServiceAttributes) => {
      if (isEmpty(serviceDetails)) {
        return;
      }

      const updatedData: ServicesType = {
        ...serviceDetails,
        serviceAttributes,
      };
      const jsonPatch = compare(serviceDetails, updatedData);

      try {
        const response = await patchService(
          serviceCategory,
          serviceDetails.id,
          jsonPatch
        );
        setServiceDetails((pre) => ({
          ...pre,
          serviceAttributes: response.serviceAttributes,
        }));
      } catch (error) {
        showErrorToast(error as AxiosError);

        // Rethrow so the card stays in edit mode and the user does not lose their input.
        throw error;
      }
    },
    [serviceDetails, serviceCategory]
  );

  const handleUpdateServiceStyle = useCallback(
    async (style: Style | null) => {
      if (isEmpty(serviceDetails)) {
        return;
      }

      const updatedData: Record<string, unknown> = {
        ...serviceDetails,
        style,
      };
      const jsonPatch = compare(serviceDetails, updatedData);

      try {
        const response = await patchService(
          serviceCategory,
          serviceDetails.id,
          jsonPatch
        );
        setServiceDetails(response);
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    },
    [serviceDetails, serviceCategory]
  );

  const handleDescriptionUpdate = useCallback(
    async (updatedHTML: string) => {
      if (
        serviceDetails.description !== updatedHTML &&
        !isEmpty(serviceDetails)
      ) {
        const updatedData: ServicesType = {
          ...serviceDetails,
          description: updatedHTML,
        };

        const jsonPatch = compare(serviceDetails, updatedData);

        try {
          const response = await patchService(
            serviceCategory,
            serviceDetails.id,
            jsonPatch
          );
          setServiceDetails(response);
        } catch (error) {
          showErrorToast(error as AxiosError);
        }
      }
    },
    [serviceDetails, serviceCategory]
  );

  const handleDataProductUpdate = useCallback(
    async (dataProducts: DataProduct[]) => {
      if (isEmpty(serviceDetails)) {
        return;
      }

      const updatedData = {
        ...serviceDetails,
        dataProducts: dataProducts.map((dataProduct) =>
          getEntityReferenceFromEntity(dataProduct, EntityType.DATA_PRODUCT)
        ),
      };

      const jsonPatch = compare(serviceDetails, updatedData);

      try {
        const response = await patchService(
          serviceCategory,
          serviceDetails.id,
          jsonPatch
        );
        setServiceDetails(response);
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    },
    [serviceDetails, serviceCategory]
  );

  const handleUpdateOwner = useCallback(
    async (owners: ServicesType['owners']) => {
      const updatedData = {
        ...serviceDetails,
        owners,
      } as ServicesUpdateRequest;

      const jsonPatch = compare(serviceDetails, updatedData);
      try {
        const res = await patchService(
          serviceCategory,
          serviceDetails?.id ?? '',
          jsonPatch
        );
        setServiceDetails(res);
      } catch (error) {
        showErrorToast(
          error as AxiosError,
          t('server.entity-updating-error', {
            entity: t('label.owner-lowercase-plural'),
          })
        );
      }
    },
    [serviceDetails, serviceCategory]
  );

  const saveUpdatedServiceData = useCallback(
    async (updatedData: ServicesType) => {
      try {
        let jsonPatch: Operation[] = [];
        if (serviceDetails) {
          jsonPatch = compare(serviceDetails, updatedData);
        }

        const response = await patchService(
          serviceCategory,
          serviceDetails.id ?? '',
          jsonPatch
        );

        setServiceDetails(response);
      } catch (err) {
        showErrorToast(err as AxiosError);
      }
    },
    [serviceDetails, serviceCategory]
  );

  const handleUpdateTier = useCallback(
    async (newTier?: Tag) => {
      const tierTag = updateTierTag(serviceDetails?.tags ?? [], newTier);
      const updatedServiceDetails = {
        ...serviceDetails,
        tags: tierTag,
      };

      return saveUpdatedServiceData(updatedServiceDetails);
    },
    [saveUpdatedServiceData, serviceDetails]
  );

  const afterDomainUpdateAction = useCallback((data: DataAssetWithDomains) => {
    const updatedData = data as ServicesType;

    setServiceDetails((data) => ({
      ...(updatedData ?? data),
      version: updatedData.version,
    }));
  }, []);

  const onPageChange = useCallback(
    ({ currentPage }: PagingHandlerParams) => {
      // Every list is read whole and paged on screen, so a page change sends no request.
      handleIngestionPageChange(currentPage);
    },
    [handleIngestionPageChange]
  );

  const onCollateAgentPageChange = useCallback(
    ({ cursorType, currentPage }: PagingHandlerParams) => {
      if (cursorType) {
        fetchCollateAgentsList({
          [cursorType]: collateAgentPaging[cursorType],
          limit: collateAgentPageSize,
        });

        handleCollateAgentPageChange(
          currentPage,
          {
            cursorType: cursorType,
            cursorValue: collateAgentPaging[cursorType],
          },
          collateAgentPageSize
        );
      }
    },
    [
      collateAgentPaging,
      collateAgentPageSize,
      handleCollateAgentPageChange,
      fetchCollateAgentsList,
    ]
  );

  const versionHandler = useCallback(() => {
    currentVersion &&
      navigate(
        getServiceVersionPath(
          serviceCategory,
          decodedServiceFQN,
          toString(currentVersion)
        )
      );
  }, [currentVersion, serviceCategory, decodedServiceFQN]);

  const entityType = useMemo(
    () => getEntityTypeFromServiceCategory(serviceCategory),
    [serviceCategory]
  );

  const onFilesPageChange = useCallback(
    ({ cursorType, currentPage }: PagingHandlerParams) => {
      if (fileSearchValue) {
        handleFilesPageChange(currentPage);
      } else if (cursorType) {
        handleFilesPageChange(
          currentPage,
          { cursorType, cursorValue: filesPaging[cursorType] },
          filesPageSize
        );
      }
    },
    [filesPaging, handleFilesPageChange, fileSearchValue, filesPageSize]
  );

  const onSpreadsheetsPageChange = useCallback(
    ({ cursorType, currentPage }: PagingHandlerParams) => {
      if (spreadSheetSearchValue) {
        handleSpreadsheetsPageChange(currentPage);
      } else if (cursorType) {
        handleSpreadsheetsPageChange(
          currentPage,
          { cursorType, cursorValue: spreadsheetsPaging[cursorType] },
          spreadsheetsPageSize
        );
      }
    },
    [
      spreadsheetsPaging,
      handleSpreadsheetsPageChange,
      spreadSheetSearchValue,
      spreadsheetsPageSize,
    ]
  );

  const handleToggleDelete = useCallback((version?: number) => {
    setServiceDetails((prev) => {
      if (!prev) {
        return prev;
      }

      return {
        ...prev,
        deleted: !prev?.deleted,
        ...(version ? { version } : {}),
      };
    });

    // toggle showDeleted to show the deleted child entities
    handleShowDeleted(!showDeleted);
  }, []);

  const afterDeleteAction = useCallback(
    (isSoftDelete?: boolean) => {
      if (!isSoftDelete) {
        navigate(
          connectionsRouterClassBase.getSettingsServicesPath(serviceCategory)
        );
      }
    },
    [serviceCategory, serviceDetails.fullyQualifiedName]
  );

  const handleRestoreService = useCallback(async () => {
    try {
      const { version: newVersion } = await restoreService(
        serviceCategory,
        serviceDetails.id
      );
      showSuccessToast(
        t('message.restore-entities-success', {
          entity: t('label.service'),
        })
      );
      handleToggleDelete(newVersion);

      return true;
    } catch (error) {
      showErrorToast(
        error as AxiosError,
        t('message.restore-entities-error', {
          entity: t('label.service'),
        })
      );

      return false;
    }
  }, [serviceCategory, serviceDetails, handleToggleDelete]);

  const [isExtraInfoLoaded, setIsExtraInfoLoaded] = useState(false);

  // Wait for the extra info, or a test started meanwhile goes out without the service's runner.
  const isTestingDisabled = useMemo(() => {
    const isOpenMetadataService =
      isMetadataService && decodedServiceFQN === OPEN_METADATA;

    return (
      !isExtraInfoLoaded ||
      !flags.canEditAll ||
      isOpenMetadataService ||
      isUndefined(connectionDetails)
    );
  }, [
    isExtraInfoLoaded,
    flags.canEditAll,
    serviceCategory,
    decodedServiceFQN,
    connectionDetails,
    isMetadataService,
  ]);

  const { disableRunAgentsButton, disableRunAgentsButtonMessage } =
    useMemo(() => {
      let disableRunAgentsButton = false;
      let disableRunAgentsButtonMessage: string | undefined;

      if (isWorkflowStatusLoading) {
        disableRunAgentsButton = true;
      }

      if (
        workflowStatesData?.mainInstanceState.status === WorkflowStatus.Running
      ) {
        disableRunAgentsButton = true;
        disableRunAgentsButtonMessage = t('message.auto-pilot-already-running');
      }

      return {
        disableRunAgentsButton,
        disableRunAgentsButtonMessage,
      };
    }, [isWorkflowStatusLoading, workflowStatesData?.mainInstanceState.status]);

  useEffect(() => {
    if (
      !searchValue &&
      isInitialPaginationLoadRef.current &&
      activeTab !== getCountLabel(serviceCategory).toLowerCase()
    ) {
      getOtherDetails({ limit: pageSize });
      isInitialPaginationLoadRef.current = false;
    }
  }, [searchValue, activeTab, serviceCategory, pageSize, getOtherDetails]);

  useEffect(() => {
    if (
      searchValue ||
      activeTab !== getCountLabel(serviceCategory).toLowerCase()
    ) {
      return;
    }
    const { cursorType, cursorValue } = pagingInfo?.pagingCursor ?? {};
    getOtherDetails({
      limit: pageSize,
      ...(cursorType && { [cursorType]: cursorValue }),
    });
    if (isInitialPaginationLoadRef.current) {
      isInitialPaginationLoadRef.current = false;
    }
  }, [
    showDeleted,
    deleted,
    pageSize,
    searchValue,
    nameSort,
    pagingInfo?.pagingCursor,
    activeTab,
    serviceCategory,
  ]);

  useEffect(() => {
    const loadInitialFiles = () => {
      if (!isEmpty(fileSearchValue)) {
        return;
      }
      const { cursorType: fileCursorType, cursorValue: fileCursorValue } =
        filesPagingInfo?.pagingCursor ?? {};
      fetchFiles({
        limit: filesPageSize,
        ...(fileCursorType &&
          activeTab === EntityTabs.FILES && {
            [fileCursorType]: fileCursorValue,
          }),
        ...getNameSortParams(fileSort),
      });
    };

    const loadInitialSpreadsheets = () => {
      if (!isEmpty(spreadSheetSearchValue)) {
        return;
      }
      const {
        cursorType: spreadSheetCursorType,
        cursorValue: spreadSheetCursorValue,
      } = spreadsheetsPagingInfo?.pagingCursor ?? {};
      fetchSpreadsheets({
        limit: spreadsheetsPageSize,
        ...(spreadSheetCursorType &&
          activeTab === EntityTabs.SPREADSHEETS && {
            [spreadSheetCursorType]: spreadSheetCursorValue,
          }),
        ...getNameSortParams(spreadsheetSort),
      });
    };

    if (serviceCategory === ServiceCategory.DASHBOARD_SERVICES) {
      fetchDashboardsDataModel({ limit: 0 });
    }

    if (
      serviceCategory === ServiceCategory.DRIVE_SERVICES &&
      isInitialLoadRef.current
    ) {
      loadInitialFiles();
      loadInitialSpreadsheets();
      isInitialLoadRef.current = false;
    }
  }, [
    serviceCategory,
    spreadsheetsPagingInfo?.pagingCursor,
    filesPagingInfo?.pagingCursor,
    activeTab,
    filesPageSize,
    spreadsheetsPageSize,
    fetchFiles,
    fetchSpreadsheets,
  ]);

  useEffect(() => {
    if (
      serviceCategory === ServiceCategory.DRIVE_SERVICES &&
      !isInitialLoadRef.current &&
      isEmpty(fileSearchValue) &&
      activeTab === EntityTabs.FILES
    ) {
      const { cursorType: fileCursorType, cursorValue: fileCursorValue } =
        filesPagingInfo?.pagingCursor ?? {};
      fetchFiles({
        limit: filesPageSize,
        ...(fileCursorType && { [fileCursorType]: fileCursorValue }),
        ...getNameSortParams(fileSort),
      });
    }
  }, [
    filesPagingInfo?.pagingCursor,
    filesPageSize,
    fileSearchValue,
    fileSort,
    activeTab,
    serviceCategory,
    fetchFiles,
  ]);

  useEffect(() => {
    if (
      serviceCategory === ServiceCategory.DRIVE_SERVICES &&
      !isInitialLoadRef.current &&
      isEmpty(spreadSheetSearchValue) &&
      activeTab === EntityTabs.SPREADSHEETS
    ) {
      const {
        cursorType: spreadSheetCursorType,
        cursorValue: spreadSheetCursorValue,
      } = spreadsheetsPagingInfo?.pagingCursor ?? {};
      fetchSpreadsheets({
        limit: spreadsheetsPageSize,
        ...(spreadSheetCursorType && {
          [spreadSheetCursorType]: spreadSheetCursorValue,
        }),
        ...getNameSortParams(spreadsheetSort),
      });
    }
  }, [
    spreadsheetsPagingInfo?.pagingCursor,
    spreadsheetsPageSize,
    spreadSheetSearchValue,
    spreadsheetSort,
    activeTab,
    serviceCategory,
    fetchSpreadsheets,
  ]);

  useEffect(() => {
    if (flags.hasViewAccess) {
      fetchServiceDetails();
    }
  }, [decodedServiceFQN, serviceCategory, flags.hasViewAccess]);

  useEffect(() => {
    if (!isOpenMetadataService) {
      fetchServicePermission();
    }
  }, [decodedServiceFQN, serviceCategory]);

  // Deliberately not gated on the airflow status: pipelines are OpenMetadata entities, so the list
  // and its run history are readable whether or not the pipeline service answers. Only the actions
  // on them need that status — see `useAgentActionAvailability`.
  useEffect(() => {
    if (!isOpenMetadataService) {
      isEmpty(searchText) && isEmpty(statusFilter) && isEmpty(typeFilter)
        ? getAllIngestionWorkflows()
        : searchPipelines(searchText);
    }
    // Not keyed on the page size: the whole list, or every match of a search, is read and paged on
    // screen, so a new page size only re-cuts the cards already loaded.
  }, [searchText, statusFilter, typeFilter]);

  useEffect(() => {
    if (isCollateAIWidgetSupported) {
      fetchCollateAgentsList({
        limit: collateAgentPagingCursor?.pageSize ?? collateAgentPageSize,
      });
    } else {
      // The widget is not rendered for this service category, so nothing will fetch —
      // release the seeded loading flag.
      setIsCollateAgentLoading(false);
    }
    // Not keyed on the page size either: both pagers share the URL `pageSize`, and the automations
    // are read whole, so a Metadata page-size change must not re-read them.
  }, [isCollateAIWidgetSupported]);

  useEffect(() => {
    fetchWorkflowInstanceStates();
  }, [serviceDetails.fullyQualifiedName]);

  const agentCounts = useMemo(() => {
    return {
      [ServiceAgentSubTabs.COLLATE_AI]: collateAgentPaging.total,
      [ServiceAgentSubTabs.METADATA]: ingestionPaging.total + discoveredCount,
    };
  }, [collateAgentPaging, ingestionPaging, discoveredCount]);

  const refreshAgentsList = useCallback(
    async (agentListType: ServiceAgentSubTabs) => {
      if (agentListType === ServiceAgentSubTabs.COLLATE_AI) {
        await fetchCollateAgentsList({
          limit: collateAgentPagingCursor?.pageSize ?? collateAgentPageSize,
        });
      } else if (isEmpty(searchText)) {
        await getAllIngestionWorkflows();
      } else {
        // Refresh means "re-read what I am looking at", so a live search is re-run rather than
        // discarded. Clearing it instead would both wipe the user's filter and cost two requests,
        // since the effect keyed on `searchText` fetches as well.
        await searchPipelines(searchText);
      }
    },
    [
      collateAgentPagingCursor,
      collateAgentPageSize,
      getAllIngestionWorkflows,
      searchPipelines,
      searchText,
    ]
  );

  const ingestionTab = useMemo(
    () => (
      <Ingestion
        agentCounts={agentCounts}
        agents={metadataAgents}
        airflowInformation={airflowInformation}
        collateAgentPagingInfo={collateAgentPagingInfo}
        collateAgentsList={collateAgentsList}
        handleIngestionListUpdate={handleIngestionListUpdate}
        handleSearchChange={handleSearchChange}
        handleStatusFilterChange={handleStatusFilterChange}
        handleTypeFilterChange={handleTypeFilterChange}
        ingestionPagingInfo={ingestionPagingInfo}
        ingestionPipelineList={ingestionPipelines}
        isCollateAgentLoading={isCollateAgentLoading}
        isLoading={isIngestionPipelineLoading}
        refreshAgentsList={refreshAgentsList}
        searchText={searchText}
        serviceDetails={serviceDetails}
        statusFilter={statusFilter}
        typeFilter={typeFilter}
        workflowStartAt={workflowStatesData?.mainInstanceState.startedAt}
        onCollateAgentPageChange={onCollateAgentPageChange}
        onIngestionWorkflowsUpdate={getAllIngestionWorkflows}
        onPageChange={onPageChange}
      />
    ),
    [
      airflowInformation,
      isIngestionPipelineLoading,
      serviceDetails,
      ingestionPipelines,
      metadataAgents,
      ingestionPaging,
      getAllIngestionWorkflows,
      handleIngestionListUpdate,
      searchText,
      handleSearchChange,
      onPageChange,
      ingestionPagingInfo,
      collateAgentsList,
      isCollateAgentLoading,
      collateAgentPagingInfo,
      onCollateAgentPageChange,
      agentCounts,
      refreshAgentsList,
      handleStatusFilterChange,
      handleTypeFilterChange,
      statusFilter,
      typeFilter,
      workflowStatesData?.mainInstanceState.startedAt,
    ]
  );

  // Resolved only after getExtraInfo() has loaded what it reads (e.g. the service's ingestion runner).
  const extraInfoData = useMemo(() => {
    return isExtraInfoLoaded
      ? serviceUtilClassBase.getServiceExtraInfo(serviceDetails)
      : null;
  }, [serviceDetails, isExtraInfoLoaded]);

  const testConnectionTab = useMemo(() => {
    // Connection configuration and service attributes are separate cards, so the tab is a plain stack.
    return (
      <div className="connection-tab-content tw:flex tw:flex-col tw:gap-4">
        <AirflowMessageBanner />

        <ServiceSectionCard
          actions={
            <>
              <Tooltip
                arrow
                title={
                  flags.canEditAll
                    ? t('label.edit-entity', {
                        entity: t('label.connection'),
                      })
                    : t('message.no-permission-for-action')
                }>
                <Button
                  color="secondary"
                  data-testid="edit-connection-button"
                  isDisabled={!flags.canEditAll}
                  size="sm"
                  onPress={goToEditConnection}>
                  {t('label.edit-entity', {
                    entity: t('label.connection'),
                  })}
                </Button>
              </Tooltip>
              {allowTestConn && (
                <TestConnection
                  connectionType={serviceDetails?.serviceType ?? ''}
                  extraInfo={extraInfoData?.name}
                  getData={() => connectionDetails}
                  hostIp={hostIp}
                  isTestingDisabled={isTestingDisabled}
                  serviceCategory={serviceCategory as ServiceCategory}
                  serviceName={serviceDetails?.name}
                  // validation is not required as we have all the data available and not in edit mode
                  shouldValidateForm={false}
                  showDetails={false}
                />
              )}
            </>
          }
          description={t('message.connection-configuration-description')}
          testId="connection-details-card"
          title={t('label.connection-details')}>
          <ServiceConnectionDetails
            connectionDetails={connectionDetails ?? {}}
            extraInfo={extraInfoData}
            serviceCategory={serviceCategory}
            serviceFQN={serviceDetails?.serviceType || ''}
          />
        </ServiceSectionCard>

        <ServiceAttributesCard
          hasEditPermission={flags.canEditAll}
          serviceAttributes={serviceDetails?.serviceAttributes}
          onSave={handleUpdateServiceAttributes}
        />
      </div>
    );
  }, [
    flags.canEditAll,
    allowTestConn,
    goToEditConnection,
    serviceDetails,
    handleUpdateServiceAttributes,
    connectionDetails,
    isTestingDisabled,
    serviceCategory,
    statusFilter,
    typeFilter,
    extraInfoData,
    hostIp,
  ]);

  const tabs: DetailsTabItem[] = useMemo(() => {
    const tabs = [];
    const ownerIds = serviceDetails?.owners?.map((owner) => owner.id) ?? [];
    const userOwnsService = ownerIds.includes(currentUser?.id ?? '');
    const userInOwnerTeam = Boolean(
      currentUser?.teams?.some((team) => ownerIds.includes(team.id))
    );

    const showIngestionTab = userInOwnerTeam || userOwnsService || isAdminUser;

    // Create extension context for plugins
    const extensionContext: PluginEntityDetailsContext = {
      serviceCategory: serviceCategory as ServiceCategory,
      serviceDetails,
    };

    if (!isMetadataService && !isSecurityService) {
      tabs.push(
        {
          name: t('label.insight-plural'),
          key: EntityTabs.INSIGHTS,
          children: (
            <ServiceInsightsTab
              collateAIagentsList={collateAgentsList}
              ingestionPipelines={ingestionPipelines}
              isCollateAIagentsLoading={isCollateAgentLoading}
              isIngestionPipelineLoading={isIngestionPipelineLoading}
              serviceDetails={serviceDetails}
              workflowStatesData={workflowStatesData}
            />
          ),
        },
        {
          name: getCountLabel(serviceCategory),
          key: getCountLabel(serviceCategory).toLowerCase(),
          count: paging.total,
          children: (
            <ServiceMainTabContent
              currentPage={currentPage}
              data={data}
              isServiceLoading={isServiceLoading}
              paging={paging}
              pagingInfo={pagingInfo}
              saveUpdatedServiceData={saveUpdatedServiceData}
              serviceDetails={serviceDetails}
              serviceName={serviceCategory}
              servicePermission={servicePermission}
              setFilters={setFilters}
              setIsServiceLoading={setIsServiceLoading}
              showDeleted={showDeleted}
              onDataProductUpdate={handleDataProductUpdate}
              onDescriptionUpdate={handleDescriptionUpdate}
              onShowDeletedChange={handleShowDeleted}
            />
          ),
        }
      );
    }

    if (serviceCategory === ServiceCategory.DASHBOARD_SERVICES) {
      tabs.push({
        name: t('label.data-model-plural'),
        key: EntityTabs.DATA_Model,
        count: dataModelPaging.total,
        children: (
          <DataModelTable
            handleShowDeleted={handleShowDeleted}
            showDeleted={showDeleted}
          />
        ),
      });
    }

    if (serviceCategory === ServiceCategory.DRIVE_SERVICES) {
      tabs.push(
        {
          name: t('label.file-plural'),
          key: EntityTabs.FILES,
          count: filesPaging.total,
          children: (
            <FilesTable
              files={files}
              handlePageChange={onFilesPageChange}
              handleShowDeleted={handleShowDeleted}
              isLoading={isFilesLoading}
              paging={filesPagingInfo}
              serviceFqn={decodedServiceFQN}
              setFiles={setFiles}
              setIsLoading={setIsFilesLoading}
              showDeleted={showDeleted}
            />
          ),
        },
        {
          name: t('label.spreadsheet-plural'),
          key: EntityTabs.SPREADSHEETS,
          count: spreadsheetsPaging.total,
          children: (
            <SpreadsheetsTable
              handlePageChange={onSpreadsheetsPageChange}
              handleShowDeleted={handleShowDeleted}
              isLoading={isSpreadsheetsLoading}
              paging={spreadsheetsPagingInfo}
              serviceFqn={decodedServiceFQN}
              setIsLoading={setIsSpreadsheetsLoading}
              setSpreadsheets={setSpreadsheets}
              showDeleted={showDeleted}
              spreadsheets={spreadsheets}
            />
          ),
        }
      );
    }

    if (!isSecurityService) {
      tabs.push({
        name: t('label.agent-plural'),
        key: EntityTabs.AGENTS,
        isHidden: !showIngestionTab,
        count:
          ingestionPaging.total + collateAgentPaging.total + discoveredCount,
        children: ingestionTab,
      });
    }

    tabs.push({
      name: t('label.connection'),
      isHidden: !flags.canEditAll,
      key: EntityTabs.CONNECTION,
      children: testConnectionTab,
    });

    // Get plugin-contributed tabs
    const pluginTabs = extensionRegistry
      .getContributions<TabContribution>(EXTENSION_POINTS.SERVICE_DETAILS_TABS)
      .filter((tab) => {
        // Apply condition if provided
        if (tab.condition) {
          return tab.condition(extensionContext);
        }

        return !tab.isHidden;
      })
      .map((tab) => ({
        key: tab.key,
        name: tab.label,
        count: tab.count,
        children: <tab.component {...extensionContext} />,
        isHidden: false, // Already filtered above
      }));

    // Merge core tabs and plugin tabs
    const allTabs = [...tabs, ...pluginTabs];

    return allTabs
      .filter((tab) => !tab.isHidden)
      .map((tab) => ({
        label: (
          <TabsLabel
            count={tab.count}
            id={tab.key}
            isActive={activeTab === tab.key}
            name={tab.name}
          />
        ),
        key: tab.key,
        children: tab.children,
      }));
  }, [
    currentUser,
    currentPage,
    serviceDetails,
    isAdminUser,
    serviceCategory,
    paging,
    servicePermission,
    flags.canEditAll,
    handleDescriptionUpdate,
    showDeleted,
    handleShowDeleted,
    data,
    isServiceLoading,
    getOtherDetails,
    saveUpdatedServiceData,
    dataModelPaging,
    ingestionPaging,
    collateAgentPaging,
    discoveredCount,
    ingestionTab,
    testConnectionTab,
    activeTab,
    isMetadataService,
    workflowStatesData,
    collateAgentsList,
    isSecurityService,
    ingestionPipelines,
    isIngestionPipelineLoading,
    isCollateAgentLoading,
    handleDataProductUpdate,
    filesPaging,
    spreadsheetsPaging,
    filesPagingInfo,
    spreadsheetsPagingInfo,
    files,
    spreadsheets,
    onFilesPageChange,
    onSpreadsheetsPageChange,
    isFilesLoading,
    isSpreadsheetsLoading,
    extensionRegistry,
    decodedServiceFQN,
    isOpenMetadataService,
  ]);
  const afterAutoPilotAppTrigger = useCallback(() => {
    fetchWorkflowInstanceStates();
  }, [serviceDetails.fullyQualifiedName, fetchWorkflowInstanceStates]);

  useEffect(() => {
    serviceUtilClassBase
      .getExtraInfo()
      .finally(() => setIsExtraInfoLoaded(true));
  }, []);

  const isCustomService = useMemo(
    () => CUSTOM_SERVICE_TYPES.has(toString(serviceDetails.serviceType)),
    [serviceDetails.serviceType]
  );

  const renderedActiveTab = getRenderedActiveTab(tabs, activeTab);
  // Keeps drafts in visited tabs, e.g. unsaved service attributes on the connection tab.
  const visitedTabs = useVisitedTabs(renderedActiveTab);

  if (isLoading) {
    return <EntityDetailsPageSkeleton />;
  }

  if (!flags.hasViewAccess || isForbidden) {
    return (
      <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
        <PermissionPlaceholder
          data-testid="permission-error-placeholder"
          permissionValue={t('label.view-entity', {
            // A 403 keeps the previous service's details, so name the one requested.
            entity: `${
              isForbidden ? decodedServiceFQN : getEntityName(serviceDetails)
            } ${t('label.service')}`,
          })}
        />
      </div>
    );
  }

  return (
    <PageLayoutV1
      className="service-details-page"
      pageTitle={getEntityName(serviceDetails)}>
      {isEmpty(serviceDetails) ? (
        <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
          <NoDataPlaceholder
            data-testid="no-data-placeholder"
            title={getEntityMissingError(
              serviceCategory as string,
              decodedServiceFQN
            )}
          />
        </div>
      ) : (
        <Box data-testid="service-page" direction="col" gap={3}>
          <div>
            <DataAssetsHeader
              isRecursiveDelete
              afterDeleteAction={afterDeleteAction}
              afterEntityUpdateAction={afterDomainUpdateAction}
              afterTriggerAction={afterAutoPilotAppTrigger}
              dataAsset={serviceDetails}
              disableRunAgentsButton={disableRunAgentsButton}
              disableRunAgentsButtonMessage={disableRunAgentsButtonMessage}
              entityType={entityType}
              extraDropdownContent={extraDropdownContent}
              isAutoPilotWorkflowStatusLoading={isWorkflowStatusLoading}
              permissions={servicePermission}
              showDomain={!isMetadataService}
              onDisplayNameUpdate={handleUpdateDisplayName}
              // The metadata service index is in no alias the Following tab
              // searches, so a followed one could never show there.
              onFollowClick={isMetadataService ? undefined : handleFollowClick}
              onOwnerUpdate={handleUpdateOwner}
              onRestoreDataAsset={handleRestoreService}
              onStyleUpdate={
                isCustomService ? handleUpdateServiceStyle : undefined
              }
              onTierUpdate={handleUpdateTier}
              onVersionClick={versionHandler}
            />
          </div>

          <Tabs
            className="tw:gap-3"
            data-testid="tabs"
            selectedKey={renderedActiveTab}
            onSelectionChange={(key) => activeTabHandler(String(key))}>
            <Tabs.List size="sm" type="underline" variant="card">
              {tabs.map(({ key, label }) => (
                <Tabs.Item id={key} key={key}>
                  {label}
                </Tabs.Item>
              ))}
            </Tabs.List>
            {tabs.map(({ key, children }) => (
              <Tabs.Panel
                className="tw:data-inert:hidden"
                id={key}
                key={key}
                shouldForceMount={visitedTabs.has(key)}>
                {children}
              </Tabs.Panel>
            ))}
          </Tabs>
        </Box>
      )}
    </PageLayoutV1>
  );
};

export default ServiceDetailsPage;
