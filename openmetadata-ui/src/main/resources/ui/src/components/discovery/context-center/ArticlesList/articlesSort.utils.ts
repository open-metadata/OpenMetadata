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
import { ArticlesColumnId, ARTICLES_COLUMNS } from './ArticlesList.constants';

export interface ArticlesSort {
  columnId: ArticlesColumnId;
  /** Whether it goes against the order the column starts with. */
  isReversed: boolean;
  option: ArticleSortOption;
}

const getColumnOption = (columnId: ArticlesColumnId): ArticleSortOption =>
  ARTICLES_COLUMNS.find(({ id }) => id === columnId)?.sort ??
  ARTICLES_COLUMNS[0].sort;

/** Newest first, as the list opens. */
export const DEFAULT_ARTICLES_SORT: ArticlesSort = {
  columnId: 'updated',
  isReversed: false,
  option: getColumnOption('updated'),
};

/** Sorts by a column, or turns the order around when the list is sorted by it already. */
export const getNextSort = (
  current: ArticlesSort,
  columnId: ArticlesColumnId
): ArticlesSort => {
  const isReversed = current.columnId === columnId && !current.isReversed;
  const option = getColumnOption(columnId);
  const opposite = option.sortOrder === 'asc' ? 'desc' : 'asc';

  return {
    columnId,
    isReversed,
    option: isReversed ? { ...option, sortOrder: opposite } : option,
  };
};
