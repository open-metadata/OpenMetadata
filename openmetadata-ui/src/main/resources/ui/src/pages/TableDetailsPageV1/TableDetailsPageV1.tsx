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

import { Box, ButtonUtility, Tabs } from '@openmetadata/ui-core-components';
import { Collapse, Expand } from '@openmetadata/ui-core-components/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { compare } from 'fast-json-patch';
import { isEmpty } from 'lodash';
import { EntityTags } from 'Models';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useLocation, useNavigate } from 'react-router-dom';
import { withActivityFeed } from '../../components/AppRouter/withActivityFeed';
import NoDataPlaceholder from '../../components/common/EmptyPlaceholder/NoDataPlaceholder';
import PermissionPlaceholder from '../../components/common/EmptyPlaceholder/PermissionPlaceholder';
import { GenericProvider } from '../../components/Customization/GenericProvider/GenericProvider';
import { DataAssetsHeader } from '../../components/DataAssets/DataAssetsHeader/DataAssetsHeader.component';
import {
  DataAssetsHeaderProps,
  DataAssetWithDomains,
} from '../../components/DataAssets/DataAssetsHeader/DataAssetsHeader.interface';
import { DataQualityIndicator } from '../../components/DataQuality/DataQualityIndicator/DataQualityIndicator';
import { DataQualityIndicatorCounts } from '../../components/DataQuality/DataQualityIndicator/DataQualityIndicator.types';
import {
  countUnresolvedIncidents,
  DQ_INDICATOR_FETCH_LIMIT,
  EMPTY_DQ_INDICATOR_COUNTS,
  OPEN_INCIDENT_STATUSES,
} from '../../components/DataQuality/DataQualityIndicator/DataQualityIndicator.utils';
import EntityDetailsPageSkeleton from '../../components/Entity/EntityDetailsPageSkeleton/EntityDetailsPageSkeleton';
import { useEntityExportModalProvider } from '../../components/Entity/EntityExportModalProvider/EntityExportModalProvider.component';
import { EntityName } from '../../components/Modals/EntityNameModal/EntityNameModal.interface';
import PageLayoutV1 from '../../components/PageLayoutV1/PageLayoutV1';
import { FQN_SEPARATOR_CHAR } from '../../constants/char.constants';
import { FEED_COUNT_INITIAL_DATA } from '../../constants/entity.constants';
import { ClientErrors } from '../../enums/Axios.enum';
import {
  EntityTabs,
  EntityType,
  FqnPart,
  TabSpecificField,
} from '../../enums/entity.enum';
import { ResourceEntity } from '../../enums/permissions.enum';
import { Tag } from '../../generated/entity/classification/tag';
import { Table, TableType } from '../../generated/entity/data/table';
import { PageType } from '../../generated/system/ui/page';
import { TestCaseStatus } from '../../generated/tests/testCase';
import { TagLabel } from '../../generated/type/tagLabel';
import LimitWrapper from '../../hoc/LimitWrapper';
import { useApplicationStore } from '../../hooks/useApplicationStore';
import { useCustomPages } from '../../hooks/useCustomPages';
import {
  permissionQueryKeys,
  PERMISSION_STALE_TIME,
} from '../../hooks/useEntityPermissions/permissionQueryKeys';
import { useEntityPermissions } from '../../hooks/useEntityPermissions/useEntityPermissions';
import { useFqn } from '../../hooks/useFqn';
import { useSub } from '../../hooks/usePubSub';
import { QueryVote } from '../../interface/entity/vote.interface';
import { FeedCounts } from '../../interface/feed.interface';
import { getListTestCaseIncidentStatus } from '../../rest/incidentManagerAPI';
import { getDataQualityLineage } from '../../rest/lineageAPI';
import { getResourcePermission } from '../../rest/permissionAPI';
import {
  tableQueryCountFn,
  tableQueryCountKey,
  tableQueryFn,
  tableQueryKey,
} from '../../rest/queries/tableQuery';
import {
  addFollower,
  patchTableDetails,
  removeFollower,
  restoreTable,
  updateTablesVotes,
} from '../../rest/tableAPI';
import { getListTestCaseBySearch } from '../../rest/testAPI';
import { Suggestion, SuggestionType } from '../../types/taskSuggestion';
import {
  checkIfExpandViewSupported,
  getDetailsTabWithNewLabel,
  getRenderedActiveTab,
  getTabLabelMapFromTabs,
} from '../../utils/CustomizePage/CustomizePageEntityTabUtils';
import { defaultFieldsWithColumns } from '../../utils/DatasetDetailsUtils';
import { getEntityName } from '../../utils/EntityNameUtils';
import { mergeEntityStateUpdate } from '../../utils/EntityUpdateUtils';
import entityUtilClassBase from '../../utils/EntityUtilClassBase';
import {
  fetchEntityActivityCountInto,
  fetchEntityTaskCountsInto,
  getFeedCounts,
} from '../../utils/FeedUtilsPure';
import { getPartialNameFromTableFQN } from '../../utils/FqnUtils';
import { getDerivedPermissionFlags } from '../../utils/PermissionDerivation';
import { PERMISSION_POLICY } from '../../utils/permissionPolicy';
import {
  DEFAULT_ENTITY_PERMISSION,
  getOperationPermissions,
} from '../../utils/PermissionsUtils';
import { addToRecentViewed } from '../../utils/RecentActivityUtils';
import { getEntityDetailsPath, getVersionPath } from '../../utils/RouterUtils';
import tableClassBase from '../../utils/TableClassBase';
import {
  findColumnByEntityLink,
  generateEntityLink,
  getJoinsFromTableJoins,
  getTagsWithoutTier,
  getTierTags,
  updateColumnInNestedStructure,
} from '../../utils/TablePureUtils';
import {
  updateCertificationTag,
  updateTierTag,
} from '../../utils/TagsPureUtils';
import { showErrorToast, showSuccessToast } from '../../utils/ToastUtils';
import { useRequiredParams } from '../../utils/useRequiredParams';
import { useTestCaseStore } from '../IncidentManager/IncidentManagerDetailPage/useTestCase.store';
// The incidents API 403s without ViewTests/ViewAll, so skip it and report no incidents.
const fetchOpenIncidents = (tableFqn: string, canViewTests: boolean) =>
  canViewTests
    ? getListTestCaseIncidentStatus({
        originEntityFQN: tableFqn,
        latest: true,
        // The server picks each test case's latest status before applying this filter, so
        // Resolved history can't fill the page. Count on `data`: `paging.total` is computed
        // before that and still includes resolved test cases.
        testCaseResolutionStatusType: OPEN_INCIDENT_STATUSES,
        // `latest` is only honoured together with a time range.
        startTs: 0,
        endTs: Date.now(),
        limit: DQ_INDICATOR_FETCH_LIMIT,
      })
    : Promise.resolve({ data: [], paging: { total: 0 } });

// useQuery rather than a fetch effect plus a loading flag: isFetching is already true on
// the render that starts the request, so the badge never flashes a placeholder 0.
const useTableQueryCount = (tableId: string, canListQueries: boolean) =>
  useQuery({
    queryKey: tableQueryCountKey(tableId),
    queryFn: tableQueryCountFn(tableId),
    enabled: Boolean(tableId) && canListQueries,
  });

// The Queries tab shows only with Query view access that is allow or, per
// PERMISSION_POLICY.tableQueriesTabConditionalAllow, conditionalAllow.
const fetchQueryResourcePermission = async () =>
  getOperationPermissions(
    await getResourcePermission(ResourceEntity.QUERY),
    PERMISSION_POLICY.tableQueriesTabConditionalAllow === 'attempt'
  );

const TableDetailsPageV1: React.FC = () => {
  const { currentUser } = useApplicationStore();
  const { setDqLineageData } = useTestCaseStore();
  const queryClient = useQueryClient();
  const { tab: activeTab } = useRequiredParams<{ tab: EntityTabs }>();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { showModal } = useEntityExportModalProvider();
  const location = useLocation();
  const breadcrumbData = (
    location.state as {
      breadcrumbData?: DataAssetsHeaderProps['breadcrumbData'];
    } | null
  )?.breadcrumbData;
  const USERId = currentUser?.id ?? '';
  const [feedCount, setFeedCount] = useState<FeedCounts>(
    FEED_COUNT_INITIAL_DATA
  );

  // Tagged with the table they were fetched for: the page is not remounted between tables,
  // so the header of the next table renders before its own counts arrive.
  const [dqIndicator, setDqIndicator] = useState<{
    tableFqn: string;
    counts: DataQualityIndicatorCounts;
  }>();
  const { customizedPage } = useCustomPages(PageType.Table);
  const [isTabExpanded, setIsTabExpanded] = useState(false);

  const {
    fqn: datasetFQN,
    entityFqn: tableFqn,
    columnFqn: columnPart,
  } = useFqn({ type: EntityType.TABLE });

  const columnFqn = useMemo(
    () => (columnPart ? datasetFQN : undefined),
    [columnPart, datasetFQN]
  );

  const {
    permissions: tablePermissions,
    isLoading: isPermissionsLoading,
    error: permissionsError,
  } = useEntityPermissions(ResourceEntity.TABLE, tableFqn);
  const {
    canViewBasic: viewBasicPermission,
    canViewAll: viewAllPermission,
    canViewCustomFields: viewCustomPropertiesPermission,
    canViewSampleData: viewSampleDataPermission,
    canViewQueries: viewQueriesPermission,
    canViewDataProfile: viewProfilerPermission,
    canViewUsage: viewUsagePermission,
    canViewTests: viewTestCasePermission,
  } = getDerivedPermissionFlags(tablePermissions);
  const {
    data: queryResourcePermission,
    isLoading: isQueryResourcePermissionLoading,
  } = useQuery({
    queryKey: permissionQueryKeys.tableQueriesTab(),
    queryFn: fetchQueryResourcePermission,
    staleTime: PERMISSION_STALE_TIME,
  });
  // Table-level ViewQueries is not enough: a deny on the Query resource must hide the tab.
  const { canViewBasic: viewQueryResourcePermission } =
    getDerivedPermissionFlags(
      queryResourcePermission ?? DEFAULT_ENTITY_PERMISSION
    );
  // Same value as viewBasicPermission above, named for what it means at its one call site
  // (the entity useQuery's `enabled` a few lines down) rather than re-destructured.
  const canViewTableInQuery = viewBasicPermission;

  useEffect(() => {
    if (permissionsError) {
      showErrorToast(
        t('server.fetch-entity-permissions-error', {
          entity: t('label.resource-permission-lowercase'),
        })
      );
    }
  }, [permissionsError]);

  // Field set the page reads from the server. The permission-gated extras (USAGE_SUMMARY,
  // TESTSUITE) become part of the React Query cache key so a permission flip doesn't serve
  // a "lite" cached body to a "heavy" caller. {@link tableQueryKey} also covers the
  // fqn axis so navigating between tables hits a fresh slot.
  const tableFields = useMemo(() => {
    let fields = defaultFieldsWithColumns;
    if (viewUsagePermission) {
      fields += `,${TabSpecificField.USAGE_SUMMARY}`;
    }
    if (viewTestCasePermission) {
      fields += `,${TabSpecificField.TESTSUITE}`;
    }

    return fields;
  }, [viewUsagePermission, viewTestCasePermission]);

  const tableCacheKey = useMemo(
    () => tableQueryKey(tableFqn, tableFields),
    [tableFqn, tableFields]
  );

  // P2: replace the manual useState + fetchTableDetails + useEffect pattern with
  // {@link useQuery}. Wins:
  //   - Background revalidation: a stale entry serves immediately, then refetches; the page
  //     is interactive on first paint when the entry is fresh.
  //   - Single source of truth: hover-prefetch from search/recently-viewed (P3) populates the
  //     same cache slot, so the page mount is free in that case.
  //   - Mutations apply optimistic updates via {@code queryClient.setQueryData}; every
  //     consumer reading the same key sees the change instantly (no prop drilling).
  //
  // {@code enabled} gates the fire so we don't fetch before view permissions have resolved.
  const isTableQueryEnabled = useMemo(
    () => Boolean(tableFqn && canViewTableInQuery),
    [tableFqn, canViewTableInQuery]
  );

  const {
    data: tableDetails,
    isLoading: tableLoading,
    error: tableError,
  } = useQuery({
    queryKey: tableCacheKey,
    queryFn: tableQueryFn(tableFqn, tableFields),
    enabled: isTableQueryEnabled,
  });

  const tableDetailsId = tableDetails?.id ?? '';

  const { data: queryCount = 0, isFetching: isQueryCountLoading } =
    useTableQueryCount(
      tableDetailsId,
      viewQueryResourcePermission && viewQueriesPermission
    );

  // A 403 on the fetch (e.g. another domain's table) shows the no-view placeholder in place,
  // unless cached data is already on screen.
  const showPermissionPlaceholder = useMemo(
    () =>
      !viewBasicPermission ||
      (!tableDetails &&
        (tableError as AxiosError | undefined)?.response?.status ===
          ClientErrors.FORBIDDEN),
    [viewBasicPermission, tableDetails, tableError]
  );

  // Side effect that used to live in the fetch callback — populate "recently viewed" on a
  // successful fetch. Decoupled from the fetch so it fires when the cache resolves the data,
  // whether that's via a network fetch or a hover-prefetch hit.
  useEffect(() => {
    if (!tableDetails) {
      return;
    }
    addToRecentViewed({
      displayName: getEntityName(tableDetails),
      entityType: EntityType.TABLE,
      fqn: tableDetails.fullyQualifiedName ?? '',
      serviceType: tableDetails.serviceType,
      timestamp: 0,
      id: tableDetails.id,
    });
  }, [tableDetails]);

  // Imperative cache writer for mutation handlers. Functionally identical to the old
  // {@code setTableDetails(updater)} — accepts a (Table | undefined) → (Table | undefined)
  // and writes the result into the cache so every reader (this page, hover-prefetched
  // siblings, future widgets that consume the key) sees the update.
  const setTableDetails = useCallback(
    (
      updater:
        | Table
        | undefined
        | ((prev: Table | undefined) => Table | undefined)
    ) => {
      if (typeof updater === 'function') {
        queryClient.setQueryData<Table | undefined>(tableCacheKey, updater);
      } else {
        queryClient.setQueryData<Table | undefined>(tableCacheKey, updater);
      }
    },
    [queryClient, tableCacheKey]
  );

  // Replacement for the old {@code fetchTableDetails()} call sites that want a fresh body
  // (e.g. after a server-side mutation we can't represent purely on the client). Triggers a
  // background refetch — stale data continues to render until the new body arrives.
  const refetchTableDetails = useCallback(
    () => queryClient.invalidateQueries({ queryKey: tableCacheKey }),
    [queryClient, tableCacheKey]
  );

  const isViewTableType = useMemo(
    () => tableDetails?.tableType === TableType.View,
    [tableDetails?.tableType]
  );

  // Lifted from above the useQuery block: depends on {@code tableDetails} so must come
  // after the query is declared. Same shape as before.
  const extraDropdownContent = useMemo(
    () =>
      tableDetails
        ? entityUtilClassBase.getManageExtraOptions(
            EntityType.TABLE,
            tableFqn,
            tablePermissions,
            tableDetails,
            navigate,
            showModal
          )
        : [],
    [tablePermissions, tableFqn, tableDetails, navigate, showModal]
  );

  const fetchDqIndicatorCounts = useCallback(
    async (isCurrent: () => boolean) => {
      if (!tableClassBase.getAlertEnableStatus()) {
        setDqIndicator(undefined);

        return;
      }

      // ponytail: incidents are classified from the first DQ_INDICATOR_FETCH_LIMIT failing tests and
      // open incidents only. Past that the level is still right, only the tooltip counts drift;
      // a server-side "open incidents on passing tests" count is the upgrade path.
      const [failingResult, incidentResult, lineageResult] =
        await Promise.allSettled([
          getListTestCaseBySearch({
            entityLink: generateEntityLink(tableFqn),
            includeAllTests: true,
            testCaseStatus: TestCaseStatus.Failed,
            limit: DQ_INDICATOR_FETCH_LIMIT,
          }),
          fetchOpenIncidents(tableFqn, viewTestCasePermission),
          getDataQualityLineage(tableFqn, { upstreamDepth: 1 }),
        ]);

      // A slower response for the table the user just left must not overwrite this one.
      if (!isCurrent()) {
        return;
      }

      const failingTests =
        failingResult.status === 'fulfilled' ? failingResult.value.data : [];
      const failingTestCaseIds = new Set(
        failingTests.map((testCase) => testCase.id ?? '')
      );

      if (lineageResult.status === 'fulfilled') {
        setDqLineageData(lineageResult.value);
      }

      setDqIndicator({
        tableFqn,
        counts: {
          failingTests:
            failingResult.status === 'fulfilled'
              ? failingResult.value.paging?.total ?? failingTests.length
              : 0,
          unresolvedIncidents:
            incidentResult.status === 'fulfilled'
              ? countUnresolvedIncidents(
                  incidentResult.value.data,
                  failingTestCaseIds
                )
              : 0,
          upstreamIssues:
            lineageResult.status === 'fulfilled'
              ? lineageResult.value.nodes?.filter(
                  (node) => node?.fullyQualifiedName !== tableFqn
                ).length ?? 0
              : 0,
        },
      });
    },
    [tableFqn, setDqLineageData, viewTestCasePermission]
  );

  const {
    tableTags,
    deleted,
    version,
    followers = [],
    entityName,
    id: tableId = '',
  } = useMemo(() => {
    if (tableDetails) {
      const { tags } = tableDetails;

      const { joins } = tableDetails ?? {};

      return {
        ...tableDetails,
        tier: getTierTags(tags ?? []),
        tableTags: getTagsWithoutTier(tags ?? []),
        entityName: getEntityName(tableDetails),
        joinedTables: getJoinsFromTableJoins(joins),
      };
    }

    return {} as Table & {
      tier: TagLabel;
      tableTags: EntityTags[];
      entityName: string;
      joinedTables: Array<{
        fullyQualifiedName: string;
        joinCount: number;
        name: string;
      }>;
    };
  }, [tableDetails, tableDetails?.tags]);

  const {
    canEditCustomFields: editCustomAttributePermission,
    canEditLineage: editLineagePermission,
  } = getDerivedPermissionFlags(tablePermissions, Boolean(deleted));

  // Permission fetching itself now lives in useEntityPermissions. This effect keeps the one
  // unrelated side effect the old fetch effect's cleanup carried —
  // resetting the DQ lineage store when the table FQN changes — decoupled from permissions.
  useEffect(() => {
    return () => {
      setDqLineageData(undefined);
    };
  }, [tableFqn]);

  const handleFeedCount = useCallback((data: FeedCounts) => {
    setFeedCount(data);
  }, []);

  const getEntityFeedCount = () => {
    getFeedCounts(EntityType.TABLE, tableFqn, handleFeedCount);
  };

  // P2-A: task counts drive the always-visible "Open Tasks" button in the page header chrome,
  // so they must stay eager on mount. The heavier activity-events fetch (up to 100 events just
  // to compute a count) only feeds the Activity Feed tab badge and is deferred below.
  const fetchTaskCounts = useCallback(() => {
    if (tableFqn) {
      fetchEntityTaskCountsInto(tableFqn, setFeedCount);
    }
  }, [tableFqn]);

  const fetchActivityCount = useCallback(() => {
    if (tableFqn) {
      fetchEntityActivityCountInto(EntityType.TABLE, tableFqn, setFeedCount);
    }
  }, [tableFqn]);

  const handleTabChange = (activeKey: string) => {
    if (activeKey !== activeTab) {
      navigate(getEntityDetailsPath(EntityType.TABLE, tableFqn, activeKey), {
        replace: true,
        state: location.state,
      });
    }
  };

  const saveUpdatedTableData = useCallback(
    (updatedData: Table) => {
      if (!tableDetails) {
        return updatedData;
      }
      const jsonPatch = compare(tableDetails, updatedData);

      return patchTableDetails(tableId, jsonPatch);
    },
    [tableDetails, tableId]
  );

  const onTableUpdate = useCallback(
    async (updatedTable: Table, key?: keyof Table) => {
      try {
        const res = await saveUpdatedTableData(updatedTable);

        setTableDetails((previous) => {
          if (!previous) {
            return;
          }

          return mergeEntityStateUpdate<Table>(
            previous,
            res,
            updatedTable,
            key
          );
        });
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    },
    [saveUpdatedTableData, setTableDetails]
  );

  const handleUpdateOwner = useCallback(
    async (newOwners?: Table['owners']) => {
      if (!tableDetails) {
        return;
      }
      const updatedTableDetails = {
        ...tableDetails,
        owners: newOwners,
      };
      await onTableUpdate(updatedTableDetails, 'owners');
    },
    [tableDetails, onTableUpdate]
  );

  const handleUpdateRetentionPeriod = useCallback(
    async (newRetentionPeriod: Table['retentionPeriod']) => {
      if (!tableDetails) {
        return;
      }
      const updatedTableDetails = {
        ...tableDetails,
        retentionPeriod: newRetentionPeriod,
      };
      await onTableUpdate(updatedTableDetails, 'retentionPeriod');
    },
    [tableDetails, onTableUpdate]
  );

  const handleDisplayNameUpdate = async (data: EntityName) => {
    if (!tableDetails) {
      return;
    }
    const updatedTable = {
      ...tableDetails,
      displayName: isEmpty(data.displayName) ? undefined : data.displayName,
    };
    await onTableUpdate(updatedTable, 'displayName');
  };

  const onExtensionUpdate = async (updatedData: Table) => {
    tableDetails &&
      (await onTableUpdate(
        {
          ...tableDetails,
          extension: updatedData.extension,
        },
        'extension'
      ));
  };

  const tabs = useMemo(() => {
    const tabLabelMap = getTabLabelMapFromTabs(customizedPage?.tabs);

    const tabs = tableClassBase.getTableDetailPageTabs({
      queryCount,
      isQueryCountLoading,
      tablePermissions,
      activeTab,
      deleted,
      tableDetails,
      feedCount,
      getEntityFeedCount,
      handleFeedCount,
      viewAllPermission,
      viewCustomPropertiesPermission,
      editCustomAttributePermission,
      viewSampleDataPermission,
      viewQueriesPermission,
      viewQueryResourcePermission,
      viewProfilerPermission,
      editLineagePermission,
      fetchTableDetails: refetchTableDetails,
      isViewTableType,
      labelMap: tabLabelMap,
      columnFqn,
      columnPart,
    });

    const updatedTabs = getDetailsTabWithNewLabel(
      tabs,
      customizedPage?.tabs,
      EntityTabs.SCHEMA
    );

    return updatedTabs;
  }, [
    queryCount,
    isQueryCountLoading,
    tablePermissions,
    activeTab,
    deleted,
    tableDetails,
    feedCount.totalCount,
    onExtensionUpdate,
    getEntityFeedCount,
    handleFeedCount,
    viewAllPermission,
    viewCustomPropertiesPermission,
    editCustomAttributePermission,
    viewSampleDataPermission,
    viewQueriesPermission,
    viewQueryResourcePermission,
    viewProfilerPermission,
    editLineagePermission,
    refetchTableDetails,
    isViewTableType,
    columnFqn,
    columnPart,
  ]);

  // The tab actually shown. A hidden or unknown tab in the URL (for example
  // knowledge_graph while RDF is off) falls back to the first tab, and the
  // widget layout must follow that fallback rather than the raw route param.
  const renderedActiveTab = useMemo(
    () => getRenderedActiveTab(tabs, activeTab),
    [tabs, activeTab]
  );

  const firstTab = tabs[0];
  const isExpandViewSupported = useMemo(
    () =>
      checkIfExpandViewSupported(firstTab, renderedActiveTab, PageType.Table),
    [firstTab, renderedActiveTab]
  );

  // {@code setTableDetails} is a closure over {@code tableCacheKey}, which itself depends on
  // {@code tableFields} (and therefore on the permission-derived USAGE_SUMMARY/TESTSUITE
  // extras). If permissions resolve after first render the cache key shifts; a stale closure
  // here would keep writing to the OLD slot while {@code useQuery} reads the NEW slot, so
  // entity-sync updates would silently no-op on screen. Including {@code setTableDetails} in
  // the deps re-binds the handler to the current slot.
  const handleTableSync = useCallback(
    (updatedTable: Table) => {
      setTableDetails(updatedTable);
    },
    [setTableDetails]
  );

  const onTierUpdate = useCallback(
    async (newTier?: Tag) => {
      if (tableDetails) {
        const tierTag: Table['tags'] = updateTierTag(tableTags, newTier);
        const updatedTableDetails = {
          ...tableDetails,
          tags: tierTag,
        };

        await onTableUpdate(updatedTableDetails, 'tags');
      }
    },
    [tableDetails, onTableUpdate, tableTags]
  );

  const onCertificationUpdate = useCallback(
    async (newCertification?: Tag) => {
      if (tableDetails) {
        const certificationTag: Table['certification'] =
          updateCertificationTag(newCertification);
        const updatedTableDetails = {
          ...tableDetails,
          certification: certificationTag,
        };

        await onTableUpdate(updatedTableDetails, 'certification');
      }
    },
    [tableDetails, onTableUpdate]
  );
  const handleToggleDelete = (version?: number) => {
    setTableDetails((prev) => {
      if (!prev) {
        return prev;
      }

      return {
        ...prev,
        deleted: !prev?.deleted,
        ...(version ? { version } : {}),
      };
    });
  };

  const handleRestoreTable = async () => {
    try {
      const { version: newVersion } = await restoreTable(
        tableDetails?.id ?? ''
      );
      showSuccessToast(
        t('message.restore-entities-success', {
          entity: t('label.table'),
        })
      );
      handleToggleDelete(newVersion);

      return true;
    } catch (error) {
      showErrorToast(
        error as AxiosError,
        t('message.restore-entities-error', {
          entity: t('label.table'),
        })
      );

      return false;
    }
  };

  const { isFollowing } = useMemo(() => {
    return {
      isFollowing: followers?.some(({ id }) => id === USERId),
    };
  }, [followers, USERId]);

  // Optimistic follow/unfollow. Why this matters: the prior code awaited the PUT round-trip
  // before flipping the button text, so users saw 200–800 ms of "did my click register?"
  // every time. {@code onMutate} patches the cache synchronously so the button updates on
  // the SAME render that fires the network call; {@code onError} rolls back if the request
  // fails; {@code onSettled} invalidates the key so a background refetch picks up any
  // additional server-side state (e.g. timestamps).
  const followMutation = useMutation<
    void,
    AxiosError,
    void,
    { previous: Table | undefined }
  >({
    mutationFn: async () => {
      if (isFollowing) {
        await removeFollower(tableId, USERId);
      } else {
        await addFollower(tableId, USERId);
      }
    },
    onMutate: async () => {
      // Cancel any in-flight refetch so it doesn't overwrite our optimistic patch.
      await queryClient.cancelQueries({ queryKey: tableCacheKey });
      const previous = queryClient.getQueryData<Table | undefined>(
        tableCacheKey
      );
      queryClient.setQueryData<Table | undefined>(tableCacheKey, (prev) => {
        if (!prev) {
          return prev;
        }
        const currentFollowers = prev.followers ?? [];
        if (isFollowing) {
          return {
            ...prev,
            followers: currentFollowers.filter(({ id }) => id !== USERId),
          };
        }

        return {
          ...prev,
          followers: [
            ...currentFollowers,
            // Minimal EntityReference patch; the real shape arrives on settle. The header
            // only reads {@code .id} to decide isFollowing, so the partial is sufficient.
            { id: USERId, type: 'user' },
          ] as Table['followers'],
        };
      });

      return { previous };
    },
    onError: (error, _variables, context) => {
      // Roll back to the pre-mutation snapshot and surface the right error message.
      if (context?.previous !== undefined) {
        queryClient.setQueryData<Table | undefined>(
          tableCacheKey,
          context.previous
        );
      }
      showErrorToast(
        error as AxiosError,
        isFollowing
          ? t('server.entity-unfollow-error', { entity: entityName })
          : t('server.entity-follow-error', { entity: entityName })
      );
    },
    onSettled: () => {
      // Background refetch picks up server-side changes we didn't represent (e.g. the new
      // entry's authoritative type/displayName). Stale data continues to render during the
      // refetch, so this is invisible to the user.
      queryClient.invalidateQueries({ queryKey: tableCacheKey });
    },
  });

  // {@code onFollowClick} on {@code DataAssetsHeader} is typed as a {@code () => Promise<void>}
  // so we wrap {@code mutate} in {@code mutateAsync} (which returns the promise) to satisfy
  // the type. The optimistic cache patch in {@code onMutate} fires synchronously regardless;
  // awaiting just keeps the prop contract intact for callers that chain off the click.
  const handleFollowTable = useCallback(async () => {
    await followMutation.mutateAsync();
  }, [followMutation]);

  const versionHandler = useCallback(() => {
    version &&
      navigate(getVersionPath(EntityType.TABLE, tableFqn, version + ''));
  }, [version, tableFqn]);

  const afterDeleteAction = useCallback(
    (isSoftDelete?: boolean) =>
      !isSoftDelete &&
      navigate(
        getEntityDetailsPath(
          EntityType.DATABASE_SCHEMA,
          getPartialNameFromTableFQN(
            tableFqn,
            [FqnPart.Service, FqnPart.Database, FqnPart.Schema],
            FQN_SEPARATOR_CHAR
          )
        )
      ),
    [tableFqn]
  );

  const updateTableDetailsState = useCallback(
    (data: DataAssetWithDomains) => {
      const updatedData = data as Table;

      setTableDetails((data) => ({
        ...(updatedData ?? data),
        version: updatedData.version,
      }));
    },
    [setTableDetails]
  );

  const updateDescriptionTagFromSuggestions = useCallback(
    (suggestion: Suggestion) => {
      setTableDetails((prev) => {
        if (!prev) {
          return;
        }

        const activeCol = findColumnByEntityLink(
          prev.fullyQualifiedName ?? '',
          prev.columns,
          suggestion.entityLink ?? ''
        );

        if (!activeCol) {
          return {
            ...prev,
            ...(suggestion.type === SuggestionType.SuggestDescription
              ? { description: suggestion.description }
              : { tags: suggestion.tagLabels }),
          };
        } else {
          const update =
            suggestion.type === SuggestionType.SuggestDescription
              ? { description: suggestion.description }
              : { tags: suggestion.tagLabels };

          // Update the column in the nested structure
          const updatedColumns = updateColumnInNestedStructure(
            prev.columns,
            activeCol.fullyQualifiedName ?? '',
            update
          );

          return {
            ...prev,
            columns: updatedColumns,
          };
        }
      });
    },
    [setTableDetails]
  );

  useEffect(() => {
    if (viewBasicPermission) {
      // Don't manually clear the cache to {@code undefined} here — that would flash a Loader
      // on every navigation between tables even when the destination is already cached.
      // {@link useQuery}'s own refetch-on-key-change handles this: a stale entry serves
      // immediately while a background refresh runs.
      fetchTaskCounts();
      fetchActivityCount();
    }
  }, [tableFqn, viewBasicPermission]);

  const loadedTableFqn = tableDetails?.fullyQualifiedName;

  // Reset on entity change so the previous table's DQ counts don't paint on the new
  // table while its DQ fetches are in flight. Without this the alerts-enabled path
  // keeps the stale badge visible until the new table's three DQ API calls resolve.
  useEffect(() => {
    setDqIndicatorCounts(EMPTY_DQ_INDICATOR_COUNTS);
  }, [loadedTableFqn]);

  // P1.2: fetchDqIndicatorCounts drives the global DQ indicator in the page chrome,
  // so it must run as soon as tableDetails resolves — deferring would mean the user could
  // miss a critical "this dataset has failing tests" indicator on first paint.
  useEffect(() => {
    if (!loadedTableFqn) {
      return;
    }
    let isCurrent = true;
    void fetchDqIndicatorCounts(() => isCurrent);

    return () => {
      isCurrent = false;
    };
  }, [loadedTableFqn, fetchDqIndicatorCounts]);

  const dqIndicatorCounts = useMemo(
    () =>
      dqIndicator?.tableFqn === tableFqn
        ? dqIndicator.counts
        : EMPTY_DQ_INDICATOR_COUNTS,
    [dqIndicator, tableFqn]
  );

  useSub(
    'updateDetails',
    (suggestion: Suggestion) => {
      updateDescriptionTagFromSuggestions(suggestion);
    },
    [tableDetails]
  );

  const updateVote = async (data: QueryVote, id: string) => {
    try {
      await updateTablesVotes(id, data);
      // Server-side {@code updateVote} mutates a relationship only — the rest of the entity
      // is unchanged. Invalidate the cache slot so the next read picks up the new vote totals
      // (a focused refetch instead of the prior full-defaultFields refetch that overwrote
      // every other field too). Background revalidation keeps current data on screen until
      // the new body arrives.
      await queryClient.invalidateQueries({ queryKey: tableCacheKey });
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  };

  const toggleTabExpanded = () => {
    setIsTabExpanded((prev) => !prev);
  };

  // Wait for permissions to resolve before deciding what to render — without this we'd flash
  // a "no permission" placeholder during the brief window before the permissions endpoint
  // returns. Once permissions are in, this gate falls through naturally. The Query permission
  // decides whether the Queries tab exists, so a deep link to it must not resolve to Schema first.
  if (isPermissionsLoading || isQueryResourcePermissionLoading) {
    return <EntityDetailsPageSkeleton />;
  }

  if (showPermissionPlaceholder) {
    return (
      <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
        <PermissionPlaceholder
          data-testid="permission-error-placeholder"
          permissionValue={t('label.view-entity', {
            entity: t('label.table-details'),
          })}
        />
      </div>
    );
  }

  // Still loading the entity itself — useQuery is mid-flight or hasn't started (e.g. the
  // FQN just changed and the new cache slot is empty). Keeps the permission-gate skeleton on
  // screen instead of swapping to a spinner between skeleton and header, or flashing the
  // missing-entity placeholder.
  if (tableLoading) {
    return <EntityDetailsPageSkeleton />;
  }

  // Fetch completed but no entity body — typically a 404 (invalid FQN) or a network error
  // that {@code tableError} surfaced. Show the missing-entity placeholder instead of
  // looping on the loader (the original page used a separate gate for this).
  if (!tableDetails) {
    return (
      <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
        <NoDataPlaceholder data-testid="no-data-placeholder" />
      </div>
    );
  }

  const renderTabs = () => (
    <Tabs
      className="tw:gap-3"
      data-testid="tabs"
      selectedKey={renderedActiveTab}
      onSelectionChange={(key) => handleTabChange(String(key))}>
      <Tabs.List
        actions={
          isExpandViewSupported && (
            <ButtonUtility
              data-testid="tab-expand-button"
              icon={isTabExpanded ? Collapse : Expand}
              size="lg"
              tooltip={isTabExpanded ? t('label.collapse') : t('label.expand')}
              onClick={toggleTabExpanded}
            />
          )
        }
        size="sm"
        type="underline"
        variant="card">
        {tabs.map(({ key, label }) => (
          <Tabs.Item id={key} key={key}>
            {label}
          </Tabs.Item>
        ))}
      </Tabs.List>
      {tabs.map(({ key, children }) => (
        <Tabs.Panel id={key} key={key}>
          {children}
        </Tabs.Panel>
      ))}
    </Tabs>
  );

  return (
    <PageLayoutV1 fillEntityTabs pageTitle={entityName}>
      <GenericProvider<Table>
        activeTab={renderedActiveTab}
        columnFqn={columnFqn}
        customizedPage={customizedPage}
        data={tableDetails}
        isTabExpanded={isTabExpanded}
        isVersionView={false}
        key={tableFqn}
        permissions={tablePermissions}
        type={EntityType.TABLE}
        onEntitySync={handleTableSync}
        onUpdate={onTableUpdate}>
        <Box direction="col" gap={3}>
          {/* Entity Heading */}
          <div data-testid="entity-page-header">
            <DataAssetsHeader
              isRecursiveDelete
              afterDeleteAction={afterDeleteAction}
              afterEntityUpdateAction={updateTableDetailsState}
              badge={
                <DataQualityIndicator
                  counts={dqIndicatorCounts}
                  tableFqn={tableFqn}
                />
              }
              breadcrumbData={breadcrumbData}
              dataAsset={tableDetails}
              entityType={EntityType.TABLE}
              extraDropdownContent={extraDropdownContent}
              openTaskCount={feedCount.openTaskCount}
              permissions={tablePermissions}
              onCertificationUpdate={onCertificationUpdate}
              onDisplayNameUpdate={handleDisplayNameUpdate}
              onFollowClick={handleFollowTable}
              onOwnerUpdate={handleUpdateOwner}
              onRestoreDataAsset={handleRestoreTable}
              onTierUpdate={onTierUpdate}
              onUpdateRetentionPeriod={handleUpdateRetentionPeriod}
              onUpdateVote={updateVote}
              onVersionClick={versionHandler}
            />
          </div>
          {/* Entity Tabs */}
          <div className="entity-details-page-tabs">{renderTabs()}</div>
          <LimitWrapper resource="table">
            <></>
          </LimitWrapper>
        </Box>
      </GenericProvider>
    </PageLayoutV1>
  );
};

export default withActivityFeed(TableDetailsPageV1);
