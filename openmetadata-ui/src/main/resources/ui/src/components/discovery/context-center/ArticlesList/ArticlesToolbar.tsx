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
import { FilterSelect } from '@openmetadata/ui-core-components';
import { FC, ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { EntityFields } from '../../../../enums/AdvancedSearch.enum';
import { SearchIndex } from '../../../../enums/search.enum';
import { EntityStatus } from '../../../../generated/entity/data/page';
import { useApplicationStore } from '../../../../hooks/useApplicationStore';
import { ExploreQuickFilterField } from '../../../../interface/quickFilter.interface';
import { PageLevelScope } from '../../../../utils/ContextCenterMenuUtils';
import ExploreQuickFilters from '../../../Explore/ExploreQuickFilters';
import { getArticlesFilter } from './articlesFilter.utils';
import ArticlesFilterTrigger from './ArticlesFilterTrigger';
import {
  ARTICLE_STATUSES,
  ARTICLE_STATUS_LABELS,
} from './ArticlesList.constants';
import { ARTICLES_LIST_STYLES } from './ArticlesList.styles';
import { ARTICLES_VIEWS } from './articlesView.utils';
import { ArticlesFilters } from './useArticlesFilters';

const FIELDS_BEFORE_STATUS: Set<string> = new Set([
  EntityFields.DOMAINS,
  EntityFields.OWNERS,
]);

const isBeforeStatus = ({ key }: ExploreQuickFilterField) =>
  FIELDS_BEFORE_STATUS.has(key);

const renderTrigger = (label: string, selected: { label: string }[]) => (
  <ArticlesFilterTrigger label={label} selected={selected} />
);

interface ArticlesToolbarProps {
  filters: ArticlesFilters;
  scope: PageLevelScope;
  /** Covers the filters while articles are selected. */
  selectionBar?: ReactNode;
}

const ArticlesToolbar: FC<ArticlesToolbarProps> = ({
  filters,
  scope,
  selectionBar,
}) => {
  const { t } = useTranslation();
  const userId = useApplicationStore((state) => state.currentUser?.id ?? '');
  const { quickFilters, setView, statuses, view } = filters;
  const statusLabel = t('label.status');
  const statusOptions = ARTICLE_STATUSES.map((status) => ({
    label: t(ARTICLE_STATUS_LABELS[status] ?? ''),
    value: status,
  }));

  // Status is not what the index calls it (see articleStatus.utils), so it stands between two
  // groups of filters, and each group offers what the rest of the toolbar leaves.
  const renderFilters = (
    fields: ExploreQuickFilterField[],
    others: ExploreQuickFilterField[]
  ) => (
    <ExploreQuickFilters
      aggregations={{}}
      defaultQueryFilter={getArticlesFilter({
        quickFilters: others,
        scope,
        statuses,
        userId,
        view,
      })}
      fields={fields}
      index={SearchIndex.KNOWLEDGE_PAGE_INDEX}
      renderTrigger={renderTrigger}
      searchText={filters.searchText}
      showDeleted={false}
      onFieldValueSelect={filters.changeQuickFilter}
    />
  );
  const before = quickFilters.filter(isBeforeStatus);
  const after = quickFilters.filter((field) => !isBeforeStatus(field));

  return (
    <div
      className={ARTICLES_LIST_STYLES.toolbar}
      data-testid="articles-toolbar">
      <fieldset
        aria-label={t('label.view')}
        className={ARTICLES_LIST_STYLES.views}
        data-testid="articles-views">
        {ARTICLES_VIEWS.map(({ id, label }) => (
          <button
            aria-pressed={view === id}
            className={
              view === id
                ? ARTICLES_LIST_STYLES.viewOn
                : ARTICLES_LIST_STYLES.view
            }
            key={id}
            type="button"
            onClick={() => setView(id)}>
            {t(label)}
          </button>
        ))}
      </fieldset>
      {renderFilters(before, after)}
      <FilterSelect
        hideCounts
        commitMode="staged"
        data-testid="search-dropdown-status"
        label={statusLabel}
        options={statusOptions}
        searchable={false}
        selectedValues={statuses}
        selectionMode="multiple"
        trigger={renderTrigger(
          statusLabel,
          statusOptions.filter(({ value }) => statuses.includes(value))
        )}
        onChange={(values) => filters.setStatuses(values as EntityStatus[])}
      />
      {renderFilters(after, before)}
      {selectionBar}
    </div>
  );
};

export default ArticlesToolbar;
