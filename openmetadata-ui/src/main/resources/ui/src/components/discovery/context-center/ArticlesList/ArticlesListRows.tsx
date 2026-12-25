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
  Checkbox,
  Dot,
  Typography,
} from '@openmetadata/ui-core-components';
import { useQueryClient } from '@tanstack/react-query';
import { FC, useCallback } from 'react';
import { useTranslation } from 'react-i18next';
import { EntityStatus } from '../../../../generated/entity/data/page';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import { CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY } from '../../../../utils/ContextCenterQueryKeys';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { getKnowledgePageName } from '../../../../utils/KnowledgePagePureUtils';
import { EntityStatusBadge } from '../../../Entity/EntityStatusBadge/EntityStatusBadge.component';
import KnowledgeCard from '../../../KnowledgeCenter/KnowledgeCard/KnowledgeCard';
import {
  KnowledgePageListErrorState,
  KnowledgePageListSkeleton,
  KnowledgePageNoSearchResults,
} from '../../../KnowledgeCenter/KnowledgePageListComponent/KnowledgePageListStates';
import { ArticlesListState } from './useArticlesList';
import { useOpenReviewCounts } from './useOpenReviewCounts';

/** The folder or parent article a page is in; nothing for a page at the top level. */
const ArticleFolder: FC<Pick<KnowledgePage, 'parent'>> = ({ parent }) => {
  const { t } = useTranslation();

  return parent ? (
    <>
      <Dot className="tw:text-fg-quaternary" size="micro" />
      <Box align="center" className="tw:max-w-40 tw:mb-0.5">
        <Typography
          ellipsis
          color="quaternary"
          data-testid="folder-name"
          size="text-xs"
          weight="medium">
          {getEntityName(parent) || t('label.untitled')}
        </Typography>
      </Box>
    </>
  ) : null;
};

/** The comments and suggestions that wait for a decision. */
const OpenReviews: FC<{ count?: number }> = ({ count }) => {
  const { t } = useTranslation();

  return count ? (
    <Typography
      className="tw:whitespace-nowrap"
      color="secondary"
      data-testid="open-review-count"
      size="text-xs"
      weight="medium">
      {t('label.comments-with-count', { count })}
    </Typography>
  ) : null;
};

interface ArticlesListRowsProps {
  list: ArticlesListState;
  selectedIds: ReadonlySet<string>;
  onToggle: (id: string) => void;
}

const ArticlesListRows: FC<ArticlesListRowsProps> = ({
  list,
  selectedIds,
  onToggle,
}) => {
  const { t } = useTranslation();
  const { articles, hasFailed, isLoading, page, reload } = list;
  const queryClient = useQueryClient();
  const openReviewCounts = useOpenReviewCounts(articles);

  // Quick links are edited and deleted on their card; the menu names them too.
  const refreshMenu = useCallback(
    () =>
      void queryClient.invalidateQueries({
        queryKey: CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY,
      }),
    [queryClient]
  );
  const handleDelete = useCallback((id: string) => void reload([id]), [reload]);

  if (isLoading) {
    return <KnowledgePageListSkeleton />;
  }

  if (hasFailed) {
    return (
      <KnowledgePageListErrorState
        onReload={() => void list.onPageChange(page)}
      />
    );
  }

  if (articles.length === 0) {
    return <KnowledgePageNoSearchResults />;
  }

  return (
    <Box data-testid="knowledge-page-listing" direction="col" gap={4}>
      {articles.map((article) => (
        <Box
          align="center"
          data-testid={`article-row-${article.id}`}
          gap={3}
          key={article.id}>
          <Checkbox
            aria-label={t('label.select-entity', {
              entity: getKnowledgePageName(article, t),
            })}
            data-testid="article-checkbox"
            isSelected={selectedIds.has(article.id)}
            onChange={() => onToggle(article.id)}
          />
          <div className="tw:min-w-0 tw:flex-1">
            <KnowledgeCard
              badge={
                <Box align="center" gap={2}>
                  <EntityStatusBadge
                    showDivider={false}
                    status={article.entityStatus ?? EntityStatus.Unprocessed}
                  />
                  <OpenReviews count={openReviewCounts?.[article.id]} />
                </Box>
              }
              folder={<ArticleFolder parent={article.parent} />}
              knowledgeItem={article}
              onDelete={handleDelete}
              onRefreshTagsCategory={refreshMenu}
            />
          </div>
        </Box>
      ))}
    </Box>
  );
};

export default ArticlesListRows;
