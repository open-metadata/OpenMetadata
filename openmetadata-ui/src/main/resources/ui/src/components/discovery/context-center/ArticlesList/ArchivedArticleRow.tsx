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
  Box,
  ButtonUtility,
  Checkbox,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  Article,
  QuickLink,
  Restore,
  Trash01,
} from '@openmetadata/ui-core-components/icons';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import {
  KnowledgePage,
  PageType,
} from '../../../../interface/knowledge-center.interface';
import contextCenterClassBase from '../../../../utils/ContextCenterClassBase';
import { getShortRelativeTime } from '../../../../utils/date-time/DateTimeUtils';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { getKnowledgePageName } from '../../../../utils/KnowledgePagePureUtils';

interface ArchivedArticleRowProps {
  article: KnowledgePage;
  canDelete: boolean;
  canRestore: boolean;
  isBusy: boolean;
  isSelected: boolean;
  onDelete: () => void;
  onRestore: () => void;
  onToggle: () => void;
}

const ArchivedArticleRow: FC<ArchivedArticleRowProps> = ({
  article,
  canDelete,
  canRestore,
  isBusy,
  isSelected,
  onDelete,
  onRestore,
  onToggle,
}) => {
  const { t } = useTranslation();
  const name = getKnowledgePageName(article, t);
  const isQuickLink = article.pageType === PageType.QUICK_LINK;
  const Icon = isQuickLink ? QuickLink : Article;
  const details = [
    article.parent && (getEntityName(article.parent) || t('label.untitled')),
    `${t('label.deleted')} ${getShortRelativeTime(article.updatedAt)}`,
    article.updatedBy,
  ].filter(Boolean);
  const title = (
    <Typography ellipsis size="text-sm" weight="medium">
      {name}
    </Typography>
  );

  return (
    <Box
      align="center"
      className="tw:border-b tw:border-secondary tw:px-4 tw:py-3 tw:last:border-0"
      data-testid={`archived-article-${article.id}`}
      gap={3}>
      <Checkbox
        aria-label={t('label.select-entity', { entity: name })}
        data-testid="archived-article-checkbox"
        isSelected={isSelected}
        onChange={onToggle}
      />
      <Icon
        aria-hidden
        className="tw:size-5 tw:shrink-0 tw:text-fg-quaternary"
      />
      <Box className="tw:min-w-0 tw:flex-1" direction="col">
        {isQuickLink ? (
          title
        ) : (
          <Link
            className="tw:text-primary tw:no-underline tw:hover:underline"
            to={contextCenterClassBase.getArticlePath(
              article.fullyQualifiedName
            )}>
            {title}
          </Link>
        )}
        <Typography ellipsis color="quaternary" size="text-xs">
          {details.join(' · ')}
        </Typography>
      </Box>
      {canRestore ? (
        <ButtonUtility
          data-testid="restore-article"
          icon={Restore}
          isDisabled={isBusy}
          tooltip={t('label.restore')}
          onClick={onRestore}
        />
      ) : null}
      {canDelete ? (
        <ButtonUtility
          data-testid="delete-article-forever"
          icon={Trash01}
          isDisabled={isBusy}
          tooltip={t('label.delete-forever')}
          onClick={onDelete}
        />
      ) : null}
    </Box>
  );
};

export default ArchivedArticleRow;
