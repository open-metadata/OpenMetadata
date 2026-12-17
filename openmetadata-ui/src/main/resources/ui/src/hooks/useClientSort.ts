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
import { Key, useCallback, useMemo, useState } from 'react';
import { SortOrder } from '../interface/table.interface';

export type RowComparator<T> = (a: T, b: T) => number;

interface SortReport {
  columnKey?: Key;
  order?: SortOrder;
}

interface ClientSortState {
  columnKey?: string;
  order: SortOrder;
}

/**
 * Sorts every row before the caller slices them into pages. A TableV2 column
 * `sorter` function orders only the rows the table is given, so a table that
 * pages on its own marks its columns `sorter: true`, reads `getSortOrder`, and
 * passes TableV2's sort report to `onSortChange`. `comparators` must be a
 * stable reference, keyed by column key.
 */
export const useClientSort = <T>(
  rows: T[],
  comparators: Record<string, RowComparator<T>>
) => {
  const [sort, setSort] = useState<ClientSortState>({ order: null });

  const sortedRows = useMemo(() => {
    const compare =
      sort.order && sort.columnKey ? comparators[sort.columnKey] : undefined;
    const direction = sort.order === 'descend' ? -1 : 1;

    return compare ? [...rows].sort((a, b) => direction * compare(a, b)) : rows;
  }, [rows, comparators, sort]);

  const onSortChange = useCallback((sorter: SortReport | SortReport[]) => {
    const { columnKey, order } = Array.isArray(sorter)
      ? sorter[0] ?? {}
      : sorter;
    setSort({
      columnKey: columnKey === undefined ? undefined : String(columnKey),
      order: order ?? null,
    });
  }, []);

  const getSortOrder = useCallback(
    (columnKey: string): SortOrder =>
      sort.columnKey === columnKey ? sort.order : null,
    [sort]
  );

  return { sortedRows, onSortChange, getSortOrder };
};
