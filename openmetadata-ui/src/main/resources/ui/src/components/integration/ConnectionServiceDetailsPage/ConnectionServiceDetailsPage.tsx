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
  Badge,
  Box,
  Button,
  Dropdown,
  FeaturedIcon,
  PageLayout,
  Tabs,
  Typography,
} from '@openmetadata/ui-core-components';
import { Loading01, Settings01 } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { compare } from 'fast-json-patch';
import { toString } from 'lodash';
import { PagingWithoutTotal } from 'Models';
import React, {
  FC,
  lazy,
  ReactNode,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate, useParams } from 'react-router-dom';
import {
  INITIAL_PAGING_VALUE,
  INITIAL_TABLE_FILTERS,
  pagingObject,
} from '../../../constants/constants';
import { ExportTypes } from '../../../constants/Export.constants';
import { usePermissionProvider } from '../../../context/PermissionProvider/PermissionProvider';
import { OperationPermission } from '../../../context/PermissionProvider/PermissionProvider.interface';
import {
  EntityTabs,
  EntityType,
  TabSpecificField,
} from '../../../enums/entity.enum';
import {
  ServiceAgentSubTabs,
  ServiceCategory,
} from '../../../enums/service.enum';
import { Tag } from '../../../generated/entity/classification/tag';
import { DataProduct } from '../../../generated/entity/domains/dataProduct';
import { EntityReference } from '../../../generated/entity/type';
import { Include } from '../../../generated/type/include';
import { LabelType, State, TagSource } from '../../../generated/type/tagLabel';
import { useAuth } from '../../../hooks/authHooks';
import { useAsyncRestore } from '../../../hooks/entity/useAsyncRestore';
import { usePaging } from '../../../hooks/paging/usePaging';
import { useActiveAnnouncements } from '../../../hooks/useActiveAnnouncements';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { useTableFilters } from '../../../hooks/useTableFilters';
import { ServicePageData } from '../../../interface/platform/service.interface';
import { ConfigData, ServicesType } from '../../../interface/service.interface';
import {
  exportDatabaseServiceDetailsInCSV,
  getServiceByFQN,
  patchService,
  restoreService,
} from '../../../rest/serviceAPI';
import connectionsRouterClassBase from '../../../utils/ConnectionsRouterClassBase';
import { commonTableFields } from '../../../utils/DatasetDetailsUtils';
import { getServiceLogo } from '../../../utils/EntityDisplayUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { getEntityImportPath } from '../../../utils/EntityPureUtils';
import {
  ActionContribution,
  AiAgentsWidgetContribution,
  EXTENSION_POINTS,
  PluginEntityDetailsContext,
  SlotContribution,
  TabContribution,
} from '../../../utils/ExtensionPointTypes';
import { getDerivedPermissionFlags } from '../../../utils/PermissionDerivation';
import { DEFAULT_ENTITY_PERMISSION } from '../../../utils/PermissionsUtils';
import { getServiceVersionPath } from '../../../utils/RouterUtils';
import {
  getCountLabel,
  getEntityTypeFromServiceCategory,
  getResourceEntityFromServiceCategory,
  shouldTestConnection,
} from '../../../utils/ServicePureUtils';
import serviceUtilClassBase from '../../../utils/ServiceUtilClassBase';
import { showErrorToast } from '../../../utils/ToastUtils';
import withSuspenseFallback, {
  TAB_CONTENT_FALLBACK,
} from '../../AppRouter/withSuspenseFallback';
import AnnouncementsWidgetV3Body from '../../common/AnnouncementsWidget/AnnouncementsWidgetV3Body.component';
import DeleteEntityModal from '../../common/DeleteWidget/DeleteEntityModal';
import AnnouncementDrawer from '../../common/EntityPageInfos/AnnouncementDrawer/AnnouncementDrawer';
import HeaderBreadcrumb from '../../common/HeaderBreadcrumb/HeaderBreadcrumb.component';
import { HeaderVersionButton } from '../../common/HeaderVersionButton/HeaderVersionButton.component';
import Loader from '../../common/Loader/Loader';
import TestConnection from '../../common/TestConnection/TestConnection.lazy';
import DataModelTable from '../../Dashboard/DataModel/DataModels/DataModelsTable.lazy';
import { useEntityExportModalProvider } from '../../Entity/EntityExportModalProvider/EntityExportModalProvider.component';
import EntityNameModal from '../../Modals/EntityNameModal/EntityNameModal.component';
import { EntityName } from '../../Modals/EntityNameModal/EntityNameModal.interface';
import { useApplicationsProvider } from '../../Settings/Applications/ApplicationsProvider/ApplicationsProvider';
import ServiceConnectionDetails from '../../Settings/Services/ServiceConnectionDetails/ServiceConnectionDetails.component';
import { useSlotInset } from '../hooks/useSlotInset';
import {
  getConnectionsRootBreadcrumb,
  getServiceCategoryBreadcrumb,
  getServiceListPath,
} from './connectionsBreadcrumb.utils';
import {
  fetchServiceChildren,
  getSecondaryAssetTabs,
} from './connectionServiceChildren.utils';
import DataAssetHeaderDetailsRow from './DataAssetHeaderDetailsRow/DataAssetHeaderDetailsRow';
import DataAssetsTab from './DataAssetsTab';
import ServiceAutoPilotButton from './ServiceAutoPilotButton';
import { ServiceFollowButton } from './ServiceFollowButton';
import { useServiceAgents } from './useServiceAgents';
import {
  DATA_ASSETS_TAB_KEY,
  useServiceAssetCounts,
} from './useServiceAssetCounts';

type StaticTabKey = typeof DATA_ASSETS_TAB_KEY | 'connection';
type TabKey = StaticTabKey | string;

// Tab bodies other than data assets load when opened. Services with data assets open on that
// eager tab. Metadata services have no data assets and open on Agents, so they show the tab
// loader for one chunk request; that is accepted because an eager Agents tab would put the
// ingestion workflow schemas and the log viewer back on every service page. Security services
// open on Connection, whose body is eager (only the test-connection button loads lazily). A
// plugin tab that sorts first renders the plugin's own component, which this file does not load.
const ServiceInsightsTab = withSuspenseFallback(
  lazy(() => import('../../ServiceInsights/ServiceInsightsTab')),
  TAB_CONTENT_FALLBACK
);

const ServiceAgentsTab = withSuspenseFallback(
  lazy(() => import('./ServiceAgentsTab')),
  TAB_CONTENT_FALLBACK
);

const ServiceFilesTab = withSuspenseFallback(
  lazy(() =>
    import('./ServiceDriveAssetTabs').then((module) => ({
      default: module.ServiceFilesTab,
    }))
  ),
  TAB_CONTENT_FALLBACK
);

const ServiceSpreadsheetsTab = withSuspenseFallback(
  lazy(() =>
    import('./ServiceDriveAssetTabs').then((module) => ({
      default: module.ServiceSpreadsheetsTab,
    }))
  ),
  TAB_CONTENT_FALLBACK
);

interface DetailsTab {
  key: TabKey;
  label: ReactNode;
  order: number;
  badge?: number;
  badgeComponent?: FC<PluginEntityDetailsContext>;
}

// OSS built-in tabs. A plugin (e.g. Collate's summary) contributes the rest via
// SERVICE_DETAILS_TABS with its own `order`; sorting the merged list ascending is what lets a
// contribution land before or after these without either side knowing about the other.
const DATA_ASSETS_TAB_ORDER = 20;
const INSIGHTS_TAB_ORDER = 30;
const AGENTS_TAB_ORDER = 40;
const CONNECTION_TAB_ORDER = 50;

// This page renders the Insights and Agents tabs and the AutoPilot trigger itself, so a plugin
// contribution still registered under the same key is dropped rather than shown twice.
const BUILT_IN_TAB_KEYS = new Set<string>([
  EntityTabs.INSIGHTS,
  EntityTabs.AGENTS,
]);
const AUTO_PILOT_ACTION_KEY = 'trigger-auto-pilot';

// A long service name ends in an ellipsis, with the full name on hover only when it is cut off.
const TITLE_ELLIPSIS = { tooltip: true } as const;

// As classic: these services have no child assets to list, so they get no data-assets tab.
const SERVICES_WITHOUT_DATA_ASSETS = new Set<ServiceCategory>([
  ServiceCategory.METADATA_SERVICES,
  ServiceCategory.SECURITY_SERVICES,
]);

const getActionButtonColor = (action: ActionContribution) => {
  if (action.danger) {
    return 'primary-destructive';
  }

  return action.type === 'primary' ? 'primary' : 'secondary';
};

const getTabItemClassName = ({
  isSelected,
  isHovered,
}: {
  isSelected: boolean;
  isHovered: boolean;
}): string => {
  const base = 'tw:py-2 tw:px-0 tw:text-sm tw:font-medium tw:transition-colors';

  if (isSelected) {
    return `${base} tw:border-fg-brand-primary tw:text-fg-brand-primary`;
  }

  const hover = isHovered ? 'tw:border-utility-gray-300 tw:text-secondary' : '';

  return `${base} tw:border-transparent tw:text-tertiary ${hover}`;
};

// This page mirrors the classic ServiceDetailsPage's breadth (tabs, actions, CRUD, export,
// permissions) in one component, so its branching is inherently high; splitting it would scatter
// tightly-coupled state without reducing real complexity.
// eslint-disable-next-line sonarjs/cyclomatic-complexity
const ConnectionServiceDetailsPage: React.FC = () => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { serviceCategory, fqn, tab } = useParams<{
    serviceCategory: string;
    fqn: string;
    tab?: string;
  }>();

  const decodedFqn = useMemo(() => decodeURIComponent(fqn ?? ''), [fqn]);

  const { getEntityPermissionByFqn, permissions } = usePermissionProvider();
  const { extensionRegistry } = useApplicationsProvider();
  const { isAdminUser } = useAuth();
  const { currentUser } = useApplicationStore();

  const [activeTab, setActiveTab] = useState<TabKey>(
    () => tab ?? DATA_ASSETS_TAB_KEY
  );

  const handleTabChange = useCallback(
    (tabKey: TabKey) => {
      setActiveTab(tabKey);
      navigate(
        `/connections/${encodeURIComponent(
          serviceCategory ?? ''
        )}/${encodeURIComponent(decodedFqn)}/${encodeURIComponent(tabKey)}`
      );
    },
    [navigate, serviceCategory, decodedFqn]
  );
  const [serviceDetails, setServiceDetails] = useState<ServicesType>(
    {} as ServicesType
  );
  const [isExtraInfoLoaded, setIsExtraInfoLoaded] = useState(false);

  useEffect(() => {
    serviceUtilClassBase
      .getExtraInfo()
      .finally(() => setIsExtraInfoLoaded(true));
  }, []);

  // Resolved only after getExtraInfo() has loaded what it reads (e.g. the service's ingestion runner).
  const extraInfoData = useMemo(() => {
    return isExtraInfoLoaded
      ? serviceUtilClassBase.getServiceExtraInfo(serviceDetails)
      : null;
  }, [serviceDetails, isExtraInfoLoaded]);
  const [servicePermission, setServicePermission] =
    useState<OperationPermission>(DEFAULT_ENTITY_PERMISSION);
  const [isServicePermissionLoading, setIsServicePermissionLoading] =
    useState<boolean>(true);
  const [data, setData] = useState<ServicePageData[]>([]);
  const [isLoading, setIsLoading] = useState(true);
  const [isServiceLoading, setIsServiceLoading] = useState<boolean>(false);

  const pagingInfo = usePaging();
  const { paging, pageSize, currentPage, handlePagingChange } = pagingInfo;

  // `schema` is the data-assets search box's URL param, owned by ServiceMainTabContent.
  const { filters: tableFilters, setFilters } = useTableFilters({
    ...INITIAL_TABLE_FILTERS,
    schema: undefined as string | undefined,
  });
  const { showDeletedTables, schema: searchValue } = tableFilters;

  // Only the latest request may write the service and its permission. The route can move to
  // another service without a remount, and a slower answer for the previous one would otherwise
  // land under the new URL, so edits would patch, and permissions gate, the wrong service.
  const latestServiceRequestRef = useRef(0);
  const latestPermissionRequestRef = useRef(0);

  const fetchServiceDetails = useCallback(async () => {
    if (!serviceCategory || !decodedFqn) {
      return;
    }
    const requestId = ++latestServiceRequestRef.current;
    const isLatest = () => requestId === latestServiceRequestRef.current;
    try {
      setIsLoading(true);
      const res = await getServiceByFQN(serviceCategory, decodedFqn, {
        fields:
          serviceCategory === 'metadataServices'
            ? 'owners,tags,followers,domains'
            : 'owners,tags,followers,domains,dataProducts',
        // Include.All so a soft-deleted service still resolves. The default is NonDeleted, which
        // 404s the moment a service is deleted — the page then shows only an error toast, even
        // though everything it renders (description, owners, tags) still exists. Classic
        // service details does the same.
        include: Include.All,
      });
      if (isLatest()) {
        setServiceDetails(res);
      }
    } catch (error) {
      if (isLatest()) {
        showErrorToast(error as AxiosError);
      }
    } finally {
      if (isLatest()) {
        setIsLoading(false);
      }
    }
  }, [serviceCategory, decodedFqn]);

  const fetchServicePermission = useCallback(async () => {
    if (!serviceCategory || !decodedFqn) {
      return;
    }
    const requestId = ++latestPermissionRequestRef.current;
    const isLatest = () => requestId === latestPermissionRequestRef.current;
    try {
      setIsServicePermissionLoading(true);
      const resource = getResourceEntityFromServiceCategory(serviceCategory);
      const perm = await getEntityPermissionByFqn(resource, decodedFqn);
      if (isLatest()) {
        setServicePermission(perm);
      }
    } catch {
      if (isLatest()) {
        setServicePermission(DEFAULT_ENTITY_PERMISSION);
      }
    } finally {
      if (isLatest()) {
        setIsServicePermissionLoading(false);
      }
    }
  }, [serviceCategory, decodedFqn, getEntityPermissionByFqn]);

  const contentScrollRef = useRef<HTMLDivElement>(null);

  // The AI plugin fills this region with its own composer/summary strip; OSS core has nothing of
  // its own to put here, so it renders only what is contributed and reserves no space when nothing
  // is (mirrors ConnectionsPage's CONNECTIONS_PAGE_FOOTER wiring).
  const { ref: footerRef, inset: footerInset } = useSlotInset();

  // Each tab is a different list; carrying the previous tab's scroll offset into it drops the
  // user part-way down a list they have not seen the top of.
  useEffect(() => {
    if (contentScrollRef.current) {
      // scrollTop rather than scrollTo: jumping is what a tab change wants, and scrollTo is not
      // implemented in jsdom so the tests could not cover this.
      contentScrollRef.current.scrollTop = 0;
    }
  }, [activeTab]);

  const { isRestoring, handleRestore: handleRestoreService } =
    useAsyncRestore<ServicesType>({
      entityLabel: t('label.service'),
      entityId: serviceDetails.id,
      restoreEntity: () =>
        restoreService(serviceCategory ?? '', serviceDetails.id, {
          async: true,
        }),
      fetchEntity: () =>
        getServiceByFQN(serviceCategory ?? '', decodedFqn, {
          include: Include.All,
        }),
      // Refetch rather than patching local state: restoring revives the service's children too,
      // and the tabs read those from their own requests.
      onRestored: () => fetchServiceDetails(),
    });

  const isServiceDeleted = useMemo(
    () => serviceDetails.deleted ?? false,
    [serviceDetails.deleted]
  );

  // A soft-deleted service's children are soft-deleted with it, so asking for live ones would
  // return nothing and the tab would read as empty rather than as deleted.
  const showDeleted = showDeletedTables || isServiceDeleted;
  const include = showDeleted ? Include.Deleted : Include.NonDeleted;
  // Keyed on the loaded service, so the counts wait for the Deleted setting it decides.
  const assetCounts = useServiceAssetCounts(
    serviceCategory as ServiceCategory,
    serviceDetails.fullyQualifiedName ?? '',
    include
  );

  const { handlePageChange } = pagingInfo;
  const handleShowDeletedChange = useCallback(
    (value: boolean) => {
      setFilters({ showDeletedTables: value ? 'true' : undefined });
      // A cursor from one list is meaningless in the other.
      handlePageChange(INITIAL_PAGING_VALUE, {
        cursorType: null,
        cursorValue: undefined,
      });
    },
    [setFilters, handlePageChange]
  );

  // Ungated derivation (no `deleted` arg): the manage-surface and edit reads below were all
  // unconditional in the migrated source, and restore must keep working on a soft-deleted
  // service — the only path back from soft-delete lives behind the same menu. Mirrors
  // DataAssetsHeader's `ungatedFlags`.
  const { canCreate, canEditAll, canViewAll, canEditDisplayName, canDelete } =
    useMemo(
      () => getDerivedPermissionFlags(servicePermission),
      [servicePermission]
    );

  // The header's domain / owner / tier edits, by contrast, are gated on `deleted` and read their
  // own field permissions — as classic's DataAssetsHeader does.
  const headerEditFlags = useMemo(
    () => getDerivedPermissionFlags(servicePermission, isServiceDeleted),
    [servicePermission, isServiceDeleted]
  );

  const categoryBreadcrumb = useMemo(
    () => getServiceCategoryBreadcrumb(t, serviceCategory),
    [t, serviceCategory]
  );

  // Usage is gated on ViewUsage, as in classic service details.
  const databaseFields = useMemo(
    () =>
      getDerivedPermissionFlags(permissions.database).canViewUsage
        ? `${commonTableFields},${TabSpecificField.USAGE_SUMMARY}`
        : commonTableFields,
    [permissions.database]
  );

  // Only the latest list request may write the table: a slower earlier one — the previous page,
  // the other side of the Deleted switch, a list a search has since replaced — would overwrite it.
  const latestListRequestRef = useRef(0);

  const getOtherDetails = useCallback(
    async (paging?: PagingWithoutTotal) => {
      const requestId = ++latestListRequestRef.current;
      const isLatest = () => requestId === latestListRequestRef.current;
      try {
        setIsServiceLoading(true);
        const res = await fetchServiceChildren(
          serviceCategory as ServiceCategory,
          {
            service: decodedFqn,
            fields:
              serviceCategory === ServiceCategory.DATABASE_SERVICES
                ? databaseFields
                : commonTableFields,
            paging: { ...paging, limit: pageSize },
            include,
          }
        );
        if (isLatest()) {
          setData(res?.data ?? []);
          handlePagingChange(res?.paging ?? pagingObject);
        }
      } catch {
        if (isLatest()) {
          setData([]);
          handlePagingChange(pagingObject);
        }
      } finally {
        if (isLatest()) {
          setIsServiceLoading(false);
        }
      }
    },
    [
      serviceCategory,
      decodedFqn,
      pageSize,
      handlePagingChange,
      include,
      databaseFields,
    ]
  );

  const onDescriptionUpdate = useCallback(
    async (updatedHTML: string) => {
      if (!serviceCategory || !serviceDetails.id) {
        return;
      }
      const updatedData = { ...serviceDetails, description: updatedHTML };
      const jsonPatch = compare(serviceDetails, updatedData);
      const res = await patchService(
        serviceCategory,
        serviceDetails.id,
        jsonPatch
      );
      setServiceDetails(res);
    },
    [serviceCategory, serviceDetails]
  );

  const saveUpdatedServiceData = useCallback(
    async (updatedData: ServicesType) => {
      if (!serviceCategory || !serviceDetails.id) {
        return;
      }
      const jsonPatch = compare(serviceDetails, updatedData);
      const res = await patchService(
        serviceCategory,
        serviceDetails.id,
        jsonPatch
      );
      setServiceDetails(res);
    },
    [serviceCategory, serviceDetails]
  );

  const onUpdateOwners = useCallback(
    async (owners?: EntityReference[]) => {
      await saveUpdatedServiceData({ ...serviceDetails, owners });
    },
    [saveUpdatedServiceData, serviceDetails]
  );

  const onUpdateDomain = useCallback(
    async (domain: EntityReference | EntityReference[] | undefined) => {
      const selectedDomains = domain ?? [];
      const domains = Array.isArray(selectedDomains)
        ? selectedDomains
        : [selectedDomains];
      await saveUpdatedServiceData({
        ...serviceDetails,
        domains: domains as unknown as typeof serviceDetails.domains,
      });
    },
    [saveUpdatedServiceData, serviceDetails]
  );

  const onUpdateTier = useCallback(
    async (tier?: Tag) => {
      const nonTierTags = (serviceDetails.tags ?? []).filter(
        (tag) => !tag.tagFQN?.startsWith('Tier.')
      );
      const updatedTags = tier
        ? [
            ...nonTierTags,
            {
              tagFQN: tier.fullyQualifiedName ?? '',
              source: TagSource.Classification,
              labelType: LabelType.Manual,
              state: State.Confirmed,
            },
          ]
        : nonTierTags;
      await saveUpdatedServiceData({ ...serviceDetails, tags: updatedTags });
    },
    [saveUpdatedServiceData, serviceDetails]
  );

  const onDataProductUpdate = useCallback(
    async (dataProducts: DataProduct[]) => {
      if (!serviceCategory || !serviceDetails.id) {
        return;
      }
      const updatedData = {
        ...serviceDetails,
        dataProducts: dataProducts.map((dp) => ({
          id: dp.id,
          type: 'dataProduct',
          name: dp.name,
          fullyQualifiedName: dp.fullyQualifiedName,
        })),
      };
      const jsonPatch = compare(serviceDetails, updatedData);
      const res = await patchService(
        serviceCategory,
        serviceDetails.id,
        jsonPatch
      );
      setServiceDetails(res);
    },
    [serviceCategory, serviceDetails]
  );

  const connectionDetails = useMemo(
    () =>
      (serviceDetails as unknown as { connection?: { config?: ConfigData } })
        ?.connection?.config,
    [serviceDetails]
  );

  const allowTestConn = useMemo(
    () => shouldTestConnection(serviceCategory ?? ''),
    [serviceCategory]
  );

  // Wait for the extra info, or a test started meanwhile goes out without the service's runner.
  const isTestingDisabled = useMemo(
    () => !isExtraInfoLoaded || !canEditAll || !connectionDetails,
    [isExtraInfoLoaded, canEditAll, connectionDetails]
  );

  const goToEditConnection = useCallback(() => {
    navigate(
      connectionsRouterClassBase.getEditConnectionPath(
        serviceCategory ?? '',
        decodedFqn ?? ''
      )
    );
  }, [serviceCategory, decodedFqn, navigate]);

  const [isAnnouncementDrawerOpen, setIsAnnouncementDrawerOpen] =
    useState(false);
  const [isDisplayNameEditing, setIsDisplayNameEditing] = useState(false);
  const [isDeleting, setIsDeleting] = useState(false);

  const serviceEntityType: EntityType = useMemo(
    () => getEntityTypeFromServiceCategory(serviceCategory as ServiceCategory),
    [serviceCategory]
  );

  const isDatabaseService =
    serviceCategory === ServiceCategory.DATABASE_SERVICES;

  const { announcements, refetch: refetchAnnouncements } =
    useActiveAnnouncements(
      serviceEntityType,
      serviceDetails.fullyQualifiedName ?? ''
    );

  const { showModal } = useEntityExportModalProvider();

  const supportsImportExport = useMemo(
    () => serviceEntityType === EntityType.DATABASE_SERVICE,
    [serviceEntityType]
  );

  const handleImportClick = useCallback(() => {
    navigate(getEntityImportPath(serviceEntityType, decodedFqn));
  }, [navigate, serviceEntityType, decodedFqn]);

  // As Context Center articles: the service's version route shows that version beside the
  // version history, and closing it returns here.
  const handleVersionClick = useCallback(() => {
    void navigate(
      getServiceVersionPath(
        serviceCategory ?? '',
        decodedFqn,
        toString(serviceDetails.version)
      )
    );
  }, [navigate, serviceCategory, decodedFqn, serviceDetails.version]);

  const handleExportClick = useCallback(() => {
    showModal({
      name: decodedFqn,
      onExport: exportDatabaseServiceDetailsInCSV,
      exportTypes: [ExportTypes.CSV],
    });
  }, [showModal, decodedFqn]);

  const handleOpenAnnouncementDrawer = useCallback(
    () => setIsAnnouncementDrawerOpen(true),
    []
  );

  const handleCloseAnnouncementDrawer = useCallback(() => {
    setIsAnnouncementDrawerOpen(false);
    // The drawer may have added, edited or removed one; the banner shows the active ones.
    void refetchAnnouncements();
  }, [refetchAnnouncements]);

  const handleFollowersChange = useCallback(
    (followers: EntityReference[]) =>
      setServiceDetails((prev) => ({ ...prev, followers })),
    []
  );

  const handleDisplayNameUpdate = useCallback(
    async (data: EntityName) => {
      await saveUpdatedServiceData({
        ...serviceDetails,
        displayName: data.displayName,
      });
    },
    [saveUpdatedServiceData, serviceDetails]
  );

  // The service is gone (or, soft-deleted, out of the default list): land on the list it was in
  // rather than on whatever page came before.
  const afterServiceDeleteAction = useCallback(() => {
    void navigate(getServiceListPath(serviceCategory));
  }, [navigate, serviceCategory]);

  // Both are keyed on the route's service, so moving to another service reloads it.
  useEffect(() => {
    void fetchServiceDetails();
    void fetchServicePermission();
  }, [fetchServiceDetails, fetchServicePermission]);

  const { cursorType, cursorValue } = pagingInfo.pagingCursor;

  // Refetches on every input of the list — page cursor, page size, the deleted switch, a restore —
  // and yields to ServiceMainTabContent while a search is active, as classic service details does.
  const hasDataAssetsTab = !SERVICES_WITHOUT_DATA_ASSETS.has(
    serviceCategory as ServiceCategory
  );

  const hasAiAgentsWidget =
    extensionRegistry.getContributions<AiAgentsWidgetContribution>(
      EXTENSION_POINTS.SERVICE_DETAILS_AI_AGENTS_WIDGET
    ).length > 0;
  const agentsState = useServiceAgents({
    serviceCategory: serviceCategory as ServiceCategory,
    serviceDetails,
    fetchAiAgents: hasAiAgentsWidget,
  });
  // As classic: the agents are shown to the service's owners (or their teams) and admins, and
  // never on a security service.
  const ownerIds = serviceDetails.owners?.map((owner) => owner.id) ?? [];
  const showAgentsTab =
    serviceCategory !== ServiceCategory.SECURITY_SERVICES &&
    (isAdminUser ||
      ownerIds.includes(currentUser?.id ?? '') ||
      Boolean(currentUser?.teams?.some((team) => ownerIds.includes(team.id))));
  const totalAgentsCount =
    agentsState.agentCounts[ServiceAgentSubTabs.METADATA] +
    agentsState.agentCounts[ServiceAgentSubTabs.COLLATE_AI];

  useEffect(() => {
    const isListShown =
      hasDataAssetsTab &&
      activeTab === DATA_ASSETS_TAB_KEY &&
      Boolean(serviceDetails.fullyQualifiedName);
    if (searchValue) {
      // The search owns the table now; a list request still in flight must not land on it.
      latestListRequestRef.current += 1;
    } else if (isListShown) {
      void getOtherDetails(
        cursorType ? { [cursorType]: cursorValue } : undefined
      );
    }
  }, [
    activeTab,
    serviceDetails.fullyQualifiedName,
    searchValue,
    cursorType,
    cursorValue,
    getOtherDetails,
    hasDataAssetsTab,
  ]);

  const extensionContext: PluginEntityDetailsContext = useMemo(
    () => ({
      serviceCategory: serviceCategory as ServiceCategory,
      serviceDetails,
      permissions: servicePermission,
      // Marks this as the AI app-mode connection details frame so a plugin can
      // gate its SERVICE_DETAILS_TABS/ACTIONS contributions to AI mode only and
      // not have them leak onto the classic ServiceDetailsPage (which reads the
      // same extension points with a context carrying serviceCategory +
      // serviceDetails but no isAiMode).
      isAiMode: true,
    }),
    [serviceCategory, serviceDetails, servicePermission]
  );

  const pluginTabs = useMemo(() => {
    const seen = new Set<string>();

    return extensionRegistry
      .getContributions<TabContribution>(EXTENSION_POINTS.SERVICE_DETAILS_TABS)
      .filter((pluginTab) => !BUILT_IN_TAB_KEYS.has(pluginTab.key))
      .filter((pluginTab) =>
        pluginTab.condition
          ? pluginTab.condition(extensionContext)
          : !pluginTab.isHidden
      )
      .filter((pluginTab) => {
        if (seen.has(pluginTab.key)) {
          return false;
        }
        seen.add(pluginTab.key);

        return true;
      });
  }, [extensionRegistry, extensionContext]);

  const pluginActions = useMemo(() => {
    const seen = new Set<string>();

    return extensionRegistry
      .getContributions<ActionContribution>(
        EXTENSION_POINTS.SERVICE_DETAILS_ACTIONS
      )
      .filter((action) => action.key !== AUTO_PILOT_ACTION_KEY)
      .filter((action) =>
        action.condition ? action.condition(extensionContext) : true
      )
      .filter((action) => {
        if (seen.has(action.key)) {
          return false;
        }
        seen.add(action.key);

        return true;
      });
  }, [extensionRegistry, extensionContext]);

  const footerContributions =
    extensionRegistry.getContributions<SlotContribution>(
      EXTENSION_POINTS.SERVICE_DETAILS_FOOTER
    );

  // Contributed tabs (e.g. Collate's summary, ordered 10) sort ahead of the
  // OSS built-ins by design — `order` is the only coupling between this page and what a plugin adds,
  // so either side can change independently. A contribution with no `order` sorts after every built
  // in tab but keeps its registration order relative to other order-less contributions.
  const tabs: DetailsTab[] = useMemo(() => {
    const builtIns: DetailsTab[] = [
      // As classic: services without data assets get no insights either.
      ...(hasDataAssetsTab
        ? [
            {
              key: EntityTabs.INSIGHTS,
              label: t('label.insight-plural'),
              order: INSIGHTS_TAB_ORDER,
            },
          ]
        : []),
      ...(showAgentsTab
        ? [
            {
              key: EntityTabs.AGENTS,
              label: t('label.agent-plural'),
              order: AGENTS_TAB_ORDER,
              badge: totalAgentsCount || undefined,
            },
          ]
        : []),
      ...(hasDataAssetsTab
        ? [
            {
              key: DATA_ASSETS_TAB_KEY,
              label: serviceCategory
                ? getCountLabel(
                    serviceCategory as unknown as Parameters<
                      typeof getCountLabel
                    >[0]
                  )
                : t('label.data-asset-plural'),
              order: DATA_ASSETS_TAB_ORDER,
              badge: assetCounts[DATA_ASSETS_TAB_KEY],
            },
          ]
        : []),
      ...getSecondaryAssetTabs(serviceCategory as ServiceCategory).map(
        ({ key, labelKey }, index) => ({
          key,
          label: t(labelKey),
          order: DATA_ASSETS_TAB_ORDER + index + 1,
          badge: assetCounts[key],
        })
      ),
      // The connection config is for those who may edit it; classic hides the tab otherwise.
      ...(canEditAll
        ? [
            {
              key: 'connection' as const,
              label: t('label.connection'),
              order: CONNECTION_TAB_ORDER,
            },
          ]
        : []),
    ];
    const contributed: DetailsTab[] = pluginTabs.map((pluginTab) => ({
      key: pluginTab.key,
      label: pluginTab.label,
      order: pluginTab.order ?? Number.MAX_SAFE_INTEGER,
      badge: pluginTab.count,
      badgeComponent: pluginTab.badgeComponent as
        | FC<PluginEntityDetailsContext>
        | undefined,
    }));

    return [...builtIns, ...contributed].sort((a, b) => a.order - b.order);
  }, [
    t,
    serviceCategory,
    pluginTabs,
    canEditAll,
    assetCounts,
    hasDataAssetsTab,
    totalAgentsCount,
    showAgentsTab,
  ]);

  const allTabKeys = useMemo(
    () => tabs.map((detailsTab) => detailsTab.key),
    [tabs]
  );
  const defaultTabKey = tabs[0]?.key ?? DATA_ASSETS_TAB_KEY;
  // A deep link can name a tab this service category doesn't have; the effect below falls back
  // from it, and until then its content must not mount (and fetch).
  const isOfferedTab = (key: TabKey) =>
    activeTab === key && allTabKeys.includes(key);
  // A plain-object extension registry (as returned by the real provider, and by a test double
  // that doesn't memoize its own return value) is a new reference on every render, which would
  // make `allTabKeys` — and this effect — re-run on every render and re-derive the active tab,
  // stomping a tab the user just clicked to before the URL (`tab`) catches up. Keying the effect
  // on the keys' content instead of the array's identity fixes that without losing the "URL tab
  // changed" trigger this effect exists for.
  const tabKeysSignature = allTabKeys.join('|');

  useEffect(() => {
    const tabParam = tab ?? '';
    if (allTabKeys.includes(tabParam)) {
      setActiveTab(tabParam);

      return;
    }
    // A deep-linked plugin tab (e.g. `sql-studio`) isn't in `allTabKeys` until
    // its contribution's condition can evaluate against the loaded
    // `serviceDetails`. Hold the URL tab optimistically while the page is still
    // loading, and only fall back to the default once everything has settled —
    // otherwise the tab flashes to the default before the plugin tab appears. The
    // same holds for the connection tab, which appears once permissions resolve.
    if (!isLoading && !isServicePermissionLoading) {
      setActiveTab(defaultTabKey);
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [
    tab,
    tabKeysSignature,
    isLoading,
    isServicePermissionLoading,
    defaultTabKey,
  ]);

  if (isLoading) {
    return (
      <div className="tw:flex tw:h-full tw:items-center tw:justify-center">
        <Loader size="small" />
      </div>
    );
  }

  return (
    <PageLayout className="tw:relative">
      <PageLayout.PageHeader
        actions={
          <>
            {/* As classic: only database services take followers, and a deleted one none. */}
            {isDatabaseService && !isServiceDeleted && serviceDetails.id ? (
              <ServiceFollowButton
                followers={serviceDetails.followers ?? []}
                serviceId={serviceDetails.id}
                serviceName={getEntityName(serviceDetails)}
                onFollowersChange={handleFollowersChange}
              />
            ) : null}
            {serviceDetails.version === undefined ? null : (
              <HeaderVersionButton
                version={toString(serviceDetails.version)}
                onClick={handleVersionClick}
              />
            )}
            {isServiceDeleted ? null : (
              <ServiceAutoPilotButton
                autoPilotAction={agentsState.autoPilotAction}
                serviceCategory={serviceCategory as ServiceCategory}
                servicePermission={servicePermission}
              />
            )}
            {pluginActions.map((action) =>
              action.component ? (
                <action.component key={action.key} {...extensionContext} />
              ) : (
                <Button
                  color={getActionButtonColor(action)}
                  iconLeading={
                    action.icon as FC<{ className?: string }> | undefined
                  }
                  key={action.key}
                  size="sm"
                  onPress={() => action.onClick?.(extensionContext)}>
                  {action.label}
                </Button>
              )
            )}
            <Dropdown.Root>
              <Button color="secondary" iconLeading={Settings01} size="sm">
                {t('label.setting-plural')}
              </Button>
              <Dropdown.Popover placement="bottom right">
                <Dropdown.Menu aria-label={t('label.setting-plural')}>
                  {canEditAll && (
                    <Dropdown.Item
                      id="announcement"
                      label={t('label.announcement-plural')}
                      onAction={handleOpenAnnouncementDrawer}
                    />
                  )}
                  {(canEditAll || canEditDisplayName) && (
                    <Dropdown.Item
                      id="rename"
                      label={t('label.rename')}
                      onAction={() => setIsDisplayNameEditing(true)}
                    />
                  )}
                  {supportsImportExport && canEditAll && !isServiceDeleted && (
                    <Dropdown.Item
                      id="import"
                      label={t('label.import')}
                      onAction={handleImportClick}
                    />
                  )}
                  {supportsImportExport && canViewAll && !isServiceDeleted && (
                    <Dropdown.Item
                      id="export"
                      label={t('label.export')}
                      onAction={handleExportClick}
                    />
                  )}
                  {/* A soft delete is meant to be reversible, but without this the page offers
                        no way back. */}
                  {canEditAll && isServiceDeleted && (
                    <Dropdown.Item
                      id="restore"
                      isDisabled={isRestoring}
                      label={t('label.restore')}
                      onAction={handleRestoreService}
                    />
                  )}
                  {canDelete && (
                    <Dropdown.Item
                      id="delete"
                      label={t('label.delete')}
                      onAction={() => setIsDeleting(true)}
                    />
                  )}
                </Dropdown.Menu>
              </Dropdown.Popover>
            </Dropdown.Root>
          </>
        }
        badge={
          // Without this the page looks like any other service, which matters most here: the
          // deleted switch is the only way in, so the state is easy to forget. Mirrors the
          // classic service header, testid included.
          isServiceDeleted ? (
            <Box align="center" gap={2}>
              <Badge
                color="error"
                data-testid="deleted-badge"
                size="sm"
                type="pill-color">
                {t('label.deleted')}
              </Badge>
              {isRestoring && (
                <Badge
                  className="tw:gap-1"
                  color="brand"
                  data-testid="restoring-badge"
                  role="status"
                  size="sm"
                  type="pill-color">
                  <Loading01
                    aria-hidden
                    className="tw:size-3 tw:animate-spin"
                  />
                  <span>{t('label.restoring')}</span>
                </Badge>
              )}
            </Box>
          ) : undefined
        }
        breadcrumb={
          <HeaderBreadcrumb
            noMargin
            items={[
              getConnectionsRootBreadcrumb(t),
              ...(categoryBreadcrumb ? [categoryBreadcrumb] : []),
              {
                label: serviceDetails.displayName || serviceDetails.name,
                ariaLabel: serviceDetails.displayName || serviceDetails.name,
              },
            ]}
            showHome={false}
          />
        }
        className="tw:mb-0! tw:pb-0"
        density="comfortable"
        footer={
          <Tabs
            className="tw:mt-2"
            selectedKey={activeTab}
            onSelectionChange={(key) => handleTabChange(String(key))}>
            <Tabs.List
              aria-label={t('label.tab')}
              className="tw:gap-7 tw:before:hidden"
              size="sm"
              type="underline">
              {tabs.map((detailsTab) => (
                <Tabs.Item
                  badge={detailsTab.badge}
                  className={getTabItemClassName}
                  data-testid={`${detailsTab.key}-tab`}
                  id={detailsTab.key}
                  key={detailsTab.key}
                  label={
                    detailsTab.badgeComponent ? (
                      <span className="tw:inline-flex tw:items-center tw:gap-2">
                        {detailsTab.label}
                        <detailsTab.badgeComponent {...extensionContext} />
                      </span>
                    ) : (
                      detailsTab.label
                    )
                  }
                />
              ))}
            </Tabs.List>
          </Tabs>
        }
        icon={
          <FeaturedIcon
            color="gray"
            icon={getServiceLogo(
              serviceDetails.serviceType,
              'tw:h-6 tw:w-6 tw:object-contain'
            )}
            radius="lg"
            shape="square"
            size="lg"
            theme="modern"
          />
        }
        meta={
          <DataAssetHeaderDetailsRow
            canEditDomains={headerEditFlags.canEditDomains}
            canEditOwners={headerEditFlags.canEditOwners}
            canEditTier={headerEditFlags.canEditTier}
            domains={
              (serviceDetails as unknown as { domains?: EntityReference[] })
                .domains
            }
            owners={serviceDetails.owners}
            tags={serviceDetails.tags}
            onUpdateDomain={onUpdateDomain}
            onUpdateOwners={onUpdateOwners}
            onUpdateTier={onUpdateTier}
          />
        }
        title={
          <Typography
            as="h3"
            className="tw:min-w-0 tw:text-primary"
            data-testid="entity-header-display-name"
            ellipsis={TITLE_ELLIPSIS}
            size="text-xl"
            weight="semibold">
            {serviceDetails.displayName || serviceDetails.name}
          </Typography>
        }
        variant="gradient"
      />
      <PageLayout.Content className="tw:relative tw:flex tw:flex-1 tw:flex-col tw:overflow-hidden! tw:p-0!">
        {/* Tab Content */}
        <div
          className="tw:relative tw:flex-1 tw:overflow-y-auto tw:overflow-x-hidden tw:py-3"
          data-testid="service-details-scroll-container"
          ref={contentScrollRef}
          // Reserve the contributed footer's height so the last of a tab's content can be scrolled
          // clear of it. Falls back to the class's own padding when there is no footer contribution,
          // so an empty slot costs no dead space. Applies to every tab because they all render into
          // this container.
          style={{ paddingBottom: footerInset || undefined }}>
          <AnnouncementsWidgetV3Body
            announcements={announcements}
            className="tw:mb-4"
            testId="entity-header-announcements"
            onItemClick={handleOpenAnnouncementDrawer}
          />
          {isOfferedTab(DATA_ASSETS_TAB_KEY) && (
            <DataAssetsTab
              currentPage={currentPage}
              data={data}
              isServiceLoading={isServiceLoading}
              paging={paging}
              pagingInfo={pagingInfo}
              saveUpdatedServiceData={saveUpdatedServiceData}
              serviceCategory={serviceCategory as ServiceCategory}
              serviceDetails={serviceDetails}
              servicePermission={servicePermission}
              setFilters={setFilters}
              setIsServiceLoading={setIsServiceLoading}
              showDeleted={showDeleted}
              onDataProductUpdate={onDataProductUpdate}
              onDescriptionUpdate={onDescriptionUpdate}
              onShowDeletedChange={handleShowDeletedChange}
            />
          )}

          {isOfferedTab(EntityTabs.INSIGHTS) && (
            <ServiceInsightsTab
              collateAIagentsList={agentsState.collateAgentsList}
              ingestionPipelines={agentsState.ingestionPipelines}
              isCollateAIagentsLoading={agentsState.isCollateAgentLoading}
              isIngestionPipelineLoading={
                agentsState.isIngestionPipelineLoading
              }
              serviceDetails={serviceDetails}
              workflowStatesData={agentsState.workflowStatesData}
            />
          )}

          {isOfferedTab(EntityTabs.AGENTS) && (
            <ServiceAgentsTab
              agentsState={agentsState}
              serviceCategory={serviceCategory as ServiceCategory}
              serviceDetails={serviceDetails}
              showAddAgent={canCreate || canEditAll}
            />
          )}

          {isOfferedTab(EntityTabs.DATA_Model) && (
            <DataModelTable
              handleShowDeleted={handleShowDeletedChange}
              showDeleted={showDeleted}
            />
          )}

          {isOfferedTab(EntityTabs.FILES) && (
            <ServiceFilesTab
              serviceFqn={decodedFqn}
              showDeleted={showDeleted}
              onShowDeletedChange={handleShowDeletedChange}
            />
          )}

          {isOfferedTab(EntityTabs.SPREADSHEETS) && (
            <ServiceSpreadsheetsTab
              serviceFqn={decodedFqn}
              showDeleted={showDeleted}
              onShowDeletedChange={handleShowDeletedChange}
            />
          )}

          {activeTab === 'connection' && canEditAll && (
            <div className="connection-tab-content">
              <div className="tw:flex tw:items-center tw:justify-end tw:mb-4 tw:gap-2 tw:min-h-9">
                {isServicePermissionLoading || isLoading ? (
                  <Loader size="small" />
                ) : (
                  <>
                    <Button
                      color="secondary-brand"
                      data-testid="edit-connection-button"
                      isDisabled={!canEditAll}
                      size="sm"
                      onPress={goToEditConnection}>
                      {t('label.edit-entity', {
                        entity: t('label.connection'),
                      })}
                    </Button>
                    {allowTestConn && (
                      <TestConnection
                        connectionType={serviceDetails?.serviceType ?? ''}
                        extraInfo={extraInfoData?.name}
                        getData={() => connectionDetails}
                        isTestingDisabled={isTestingDisabled}
                        serviceCategory={serviceCategory as ServiceCategory}
                        serviceName={serviceDetails?.name}
                        shouldValidateForm={false}
                        showDetails={false}
                      />
                    )}
                  </>
                )}
              </div>
              {connectionDetails ? (
                <ServiceConnectionDetails
                  connectionDetails={connectionDetails}
                  serviceCategory={
                    serviceCategory as unknown as Parameters<
                      typeof ServiceConnectionDetails
                    >[0]['serviceCategory']
                  }
                  serviceFQN={serviceDetails.serviceType ?? ''}
                />
              ) : (
                <div className="tw:flex tw:h-48 tw:items-center tw:justify-center">
                  <p className="tw:text-sm tw:text-utility-gray-400">
                    {t('label.no-connection-details')}
                  </p>
                </div>
              )}
            </div>
          )}

          {pluginTabs.map(
            (pluginTab) =>
              activeTab === pluginTab.key && (
                <pluginTab.component
                  key={pluginTab.key}
                  {...extensionContext}
                />
              )
          )}
        </div>

        {footerContributions.length > 0 && (
          <div
            className="tw:absolute tw:bottom-0 tw:left-0 tw:right-0 tw:z-10 tw:overflow-hidden tw:rounded-b-card"
            ref={footerRef}>
            {footerContributions.map((contribution) => (
              <contribution.component
                key={contribution.key}
                {...extensionContext}
              />
            ))}
          </div>
        )}

        {isAnnouncementDrawerOpen && (
          <AnnouncementDrawer
            createPermission={canEditAll}
            entityFQN={serviceDetails.fullyQualifiedName ?? ''}
            entityType={serviceEntityType}
            open={isAnnouncementDrawerOpen}
            onClose={handleCloseAnnouncementDrawer}
          />
        )}

        {isDisplayNameEditing && (
          <EntityNameModal
            entity={{
              displayName: serviceDetails.displayName,
              name: serviceDetails.name ?? '',
            }}
            title={t('label.edit-entity', {
              entity: t('label.display-name'),
            })}
            visible={isDisplayNameEditing}
            onCancel={() => setIsDisplayNameEditing(false)}
            onSave={async (data) => {
              await handleDisplayNameUpdate(data);
              setIsDisplayNameEditing(false);
            }}
          />
        )}

        {isDeleting && (
          <DeleteEntityModal
            isAsyncDelete
            isRecursiveDelete
            afterDeleteAction={afterServiceDeleteAction}
            allowSoftDelete={!serviceDetails.deleted}
            entityId={serviceDetails.id ?? ''}
            entityName={getEntityName(serviceDetails)}
            entityType={serviceEntityType}
            visible={isDeleting}
            onCancel={() => setIsDeleting(false)}
          />
        )}
      </PageLayout.Content>
    </PageLayout>
  );
};

export default ConnectionServiceDetailsPage;
