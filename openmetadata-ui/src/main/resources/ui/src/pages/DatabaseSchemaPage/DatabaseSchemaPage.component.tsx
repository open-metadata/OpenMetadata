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

import {
  Box,
  ButtonUtility,
  Skeleton,
  Tabs,
} from '@openmetadata/ui-core-components';
import { Collapse, Expand } from '@openmetadata/ui-core-components/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { compare, Operation } from 'fast-json-patch';
import { isEmpty, isUndefined } from 'lodash';
import {
  FunctionComponent,
  useCallback,
  useEffect,
  useMemo,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { withActivityFeed } from '../../components/AppRouter/withActivityFeed';
import NoDataPlaceholder from '../../components/common/EmptyPlaceholder/NoDataPlaceholder';
import PermissionPlaceholder from '../../components/common/EmptyPlaceholder/PermissionPlaceholder';
import { GenericProvider } from '../../components/Customization/GenericProvider/GenericProvider';
import { DataAssetsHeader } from '../../components/DataAssets/DataAssetsHeader/DataAssetsHeader.component';
import { DataAssetWithDomains } from '../../components/DataAssets/DataAssetsHeader/DataAssetsHeader.interface';
import ProfilerSettings from '../../components/Database/Profiler/ProfilerSettings/ProfilerSettings';
import EntityDetailsPageSkeleton from '../../components/Entity/EntityDetailsPageSkeleton/EntityDetailsPageSkeleton';
import { useEntityExportModalProvider } from '../../components/Entity/EntityExportModalProvider/EntityExportModalProvider.component';
import { EntityName } from '../../components/Modals/EntityNameModal/EntityNameModal.interface';
import PageLayoutV1 from '../../components/PageLayoutV1/PageLayoutV1';
import { FQN_SEPARATOR_CHAR } from '../../constants/char.constants';
import {
  INITIAL_PAGING_VALUE,
  INITIAL_TABLE_FILTERS,
  ROUTES,
} from '../../constants/constants';
import { FEED_COUNT_INITIAL_DATA } from '../../constants/entity.constants';
import { GlobalSettingOptions } from '../../constants/GlobalSettings.constants';
import { ClientErrors } from '../../enums/Axios.enum';
import {
  EntityTabs,
  EntityType,
  FqnPart,
  TabSpecificField,
} from '../../enums/entity.enum';
import { ResourceEntity } from '../../enums/permissions.enum';
import { Tag } from '../../generated/entity/classification/tag';
import { DatabaseSchema } from '../../generated/entity/data/databaseSchema';
import { PageType } from '../../generated/system/ui/page';
import { Include } from '../../generated/type/include';
import { useApplicationStore } from '../../hooks/useApplicationStore';
import { useCustomPages } from '../../hooks/useCustomPages';
import { useEntityPermissions } from '../../hooks/useEntityPermissions/useEntityPermissions';
import { useFqn } from '../../hooks/useFqn';
import { useTableFilters } from '../../hooks/useTableFilters';
import { QueryVote } from '../../interface/entity/vote.interface';
import { FeedCounts } from '../../interface/feed.interface';
import {
  addFollowers,
  patchDatabaseSchemaDetails,
  removeFollowers,
  restoreDatabaseSchema,
  updateDatabaseSchemaVotes,
} from '../../rest/databaseAPI';
import {
  databaseSchemaQueryFn,
  databaseSchemaQueryKey,
  DATABASE_SCHEMA_DEFAULT_FIELDS,
} from '../../rest/queries/databaseSchemaQuery';
import { getStoredProceduresList } from '../../rest/storedProceduresAPI';
import { getTableList } from '../../rest/tableAPI';
import {
  checkIfExpandViewSupported,
  DetailsTabItem,
  getDetailsTabWithNewLabel,
  getRenderedActiveTab,
  getTabLabelMapFromTabs,
} from '../../utils/CustomizePage/CustomizePageEntityTabUtils';
import databaseSchemaClassBase from '../../utils/DatabaseSchemaClassBase';
import { getEntityMissingError } from '../../utils/EntityDisplayPureUtils';
import { getEntityName } from '../../utils/EntityNameUtils';
import entityUtilClassBase from '../../utils/EntityUtilClassBase';
import {
  fetchEntityActivityCountInto,
  fetchEntityTaskCountsInto,
  getFeedCounts,
} from '../../utils/FeedUtilsPure';
import { getPartialNameFromTableFQN } from '../../utils/FqnUtils';
import { getEntityDetailsPath, getVersionPath } from '../../utils/RouterUtils';
import {
  updateCertificationTag,
  updateTierTag,
} from '../../utils/TagsPureUtils';
import { showErrorToast, showSuccessToast } from '../../utils/ToastUtils';
import { useRequiredParams } from '../../utils/useRequiredParams';
const DatabaseSchemaPage: FunctionComponent = () => {
  const { t } = useTranslation();
  const { currentUser } = useApplicationStore();
  const USERId = currentUser?.id ?? '';
  const queryClient = useQueryClient();

  const { setFilters, filters } = useTableFilters(INITIAL_TABLE_FILTERS);
  const { tab: activeTab = EntityTabs.TABLE } = useRequiredParams<{
    tab: EntityTabs;
  }>();
  const { entityFqn: decodedDatabaseSchemaFQN } = useFqn({
    type: EntityType.DATABASE_SCHEMA,
  });
  const navigate = useNavigate();
  const { showModal } = useEntityExportModalProvider();

  const [feedCount, setFeedCount] = useState<FeedCounts>(
    FEED_COUNT_INITIAL_DATA
  );
  const [isTabExpanded, setIsTabExpanded] = useState(false);
  const { customizedPage } = useCustomPages(PageType.DatabaseSchema);
  const [storedProcedureCount, setStoredProcedureCount] = useState(0);
  const [tableCount, setTableCount] = useState(0);

  const [updateProfilerSetting, setUpdateProfilerSetting] =
    useState<boolean>(false);

  // View-tier useEntityPermissions call — ungated (none of these named flags ever gated on
  // `deleted` in the old code). Runs before {@code databaseSchema} exists because
  // {@code databaseSchemaFields}/the entity {@code useQuery}'s `enabled` below need these
  // view flags to even run that query (a real ordering cycle, TableDetailsPageV1.tsx
  // precedent). `canViewBasic` (not `hasViewAccess`) matches the old code's own
  // `getPrioritizedViewPermission(perms, Operation.ViewBasic)` call exactly — this page never
  // used the bare ViewBasic-or-ViewAll OR.
  const {
    permissions: databaseSchemaPermission,
    isLoading: isPermissionsLoading,
    error: permissionsError,
    canViewBasic: viewDatabaseSchemaPermission,
    canViewUsage: viewUsagePermission,
    canViewAll: viewAllPermission,
    canViewCustomFields: viewCustomPropertiesPermission,
  } = useEntityPermissions(
    ResourceEntity.DATABASE_SCHEMA,
    decodedDatabaseSchemaFQN,
    { enabled: Boolean(decodedDatabaseSchemaFQN) }
  );

  useEffect(() => {
    if (permissionsError) {
      showErrorToast(permissionsError as AxiosError);
    }
  }, [permissionsError]);

  const databaseSchemaFields = useMemo(() => {
    // {@code DATABASE_SCHEMA_DEFAULT_FIELDS} matches the order
    // {@code [OWNERS, TAGS, DOMAINS, VOTES, EXTENSION, FOLLOWERS, DATA_PRODUCTS]}; when the
    // viewer has {@code ViewUsage}, we splice in {@code USAGE_SUMMARY} immediately after
    // {@code OWNERS} to match the legacy fetch order the tests assert against.
    if (viewUsagePermission) {
      return [
        TabSpecificField.OWNERS,
        TabSpecificField.USAGE_SUMMARY,
        TabSpecificField.TAGS,
        TabSpecificField.DOMAINS,
        TabSpecificField.VOTES,
        TabSpecificField.EXTENSION,
        TabSpecificField.FOLLOWERS,
        TabSpecificField.DATA_PRODUCTS,
      ].join(',');
    }

    return DATABASE_SCHEMA_DEFAULT_FIELDS;
  }, [viewUsagePermission]);

  const databaseSchemaCacheKey = useMemo(
    () =>
      databaseSchemaQueryKey(decodedDatabaseSchemaFQN, databaseSchemaFields),
    [decodedDatabaseSchemaFQN, databaseSchemaFields]
  );

  const isDatabaseSchemaQueryEnabled = useMemo(
    () =>
      Boolean(
        decodedDatabaseSchemaFQN &&
          viewDatabaseSchemaPermission &&
          !isPermissionsLoading
      ),
    [
      decodedDatabaseSchemaFQN,
      viewDatabaseSchemaPermission,
      isPermissionsLoading,
    ]
  );

  const {
    data: databaseSchema,
    isLoading: databaseSchemaLoading,
    error: databaseSchemaError,
  } = useQuery({
    queryKey: databaseSchemaCacheKey,
    queryFn: databaseSchemaQueryFn(
      decodedDatabaseSchemaFQN,
      databaseSchemaFields
    ),
    enabled: isDatabaseSchemaQueryEnabled,
  });

  const isError = useMemo(
    () =>
      (databaseSchemaError as AxiosError | undefined)?.response?.status === 404,
    [databaseSchemaError]
  );

  useEffect(() => {
    const status = (databaseSchemaError as AxiosError | undefined)?.response
      ?.status;
    if (status === ClientErrors.FORBIDDEN) {
      navigate(ROUTES.FORBIDDEN, { replace: true });
    } else if (status && status !== 404) {
      showErrorToast(
        databaseSchemaError as AxiosError,
        t('server.entity-details-fetch-error', {
          entityType: t('label.database-schema'),
          entityName: decodedDatabaseSchemaFQN,
        })
      );
    }
  }, [databaseSchemaError, navigate, decodedDatabaseSchemaFQN, t]);

  const setDatabaseSchema = useCallback(
    (
      updater:
        | DatabaseSchema
        | undefined
        | ((prev: DatabaseSchema | undefined) => DatabaseSchema | undefined)
    ) => {
      queryClient.setQueryData<DatabaseSchema | undefined>(
        databaseSchemaCacheKey,
        updater
      );
    },
    [queryClient, databaseSchemaCacheKey]
  );

  const refetchDatabaseSchema = useCallback(
    () => queryClient.invalidateQueries({ queryKey: databaseSchemaCacheKey }),
    [queryClient, databaseSchemaCacheKey]
  );

  const fetchDatabaseSchemaDetails = useCallback(
    () => refetchDatabaseSchema(),
    [refetchDatabaseSchema]
  );

  // Sync filters when the fetched schema is deleted.
  useEffect(() => {
    if (databaseSchema?.deleted) {
      setFilters({
        showDeletedTables: databaseSchema.deleted,
      });
    }
  }, [databaseSchema?.deleted]);

  const isFollowing = useMemo(
    () =>
      databaseSchema?.followers?.some(({ id }) => id === currentUser?.id) ??
      false,
    [currentUser, databaseSchema]
  );
  const extraDropdownContent = useMemo(
    () =>
      entityUtilClassBase.getManageExtraOptions(
        EntityType.DATABASE_SCHEMA,
        decodedDatabaseSchemaFQN,
        databaseSchemaPermission,
        databaseSchema ?? ({} as DatabaseSchema),
        navigate,
        showModal
      ),
    [
      databaseSchemaPermission,
      decodedDatabaseSchemaFQN,
      databaseSchema?.deleted,
      showModal,
    ]
  );

  const { version: currentVersion, id: databaseSchemaId = '' } = useMemo(
    () => databaseSchema ?? ({} as DatabaseSchema),
    [databaseSchema]
  );

  const handleFeedCount = useCallback((data: FeedCounts) => {
    setFeedCount(data);
  }, []);

  const getEntityFeedCount = useCallback(() => {
    getFeedCounts(
      EntityType.DATABASE_SCHEMA,
      decodedDatabaseSchemaFQN,
      handleFeedCount
    );
  }, [decodedDatabaseSchemaFQN, handleFeedCount]);

  const fetchTaskCounts = useCallback(() => {
    if (decodedDatabaseSchemaFQN) {
      fetchEntityTaskCountsInto(decodedDatabaseSchemaFQN, setFeedCount);
    }
  }, [decodedDatabaseSchemaFQN]);

  const fetchActivityCount = useCallback(() => {
    if (decodedDatabaseSchemaFQN) {
      fetchEntityActivityCountInto(
        EntityType.DATABASE_SCHEMA,
        decodedDatabaseSchemaFQN,
        setFeedCount
      );
    }
  }, [decodedDatabaseSchemaFQN]);

  const saveUpdatedDatabaseSchemaData = useCallback(
    (updatedData: DatabaseSchema) => {
      let jsonPatch: Operation[] = [];
      if (databaseSchema) {
        jsonPatch = compare(databaseSchema, updatedData);
      }

      return patchDatabaseSchemaDetails(databaseSchemaId, jsonPatch);
    },
    [databaseSchemaId, databaseSchema]
  );

  const activeTabHandler = useCallback(
    (activeKey: string) => {
      if (activeKey !== activeTab) {
        navigate(
          {
            pathname: getEntityDetailsPath(
              EntityType.DATABASE_SCHEMA,
              decodedDatabaseSchemaFQN,
              activeKey
            ),
          },
          { replace: true }
        );
      }
    },
    [activeTab, decodedDatabaseSchemaFQN]
  );

  const handleUpdateOwner = useCallback(
    async (owners: DatabaseSchema['owners']) => {
      if (!databaseSchema) {
        return;
      }
      try {
        const updatedData = {
          ...databaseSchema,
          owners,
        };

        const response = await saveUpdatedDatabaseSchemaData(
          updatedData as DatabaseSchema
        );

        setDatabaseSchema(response);
      } catch (error) {
        showErrorToast(
          error as AxiosError,
          t('server.entity-updating-error', {
            entity: t('label.database-schema'),
          })
        );
      }
    },
    [databaseSchema, saveUpdatedDatabaseSchemaData, setDatabaseSchema, t]
  );

  const handleUpdateTier = useCallback(
    async (newTier?: Tag) => {
      if (!databaseSchema) {
        return;
      }
      const tierTag = updateTierTag(databaseSchema?.tags ?? [], newTier);
      const updatedSchemaDetails = {
        ...databaseSchema,
        tags: tierTag,
      };

      const res = await saveUpdatedDatabaseSchemaData(
        updatedSchemaDetails as DatabaseSchema
      );
      setDatabaseSchema(res);
    },
    [saveUpdatedDatabaseSchemaData, databaseSchema, setDatabaseSchema]
  );

  const handleUpdateDisplayName = useCallback(
    async (data: EntityName) => {
      if (isUndefined(databaseSchema)) {
        return;
      }
      const updatedData = { ...databaseSchema, displayName: data.displayName };

      try {
        const res = await saveUpdatedDatabaseSchemaData(updatedData);
        setDatabaseSchema(res);
      } catch (error) {
        showErrorToast(error as AxiosError, t('server.api-error'));
      }
    },
    [databaseSchema, saveUpdatedDatabaseSchemaData, setDatabaseSchema, t]
  );

  const handleToggleDelete = useCallback(
    (version?: number) => {
      navigate('', {
        state: {
          cursorData: null,
          pageSize: null,
          currentPage: INITIAL_PAGING_VALUE,
          replace: true,
        },
      });
      setDatabaseSchema((prev) => {
        if (!prev) {
          return prev;
        }

        return {
          ...prev,
          deleted: !prev?.deleted,
          ...(version ? { version } : {}),
        };
      });
    },
    [navigate, setDatabaseSchema]
  );

  const handleRestoreDatabaseSchema = useCallback(async () => {
    try {
      const { version: newVersion } = await restoreDatabaseSchema(
        databaseSchemaId
      );
      showSuccessToast(
        t('message.restore-entities-success', {
          entity: t('label.database-schema'),
        })
      );
      handleToggleDelete(newVersion);

      return true;
    } catch (error) {
      showErrorToast(
        error as AxiosError,
        t('message.restore-entities-error', {
          entity: t('label.database-schema'),
        })
      );

      return false;
    }
  }, [databaseSchemaId, handleToggleDelete]);

  const versionHandler = useCallback(() => {
    currentVersion &&
      navigate(
        getVersionPath(
          EntityType.DATABASE_SCHEMA,
          decodedDatabaseSchemaFQN,
          String(currentVersion),
          EntityTabs.TABLE
        )
      );
  }, [currentVersion, decodedDatabaseSchemaFQN]);

  const afterDeleteAction = useCallback(
    (isSoftDelete?: boolean) =>
      !isSoftDelete &&
      navigate(
        getEntityDetailsPath(
          EntityType.DATABASE,
          getPartialNameFromTableFQN(
            decodedDatabaseSchemaFQN,
            [FqnPart.Service, FqnPart.Database],
            FQN_SEPARATOR_CHAR
          )
        )
      ),
    [decodedDatabaseSchemaFQN]
  );

  const afterDomainUpdateAction = useCallback(
    (data: DataAssetWithDomains) => {
      const updatedData = data as DatabaseSchema;

      setDatabaseSchema((prev) => ({
        ...(updatedData ?? prev),
        version: updatedData.version,
      }));
    },
    [setDatabaseSchema]
  );

  // Fetch stored procedure count to show it in Tab label
  const fetchStoreProcedureCount = useCallback(async () => {
    try {
      const { paging } = await getStoredProceduresList({
        databaseSchema: decodedDatabaseSchemaFQN,
        limit: 0,
      });
      setStoredProcedureCount(paging.total);
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  }, [decodedDatabaseSchemaFQN]);

  const fetchTableCount = useCallback(async () => {
    try {
      const { paging } = await getTableList({
        databaseSchema: decodedDatabaseSchemaFQN,
        limit: 0,
        include: filters.showDeletedTables
          ? Include.Deleted
          : Include.NonDeleted,
      });
      setTableCount(paging.total);
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  }, [decodedDatabaseSchemaFQN, filters.showDeletedTables]);

  useEffect(() => {
    if (viewDatabaseSchemaPermission) {
      fetchStoreProcedureCount();
      fetchTaskCounts();
      fetchActivityCount();
    }
  }, [
    viewDatabaseSchemaPermission,
    fetchStoreProcedureCount,
    fetchTaskCounts,
    fetchActivityCount,
  ]);

  useEffect(() => {
    fetchTableCount();
  }, [filters.showDeletedTables]);

  // Edit-tier useEntityPermissions call — the counterpart to the view-tier call near the top
  // of this component (see its comment for why this component calls the hook twice). This is
  // the earliest point `deleted` exists (from {@code databaseSchema}, resolved by the entity
  // useQuery above): `canEditCustomFields` is gated on it, matching the old code's own
  // `&& !databaseSchema?.deleted` suffix. Both calls share one React Query cache entry (same
  // resource/identifier), so this costs an extra derivation, not an extra fetch.
  const { canEditCustomFields: editCustomAttributePermission } =
    useEntityPermissions(
      ResourceEntity.DATABASE_SCHEMA,
      decodedDatabaseSchemaFQN,
      { deleted: Boolean(databaseSchema?.deleted) }
    );

  const handleExtensionUpdate = async (schema: DatabaseSchema) => {
    if (!databaseSchema) {
      return;
    }
    const response = await saveUpdatedDatabaseSchemaData({
      ...databaseSchema,
      extension: schema.extension,
    });
    setDatabaseSchema((prev) => {
      if (!prev) {
        return prev;
      }

      return {
        ...prev,
        extension: response.extension,
      };
    });
  };

  const handleUpdateDatabaseSchema = async (data: DatabaseSchema) => {
    try {
      const response = await saveUpdatedDatabaseSchemaData(data);
      setDatabaseSchema(response);
    } catch (error) {
      showErrorToast(
        error as AxiosError,
        t('server.entity-updating-error', {
          entity: t('label.database-schema'),
        })
      );
    }
  };

  const tabs: DetailsTabItem[] = useMemo(() => {
    const tabLabelMap = getTabLabelMapFromTabs(customizedPage?.tabs);

    const tabs = databaseSchemaClassBase.getDatabaseSchemaPageTabs({
      feedCount,
      activeTab,
      editCustomAttributePermission,
      viewAllPermission,
      viewCustomPropertiesPermission,
      databaseSchemaPermission,
      storedProcedureCount,
      getEntityFeedCount,
      fetchDatabaseSchemaDetails,
      handleFeedCount,
      tableCount,
      labelMap: tabLabelMap,
    });

    return getDetailsTabWithNewLabel(
      tabs,
      customizedPage?.tabs,
      EntityTabs.TABLE
    );
  }, [
    customizedPage?.tabs,
    feedCount,
    activeTab,
    databaseSchema,
    editCustomAttributePermission,
    tableCount,
    viewAllPermission,
    viewCustomPropertiesPermission,
    storedProcedureCount,
    databaseSchemaPermission,
    handleExtensionUpdate,
    getEntityFeedCount,
    fetchDatabaseSchemaDetails,
    handleFeedCount,
  ]);

  const updateVote = async (data: QueryVote, id: string) => {
    try {
      await updateDatabaseSchemaVotes(id, data);
      // Server-side {@code updateVote} mutates a relationship only — the rest of the entity is
      // unchanged. Invalidate the cache slot so the next read picks up the new vote totals
      // (a focused refetch instead of the prior narrow GET + {@code setDatabaseSchema} that
      // would null out domains/followers/extension/dataProducts). Background revalidation
      // keeps the current data on screen until the new body arrives.
      await refetchDatabaseSchema();
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  };

  const toggleTabExpanded = () => {
    setIsTabExpanded(!isTabExpanded);
  };

  const isExpandViewSupported = useMemo(
    () =>
      checkIfExpandViewSupported(tabs[0], activeTab, PageType.DatabaseSchema),
    [tabs[0], activeTab]
  );

  const isSchemaMissing = useMemo(
    () => isEmpty(databaseSchema) && !databaseSchemaLoading,
    [databaseSchema, databaseSchemaLoading]
  );

  const expandButton = useMemo(
    () =>
      isExpandViewSupported && (
        <ButtonUtility
          data-testid="tab-expand-button"
          icon={isTabExpanded ? Collapse : Expand}
          size="lg"
          tooltip={isTabExpanded ? t('label.collapse') : t('label.expand')}
          onClick={toggleTabExpanded}
        />
      ),
    [isExpandViewSupported, isTabExpanded, t, toggleTabExpanded]
  );

  const followMutation = useMutation<
    void,
    AxiosError,
    void,
    { previous: DatabaseSchema | undefined }
  >({
    mutationFn: async () => {
      if (!databaseSchemaId) {
        return;
      }
      if (isFollowing) {
        await removeFollowers(
          databaseSchemaId,
          USERId,
          GlobalSettingOptions.DATABASE_SCHEMA
        );
      } else {
        await addFollowers(
          databaseSchemaId,
          USERId,
          GlobalSettingOptions.DATABASE_SCHEMA
        );
      }
    },
    onMutate: async () => {
      await queryClient.cancelQueries({ queryKey: databaseSchemaCacheKey });
      const previous = queryClient.getQueryData<DatabaseSchema | undefined>(
        databaseSchemaCacheKey
      );
      queryClient.setQueryData<DatabaseSchema | undefined>(
        databaseSchemaCacheKey,
        (prev) => {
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
              { id: USERId, type: 'user' },
            ] as DatabaseSchema['followers'],
          };
        }
      );

      return { previous };
    },
    onError: (error, _variables, context) => {
      if (context?.previous !== undefined) {
        queryClient.setQueryData<DatabaseSchema | undefined>(
          databaseSchemaCacheKey,
          context.previous
        );
      }
      showErrorToast(
        error as AxiosError,
        isFollowing
          ? t('server.entity-unfollow-error', {
              entity: getEntityName(databaseSchema),
            })
          : t('server.entity-follow-error', {
              entity: getEntityName(databaseSchema),
            })
      );
    },
    onSettled: () => {
      queryClient.invalidateQueries({ queryKey: databaseSchemaCacheKey });
    },
  });

  const followSchema = useCallback(async () => {
    await followMutation.mutateAsync();
  }, [followMutation]);

  const unFollowSchema = useCallback(async () => {
    await followMutation.mutateAsync();
  }, [followMutation]);

  const onCertificationUpdate = useCallback(
    async (newCertification?: Tag) => {
      if (databaseSchema) {
        const certificationTag: DatabaseSchema['certification'] =
          updateCertificationTag(newCertification);
        const updatedTableDetails = {
          ...databaseSchema,
          certification: certificationTag,
        };

        await handleUpdateDatabaseSchema(updatedTableDetails as DatabaseSchema);
      }
    },
    [handleUpdateDatabaseSchema, databaseSchema]
  );

  const handleFollowClick = useCallback(async () => {
    isFollowing ? await unFollowSchema() : await followSchema();
  }, [isFollowing, unFollowSchema, followSchema]);

  if (isPermissionsLoading) {
    return <EntityDetailsPageSkeleton />;
  }

  if (isError) {
    return (
      <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
        <NoDataPlaceholder
          data-testid="no-data-placeholder"
          title={getEntityMissingError(
            EntityType.DATABASE_SCHEMA,
            decodedDatabaseSchemaFQN
          )}
        />
      </div>
    );
  }

  if (!viewDatabaseSchemaPermission) {
    return (
      <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
        <PermissionPlaceholder
          data-testid="permission-error-placeholder"
          permissionValue={t('label.view-entity', {
            entity: t('label.database-schema'),
          })}
        />
      </div>
    );
  }

  return (
    <PageLayoutV1 fillEntityTabs pageTitle={getEntityName(databaseSchema)}>
      {isSchemaMissing ? (
        <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
          <NoDataPlaceholder
            data-testid="no-data-placeholder"
            title={getEntityMissingError(
              EntityType.DATABASE_SCHEMA,
              decodedDatabaseSchemaFQN
            )}
          />
        </div>
      ) : (
        <Box direction="col" gap={3}>
          <div>
            {databaseSchemaLoading || !databaseSchema ? (
              <div className="tw:flex tw:flex-col tw:gap-3 m-b-md">
                <Skeleton height={16} width="38%" />
                <Skeleton height={16} width="20%" />
                <Skeleton height={16} width="80%" />
              </div>
            ) : (
              <DataAssetsHeader
                isRecursiveDelete
                afterDeleteAction={afterDeleteAction}
                afterEntityUpdateAction={afterDomainUpdateAction}
                dataAsset={databaseSchema}
                entityType={EntityType.DATABASE_SCHEMA}
                extraDropdownContent={extraDropdownContent}
                permissions={databaseSchemaPermission}
                onCertificationUpdate={onCertificationUpdate}
                onDisplayNameUpdate={handleUpdateDisplayName}
                onFollowClick={handleFollowClick}
                onOwnerUpdate={handleUpdateOwner}
                onProfilerSettingUpdate={() => setUpdateProfilerSetting(true)}
                onRestoreDataAsset={handleRestoreDatabaseSchema}
                onTierUpdate={handleUpdateTier}
                onUpdateVote={updateVote}
                onVersionClick={versionHandler}
              />
            )}
          </div>
          <GenericProvider<DatabaseSchema>
            customizedPage={customizedPage}
            data={databaseSchema ?? ({} as DatabaseSchema)}
            isTabExpanded={isTabExpanded}
            permissions={databaseSchemaPermission}
            type={EntityType.DATABASE_SCHEMA}
            onUpdate={handleUpdateDatabaseSchema}>
            <div className="entity-details-page-tabs">
              <Tabs
                className="tw:gap-3"
                data-testid="tabs"
                selectedKey={getRenderedActiveTab(tabs, activeTab)}
                onSelectionChange={(key) => activeTabHandler(String(key))}>
                <Tabs.List
                  actions={expandButton}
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
          {updateProfilerSetting && (
            <ProfilerSettings
              entityId={databaseSchemaId}
              entityType={EntityType.DATABASE_SCHEMA}
              visible={updateProfilerSetting}
              onVisibilityChange={(value) => setUpdateProfilerSetting(value)}
            />
          )}
        </Box>
      )}
    </PageLayoutV1>
  );
};

export default withActivityFeed(DatabaseSchemaPage);
