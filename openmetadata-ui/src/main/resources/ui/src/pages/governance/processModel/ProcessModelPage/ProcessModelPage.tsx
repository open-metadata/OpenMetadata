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
import { Box } from '@openmetadata/ui-core-components';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { compare } from 'fast-json-patch';
import { isUndefined, omitBy } from 'lodash';
import { useEffect, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import NoDataPlaceholder from '../../../../components/common/EmptyPlaceholder/NoDataPlaceholder';
import PermissionPlaceholder from '../../../../components/common/EmptyPlaceholder/PermissionPlaceholder';
import { DataAssetsHeader } from '../../../../components/DataAssets/DataAssetsHeader/DataAssetsHeader.component';
import EntityDetailsPageSkeleton from '../../../../components/Entity/EntityDetailsPageSkeleton/EntityDetailsPageSkeleton';
import ProcessModelDiagram from '../../../../components/governance/processModel/ProcessModelDiagram/ProcessModelDiagram';
import { EntityName } from '../../../../components/Modals/EntityNameModal/EntityNameModal.interface';
import PageLayoutV1 from '../../../../components/PageLayoutV1/PageLayoutV1';
import { ROUTES } from '../../../../constants/constants';
import { ClientErrors } from '../../../../enums/Axios.enum';
import { EntityType } from '../../../../enums/entity.enum';
import { ResourceEntity } from '../../../../enums/permissions.enum';
import { Tag } from '../../../../generated/entity/classification/tag';
import { ProcessModel } from '../../../../generated/entity/data/processModel';
import { useApplicationStore } from '../../../../hooks/useApplicationStore';
import { useEntityPermissions } from '../../../../hooks/useEntityPermissions/useEntityPermissions';
import { useFqn } from '../../../../hooks/useFqn';
import { QueryVote } from '../../../../interface/entity/vote.interface';
import {
  addProcessModelFollower,
  patchProcessModel,
  removeProcessModelFollower,
  restoreProcessModel,
  updateProcessModelVote,
} from '../../../../rest/processModelAPI';
import {
  processModelQueryFn,
  processModelQueryKey,
} from '../../../../rest/queries/processModelQuery';
import { getEntityMissingError } from '../../../../utils/EntityDisplayPureUtils';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { getDerivedPermissionFlags } from '../../../../utils/PermissionDerivation';
import { addToRecentViewed } from '../../../../utils/RecentActivityUtils';
import { getEntityDetailsPath } from '../../../../utils/RouterUtils';
import {
  updateCertificationTag,
  updateTierTag,
} from '../../../../utils/TagsPureUtils';
import { showErrorToast } from '../../../../utils/ToastUtils';

const ProcessModelPage = () => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const { currentUser } = useApplicationStore();
  const { fqn } = useFqn();

  const {
    permissions,
    isLoading: isPermissionsLoading,
    canViewBasic,
    hasViewAccess,
  } = useEntityPermissions(ResourceEntity.PROCESS_MODEL, fqn, {
    enabled: Boolean(fqn),
  });

  const queryKey = useMemo(() => processModelQueryKey(fqn), [fqn]);
  const {
    data: processModel,
    isLoading,
    error,
  } = useQuery({
    queryKey,
    queryFn: processModelQueryFn(fqn),
    enabled: Boolean(fqn && canViewBasic && !isPermissionsLoading),
  });

  const status = (error as AxiosError | null)?.response?.status;

  useEffect(() => {
    if (status === ClientErrors.FORBIDDEN) {
      navigate(ROUTES.FORBIDDEN, { replace: true });
    } else if (status && status !== ClientErrors.NOT_FOUND) {
      showErrorToast(
        error as AxiosError,
        t('server.entity-details-fetch-error', {
          entityType: t('label.process'),
          entityName: fqn,
        })
      );
    }
  }, [status, error, fqn, navigate, t]);

  useEffect(() => {
    if (processModel) {
      addToRecentViewed({
        displayName: getEntityName(processModel),
        entityType: EntityType.PROCESS_MODEL,
        fqn: processModel.fullyQualifiedName ?? '',
        timestamp: 0,
        id: processModel.id,
      });
    }
  }, [processModel]);

  const flags = useMemo(
    () => getDerivedPermissionFlags(permissions, processModel?.deleted),
    [permissions, processModel?.deleted]
  );
  const refetch = () => queryClient.invalidateQueries({ queryKey });
  const isFollowing = processModel?.followers?.some(
    ({ id }) => id === currentUser?.id
  );

  const guarded = async (action: () => Promise<unknown>) => {
    try {
      await action();
      await refetch();
    } catch (e) {
      showErrorToast(e as AxiosError);
    }
  };

  const handleUpdate = (updated: ProcessModel) =>
    guarded(() =>
      patchProcessModel(
        updated.id,
        compare(omitBy(processModel, isUndefined), updated)
      )
    );

  const handleDisplayNameUpdate = async ({ name, displayName }: EntityName) => {
    await handleUpdate({
      ...(processModel as ProcessModel),
      displayName: displayName?.trim(),
      name: name?.trim() ?? processModel?.name ?? '',
    });
    if (name && name.trim() !== processModel?.name) {
      navigate(getEntityDetailsPath(EntityType.PROCESS_MODEL, name.trim()), {
        replace: true,
      });
    }
  };

  const handleRestore = async () => {
    try {
      await restoreProcessModel(processModel?.id ?? '');
      await refetch();

      return true;
    } catch (e) {
      showErrorToast(
        e as AxiosError,
        t('message.restore-entities-error', { entity: t('label.process') })
      );

      return false;
    }
  };

  const handleFollow = () =>
    guarded(() =>
      isFollowing
        ? removeProcessModelFollower(
            processModel?.id ?? '',
            currentUser?.id ?? ''
          )
        : addProcessModelFollower(processModel?.id ?? '', currentUser?.id ?? '')
    );

  const handleVote = (data: QueryVote, id: string) =>
    guarded(() => updateProcessModelVote(id, data));

  if (isPermissionsLoading || isLoading) {
    return <EntityDetailsPageSkeleton />;
  }

  if (status === ClientErrors.NOT_FOUND) {
    return (
      <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
        <NoDataPlaceholder
          data-testid="no-data-placeholder"
          title={getEntityMissingError(EntityType.PROCESS_MODEL, fqn)}
        />
      </div>
    );
  }

  if (!hasViewAccess) {
    return (
      <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
        <PermissionPlaceholder
          data-testid="permission-error-placeholder"
          permissionValue={t('label.view-entity', {
            entity: t('label.process'),
          })}
        />
      </div>
    );
  }

  if (!processModel) {
    return <EntityDetailsPageSkeleton />;
  }

  return (
    <PageLayoutV1 pageTitle={getEntityName(processModel)}>
      <Box direction="col" gap={3}>
        <DataAssetsHeader
          afterDeleteAction={(isSoftDelete) =>
            isSoftDelete ? refetch() : navigate(ROUTES.PROCESSES)
          }
          afterDomainUpdateAction={refetch}
          dataAsset={processModel}
          entityType={EntityType.PROCESS_MODEL}
          permissions={permissions}
          onCertificationUpdate={(certification?: Tag) =>
            handleUpdate({
              ...processModel,
              certification: updateCertificationTag(certification),
            })
          }
          onDeleteFailure={refetch}
          onDisplayNameUpdate={handleDisplayNameUpdate}
          onFollowClick={handleFollow}
          onOwnerUpdate={(owners) => handleUpdate({ ...processModel, owners })}
          onRestoreDataAsset={handleRestore}
          onTierUpdate={(tier?: Tag) =>
            handleUpdate({
              ...processModel,
              tags: updateTierTag(processModel.tags ?? [], tier),
            })
          }
          onUpdateVote={handleVote}
        />
        <ProcessModelDiagram
          canEdit={flags.canEditAll}
          processModel={processModel}
        />
      </Box>
    </PageLayoutV1>
  );
};

export default ProcessModelPage;
