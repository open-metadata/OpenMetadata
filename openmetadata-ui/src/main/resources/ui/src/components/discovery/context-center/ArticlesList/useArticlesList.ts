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
import { useCallback } from 'react';
import { ArticleSortOption } from '../../../../constants/ContextCenter.constants';
import { getKnowledgePageFields } from '../../../../constants/KnowledgeCenter.constant';
import { SearchIndex } from '../../../../enums/search.enum';
import { EntityStatus } from '../../../../generated/entity/data/page';
import { Include } from '../../../../generated/type/include';
import { useApplicationStore } from '../../../../hooks/useApplicationStore';
import { CursorPageParams } from '../../../../hooks/useCursorPagedList';
import { useReloadablePagedList } from '../../../../hooks/useReloadablePagedList';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import { ExploreQuickFilterField } from '../../../../interface/quickFilter.interface';
import { getListKnowledgePages } from '../../../../rest/knowledgeCenterAPI';
import { PageLevelScope } from '../../../../utils/ContextCenterMenuUtils';
import {
  fetchSearchPage,
  getCursorOffset,
  getOffsetPaging,
} from '../../../../utils/SearchPagedList.utils';
import { getArticlesFilter } from './articlesFilter.utils';
import { ArticlesView } from './articlesView.utils';

export interface ArticlesListFilters {
  /** Lists what is in the archive instead. */
  isArchived?: boolean;
  scope?: PageLevelScope;
  searchText: string;
  quickFilters?: ExploreQuickFilterField[];
  statuses?: EntityStatus[];
  pageSizeOptions?: number[];
  sort: ArticleSortOption;
  view?: ArticlesView;
}

const NO_SCOPE: PageLevelScope = {};
const NO_QUICK_FILTERS: ExploreQuickFilterField[] = [];
const NO_STATUSES: EntityStatus[] = [];

const readPageFromDatabase = async (
  params: CursorPageParams,
  { restSortBy, sortOrder }: ArticleSortOption,
  isArchived: boolean
) => {
  const offset = getCursorOffset(params);
  const { data, paging } = await getListKnowledgePages({
    fields: getKnowledgePageFields(['parent']),
    include: isArchived ? Include.Deleted : Include.NonDeleted,
    limit: params.limit,
    offset,
    sortBy: restSortBy,
    sortOrder,
  });

  return { data, paging: getOffsetPaging(offset, params.limit, paging.total) };
};

/**
 * One numbered page of articles and quick links: read from the database, or from search once the
 * list is narrowed or sorted by something only search can sort by.
 */
export const useArticlesList = ({
  isArchived = false,
  scope = NO_SCOPE,
  searchText,
  quickFilters = NO_QUICK_FILTERS,
  statuses = NO_STATUSES,
  pageSizeOptions,
  sort,
  view = 'all',
}: ArticlesListFilters) => {
  const userId = useApplicationStore((state) => state.currentUser?.id ?? '');
  const hasActiveFilters =
    view !== 'all' ||
    Object.keys(scope).length > 0 ||
    statuses.length > 0 ||
    quickFilters.some((field) => field.value?.length);
  const isNarrowed = Boolean(searchText) || hasActiveFilters;
  const isSearch = isNarrowed || !sort.restSortBy;

  const fetchPage = useCallback(
    (params: CursorPageParams) =>
      isSearch
        ? fetchSearchPage<KnowledgePage>(
            {
              includeDeleted: isArchived,
              query: searchText,
              queryFilter: getArticlesFilter({
                quickFilters,
                scope,
                statuses,
                userId,
                view,
              }),
              searchIndex: SearchIndex.KNOWLEDGE_PAGE_INDEX,
              sortField: sort.esSortField,
              sortOrder: sort.sortOrder,
            },
            params
          )
        : readPageFromDatabase(params, sort, isArchived),
    [
      isArchived,
      isSearch,
      quickFilters,
      scope,
      searchText,
      sort,
      statuses,
      userId,
      view,
    ]
  );

  const { rows, ...list } = useReloadablePagedList(fetchPage, pageSizeOptions);

  return {
    ...list,
    articles: rows,
    /** There is no article at all, rather than none that match or a load that failed. */
    isEmpty:
      !list.isLoading && !list.hasFailed && !isNarrowed && list.total === 0,
  };
};

export type ArticlesListState = ReturnType<typeof useArticlesList>;
