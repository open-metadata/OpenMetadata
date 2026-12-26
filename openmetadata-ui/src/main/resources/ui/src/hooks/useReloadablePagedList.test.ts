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

import { act, renderHook, waitFor } from '@testing-library/react';
import { CursorPageParams } from './useCursorPagedList';
import { useReloadablePagedList } from './useReloadablePagedList';

const ROWS = Array.from({ length: 16 }, (_, index) => ({ id: `${index + 1}` }));

/** A search index that has not caught up yet: it keeps answering with every row. */
const fetchStale = async ({ after, limit }: CursorPageParams) => {
  const offset = Number(after ?? 0);

  return {
    data: ROWS.slice(offset, offset + limit),
    paging: { total: ROWS.length, after: after ? undefined : `${limit}` },
  };
};

const renderList = async () => {
  const hook = renderHook(
    ({ fetchPage }) => useReloadablePagedList(fetchPage),
    { initialProps: { fetchPage: fetchStale } }
  );
  await waitFor(() => expect(hook.result.current.isLoading).toBe(false));

  return hook;
};

describe('useReloadablePagedList', () => {
  it('holds back a removed row that search still returns', async () => {
    const { result } = await renderList();

    await act(async () => result.current.reload(['1']));

    expect(result.current.rows).toHaveLength(14);
    expect(result.current.rows[0]).toEqual({ id: '2' });
  });

  it('goes back a page when the removed rows were all it showed', async () => {
    const { result } = await renderList();
    await act(async () => result.current.onPageChange(2));

    expect(result.current.rows).toEqual([{ id: '16' }]);

    await act(async () => result.current.reload(['16']));

    expect(result.current.page).toBe(1);
  });

  it('stays on its page when it is read again without a removal', async () => {
    const { result } = await renderList();
    await act(async () => result.current.onPageChange(2));

    await act(async () => result.current.reload());

    expect(result.current.page).toBe(2);
    expect(result.current.rows).toEqual([{ id: '16' }]);
  });

  it('shows a held back row again once the filters change', async () => {
    const { result, rerender } = await renderList();
    await act(async () => result.current.reload(['1']));

    rerender({ fetchPage: (params) => fetchStale(params) });

    await waitFor(() => expect(result.current.rows[0]).toEqual({ id: '1' }));
  });

  it('reads the list that is open now when an undo comes from an earlier one', async () => {
    const { result, rerender } = await renderList();
    const undoFromBefore = result.current.reload;
    const other = [{ id: 'other' }];
    rerender({
      fetchPage: async () => ({
        data: other,
        paging: { total: 1, after: undefined },
      }),
    });
    await waitFor(() => expect(result.current.rows).toEqual(other));

    await act(async () => undoFromBefore([], ['1']));

    expect(result.current.rows).toEqual(other);
  });

  it('shows a held back row again when it is refreshed after changes elsewhere', async () => {
    const { result } = await renderList();
    await act(async () => result.current.reload(['1']));
    await act(async () => result.current.onPageChange(2));

    await act(async () => result.current.refresh());

    expect(result.current.page).toBe(2);

    await act(async () => result.current.onPageChange(1));

    expect(result.current.rows[0]).toEqual({ id: '1' });
  });

  it('opens the last page there is when the open one emptied elsewhere', async () => {
    let total = 61;
    const fetchPage = async ({ after, limit }: CursorPageParams) => {
      const offset = Number(after ?? 0);

      return {
        data: Array.from(
          { length: Math.max(0, Math.min(limit, total - offset)) },
          (_, index) => ({ id: `${offset + index + 1}` })
        ),
        paging: { total },
      };
    };
    const { result } = renderHook(() =>
      useReloadablePagedList(fetchPage, [15], true)
    );
    await waitFor(() => expect(result.current.isLoading).toBe(false));
    await act(async () => result.current.onPageChange(5));

    expect(result.current.rows).toEqual([{ id: '61' }]);

    total = 20;
    await act(async () => result.current.refresh());

    await waitFor(() => expect(result.current.page).toBe(2));

    expect(result.current.rows.map(({ id }) => id)).toEqual([
      '16',
      '17',
      '18',
      '19',
      '20',
    ]);
    expect(result.current.isLoading).toBe(false);
  });

  it('says so, once, when the way back from an emptied page cannot be read', async () => {
    let rowCount = 104;
    let isOffline = false;
    let requestCount = 0;
    // Its cursors are kept for 100 pages, so page 103 is not reached without reading page 102.
    const fetchPage = async ({ after }: CursorPageParams) => {
      requestCount++;
      const offset = Number(after ?? 0);
      if (isOffline) {
        throw new Error('offline');
      }
      // The connection goes once the emptied page was read.
      isOffline = offset >= rowCount;

      return {
        data: isOffline ? [] : [{ id: `${offset + 1}` }],
        paging: { total: rowCount, after: `${offset + 1}` },
      };
    };
    const { result } = renderHook(() => useReloadablePagedList(fetchPage, [1]));
    await waitFor(() => expect(result.current.isLoading).toBe(false));
    await act(async () => result.current.onPageChange(104));

    expect(result.current.rows).toEqual([{ id: '104' }]);

    const requestsBefore = requestCount;
    rowCount = 103;
    await act(async () => result.current.refresh());

    await waitFor(() => expect(result.current.hasFailed).toBe(true));

    expect(result.current.isLoading).toBe(false);
    expect(requestCount - requestsBefore).toBeLessThan(10);
  });
});
