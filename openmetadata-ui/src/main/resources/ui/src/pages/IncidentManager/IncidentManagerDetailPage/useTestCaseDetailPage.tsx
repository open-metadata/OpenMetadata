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
import { Dimension } from '@openmetadata/ui-core-components/icons';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { compare, Operation as PatchOperation } from 'fast-json-patch';
import { isUndefined, toString } from 'lodash';
import { ReactNode, useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { ManageButtonItemLabel } from '../../../components/common/ManageButtonContentItem/ManageButtonContentItem.component';
import { EntityName } from '../../../components/Modals/EntityNameModal/EntityNameModal.interface';
import { FEED_COUNT_INITIAL_DATA } from '../../../constants/entity.constants';
import { EntityField } from '../../../constants/Feeds.constants';
import { OperationPermission } from '../../../context/PermissionProvider/PermissionProvider.interface';
import { EntityTabs, EntityType } from '../../../enums/entity.enum';
import { ResourceEntity } from '../../../enums/permissions.enum';
import {
  ChangeDescription,
  EntityReference,
  TestCase,
} from '../../../generated/tests/testCase';
import { EntityHistory } from '../../../generated/type/entityHistory';
import useCustomLocation from '../../../hooks/useCustomLocation/useCustomLocation';
import { useEntityPermissions } from '../../../hooks/useEntityPermissions/useEntityPermissions';
import { useFqn } from '../../../hooks/useFqn';
import { FeedCounts } from '../../../interface/feed.interface';
import {
  testCaseQueryFn,
  testCaseQueryKey,
} from '../../../rest/queries/incidentManagerQuery';
import {
  getTestCaseVersionDetails,
  getTestCaseVersionList,
  restoreTestCase,
  updateTestCaseById,
} from '../../../rest/testAPI';
import { getRenderedActiveTab } from '../../../utils/CustomizePage/CustomizePageEntityTabUtils';
import { getEntityVersionByField } from '../../../utils/EntityVersionUtilsPure';
import {
  fetchEntityTaskCountsInto,
  getFeedCounts,
} from '../../../utils/FeedUtilsPure';
import observabilityRouterClassBase from '../../../utils/ObservabilityRouterClassBase';
import { showErrorToast, showSuccessToast } from '../../../utils/ToastUtils';
import { useRequiredParams } from '../../../utils/useRequiredParams';
import { TestCasePageTabs } from '../IncidentManager.interface';
import testCaseClassBase, { TestCaseTabType } from './TestCaseClassBase';
import { keepFetchedOnlyFields, useTestCaseStore } from './useTestCase.store';

export interface UseTestCaseDetailPageProps {
  isVersionPage?: boolean;
}

export interface UseTestCaseDetailPageResult {
  testCase: TestCase | undefined;
  testCaseFQN: string;
  isLoading: boolean;
  testCasePermission: OperationPermission | undefined;
  hasViewPermission: boolean | undefined;
  hasEditPermission: boolean | undefined;
  hasDeletePermission: boolean | undefined;
  editDisplayNamePermission: boolean | undefined;
  canRestorePermission: boolean;
  feedCount: FeedCounts;
  displayName: string | undefined;
  tabs: TestCaseTabType[];
  activeTab: EntityTabs | TestCasePageTabs;
  handleTabChange: (activeKey: string) => void;
  isExpandViewSupported: boolean;
  isTabExpanded: boolean;
  toggleTabExpanded: () => void;
  version: string;
  versionList: EntityHistory;
  versionHandler: (newVersion?: string) => void;
  onVersionClick: () => void;
  isDimensionPage: boolean;
  dimensionKey: string | undefined;
  isDimensionEdit: boolean;
  setIsDimensionEdit: (isDimensionEdit: boolean) => void;
  handleCancelDimension: () => void;
  extraDropdownContent: Array<{
    key: string;
    label: ReactNode;
    onClick: () => void;
  }>;
  handleOwnerChange: (owners?: EntityReference[]) => Promise<void>;
  handleDisplayNameChange: (entityName?: EntityName) => Promise<void>;
  handleRestore: () => Promise<boolean>;
  getEntityFeedCount: () => void;
  mergeTestCase: (testCase: TestCase) => void;
}

/**
 * Data + handlers for the test-case detail page (details, version, and
 * dimension variants). Shared by the OSS antd renderer
 * (IncidentManagerDetailPage) and the AskCollate AI renderer — chrome
 * (breadcrumbs, tab labels, layout) stays in each renderer.
 */
export const useTestCaseDetailPage = ({
  isVersionPage = false,
}: UseTestCaseDetailPageProps = {}): UseTestCaseDetailPageResult => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const location = useCustomLocation();
  const queryClient = useQueryClient();

  const {
    tab: urlTab = TestCasePageTabs.TEST_CASE_RESULTS,
    version,
    dimensionKey,
  } = useRequiredParams<{
    tab: EntityTabs;
    version: string;
    dimensionKey?: string;
  }>();

  const { fqn: testCaseFQN } = useFqn();
  const isDimensionPage = Boolean(dimensionKey);

  const {
    setIsLoading,
    setTestCase,
    mergeTestCase,
    testCase,
    reset,
    setTestCasePermission,
    setIsPermissionLoading,
    isTabExpanded,
    setIsTabExpanded,
  } = useTestCaseStore();
  const [feedCount, setFeedCount] = useState<FeedCounts>(
    FEED_COUNT_INITIAL_DATA
  );
  const [versionList, setVersionList] = useState<EntityHistory>({
    entityType: EntityType.TEST_CASE,
    versions: [],
  });
  const [isDimensionEdit, setIsDimensionEdit] = useState<boolean>(false);

  // Fetch-owner: this hook is the sole writer of the store's testCasePermission/
  // isPermissionLoading (see the sync effects below) — useTestCaseResultTab.tsx and
  // useTestCaseIncidentHeader.ts (Task 8 Batch 6) read testCasePermission back off the
  // store as a raw OperationPermission and derive their own flags, so the store must keep
  // receiving the raw object, not just the named flags this hook consumes locally.
  // canEditDisplayName is an explicit-deny-wins fix, same precedent as canViewBasic
  // (Task 6 Finding 1): a field-specific deny now wins over a broader EditAll grant.
  // Soft-delete support (base commit fa824bf1b4): every edit-family flag must go false once
  // the test case itself is deleted, EXCEPT canRestorePermission (offered only on a deleted
  // row, so it must stay ungated — same `ungatedFlags` precedent as
  // DataAssetsHeader.component.tsx). `useEntityPermissions`'s own `deleted` option isn't used
  // here since `canRestorePermission` needs the same underlying `canEditAll` read left
  // ungated; instead each flag is gated individually below, matching upstream's
  // `!isDeleted && ...` reads 1:1.
  const isDeleted = Boolean(testCase?.deleted);

  const {
    permissions: testCasePermission,
    isLoading: isPermissionLoading,
    error: permissionsError,
    hasViewAccess: hasViewPermission,
    canEditAll,
    canEditDisplayName,
    canDelete,
  } = useEntityPermissions(ResourceEntity.TEST_CASE, testCaseFQN, {
    enabled: Boolean(testCaseFQN),
  });

  const hasEditPermission = !isDeleted && canEditAll;
  const editDisplayNamePermission = !isDeleted && canEditDisplayName;
  const hasDeletePermission = !isDeleted && canDelete;
  const canRestorePermission = canEditAll;

  useEffect(() => {
    if (permissionsError) {
      showErrorToast(permissionsError as AxiosError);
    }
  }, [permissionsError]);

  // Mirror into the Zustand store — the pre-existing single source of truth for the
  // other IncidentManager hooks/components that read testCasePermission directly off
  // {@code useTestCaseStore()} rather than from this hook's return value. Gated on
  // `!isPermissionLoading` so the store keeps its old "undefined until populated"
  // contract instead of eagerly writing the hook's DEFAULT_ENTITY_PERMISSION placeholder.
  useEffect(() => {
    setIsPermissionLoading(isPermissionLoading);
  }, [isPermissionLoading, setIsPermissionLoading]);

  useEffect(() => {
    if (!isPermissionLoading) {
      setTestCasePermission(testCasePermission);
    }
  }, [testCasePermission, isPermissionLoading, setTestCasePermission]);

  const testCaseFields = useMemo(() => testCaseClassBase.getFields(), []);

  const testCaseCacheKey = useMemo(
    () => testCaseQueryKey(testCaseFQN, testCaseFields),
    [testCaseFQN, testCaseFields]
  );

  const {
    data: testCaseData,
    isLoading: testCaseLoading,
    error: testCaseError,
  } = useQuery({
    queryKey: testCaseCacheKey,
    queryFn: testCaseQueryFn(testCaseFQN, testCaseFields),
    enabled: Boolean(testCaseFQN && hasViewPermission && !isPermissionLoading),
  });

  const setEntityDetails = useCallback(
    (
      updater:
        | TestCase
        | undefined
        | ((prev: TestCase | undefined) => TestCase | undefined)
    ) => {
      queryClient.setQueryData<TestCase | undefined>(testCaseCacheKey, updater);
    },
    [queryClient, testCaseCacheKey]
  );

  // Mirror query data into the Zustand store so child components
  // (TestCaseResultTab, IncidentTab, page header) — which read directly from
  // {@code useTestCaseStore} — continue to receive updates without having to
  // be migrated to React Query themselves.
  useEffect(() => {
    if (testCaseData) {
      testCaseClassBase.setShowSqlQueryTab(
        !isUndefined(testCaseData.inspectionQuery)
      );
      setTestCase(testCaseData);
    }
  }, [testCaseData, setTestCase]);

  useEffect(() => {
    setIsLoading(testCaseLoading);
  }, [testCaseLoading, setIsLoading]);

  useEffect(() => {
    if (testCaseError) {
      showErrorToast(
        testCaseError as AxiosError,
        t('server.entity-fetch-error', { entity: t('label.test-case') })
      );
    }
  }, [testCaseError, t]);

  useEffect(() => {
    if (!isVersionPage || !testCaseData?.id) {
      return;
    }
    getTestCaseVersionList(testCaseData.id)
      .then(setVersionList)
      .catch((error) => showErrorToast(error as AxiosError));
  }, [isVersionPage, testCaseData?.id]);

  const toggleTabExpanded = useCallback(() => {
    setIsTabExpanded(!isTabExpanded);
  }, [isTabExpanded, setIsTabExpanded]);

  const tabs = useMemo(() => {
    const isDimensionalityTabVisible =
      testCase?.dimensionColumns && testCase.dimensionColumns.length > 0;

    return testCaseClassBase.getTab(
      feedCount.openTaskCount,
      isVersionPage,
      isDimensionalityTabVisible
    );
  }, [
    feedCount.openTaskCount,
    testCaseClassBase.showSqlQueryTab,
    testCase?.dimensionColumns,
    isVersionPage,
  ]);

  // The URL tab may not be rendered (e.g. `issues` on a version page), so every
  // consumer reads the tab actually on screen; navigation keeps the URL tab.
  const activeTab = useMemo(
    () =>
      getRenderedActiveTab<EntityTabs | TestCasePageTabs>(
        tabs,
        urlTab,
        TestCasePageTabs.TEST_CASE_RESULTS
      ),
    [tabs, urlTab]
  );

  const isExpandViewSupported =
    activeTab === TestCasePageTabs.TEST_CASE_RESULTS;

  const handleTabChange = (activeKey: string) => {
    if (activeKey !== activeTab) {
      const testCaseDetailsPath = isDimensionPage
        ? observabilityRouterClassBase.getTestCaseDimensionsDetailPagePath(
            testCaseFQN,
            dimensionKey || '',
            activeKey as TestCasePageTabs
          )
        : observabilityRouterClassBase.getTestCaseDetailPagePath(
            testCaseFQN,
            activeKey as TestCasePageTabs
          );

      navigate(
        isVersionPage
          ? observabilityRouterClassBase.getTestCaseVersionPath(
              testCaseFQN,
              version,
              activeKey
            )
          : testCaseDetailsPath,
        { state: location.state }
      );
    }
  };
  const updateTestCase = useCallback(
    async (id: string, patch: PatchOperation[]) => {
      if (testCase?.deleted) {
        return;
      }

      try {
        const res = await updateTestCaseById(id, patch);
        setEntityDetails((prev) => keepFetchedOnlyFields(prev, res));
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    },
    [setEntityDetails, testCase?.deleted]
  );

  const handleRestore = useCallback(async () => {
    if (!testCase?.id) {
      return false;
    }

    try {
      const restoredTestCase = await restoreTestCase(testCase.id);
      setEntityDetails((prev) => keepFetchedOnlyFields(prev, restoredTestCase));
      showSuccessToast(
        t('server.restore-entity-success', {
          entity: testCase.displayName ?? testCase.name,
        })
      );

      return true;
    } catch (error) {
      showErrorToast(error as AxiosError);

      return false;
    }
  }, [setEntityDetails, t, testCase]);
  const handleOwnerChange = async (owners?: EntityReference[]) => {
    if (testCase) {
      const updatedTestCase = {
        ...testCase,
        owners,
      };
      const jsonPatch = compare(testCase, updatedTestCase);

      if (jsonPatch.length && testCase.id) {
        await updateTestCase(testCase.id, jsonPatch);
      }
    }
  };

  const handleDisplayNameChange = async (entityName?: EntityName) => {
    try {
      if (testCase) {
        const updatedTestCase = {
          ...testCase,
          ...entityName,
        };
        const jsonPatch = compare(testCase, updatedTestCase);

        if (jsonPatch.length && testCase.id) {
          await updateTestCase(testCase.id, jsonPatch);
        }
      }
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  };

  const handleFeedCount = useCallback((data: FeedCounts) => {
    setFeedCount(data);
  }, []);

  const getEntityFeedCount = useCallback(() => {
    getFeedCounts(EntityType.TEST_CASE, testCaseFQN, handleFeedCount);
  }, [testCaseFQN]);

  // Only the open-task count is used here (tab badge); skip the
  // activity-events fetch that getFeedCounts would bundle in.
  const fetchTaskCounts = useCallback(() => {
    if (testCaseFQN) {
      fetchEntityTaskCountsInto(testCaseFQN, setFeedCount);
    }
  }, [testCaseFQN]);

  const handleCancelDimension = useCallback(
    () => setIsDimensionEdit(false),
    []
  );

  const onVersionClick = () => {
    navigate(
      isVersionPage
        ? observabilityRouterClassBase.getTestCaseDetailPagePath(testCaseFQN)
        : observabilityRouterClassBase.getTestCaseVersionPath(
            testCaseFQN,
            toString(testCase?.version) ?? '',
            urlTab
          ),
      { state: location.state }
    );
  };

  const versionHandler = useCallback(
    (newVersion = version) => {
      navigate(
        observabilityRouterClassBase.getTestCaseVersionPath(
          testCaseFQN,
          toString(newVersion),
          urlTab
        ),
        { state: location.state }
      );
    },
    [testCaseFQN, urlTab, location.state]
  );
  // The store outlives this page, so a response that lands after the user left
  // this version (signal aborted) would put a snapshot nobody is viewing on screen.
  const fetchCurrentVersion = useCallback(
    async (id: string, signal: AbortSignal) => {
      try {
        const response = await getTestCaseVersionDetails(id, version);
        if (!signal.aborted) {
          setTestCase(response);
        }
      } catch (error) {
        if (!signal.aborted) {
          showErrorToast(error as AxiosError);
        }
      }
    },
    [version, setTestCase]
  );

  const displayName = useMemo(() => {
    return isVersionPage
      ? getEntityVersionByField(
          testCase?.changeDescription as ChangeDescription,
          EntityField.DISPLAYNAME,
          testCase?.displayName
        )
      : testCase?.displayName;
  }, [testCase?.changeDescription, testCase?.displayName, isVersionPage]);

  useEffect(() => {
    if (hasViewPermission && testCaseFQN) {
      fetchTaskCounts();
    }

    return () => {
      reset();
      testCaseClassBase.setShowSqlQueryTab(false);
    };
  }, [testCaseFQN, hasViewPermission]);

  useEffect(() => {
    const controller = new AbortController();

    if (testCase?.id && isVersionPage) {
      fetchCurrentVersion(testCase.id, controller.signal);
    }

    return () => controller.abort();
  }, [testCase?.id, isVersionPage, fetchCurrentVersion]);

  const extraDropdownContent = useMemo(() => {
    const isColumn = testCase?.entityLink.includes('::columns::');

    if (!hasEditPermission || isVersionPage || !isColumn) {
      return [];
    }

    return [
      {
        key: 'edit-dimensions',
        label: (
          <ManageButtonItemLabel
            description={t('message.edit-dimension-description')}
            icon={Dimension}
            id="profiler-setting-button"
            name={t('label.dimension-plural')}
          />
        ),
        onClick: () => setIsDimensionEdit(true),
      },
    ];
  }, [t, hasEditPermission, isVersionPage, testCase?.entityLink]);

  return {
    testCase,
    testCaseFQN,
    isLoading: isPermissionLoading || testCaseLoading,
    testCasePermission,
    hasViewPermission,
    hasEditPermission,
    hasDeletePermission,
    editDisplayNamePermission,
    canRestorePermission,
    feedCount,
    displayName,
    tabs,
    activeTab,
    handleTabChange,
    isExpandViewSupported,
    isTabExpanded,
    toggleTabExpanded,
    version,
    versionList,
    versionHandler,
    onVersionClick,
    isDimensionPage,
    dimensionKey,
    isDimensionEdit,
    setIsDimensionEdit,
    handleCancelDimension,
    extraDropdownContent,
    handleOwnerChange,
    handleDisplayNameChange,
    handleRestore,
    getEntityFeedCount,
    mergeTestCase,
  };
};
