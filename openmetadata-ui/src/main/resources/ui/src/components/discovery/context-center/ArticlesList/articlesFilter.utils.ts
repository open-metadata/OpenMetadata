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
import { ArticleSortOption } from '../../../../constants/ContextCenter.constants';
import { SearchIndex } from '../../../../enums/search.enum';
import { EntityStatus } from '../../../../generated/entity/data/page';
import { ExploreQuickFilterField } from '../../../../interface/quickFilter.interface';
import {
  getArticlesScopeFilter,
  PageLevelScope,
} from '../../../../utils/ContextCenterMenuUtils';
import { getCombinedQueryFilterObject } from '../../../../utils/ExplorePage/ExplorePageUtils';
import { getQuickFilterQuery } from '../../../../utils/ExplorePureUtils';
import { SearchPageRequest } from '../../../../utils/SearchPagedList.utils';
import { getArticleStatusFilter } from './articleStatus.utils';
import { ArticlesView, getArticlesViewFilter } from './articlesView.utils';

export interface ArticlesFilterParts {
  quickFilters: ExploreQuickFilterField[];
  scope: PageLevelScope;
  statuses: EntityStatus[];
  userId: string;
  view: ArticlesView;
}

/** Everything the list is narrowed to, as one search filter. */
export const getArticlesFilter = ({
  quickFilters,
  scope,
  statuses,
  userId,
  view,
}: ArticlesFilterParts) =>
  getCombinedQueryFilterObject(
    getCombinedQueryFilterObject(
      getQuickFilterQuery(quickFilters),
      getArticleStatusFilter(statuses)
    ),
    getArticlesScopeFilter(scope),
    getArticlesViewFilter(view, userId)
  );

interface ArticlesSearch extends ArticlesFilterParts {
  isArchived?: boolean;
  searchText: string;
  sort: ArticleSortOption;
}

export const getArticlesSearch = ({
  isArchived = false,
  searchText,
  sort,
  ...parts
}: ArticlesSearch): SearchPageRequest => ({
  includeDeleted: isArchived,
  query: searchText,
  queryFilter: getArticlesFilter(parts),
  searchIndex: SearchIndex.KNOWLEDGE_PAGE_INDEX,
  sortField: sort.esSortField,
  sortOrder: sort.sortOrder,
});
