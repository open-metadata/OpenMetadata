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
  Breadcrumbs,
  Button,
  Divider,
  Typography,
} from '@openmetadata/ui-core-components';
import { ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { EntityType } from '../../../../enums/entity.enum';
import { PublicationStatus } from '../../../../generated/entity/data/businessProcess';
import { getVersionPath } from '../../../../utils/RouterUtils';

interface ProcessDesignerHeaderProps {
  title: string;
  fullyQualifiedName: string;
  /** the entity version, which the status badge links to in the version history */
  version?: string;
  /** publishes so far, shown as v1, v2, ... */
  revision?: number;
  publicationStatus?: `${PublicationStatus}`;
  /** editors only; viewers get the title and the status */
  canEdit: boolean;
  isSaving: boolean;
  isPublishing: boolean;
  /** why the current user cannot publish, or undefined when they can */
  publishBlockedReason?: string;
  actions?: ReactNode;
  onNavigateToList: () => void;
  onSaveDraft: () => void;
  onPublish: () => void;
}

const StatusBadge = ({
  status,
  revision,
}: Pick<ProcessDesignerHeaderProps, 'revision'> & {
  status: `${PublicationStatus}`;
}) => {
  const { t } = useTranslation();
  if (status === 'Published') {
    return (
      <Badge color="success" size="sm">
        {t('label.published-version', { version: `v${revision ?? 1}` })}
      </Badge>
    );
  }

  return status === 'UnpublishedChanges' ? (
    <Badge color="warning" size="sm">
      {t('label.unpublished-changes')}
    </Badge>
  ) : (
    <Badge color="gray" size="sm">
      {t('label.draft')}
    </Badge>
  );
};

const ProcessDesignerHeader = ({
  title,
  fullyQualifiedName,
  version,
  revision,
  publicationStatus = 'Draft',
  canEdit,
  isSaving,
  isPublishing,
  publishBlockedReason,
  actions,
  onNavigateToList,
  onSaveDraft,
  onPublish,
}: ProcessDesignerHeaderProps) => {
  const { t } = useTranslation();

  return (
    <Box
      align="center"
      className="tw:border-b tw:border-secondary tw:px-4 tw:py-3"
      gap={4}
      justify="between"
      wrap="nowrap">
      <Box className="tw:min-w-0" direction="col" gap={1}>
        <Breadcrumbs
          items={[
            { id: 'list', label: t('label.business-process-plural') },
            { id: 'current', label: title },
          ]}
          size="sm"
          onAction={onNavigateToList}
        />
        <Box align="center" gap={3}>
          <Typography
            ellipsis
            as="h1"
            data-testid="process-designer-title"
            size="text-lg"
            weight="semibold">
            {title}
          </Typography>
          {version ? (
            <Link
              data-testid="process-status-badge"
              to={getVersionPath(
                EntityType.BUSINESS_PROCESS,
                fullyQualifiedName,
                version
              )}>
              <StatusBadge revision={revision} status={publicationStatus} />
            </Link>
          ) : (
            <StatusBadge revision={revision} status={publicationStatus} />
          )}
        </Box>
      </Box>
      <Box align="center" data-testid="process-designer-actions" gap={2}>
        {actions}
        {canEdit && (
          <>
            {actions && <Divider className="tw:h-6" orientation="vertical" />}
            <Button
              color="secondary"
              data-testid="business-process-save"
              isLoading={isSaving}
              size="sm"
              onPress={onSaveDraft}>
              {t('label.save-draft')}
            </Button>
            <Button
              color="primary"
              data-testid="business-process-publish"
              isDisabled={Boolean(publishBlockedReason)}
              isLoading={isPublishing}
              size="sm"
              tooltip={publishBlockedReason}
              onPress={onPublish}>
              {t('label.publish')}
            </Button>
          </>
        )}
      </Box>
    </Box>
  );
};

export default ProcessDesignerHeader;
