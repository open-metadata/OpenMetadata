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
  BadgeWithDot,
  Box,
  Button,
  Divider,
} from '@openmetadata/ui-core-components';
import { ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { ROUTES } from '../../../../constants/constants';
import { EntityType } from '../../../../enums/entity.enum';
import { PublicationStatus } from '../../../../generated/entity/data/businessProcess';
import { revisionLabel } from '../../../../utils/BpmnDocumentUtils';
import { getVersionPath } from '../../../../utils/RouterUtils';

const CRUMB =
  'tw:w-fit tw:font-medium tw:text-brand-secondary tw:hover:underline';

interface ProcessDesignerHeaderProps {
  title: string;
  fullyQualifiedName: string;
  /** the entity version, which the status badge links to in the version history */
  version?: string;
  /** publishes so far, shown as v1, v2, ... */
  revision?: number;
  publicationStatus?: `${PublicationStatus}`;
  /** a line under the title, such as the domain, owner and process type */
  subtitle?: string;
  /** the process page the designer was opened from, as a second breadcrumb */
  viewPath?: string;
  /** shows Save draft and Publish; viewers and the process page get the title and the status */
  canEdit: boolean;
  isSaving?: boolean;
  isPublishing?: boolean;
  /** why the current user cannot publish, or undefined when they can */
  publishBlockedReason?: string;
  actions?: ReactNode;
  onSaveDraft?: () => void;
  onPublish?: () => void;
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
      <BadgeWithDot color="success" size="sm" type="pill-color">
        {t('label.published-version', { version: revisionLabel(revision) })}
      </BadgeWithDot>
    );
  }

  return status === 'UnpublishedChanges' ? (
    <BadgeWithDot color="warning" size="sm" type="pill-color">
      {t('label.unpublished-changes')}
    </BadgeWithDot>
  ) : (
    <BadgeWithDot color="gray" size="sm" type="pill-color">
      {t('label.draft')}
    </BadgeWithDot>
  );
};

const ProcessDesignerHeader = ({
  title,
  fullyQualifiedName,
  version,
  revision,
  publicationStatus = 'Draft',
  subtitle,
  viewPath,
  canEdit,
  isSaving,
  isPublishing,
  publishBlockedReason,
  actions,
  onSaveDraft,
  onPublish,
}: ProcessDesignerHeaderProps) => {
  const { t } = useTranslation();

  return (
    <header className="tw:flex tw:flex-wrap tw:items-center tw:gap-4 tw:border-b tw:border-secondary tw:bg-primary tw:px-5 tw:py-3.5">
      <Box className="tw:min-w-0 tw:flex-1" direction="col" gap={1}>
        <nav aria-label={t('label.breadcrumb')}>
          <ol className="tw:m-0 tw:flex tw:list-none tw:items-center tw:gap-1.5 tw:p-0 tw:text-[13px]">
            <li>
              {/* Core Breadcrumbs has no size that draws the prototype's 13px brand links. */}
              <Link
                className={CRUMB}
                data-testid="process-designer-breadcrumb"
                to={ROUTES.BUSINESS_PROCESSES}>
                {t('label.business-process-plural')}
              </Link>
            </li>
            {viewPath && (
              <>
                <li aria-hidden className="tw:text-quaternary">
                  /
                </li>
                <li>
                  <Link
                    className={CRUMB}
                    data-testid="process-page-breadcrumb"
                    to={viewPath}>
                    {t('label.process-page')}
                  </Link>
                </li>
              </>
            )}
          </ol>
        </nav>
        <Box align="center" className="tw:gap-2.5">
          {/* Plain h1: Typography as="h1" sits in .prose, whose unlayered h1 size beats the size utility. */}
          <h1
            className="tw:m-0 tw:min-w-0 tw:truncate tw:text-[20px] tw:leading-7 tw:font-semibold tw:text-primary"
            data-testid="process-designer-title">
            {title}
          </h1>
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
        {subtitle && (
          <span
            className="tw:text-[13px] tw:text-tertiary"
            data-testid="process-subtitle">
            {subtitle}
          </span>
        )}
      </Box>
      <Box
        align="center"
        data-testid="process-designer-actions"
        gap={2}
        wrap="wrap">
        {actions}
        {canEdit && (
          <>
            {actions && (
              <Divider className="tw:mx-1 tw:h-6" orientation="vertical" />
            )}
            <Button
              color="secondary"
              data-testid="business-process-save"
              isLoading={isSaving}
              size="md"
              onPress={onSaveDraft}>
              {t('label.save-draft')}
            </Button>
            <Button
              color="primary"
              data-testid="business-process-publish"
              isDisabled={Boolean(publishBlockedReason)}
              isLoading={isPublishing}
              size="md"
              tooltip={publishBlockedReason}
              onPress={onPublish}>
              {t('label.publish')}
            </Button>
          </>
        )}
      </Box>
    </header>
  );
};

export default ProcessDesignerHeader;
