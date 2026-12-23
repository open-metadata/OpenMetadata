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
import { Box, Button, Dropdown } from '@openmetadata/ui-core-components';
import { useQueryClient } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { isAIRegistryEntityType } from '../../../constants/aiRegistry.constants';
import { REGISTRY_RESOURCES } from '../../../constants/aiRegistryPermissions.constants';
import { ROUTES } from '../../../constants/constants';
import { useRegistryReviewTasks } from '../../../hooks/governance/useRegistryReviewTasks';
import { useEntityPermissions } from '../../../hooks/useEntityPermissions/useEntityPermissions';
import {
  RegistryAsset,
  RegistryAssetType,
  transitionRegistryAsset,
} from '../../../rest/aiRegistryAPI';
import { getAIRegistryReviewPath } from '../../../utils/RouterUtils';
import { showErrorToast } from '../../../utils/ToastUtils';
import DeleteEntityModal from '../../common/DeleteWidget/DeleteEntityModal';
import { useCurrentUserIds } from '../../discovery/personal-space/InboxPage/useCurrentUserIds';

import {
  getRegistryLifecycle,
  hasRegistryEditAccess,
} from './RegistryAssetForm.utils';

import {
  ClockRewind,
  Edit01,
  ShieldTick,
  Trash01,
} from '@openmetadata/ui-core-components/icons';
import entityUtilClassBase from '../../../utils/EntityUtilClassBase';

interface RegistryAssetActionsProps {
  type: RegistryAssetType;
  asset: RegistryAsset;
  onSaved: (type: RegistryAssetType, asset: RegistryAsset) => void;
  onEdit: () => void;
  onVersions?: () => void;
}

function RegistryMenu({
  asset,
  type,
  editable,
  busy,
  canDelete,
  compliance,
  onEdit,
  onVersions,
}: Pick<
  RegistryAssetActionsProps,
  'asset' | 'type' | 'onEdit' | 'onVersions'
> & {
  editable: boolean;
  busy: boolean;
  canDelete: boolean;
  compliance?: string;
}) {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const client = useQueryClient();
  const [deleting, setDeleting] = useState(false);
  const choices = [
    {
      id: 'edit',
      label: 'label.edit',
      icon: Edit01,
      action: editable ? onEdit : undefined,
    },
    {
      id: 'compliance',
      label: 'label.compliance-in-ai-governance',
      icon: ShieldTick,
      href: compliance,
    },
    {
      id: 'history',
      label: 'label.version-history',
      icon: ClockRewind,
      action: onVersions,
    },
    {
      id: 'delete',
      label: 'label.delete',
      icon: Trash01,
      action: canDelete ? () => setDeleting(true) : undefined,
    },
  ].filter((choice) => choice.action || choice.href);
  if (!choices.length) {
    return null;
  }

  return (
    <>
      <Dropdown.Root>
        <Dropdown.DotsButton aria-label={t('label.action-plural')} />
        <Dropdown.Popover>
          <Dropdown.Menu
            aria-label={t('label.action-plural')}
            selectionMode="none"
            onAction={(key) =>
              choices.find((item) => item.id === key)?.action?.()
            }>
            {choices.map((choice) => (
              <Dropdown.Item
                href={choice.href}
                icon={choice.icon}
                id={choice.id}
                isDisabled={busy}
                key={choice.id}
                label={t(choice.label)}
                textValue={t(choice.label)}
              />
            ))}
          </Dropdown.Menu>
        </Dropdown.Popover>
      </Dropdown.Root>
      {deleting && isAIRegistryEntityType(type) && (
        <DeleteEntityModal
          allowSoftDelete
          prepareType
          visible
          afterDeleteAction={() => {
            void client.invalidateQueries({ queryKey: ['ai-registry-list'] });
            navigate(ROUTES.AI_REGISTRY, { replace: true });
          }}
          entityId={asset.id}
          entityName={asset.displayName ?? asset.name}
          entityType={type}
          onCancel={() => setDeleting(false)}
        />
      )}
    </>
  );
}

export default function RegistryAssetActions({
  type,
  asset,
  onSaved,
  onEdit,
  onVersions,
}: RegistryAssetActionsProps) {
  const { t } = useTranslation();
  const permissions = useEntityPermissions(
    REGISTRY_RESOURCES[type],
    { id: asset.id },
    { deleted: asset.deleted }
  );
  const pending = useRef(false);
  const [busy, setBusy] = useState(false);
  const { inReview, canSubmit, missingReviewer } = getRegistryLifecycle(
    type,
    asset,
    permissions
  );
  const viewerIds = useCurrentUserIds();
  const { assignedTasksByAsset } = useRegistryReviewTasks(
    inReview && !asset.deleted ? [asset.id] : [],
    viewerIds
  );
  const reviewTask = assignedTasksByAsset.get(asset.id);
  const submitForReview = async () => {
    if (pending.current) {
      return;
    }
    pending.current = true;
    setBusy(true);
    try {
      onSaved(
        type,
        await transitionRegistryAsset(type, asset.id, 'submitForReview')
      );
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setBusy(false);
      pending.current = false;
    }
  };

  const compliance = entityUtilClassBase.getAIRegistryComplianceLink(
    type,
    asset.fullyQualifiedName ?? asset.name
  );
  const editable = hasRegistryEditAccess(type, permissions);

  return (
    <Box align="center" gap={2} wrap="wrap">
      <RegistryMenu
        asset={asset}
        busy={busy}
        canDelete={permissions.canDelete}
        compliance={compliance}
        editable={editable}
        type={type}
        onEdit={onEdit}
        onVersions={onVersions}
      />
      {reviewTask && (
        <Button
          href={getAIRegistryReviewPath(
            type,
            asset.fullyQualifiedName ?? asset.name,
            reviewTask.id
          )}>
          {t('label.review')}
        </Button>
      )}
      {!asset.deleted && canSubmit && (
        <Button
          isDisabled={missingReviewer}
          isLoading={busy}
          tooltip={
            missingReviewer
              ? t('message.registry-reviewer-required')
              : undefined
          }
          onPress={submitForReview}>
          {t('label.submit-for-review')}
        </Button>
      )}
    </Box>
  );
}
