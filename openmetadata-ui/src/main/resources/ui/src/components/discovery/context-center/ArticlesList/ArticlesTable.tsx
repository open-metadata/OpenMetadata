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
import { Skeleton } from '@openmetadata/ui-core-components';
import { ArticleSort } from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { getArticlePlace } from './articlePlace.utils';
import {
  ArticlesColumn,
  ArticlesColumnId,
  ARTICLES_COLUMNS,
} from './ArticlesList.constants';
import { ARTICLES_LIST_STYLES } from './ArticlesList.styles';
import { ArticlesSort } from './articlesSort.utils';
import ArticleTableRow from './ArticleTableRow';
import { useArticlePlaces } from './useArticlePlaces';
import { ArticleSelection } from './useArticleSelection';
import { ArticlesListState } from './useArticlesList';
import { useOpenReviewCounts } from './useOpenReviewCounts';

const LOADING_ROWS = 8;

interface ColumnHeaderProps {
  column: ArticlesColumn;
  sort: ArticlesSort;
  onSort: (id: ArticlesColumnId) => void;
}

const ColumnHeader: FC<ColumnHeaderProps> = ({ column, sort, onSort }) => {
  const { t } = useTranslation();
  const isSorted = sort.columnId === column.id;
  const order = sort.option.sortOrder === 'asc' ? 'ascending' : 'descending';

  return (
    <th
      aria-sort={isSorted ? order : undefined}
      className={classNames(
        ARTICLES_LIST_STYLES.headCell,
        column.widthClassName
      )}
      scope="col">
      <button
        className={ARTICLES_LIST_STYLES.sort}
        type="button"
        onClick={() => onSort(column.id)}>
        {t(column.label)}
        {isSorted && (
          <ArticleSort
            className={classNames({ 'tw:rotate-180': sort.isReversed })}
            size={13}
          />
        )}
      </button>
    </th>
  );
};

interface ArticlesTableProps {
  list: ArticlesListState;
  selection: ArticleSelection;
  sort: ArticlesSort;
  onQuickLinkChanged: () => void;
  onSort: (id: ArticlesColumnId) => void;
}

const ArticlesTable: FC<ArticlesTableProps> = ({
  list,
  selection,
  sort,
  onQuickLinkChanged,
  onSort,
}) => {
  const { t } = useTranslation();
  const { articles, isLoading } = list;
  const openReviewCounts = useOpenReviewCounts(articles);
  const places = useArticlePlaces(articles);
  const isFirstLoad = isLoading && articles.length === 0;

  return (
    <div
      className={ARTICLES_LIST_STYLES.tableFrame}
      data-testid="knowledge-page-listing">
      <table
        aria-busy={isLoading}
        aria-label={t('label.article-plural')}
        className={ARTICLES_LIST_STYLES.table}>
        <thead>
          <tr>
            <th
              className={classNames(ARTICLES_LIST_STYLES.headCell, 'tw:w-[4%]')}
              scope="col">
              <input
                aria-label={t('label.select-all-shown')}
                checked={selection.isAllSelected}
                className={ARTICLES_LIST_STYLES.check}
                data-testid="select-all-articles"
                type="checkbox"
                onChange={selection.toggleAll}
              />
            </th>
            {ARTICLES_COLUMNS.map((column) => (
              <ColumnHeader
                column={column}
                key={column.id}
                sort={sort}
                onSort={onSort}
              />
            ))}
          </tr>
        </thead>
        <tbody>
          {isFirstLoad
            ? Array.from({ length: LOADING_ROWS }, (_, index) => (
                <tr className={ARTICLES_LIST_STYLES.row} key={index}>
                  <td
                    className={ARTICLES_LIST_STYLES.cell}
                    colSpan={ARTICLES_COLUMNS.length + 1}>
                    <Skeleton height={16} width="100%" />
                  </td>
                </tr>
              ))
            : articles.map((article) => (
                <ArticleTableRow
                  article={article}
                  isSelected={selection.selectedIds.has(article.id)}
                  key={article.id}
                  openReviewCount={openReviewCounts?.[article.id]}
                  place={getArticlePlace(article, places)}
                  onQuickLinkChanged={onQuickLinkChanged}
                  onToggle={selection.toggle}
                />
              ))}
        </tbody>
      </table>
    </div>
  );
};

export default ArticlesTable;
