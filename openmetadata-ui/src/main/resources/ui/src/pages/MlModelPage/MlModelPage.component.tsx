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

import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { isUndefined, omitBy, toString } from 'lodash';
import { useCallback, useEffect, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import NoDataPlaceholder from '../../components/common/EmptyPlaceholder/NoDataPlaceholder';
import PermissionPlaceholder from '../../components/common/EmptyPlaceholder/PermissionPlaceholder';
import { DataAssetWithDomains } from '../../components/DataAssets/DataAssetsHeader/DataAssetsHeader.interface';
import EntityDetailsPageSkeleton from '../../components/Entity/EntityDetailsPageSkeleton/EntityDetailsPageSkeleton';
import MlModelDetailComponent from '../../components/MlModel/MlModelDetail/MlModelDetail.component';
import { ROUTES } from '../../constants/constants';
import { ClientErrors } from '../../enums/Axios.enum';
import { EntityType, TabSpecificField } from '../../enums/entity.enum';
import { ResourceEntity } from '../../enums/permissions.enum';
import { Mlmodel } from '../../generated/entity/data/mlmodel';
import { useApplicationStore } from '../../hooks/useApplicationStore';
import { useEntityPermissions } from '../../hooks/useEntityPermissions/useEntityPermissions';
import { useFqn } from '../../hooks/useFqn';
import { QueryVote } from '../../interface/entity/vote.interface';
import {
  addFollower,
  patchMlModelDetails,
  removeFollower,
  updateMlModelVotes,
} from '../../rest/mlModelAPI';
import {
  mlModelQueryFn,
  mlModelQueryKey,
} from '../../rest/queries/mlModelQuery';
import { getEntityMissingError } from '../../utils/EntityDisplayPureUtils';
import { getEntityName } from '../../utils/EntityNameUtils';
import { compareGuardingTags } from '../../utils/EntityUpdateUtils';
import { defaultFields } from '../../utils/MlModelDetailsUtils';
import { addToRecentViewed } from '../../utils/RecentActivityUtils';
import { getVersionPath } from '../../utils/RouterUtils';
import { showErrorToast } from '../../utils/ToastUtils';

const MlModelPage = () => {
  const { t } = useTranslation();
  const { currentUser } = useApplicationStore();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const { entityFqn: mlModelFqn } = useFqn({ type: EntityType.MLMODEL });
  const USERId = currentUser?.id ?? '';

  // Fetch-owner, by fqn. Deliberately kept even though MlModelDetailComponent (child) also
  // calls useEntityPermissions itself (by id, for its own edit-tier flags) — this page's
  // view-tier flags gate the ml-model entity query below (canViewUsage decides whether
  // USAGE_SUMMARY is requested; hasViewAccess decides whether the query fires and drives
  // the permission-denied placeholder), and the child only exists once mlModelId is known.
  // NOTE: two network requests — this page fetches by fqn while MlModelDetailComponent
  // fetches by id (different query keys, different REST calls — NOT the same shared-cache
  // situation as TableDetailsPageV1's own two same-fqn calls). Consolidation candidate: pass
  // one identifier form through or drop the page fetch if the child's data suffices.
  const {
    isLoading: permissionsLoading,
    error: permissionsError,
    canViewUsage: viewUsagePermission,
    hasViewAccess: canViewMlModel,
  } = useEntityPermissions(ResourceEntity.ML_MODEL, mlModelFqn, {
    enabled: Boolean(mlModelFqn),
  });

  useEffect(() => {
    if (permissionsError) {
      showErrorToast(
        t('server.fetch-entity-permissions-error', {
          entity: mlModelFqn,
        })
      );
    }
  }, [permissionsError]);

  const mlModelFields = useMemo(() => {
    let fields = defaultFields;
    if (viewUsagePermission) {
      fields += `,${TabSpecificField.USAGE_SUMMARY}`;
    }

    return fields;
  }, [viewUsagePermission]);

  const mlModelCacheKey = useMemo(
    () => mlModelQueryKey(mlModelFqn, mlModelFields),
    [mlModelFqn, mlModelFields]
  );

  const {
    data: mlModelDetail,
    isLoading: mlModelLoading,
    error: mlModelError,
  } = useQuery({
    queryKey: mlModelCacheKey,
    queryFn: mlModelQueryFn(mlModelFqn, mlModelFields),
    enabled: Boolean(mlModelFqn && canViewMlModel && !permissionsLoading),
  });

  useEffect(() => {
    if (!mlModelError) {
      return;
    }
    const status = (mlModelError as AxiosError | undefined)?.response?.status;
    if (status === ClientErrors.FORBIDDEN) {
      navigate(ROUTES.FORBIDDEN, { replace: true });

      return;
    }
    showErrorToast(mlModelError as AxiosError);
  }, [mlModelError, navigate]);

  useEffect(() => {
    if (!mlModelDetail) {
      return;
    }
    addToRecentViewed({
      displayName: getEntityName(mlModelDetail),
      entityType: EntityType.MLMODEL,
      fqn: mlModelDetail.fullyQualifiedName ?? '',
      serviceType: mlModelDetail.serviceType,
      timestamp: 0,
      id: mlModelDetail.id,
    });
  }, [mlModelDetail]);

  const setMlModelDetail = useCallback(
    (
      updater:
        | Mlmodel
        | undefined
        | ((prev: Mlmodel | undefined) => Mlmodel | undefined)
    ) => {
      queryClient.setQueryData<Mlmodel | undefined>(mlModelCacheKey, updater);
    },
    [queryClient, mlModelCacheKey]
  );

  const refetchMlModel = useCallback(
    () => queryClient.invalidateQueries({ queryKey: mlModelCacheKey }),
    [queryClient, mlModelCacheKey]
  );

  const { mlModelId, followers } = useMemo(() => {
    return {
      mlModelId: mlModelDetail?.id,
      followers: mlModelDetail?.followers ?? [],
    };
  }, [mlModelDetail]);

  const isFollowing = useMemo(
    () => followers.some(({ id }) => id === USERId),
    [followers, USERId]
  );

  const saveUpdatedMlModelData = useCallback(
    (updatedData: Mlmodel) => {
      if (!mlModelDetail || !mlModelId) {
        return Promise.reject(new Error('MlModel not loaded'));
      }
      const jsonPatch = compareGuardingTags(
        omitBy(mlModelDetail, isUndefined),
        updatedData
      );

      return patchMlModelDetails(mlModelId, jsonPatch);
    },
    [mlModelDetail, mlModelId]
  );

  const followMutation = useMutation<
    void,
    AxiosError,
    void,
    { previous: Mlmodel | undefined }
  >({
    mutationFn: async () => {
      if (!mlModelId) {
        return;
      }
      if (isFollowing) {
        await removeFollower(mlModelId, USERId);
      } else {
        await addFollower(mlModelId, USERId);
      }
    },
    onMutate: async () => {
      await queryClient.cancelQueries({ queryKey: mlModelCacheKey });
      const previous = queryClient.getQueryData<Mlmodel | undefined>(
        mlModelCacheKey
      );
      queryClient.setQueryData<Mlmodel | undefined>(mlModelCacheKey, (prev) => {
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
          ] as Mlmodel['followers'],
        };
      });

      return { previous };
    },
    onError: (error, _variables, context) => {
      if (context?.previous !== undefined) {
        queryClient.setQueryData<Mlmodel | undefined>(
          mlModelCacheKey,
          context.previous
        );
      }
      showErrorToast(
        error as AxiosError,
        isFollowing
          ? t('server.entity-unfollow-error', {
              entity: getEntityName(mlModelDetail),
            })
          : t('server.entity-follow-error', {
              entity: getEntityName(mlModelDetail),
            })
      );
    },
    onSettled: () => {
      queryClient.invalidateQueries({ queryKey: mlModelCacheKey });
    },
  });

  const followMlModel = useCallback(async () => {
    await followMutation.mutateAsync();
  }, [followMutation]);

  const unFollowMlModel = useCallback(async () => {
    await followMutation.mutateAsync();
  }, [followMutation]);

  const settingsUpdateHandler = async (
    updatedMlModel: Mlmodel
  ): Promise<void> => {
    try {
      const { displayName, owners, tags, version } =
        await saveUpdatedMlModelData(updatedMlModel);
      setMlModelDetail((preVDetail) => {
        if (!preVDetail) {
          return preVDetail;
        }

        return {
          ...preVDetail,
          displayName,
          owners,
          tags,
          version,
        };
      });
    } catch (error) {
      showErrorToast(
        error as AxiosError,
        t('server.entity-updating-error', {
          entity: getEntityName(mlModelDetail),
        })
      );
    }
  };

  const versionHandler = () => {
    navigate(
      getVersionPath(
        EntityType.MLMODEL,
        mlModelFqn,
        toString(mlModelDetail?.version)
      )
    );
  };

  const handleToggleDelete = (version?: number) => {
    setMlModelDetail((prev) => {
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

  const updateVote = async (data: QueryVote, id: string) => {
    try {
      await updateMlModelVotes(id, data);
      await queryClient.invalidateQueries({ queryKey: mlModelCacheKey });
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  };

  const updateMlModelDetailsState = useCallback(
    (data: DataAssetWithDomains) => {
      const updatedData = data as Mlmodel;
      setMlModelDetail((prev) => ({
        ...(updatedData ?? prev),
        version: updatedData.version,
      }));
    },
    [setMlModelDetail]
  );

  const handleMlModelUpdate = useCallback(
    async (data: Mlmodel) => {
      try {
        const response = await saveUpdatedMlModelData(data);
        setMlModelDetail((prev) => {
          if (!prev) {
            return prev;
          }

          return {
            ...prev,
            ...response,
          };
        });
      } catch (error) {
        showErrorToast(
          error as AxiosError,
          t('server.entity-updating-error', {
            entity: getEntityName(mlModelDetail),
          })
        );
      }
    },
    [saveUpdatedMlModelData, setMlModelDetail, mlModelDetail, t]
  );

  const onMlModelUpdateCertification = async (
    updatedMlModel: Mlmodel,
    key?: keyof Mlmodel
  ) => {
    try {
      const response = await saveUpdatedMlModelData(updatedMlModel);
      setMlModelDetail((previous) => {
        if (!previous) {
          return previous;
        }

        return {
          ...previous,
          version: response.version,
          ...(key ? { [key]: response[key] } : response),
        };
      });
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  };

  if (permissionsLoading || mlModelLoading) {
    return <EntityDetailsPageSkeleton />;
  }

  if (mlModelError) {
    return (
      <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
        <NoDataPlaceholder
          data-testid="no-data-placeholder"
          title={getEntityMissingError('mlModel', mlModelFqn)}
        />
      </div>
    );
  }

  if (!canViewMlModel) {
    return (
      <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
        <PermissionPlaceholder
          data-testid="permission-error-placeholder"
          permissionValue={t('label.view-entity', {
            entity: t('label.ml-model'),
          })}
        />
      </div>
    );
  }

  if (!mlModelDetail) {
    return <EntityDetailsPageSkeleton />;
  }

  return (
    <MlModelDetailComponent
      fetchMlModel={refetchMlModel}
      followMlModelHandler={followMlModel}
      handleToggleDelete={handleToggleDelete}
      mlModelDetail={mlModelDetail}
      settingsUpdateHandler={settingsUpdateHandler}
      unFollowMlModelHandler={unFollowMlModel}
      updateMlModelDetailsState={updateMlModelDetailsState}
      versionHandler={versionHandler}
      onMlModelUpdate={handleMlModelUpdate}
      onMlModelUpdateCertification={onMlModelUpdateCertification}
      onUpdateVote={updateVote}
    />
  );
};

export default MlModelPage;
