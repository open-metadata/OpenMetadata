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
import { act, renderHook } from '@testing-library/react';
import { RowComparator, useClientSort } from './useClientSort';

interface Row {
  name: string;
  size: number;
}

const ROWS: Row[] = [
  { name: 'bravo', size: 2 },
  { name: 'alpha', size: 3 },
  { name: 'charlie', size: 1 },
];

const COMPARATORS: Record<string, RowComparator<Row>> = {
  name: (a, b) => a.name.localeCompare(b.name),
  size: (a, b) => a.size - b.size,
};

const names = (rows: Row[]) => rows.map((row) => row.name);

const renderSort = () => renderHook(() => useClientSort(ROWS, COMPARATORS));

describe('useClientSort', () => {
  it('keeps the rows as given until a sort is reported', () => {
    const { result } = renderSort();

    expect(result.current.sortedRows).toBe(ROWS);
    expect(result.current.getSortOrder('name')).toBeNull();
  });

  it('sorts every row by the reported column, ascending and descending', () => {
    const { result } = renderSort();

    act(() =>
      result.current.onSortChange({ columnKey: 'name', order: 'ascend' })
    );

    expect(names(result.current.sortedRows)).toEqual([
      'alpha',
      'bravo',
      'charlie',
    ]);
    expect(result.current.getSortOrder('name')).toBe('ascend');
    expect(result.current.getSortOrder('size')).toBeNull();

    act(() =>
      result.current.onSortChange([{ columnKey: 'size', order: 'descend' }])
    );

    expect(names(result.current.sortedRows)).toEqual([
      'alpha',
      'bravo',
      'charlie',
    ]);
    expect(result.current.getSortOrder('size')).toBe('descend');
  });

  it('goes back to the given order when the sort is cleared or has no comparator', () => {
    const { result } = renderSort();

    act(() => result.current.onSortChange({ columnKey: 'name', order: null }));

    expect(result.current.sortedRows).toBe(ROWS);

    act(() =>
      result.current.onSortChange({ columnKey: 'unknown', order: 'ascend' })
    );

    expect(result.current.sortedRows).toBe(ROWS);
    expect(result.current.getSortOrder('unknown')).toBe('ascend');
  });
});
