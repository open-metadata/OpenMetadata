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
import { Box, Button, Typography } from '@openmetadata/ui-core-components';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { useEffect, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { Navigate, useNavigate, useParams } from 'react-router-dom';
import DocumentTitle from '../../../../components/common/DocumentTitle/DocumentTitle';
import NoDataPlaceholder from '../../../../components/common/EmptyPlaceholder/NoDataPlaceholder';
import PermissionPlaceholder from '../../../../components/common/EmptyPlaceholder/PermissionPlaceholder';
import EntityDetailsPageSkeleton from '../../../../components/Entity/EntityDetailsPageSkeleton/EntityDetailsPageSkeleton';
import BusinessProcessDiagram from '../../../../components/governance/businessProcess/BusinessProcessDiagram/BusinessProcessDiagram';
import ProcessView from '../../../../components/governance/businessProcess/ProcessView/ProcessView';
import { DESIGNER_TAB } from '../../../../components/governance/businessProcess/ProcessView/ProcessView.constants';
import { ROUTES } from '../../../../constants/constants';
import { ClientErrors } from '../../../../enums/Axios.enum';
import { EntityType } from '../../../../enums/entity.enum';
import { ResourceEntity } from '../../../../enums/permissions.enum';
import { useEntityPermissions } from '../../../../hooks/useEntityPermissions/useEntityPermissions';
import { useFqn } from '../../../../hooks/useFqn';
import { restoreBusinessProcess } from '../../../../rest/businessProcessAPI';
import {
  businessProcessQueryFn,
  businessProcessQueryKey,
} from '../../../../rest/queries/businessProcessQuery';
import { getEntityMissingError } from '../../../../utils/EntityDisplayPureUtils';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { getDerivedPermissionFlags } from '../../../../utils/PermissionDerivation';
import { addToRecentViewed } from '../../../../utils/RecentActivityUtils';
import { getEntityDetailsPath } from '../../../../utils/RouterUtils';
import { showErrorToast, showSuccessToast } from '../../../../utils/ToastUtils';

const BusinessProcessPage = () => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { fqn } = useFqn();
  const isDesigner = useParams<{ tab?: string }>().tab === DESIGNER_TAB;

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

  // Restore is the way back from soft-delete, so it must not be gated on the entity not being deleted
  const ungatedFlags = useMemo(
    () => getDerivedPermissionFlags(permissions),
    [permissions]
  );

  const queryClient = useQueryClient();
  const { mutate: restore, isPending: isRestoring } = useMutation({
    mutationFn: () => restoreBusinessProcess(businessProcess?.id ?? ''),
    onSuccess: () => {
      showSuccessToast(
        t('message.entity-restored-success', {
          entity: t('label.process'),
        })
      );
      queryClient.invalidateQueries({ queryKey });
    },
    onError: (restoreError) => showErrorToast(restoreError as AxiosError),
  });
  const handleRestore = () => restore();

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

  // The process page is the view; its edit tab is the designer, which only an editor can open.
  const renderBody = () => {
    if (!isDesigner) {
      return (
        <ProcessView
          businessProcess={businessProcess}
          canEdit={flags.canEditAll}
        />
      );
    }

    return flags.canEditAll ? (
      <BusinessProcessDiagram businessProcess={businessProcess} flags={flags} />
    ) : (
      <Navigate
        replace
        to={getEntityDetailsPath(EntityType.BUSINESS_PROCESS, fqn)}
      />
    );
  };

  return (
    <div className="tw:h-[calc(100vh-var(--navbar-height))] tw:flex tw:flex-col">
      <DocumentTitle title={getEntityName(businessProcess)} />
      {businessProcess.deleted && (
        <Box
          align="center"
          className="tw:border-b tw:border-secondary tw:px-4 tw:py-2"
          justify="between">
          <Typography
            color="secondary"
            data-testid="business-process-deleted"
            size="text-sm">
            {t('label.deleted')}
          </Typography>
          {ungatedFlags.canEditAll && (
            <Button
              color="secondary"
              data-testid="business-process-restore"
              isLoading={isRestoring}
              size="sm"
              onPress={handleRestore}>
              {t('label.restore')}
            </Button>
          )}
        </Box>
      )}
      {renderBody()}
    </div>
  );
};

export default BusinessProcessPage;
