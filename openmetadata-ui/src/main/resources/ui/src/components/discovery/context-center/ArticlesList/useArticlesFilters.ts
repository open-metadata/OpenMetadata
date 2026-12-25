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
import { useCallback, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ARTICLES_LIST_QUICK_FILTER_FIELDS } from '../../../../constants/ContextCenter.constants';
import { EntityStatus } from '../../../../generated/entity/data/page';
import { ExploreQuickFilterField } from '../../../../interface/quickFilter.interface';
import { ARTICLE_STATUS_LABELS } from './ArticlesList.constants';
import { ArticlesView, ARTICLES_VIEWS } from './articlesView.utils';

export interface ActiveArticlesFilter {
  id: string;
  label: string;
  onRemove: () => void;
}

const getDefaultQuickFilters = (): ExploreQuickFilterField[] =>
  ARTICLES_LIST_QUICK_FILTER_FIELDS.map((field) => ({
    ...field,
    singleSelect: false,
  }));

const withoutValue = (field: ExploreQuickFilterField, key: string) => ({
  ...field,
  value: field.value?.filter((option) => option.key !== key),
});

/** What the Articles list is narrowed to, besides the folder picked in the menu. */
export const useArticlesFilters = () => {
  const { t } = useTranslation();
  const [searchText, setSearchText] = useState('');
  const [quickFilters, setQuickFilters] = useState(getDefaultQuickFilters);
  const [statuses, setStatuses] = useState<EntityStatus[]>([]);
  const [view, setView] = useState<ArticlesView>('all');

  const changeQuickFilter = useCallback(
    (field: ExploreQuickFilterField) =>
      setQuickFilters((current) =>
        current.map((existing) =>
          existing.key === field.key ? field : existing
        )
      ),
    []
  );

  const removeStatus = useCallback(
    (status: EntityStatus) =>
      setStatuses((current) => current.filter((item) => item !== status)),
    []
  );

  const clear = useCallback(() => {
    setSearchText('');
    setQuickFilters(getDefaultQuickFilters());
    setStatuses([]);
    setView('all');
  }, []);

  const active = useMemo<ActiveArticlesFilter[]>(() => {
    const viewLabel = ARTICLES_VIEWS.find(({ id }) => id === view)?.label;
    const text = searchText.trim();

    return [
      ...(view === 'all'
        ? []
        : [
            {
              id: 'view',
              label: t(viewLabel ?? ''),
              onRemove: () => setView('all'),
            },
          ]),
      ...(text
        ? [
            {
              id: 'text',
              label: `“${text}”`,
              onRemove: () => setSearchText(''),
            },
          ]
        : []),
      ...statuses.map((status) => ({
        id: `status-${status}`,
        label: t(ARTICLE_STATUS_LABELS[status] ?? ''),
        onRemove: () => removeStatus(status),
      })),
      ...quickFilters.flatMap((field) =>
        (field.value ?? []).map(({ key, label }) => ({
          id: `${field.key}-${key}`,
          label,
          onRemove: () => changeQuickFilter(withoutValue(field, key)),
        }))
      ),
    ];
  }, [
    changeQuickFilter,
    quickFilters,
    removeStatus,
    searchText,
    statuses,
    t,
    view,
  ]);

  return {
    active,
    changeQuickFilter,
    clear,
    quickFilters,
    searchText,
    setSearchText,
    setStatuses,
    setView,
    statuses,
    view,
  };
};

export type ArticlesFilters = ReturnType<typeof useArticlesFilters>;
