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
import {
  fromTableSortOrder,
  NAME_SORT_URL_KEY,
  parseNameSortOrder,
  toTableSortOrder,
} from '../utils/EntitySortUtils';
import { useTableFilters } from './useTableFilters';

/** The parts of the table's `onChange` sorter and extra arguments this hook reads. */
interface TableSorter {
  order?: 'ascend' | 'descend' | null;
}
interface TableChangeExtra {
  action: 'paginate' | 'sort' | 'filter';
}

/**
 * Server-side sort of a list's Name column by the label it shows (display name, falling back to
 * name). The order lives in the URL under `urlKey`, so a reload or a shared link keeps it; lists
 * that share a page (a service's tabs) pass their own key so one tab's sort does not leak into
 * another's.
 *
 * A sort function would only reorder the page the table holds, so the column takes
 * `sorter: true` with `nameColumnSortOrder`, and the list fetches each page already ordered by
 * `nameSort`. `onSortChange` runs before the order changes; callers reset to the first page there.
 * ADR:2026-12-08-name-sorted-entity-lists-read-pages-from-search
 */
export const useNameSort = (
  onSortChange: () => void,
  urlKey = NAME_SORT_URL_KEY
) => {
  const { filters, setFilters } = useTableFilters({
    [urlKey]: undefined as string | undefined,
  });
  const nameSort = parseNameSortOrder(filters[urlKey]);

  const handleNameSortChange = useCallback(
    (
      _pagination: unknown,
      _filters: unknown,
      sorter: TableSorter | TableSorter[],
      extra: TableChangeExtra
    ) => {
      if (extra.action !== 'sort') {
        return;
      }
      const { order } = Array.isArray(sorter) ? sorter[0] : sorter;
      onSortChange();
      setFilters({ [urlKey]: fromTableSortOrder(order) ?? null });
    },
    [onSortChange, setFilters, urlKey]
  );

  return {
    nameSort,
    nameColumnSortOrder: toTableSortOrder(nameSort),
    handleNameSortChange,
  };
};
