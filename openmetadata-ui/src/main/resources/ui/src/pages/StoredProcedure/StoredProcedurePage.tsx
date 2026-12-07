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
import { useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { withActivityFeed } from '../../components/AppRouter/withActivityFeed';
import NoDataPlaceholder from '../../components/common/EmptyPlaceholder/NoDataPlaceholder';
import PermissionPlaceholder from '../../components/common/EmptyPlaceholder/PermissionPlaceholder';
import { GenericProvider } from '../../components/Customization/GenericProvider/GenericProvider';
import { DataAssetsHeader } from '../../components/DataAssets/DataAssetsHeader/DataAssetsHeader.component';
import { DataAssetWithDomains } from '../../components/DataAssets/DataAssetsHeader/DataAssetsHeader.interface';
import EntityDetailsPageSkeleton from '../../components/Entity/EntityDetailsPageSkeleton/EntityDetailsPageSkeleton';
import { EntityName } from '../../components/Modals/EntityNameModal/EntityNameModal.interface';
import PageLayoutV1 from '../../components/PageLayoutV1/PageLayoutV1';
import { FQN_SEPARATOR_CHAR } from '../../constants/char.constants';
import { ROUTES } from '../../constants/constants';
import { FEED_COUNT_INITIAL_DATA } from '../../constants/entity.constants';
import { ClientErrors } from '../../enums/Axios.enum';
import { EntityTabs, EntityType, FqnPart } from '../../enums/entity.enum';
import { ResourceEntity } from '../../enums/permissions.enum';
import { Tag } from '../../generated/entity/classification/tag';
import {
  StoredProcedure,
  StoredProcedureCodeObject,
} from '../../generated/entity/data/storedProcedure';
import { PageType } from '../../generated/system/ui/page';
import LimitWrapper from '../../hoc/LimitWrapper';
import { useApplicationStore } from '../../hooks/useApplicationStore';
import { useCustomPages } from '../../hooks/useCustomPages';
import { useEntityPermissions } from '../../hooks/useEntityPermissions/useEntityPermissions';
import { useFqn } from '../../hooks/useFqn';
import { QueryVote } from '../../interface/entity/vote.interface';
import { FeedCounts } from '../../interface/feed.interface';
import {
  storedProcedureQueryFn,
  storedProcedureQueryKey,
} from '../../rest/queries/storedProcedureQuery';
import {
  addStoredProceduresFollower,
  patchStoredProceduresDetails,
  removeStoredProceduresFollower,
  restoreStoredProcedures,
  updateStoredProcedureVotes,
} from '../../rest/storedProceduresAPI';
import {
  checkIfExpandViewSupported,
  getDetailsTabWithNewLabel,
  getRenderedActiveTab,
  getTabLabelMapFromTabs,
} from '../../utils/CustomizePage/CustomizePageEntityTabUtils';
import { getEntityName } from '../../utils/EntityNameUtils';
import {
  fetchEntityActivityCountInto,
  fetchEntityTaskCountsInto,
  getFeedCounts,
} from '../../utils/FeedUtilsPure';
import { getPartialNameFromTableFQN } from '../../utils/FqnUtils';
import { addToRecentViewed } from '../../utils/RecentActivityUtils';
import { getEntityDetailsPath, getVersionPath } from '../../utils/RouterUtils';
import {
  getStoredProcedureDetailsPageTabs,
  STORED_PROCEDURE_DEFAULT_FIELDS,
} from '../../utils/StoredProceduresUtils';
import { getTagsWithoutTier, getTierTags } from '../../utils/TablePureUtils';
import {
  updateCertificationTag,
  updateTierTag,
} from '../../utils/TagsPureUtils';
import { showErrorToast, showSuccessToast } from '../../utils/ToastUtils';
import { useRequiredParams } from '../../utils/useRequiredParams';
const StoredProcedurePage = () => {
  const { t } = useTranslation();
  const { currentUser } = useApplicationStore();
  const USER_ID = currentUser?.id ?? '';
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const { tab: activeTab = EntityTabs.CODE } = useRequiredParams<{
    tab: EntityTabs;
  }>();

  const { entityFqn: decodedStoredProcedureFQN } = useFqn({
    type: EntityType.STORED_PROCEDURE,
  });

  // Full fetch-owner conversion (TableDetailsPageV1.tsx precedent): the old raw expressions
  // never gated editCustomAttributePermission/editLineagePermission on `deleted` (the
  // separate `deleted` field is passed straight through to
  // getStoredProcedureDetailsPageTabs instead), so this call is deliberately ungated — no
  // `deleted` option — to avoid introducing gating that wasn't there before.
  // editCustomAttributePermission/editLineagePermission are also an explicit-deny-wins fix,
  // same precedent as canViewBasic (Task 6 Finding 1): a field-specific deny now wins over a
  // broader EditAll grant.
  const {
    permissions: storedProcedurePermissions,
    isLoading: permissionsLoading,
    error: permissionsError,
    hasViewAccess: viewBasicPermission,
    canViewAll: viewAllPermission,
    canEditCustomFields: editCustomAttributePermission,
    canEditLineage: editLineagePermission,
    canViewCustomFields: viewCustomPropertiesPermission,
  } = useEntityPermissions(
    ResourceEntity.STORED_PROCEDURE,
    decodedStoredProcedureFQN
  );

  useEffect(() => {
    if (permissionsError) {
      showErrorToast(
        t('server.fetch-entity-permissions-error', {
          entity: t('label.resource-permission-lowercase'),
        })
      );
    }
  }, [permissionsError]);

  const [isTabExpanded, setIsTabExpanded] = useState(false);
  const { customizedPage, isLoading: loading } = useCustomPages(
    PageType.StoredProcedure
  );
  const [feedCount, setFeedCount] = useState<FeedCounts>(
    FEED_COUNT_INITIAL_DATA
  );

  const storedProcedureCacheKey = useMemo(
    () =>
      storedProcedureQueryKey(
        decodedStoredProcedureFQN,
        STORED_PROCEDURE_DEFAULT_FIELDS
      ),
    [decodedStoredProcedureFQN]
  );

  const isStoredProcedureQueryEnabled = useMemo(
    () =>
      Boolean(
        decodedStoredProcedureFQN && viewBasicPermission && !permissionsLoading
      ),
    [decodedStoredProcedureFQN, viewBasicPermission, permissionsLoading]
  );

  const {
    data: storedProcedure,
    isLoading: storedProcedureLoading,
    error: storedProcedureError,
  } = useQuery({
    queryKey: storedProcedureCacheKey,
    queryFn: storedProcedureQueryFn(
      decodedStoredProcedureFQN,
      STORED_PROCEDURE_DEFAULT_FIELDS
    ),
    enabled: isStoredProcedureQueryEnabled,
  });

  useEffect(() => {
    if (!storedProcedureError) {
      return;
    }
    const status = (storedProcedureError as AxiosError | undefined)?.response
      ?.status;
    if (status === ClientErrors.FORBIDDEN) {
      navigate(ROUTES.FORBIDDEN, { replace: true });
    }
  }, [storedProcedureError, navigate]);

  useEffect(() => {
    if (!storedProcedure) {
      return;
    }
    addToRecentViewed({
      displayName: getEntityName(storedProcedure),
      entityType: EntityType.STORED_PROCEDURE,
      fqn: storedProcedure.fullyQualifiedName ?? '',
      serviceType: storedProcedure.serviceType,
      timestamp: 0,
      id: storedProcedure.id ?? '',
    });
  }, [storedProcedure]);

  const setStoredProcedure = useCallback(
    (
      updater:
        | StoredProcedure
        | undefined
        | ((prev: StoredProcedure | undefined) => StoredProcedure | undefined)
    ) => {
      queryClient.setQueryData<StoredProcedure | undefined>(
        storedProcedureCacheKey,
        updater
      );
    },
    [queryClient, storedProcedureCacheKey]
  );

  const refetchStoredProcedureDetails = useCallback(
    () => queryClient.invalidateQueries({ queryKey: storedProcedureCacheKey }),
    [queryClient, storedProcedureCacheKey]
  );

  const {
    id: storedProcedureId = '',
    followers,
    owners,
    tags,
    version,
    code,
    deleted,
    entityName,
    entityFQN,
  } = useMemo(() => {
    return {
      ...storedProcedure,
      tier: getTierTags(storedProcedure?.tags ?? []),
      tags: getTagsWithoutTier(storedProcedure?.tags ?? []),
      entityName: getEntityName(storedProcedure),
      entityFQN: storedProcedure?.fullyQualifiedName ?? '',
      code:
        (storedProcedure?.storedProcedureCode as StoredProcedureCodeObject)
          ?.code ?? '',
    };
  }, [storedProcedure]);

  const { isFollowing } = useMemo(() => {
    return {
      isFollowing: followers?.some(({ id }) => id === USER_ID),
    };
  }, [followers, USER_ID]);

  const handleFeedCount = useCallback((data: FeedCounts) => {
    setFeedCount(data);
  }, []);

  const getEntityFeedCount = () => {
    getFeedCounts(
      EntityType.STORED_PROCEDURE,
      decodedStoredProcedureFQN,
      handleFeedCount
    );
  };

  const fetchTaskCounts = useCallback(() => {
    if (decodedStoredProcedureFQN) {
      fetchEntityTaskCountsInto(decodedStoredProcedureFQN, setFeedCount);
    }
  }, [decodedStoredProcedureFQN]);

  const fetchActivityCount = useCallback(() => {
    if (decodedStoredProcedureFQN) {
      fetchEntityActivityCountInto(
        EntityType.STORED_PROCEDURE,
        decodedStoredProcedureFQN,
        setFeedCount
      );
    }
  }, [decodedStoredProcedureFQN]);

  const versionHandler = useCallback(() => {
    version &&
      navigate(
        getVersionPath(
          EntityType.STORED_PROCEDURE,
          decodedStoredProcedureFQN,
          version + ''
        )
      );
  }, [decodedStoredProcedureFQN, version]);

  const saveUpdatedStoredProceduresData = useCallback(
    (updatedData: StoredProcedure) => {
      if (!storedProcedure) {
        return updatedData;
      }
      const jsonPatch = compare(storedProcedure ?? '', updatedData);

      return patchStoredProceduresDetails(storedProcedureId ?? '', jsonPatch);
    },
    [storedProcedure, storedProcedureId]
  );

  const handleStoreProcedureUpdate = async (
    updatedData: StoredProcedure,
    key?: keyof StoredProcedure
  ) => {
    try {
      const res = await saveUpdatedStoredProceduresData(updatedData);

      setStoredProcedure((previous) => {
        if (!previous) {
          return;
        }

        return {
          ...previous,
          ...res,
          ...(key && { [key]: res[key] }),
        };
      });
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  };

  const followMutation = useMutation<
    void,
    AxiosError,
    void,
    { previous: StoredProcedure | undefined }
  >({
    mutationFn: async () => {
      if (!storedProcedureId) {
        return;
      }
      if (isFollowing) {
        await removeStoredProceduresFollower(storedProcedureId, USER_ID);
      } else {
        await addStoredProceduresFollower(storedProcedureId, USER_ID);
      }
    },
    onMutate: async () => {
      await queryClient.cancelQueries({ queryKey: storedProcedureCacheKey });
      const previous = queryClient.getQueryData<StoredProcedure | undefined>(
        storedProcedureCacheKey
      );
      queryClient.setQueryData<StoredProcedure | undefined>(
        storedProcedureCacheKey,
        (prev) => {
          if (!prev) {
            return prev;
          }
          const currentFollowers = prev.followers ?? [];
          if (isFollowing) {
            return {
              ...prev,
              followers: currentFollowers.filter(({ id }) => id !== USER_ID),
            };
          }

          return {
            ...prev,
            followers: [
              ...currentFollowers,
              { id: USER_ID, type: 'user' },
            ] as StoredProcedure['followers'],
          };
        }
      );

      return { previous };
    },
    onError: (error, _variables, context) => {
      if (context?.previous !== undefined) {
        queryClient.setQueryData<StoredProcedure | undefined>(
          storedProcedureCacheKey,
          context.previous
        );
      }
      showErrorToast(
        error as AxiosError,
        isFollowing
          ? t('server.entity-unfollow-error', {
              entity: getEntityName(storedProcedure),
            })
          : t('server.entity-follow-error', {
              entity: getEntityName(storedProcedure),
            })
      );
    },
    onSettled: () => {
      queryClient.invalidateQueries({ queryKey: storedProcedureCacheKey });
    },
  });

  const handleDisplayNameUpdate = async (data: EntityName) => {
    if (!storedProcedure) {
      return;
    }
    const updatedData = { ...storedProcedure, displayName: data.displayName };
    await handleStoreProcedureUpdate(updatedData, 'displayName');
  };

  const handleFollow = useCallback(async () => {
    await followMutation.mutateAsync();
  }, [followMutation]);

  const handleUpdateOwner = useCallback(
    async (newOwner?: StoredProcedure['owners']) => {
      if (!storedProcedure) {
        return;
      }
      const updatedEntityDetails = {
        ...storedProcedure,
        owners: newOwner,
      };
      await handleStoreProcedureUpdate(updatedEntityDetails, 'owners');
    },
    [owners, storedProcedure]
  );

  const handleToggleDelete = (version?: number) => {
    setStoredProcedure((prev) => {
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

  const handleRestoreStoredProcedures = async () => {
    try {
      const { version: newVersion } = await restoreStoredProcedures(
        storedProcedureId
      );
      showSuccessToast(
        t('message.restore-entities-success', {
          entity: t('label.stored-procedure-plural'),
        })
      );
      handleToggleDelete(newVersion);

      return true;
    } catch (error) {
      showErrorToast(
        error as AxiosError,
        t('message.restore-entities-error', {
          entity: t('label.stored-procedure-plural'),
        })
      );

      return false;
    }
  };

  const onTierUpdate = useCallback(
    async (newTier?: Tag) => {
      if (storedProcedure) {
        const tierTag: StoredProcedure['tags'] = updateTierTag(tags, newTier);
        const updatedDetails = {
          ...storedProcedure,
          tags: tierTag,
        };

        await handleStoreProcedureUpdate(updatedDetails, 'tags');
      }
    },
    [storedProcedure, tags]
  );

  const afterDeleteAction = useCallback(
    (isSoftDelete?: boolean) =>
      !isSoftDelete &&
      navigate(
        getEntityDetailsPath(
          EntityType.DATABASE_SCHEMA,
          getPartialNameFromTableFQN(
            decodedStoredProcedureFQN,
            [FqnPart.Service, FqnPart.Database, FqnPart.Schema],
            FQN_SEPARATOR_CHAR
          )
        )
      ),
    [decodedStoredProcedureFQN, navigate]
  );

  const afterDomainUpdateAction = useCallback(
    (data: DataAssetWithDomains) => {
      const updatedData = data as StoredProcedure;

      setStoredProcedure((prev) => ({
        ...(updatedData ?? prev),
        version: updatedData.version,
      }));
    },
    [setStoredProcedure]
  );

  const handleTabChange = (activeKey: EntityTabs) => {
    if (activeKey !== activeTab) {
      navigate(
        getEntityDetailsPath(
          EntityType.STORED_PROCEDURE,
          decodedStoredProcedureFQN,
          activeKey
        )
      );
    }
  };

  const onExtensionUpdate = useCallback(
    async (updatedData: StoredProcedure) => {
      if (storedProcedure) {
        const response = await saveUpdatedStoredProceduresData({
          ...storedProcedure,
          extension: updatedData.extension,
        });
        setStoredProcedure((prev) => {
          if (!prev) {
            return prev;
          }

          return {
            ...prev,
            extension: response.extension,
          };
        });
      }
    },
    [saveUpdatedStoredProceduresData, storedProcedure, setStoredProcedure]
  );

  const tabs = useMemo(() => {
    const tabLabelMap = getTabLabelMapFromTabs(customizedPage?.tabs);

    const tabs = getStoredProcedureDetailsPageTabs({
      activeTab,
      feedCount,
      decodedStoredProcedureFQN,
      entityName,
      code,
      deleted: deleted ?? false,
      owners: owners ?? [],
      storedProcedure: storedProcedure as StoredProcedure,
      editLineagePermission,
      editCustomAttributePermission,
      viewAllPermission,
      viewCustomPropertiesPermission,
      onExtensionUpdate,
      getEntityFeedCount: getEntityFeedCount,
      fetchStoredProcedureDetails: refetchStoredProcedureDetails,
      handleFeedCount: handleFeedCount,
      labelMap: tabLabelMap,
    });

    const updatedTabs = getDetailsTabWithNewLabel(
      tabs,
      customizedPage?.tabs,
      EntityTabs.CODE
    );

    return updatedTabs;
  }, [
    customizedPage?.tabs,
    code,
    deleted,
    feedCount.totalCount,
    activeTab,
    entityFQN,
    entityName,
    storedProcedure,
    decodedStoredProcedureFQN,
    editLineagePermission,
    editCustomAttributePermission,
    viewAllPermission,
    viewCustomPropertiesPermission,
    onExtensionUpdate,
    getEntityFeedCount,
    refetchStoredProcedureDetails,
    handleFeedCount,
  ]);

  const toggleTabExpanded = () => {
    setIsTabExpanded(!isTabExpanded);
  };

  const isExpandViewSupported = useMemo(
    () =>
      checkIfExpandViewSupported(tabs[0], activeTab, PageType.StoredProcedure),
    [tabs[0], activeTab]
  );

  const updateVote = async (data: QueryVote, id: string) => {
    try {
      await updateStoredProcedureVotes(id, data);
      await queryClient.invalidateQueries({
        queryKey: storedProcedureCacheKey,
      });
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  };

  const onCertificationUpdate = useCallback(
    async (newCertification?: Tag) => {
      if (storedProcedure) {
        const certificationTag: StoredProcedure['certification'] =
          updateCertificationTag(newCertification);
        const updatedStoredProcedureDetails = {
          ...storedProcedure,
          certification: certificationTag,
        };

        await handleStoreProcedureUpdate(
          updatedStoredProcedureDetails,
          'certification'
        );
      }
    },
    [storedProcedure, handleStoreProcedureUpdate]
  );

  useEffect(() => {
    if (viewBasicPermission) {
      fetchTaskCounts();
      fetchActivityCount();
    }
  }, [decodedStoredProcedureFQN, viewBasicPermission]);

  const isPageLoading = useMemo(
    () => permissionsLoading || loading || storedProcedureLoading,
    [permissionsLoading, loading, storedProcedureLoading]
  );

  if (isPageLoading) {
    return <EntityDetailsPageSkeleton />;
  }

  if (!viewBasicPermission) {
    return (
      <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
        <PermissionPlaceholder
          data-testid="permission-error-placeholder"
          permissionValue={t('label.view-entity', {
            entity: t('label.stored-procedure'),
          })}
        />
      </div>
    );
  }

  if (storedProcedureError || !storedProcedure) {
    return (
      <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
        <NoDataPlaceholder data-testid="no-data-placeholder" />
      </div>
    );
  }

  return (
    <PageLayoutV1 fillEntityTabs pageTitle={entityName}>
      <Box direction="col" gap={3}>
        <div data-testid="entity-page-header">
          <DataAssetsHeader
            isRecursiveDelete
            afterDeleteAction={afterDeleteAction}
            afterEntityUpdateAction={afterDomainUpdateAction}
            dataAsset={storedProcedure}
            entityType={EntityType.STORED_PROCEDURE}
            openTaskCount={feedCount.openTaskCount}
            permissions={storedProcedurePermissions}
            onCertificationUpdate={onCertificationUpdate}
            onDisplayNameUpdate={handleDisplayNameUpdate}
            onFollowClick={handleFollow}
            onOwnerUpdate={handleUpdateOwner}
            onRestoreDataAsset={handleRestoreStoredProcedures}
            onTierUpdate={onTierUpdate}
            onUpdateVote={updateVote}
            onVersionClick={versionHandler}
          />
        </div>

        <GenericProvider<StoredProcedure>
          customizedPage={customizedPage}
          data={storedProcedure}
          isTabExpanded={isTabExpanded}
          permissions={storedProcedurePermissions}
          type={EntityType.STORED_PROCEDURE}
          onUpdate={handleStoreProcedureUpdate}>
          {/* Entity Tabs */}
          <div className="entity-details-page-tabs">
            <Tabs
              className="tw:gap-3"
              data-testid="tabs"
              selectedKey={getRenderedActiveTab(tabs, activeTab)}
              onSelectionChange={(key) =>
                handleTabChange(String(key) as EntityTabs)
              }>
              <Tabs.List
                actions={
                  isExpandViewSupported && (
                    <ButtonUtility
                      data-testid="tab-expand-button"
                      icon={isTabExpanded ? Collapse : Expand}
                      size="lg"
                      tooltip={
                        isTabExpanded ? t('label.collapse') : t('label.expand')
                      }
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
          </div>
        </GenericProvider>

        <LimitWrapper resource="storedProcedure">
          <></>
        </LimitWrapper>
      </Box>
    </PageLayoutV1>
  );
};

export default withActivityFeed(StoredProcedurePage);
