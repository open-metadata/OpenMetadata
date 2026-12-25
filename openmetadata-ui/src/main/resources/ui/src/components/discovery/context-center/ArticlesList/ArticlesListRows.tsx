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
import { Box, Dot, Typography } from '@openmetadata/ui-core-components';
import { useQueryClient } from '@tanstack/react-query';
import { FC, useCallback } from 'react';
import { useTranslation } from 'react-i18next';
import { EntityStatus } from '../../../../generated/entity/data/page';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import { CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY } from '../../../../utils/ContextCenterQueryKeys';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { EntityStatusBadge } from '../../../Entity/EntityStatusBadge/EntityStatusBadge.component';
import KnowledgeCard from '../../../KnowledgeCenter/KnowledgeCard/KnowledgeCard';
import {
  KnowledgePageListErrorState,
  KnowledgePageListSkeleton,
  KnowledgePageNoSearchResults,
} from '../../../KnowledgeCenter/KnowledgePageListComponent/KnowledgePageListStates';
import { ArticlesListState } from './useArticlesList';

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

interface ArticlesListRowsProps {
  list: ArticlesListState;
}

const ArticlesListRows: FC<ArticlesListRowsProps> = ({ list }) => {
  const { articles, hasFailed, isLoading, page, reload } = list;
  const queryClient = useQueryClient();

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
        <KnowledgeCard
          badge={
            <EntityStatusBadge
              showDivider={false}
              status={article.entityStatus ?? EntityStatus.Unprocessed}
            />
          }
          folder={<ArticleFolder parent={article.parent} />}
          key={article.id}
          knowledgeItem={article}
          onDelete={handleDelete}
          onRefreshTagsCategory={refreshMenu}
        />
      ))}
    </Box>
  );
};

export default ArticlesListRows;
