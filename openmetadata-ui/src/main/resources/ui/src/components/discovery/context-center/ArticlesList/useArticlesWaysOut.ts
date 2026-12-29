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

import { useTranslation } from 'react-i18next';
import { DEFAULT_ARTICLE_SORT_OPTION } from '../../../../constants/ContextCenter.constants';
import { useApplicationStore } from '../../../../hooks/useApplicationStore';
import { PageLevelScope } from '../../../../utils/ContextCenterMenuUtils';
import { useNarrowingFields } from '../EmptyList/useNarrowingFields';
import { WayOut } from '../EmptyList/useWaysOut';
import { getArticlesSearch } from './articlesFilter.utils';
import { ARTICLE_STATUS_LABELS } from './ArticlesList.constants';
import { ARTICLES_VIEWS } from './articlesView.utils';
import { ArticlesFilters } from './useArticlesFilters';

interface ArticlesWaysOutInput {
  filters: ArticlesFilters;
  /** Name of the folder in the scope. */
  folder?: string;
  scope: PageLevelScope;
  /** The text the list shows results for, which follows typing after a moment. */
  searchText: string;
  onLeaveFolder: () => void;
}

interface NarrowingWayOut extends WayOut {
  /** Whether it narrows the list now, and is not all that does. */
  applies: boolean;
}

/** What narrows the Articles list, each with the search the list would do without it. */
export const useArticlesWaysOut = ({
  filters,
  folder,
  scope,
  searchText,
  onLeaveFolder,
}: ArticlesWaysOutInput) => {
  const { t } = useTranslation();
  const userId = useApplicationStore((state) => state.currentUser?.id ?? '');
  const { hasFilters, quickFilters, statuses, view } = filters;
  const fields = useNarrowingFields(quickFilters);
  const now = {
    quickFilters,
    scope,
    searchText,
    sort: DEFAULT_ARTICLE_SORT_OPTION,
    statuses,
    userId,
    view,
  };
  const name = (key: string, value = '') => `${t(key)}: ${value}`;
  const viewLabel = ARTICLES_VIEWS.find(({ id }) => id === view)?.label ?? '';
  const isSearchOrFilter = hasFilters || Boolean(searchText);

  const narrowing: NarrowingWayOut[] = [
    ...fields.map(({ id, label, without }) => ({
      applies: true,
      id,
      label,
      request: getArticlesSearch({ ...now, quickFilters: without }),
      remove: () => filters.setQuickFilters(without),
    })),
    {
      applies: statuses.length > 0,
      id: 'status',
      label: name(
        'label.status-lowercase',
        statuses
          .map((status) => t(ARTICLE_STATUS_LABELS[status] ?? ''))
          .join(', ')
      ),
      request: getArticlesSearch({ ...now, statuses: [] }),
      remove: () => filters.setStatuses([]),
    },
    {
      applies: isSearchOrFilter && view !== 'all',
      id: 'view',
      label: name('label.view-lowercase', t(viewLabel)),
      request: getArticlesSearch({ ...now, view: 'all' }),
      remove: () => filters.setView('all'),
    },
    {
      applies: isSearchOrFilter && Boolean(folder),
      id: 'folder',
      label: name('label.folder-lowercase', folder),
      request: getArticlesSearch({ ...now, scope: {} }),
      remove: onLeaveFolder,
    },
    {
      applies: hasFilters && Boolean(searchText),
      id: 'search',
      label: name('label.search-lowercase', `“${searchText}”`),
      request: getArticlesSearch({ ...now, searchText: '' }),
      remove: () => filters.setSearchText(''),
    },
  ];

  return {
    candidates: narrowing.filter(({ applies }) => applies),
    folderRequest:
      folder && (isSearchOrFilter || view !== 'all')
        ? getArticlesSearch({
            ...now,
            quickFilters: [],
            searchText: '',
            statuses: [],
            view: 'all',
          })
        : undefined,
  };
};
