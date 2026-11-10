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
import BusinessProcessDiagram from '../../../../components/governance/businessProcess/BusinessProcessDiagram/BusinessProcessDiagram';
import { EntityName } from '../../../../components/Modals/EntityNameModal/EntityNameModal.interface';
import PageLayoutV1 from '../../../../components/PageLayoutV1/PageLayoutV1';
import { ROUTES } from '../../../../constants/constants';
import { ClientErrors } from '../../../../enums/Axios.enum';
import { EntityType } from '../../../../enums/entity.enum';
import { ResourceEntity } from '../../../../enums/permissions.enum';
import { Tag } from '../../../../generated/entity/classification/tag';
import { BusinessProcess } from '../../../../generated/entity/data/businessProcess';
import { useApplicationStore } from '../../../../hooks/useApplicationStore';
import { useEntityPermissions } from '../../../../hooks/useEntityPermissions/useEntityPermissions';
import { useFqn } from '../../../../hooks/useFqn';
import { QueryVote } from '../../../../interface/entity/vote.interface';
import {
  addBusinessProcessFollower,
  patchBusinessProcess,
  removeBusinessProcessFollower,
  restoreBusinessProcess,
  updateBusinessProcessVote,
} from '../../../../rest/businessProcessAPI';
import {
  businessProcessQueryFn,
  businessProcessQueryKey,
} from '../../../../rest/queries/businessProcessQuery';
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

const BusinessProcessPage = () => {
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
  } = useEntityPermissions(ResourceEntity.BUSINESS_PROCESS, fqn, {
    enabled: Boolean(fqn),
  });

  const queryKey = useMemo(() => businessProcessQueryKey(fqn), [fqn]);
  const {
    data: businessProcess,
    isLoading,
    error,
  } = useQuery({
    queryKey,
    queryFn: businessProcessQueryFn(fqn),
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
    if (businessProcess) {
      addToRecentViewed({
        displayName: getEntityName(businessProcess),
        entityType: EntityType.BUSINESS_PROCESS,
        fqn: businessProcess.fullyQualifiedName ?? '',
        timestamp: 0,
        id: businessProcess.id,
      });
    }
  }, [businessProcess]);

  const flags = useMemo(
    () => getDerivedPermissionFlags(permissions, businessProcess?.deleted),
    [permissions, businessProcess?.deleted]
  );
  const refetch = () => queryClient.invalidateQueries({ queryKey });
  const isFollowing = businessProcess?.followers?.some(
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

  const handleUpdate = (updated: BusinessProcess) =>
    guarded(() =>
      patchBusinessProcess(
        updated.id,
        compare(omitBy(businessProcess, isUndefined), updated)
      )
    );

  const handleDisplayNameUpdate = async ({ name, displayName }: EntityName) => {
    await handleUpdate({
      ...(businessProcess as BusinessProcess),
      displayName: displayName?.trim(),
      name: name?.trim() ?? businessProcess?.name ?? '',
    });
    if (name && name.trim() !== businessProcess?.name) {
      navigate(getEntityDetailsPath(EntityType.BUSINESS_PROCESS, name.trim()), {
        replace: true,
      });
    }
  };

  const handleRestore = async () => {
    try {
      await restoreBusinessProcess(businessProcess?.id ?? '');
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
        ? removeBusinessProcessFollower(
            businessProcess?.id ?? '',
            currentUser?.id ?? ''
          )
        : addBusinessProcessFollower(
            businessProcess?.id ?? '',
            currentUser?.id ?? ''
          )
    );

  const handleVote = (data: QueryVote, id: string) =>
    guarded(() => updateBusinessProcessVote(id, data));

  if (isPermissionsLoading || isLoading) {
    return <EntityDetailsPageSkeleton />;
  }

  if (status === ClientErrors.NOT_FOUND) {
    return (
      <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
        <NoDataPlaceholder
          data-testid="no-data-placeholder"
          title={getEntityMissingError(EntityType.BUSINESS_PROCESS, fqn)}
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

  if (!businessProcess) {
    return <EntityDetailsPageSkeleton />;
  }

  return (
    <PageLayoutV1 pageTitle={getEntityName(businessProcess)}>
      <Box direction="col" gap={3}>
        <DataAssetsHeader
          afterDeleteAction={(isSoftDelete) =>
            isSoftDelete ? refetch() : navigate(ROUTES.PROCESSES)
          }
          afterDomainUpdateAction={refetch}
          dataAsset={businessProcess}
          entityType={EntityType.BUSINESS_PROCESS}
          permissions={permissions}
          onCertificationUpdate={(certification?: Tag) =>
            handleUpdate({
              ...businessProcess,
              certification: updateCertificationTag(certification),
            })
          }
          onDeleteFailure={refetch}
          onDisplayNameUpdate={handleDisplayNameUpdate}
          onFollowClick={handleFollow}
          onOwnerUpdate={(owners) =>
            handleUpdate({ ...businessProcess, owners })
          }
          onRestoreDataAsset={handleRestore}
          onTierUpdate={(tier?: Tag) =>
            handleUpdate({
              ...businessProcess,
              tags: updateTierTag(businessProcess.tags ?? [], tier),
            })
          }
          onUpdateVote={handleVote}
        />
        <BusinessProcessDiagram
          businessProcess={businessProcess}
          canEdit={flags.canEditAll}
        />
      </Box>
    </PageLayoutV1>
  );
};

export default BusinessProcessPage;
