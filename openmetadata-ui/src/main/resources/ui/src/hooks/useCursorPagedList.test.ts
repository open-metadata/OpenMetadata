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
import { useCursorPagedList } from './useCursorPagedList';

jest.mock('../utils/ToastUtils', () => ({ showErrorToast: jest.fn() }));

const fetchPage = jest.fn();

describe('useCursorPagedList', () => {
  beforeEach(() => {
    fetchPage.mockReset();
    fetchPage.mockResolvedValue({
      data: ['a'],
      paging: { total: 40, after: 'next', before: 'prev' },
    });
  });

  it('loads the first page with the default page size', async () => {
    const { result } = renderHook(() => useCursorPagedList(fetchPage));

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(fetchPage).toHaveBeenCalledWith({ limit: 15 });
    expect(result.current.items).toEqual(['a']);
    expect(result.current.totalPages).toBe(3);
    expect(result.current.showPagination).toBe(true);
  });

  it('says a page failed to load, until one loads again', async () => {
    fetchPage.mockRejectedValueOnce(new Error('500'));
    const { result } = renderHook(() => useCursorPagedList(fetchPage));
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(result.current.hasFailed).toBe(true);

    await act(async () => result.current.onPageChange(1));

    expect(result.current.hasFailed).toBe(false);
    expect(result.current.items).toEqual(['a']);
  });

  it('starts at the first step of the scale its caller passes', async () => {
    const { result } = renderHook(() =>
      useCursorPagedList(fetchPage, [12, 24, 48])
    );

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(fetchPage).toHaveBeenCalledWith({ limit: 12 });
    expect(result.current.pageSize).toBe(12);
    expect(result.current.totalPages).toBe(4);
  });

  it('follows the after cursor forward and reloads the first page going back to 1', async () => {
    const { result } = renderHook(() => useCursorPagedList(fetchPage));
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    await act(async () => result.current.onPageChange(2));

    expect(fetchPage).toHaveBeenLastCalledWith({ after: 'next', limit: 15 });

    await act(async () => result.current.onPageChange(1));

    // Page 1 needs no cursor: it is simply the first page again.
    expect(fetchPage).toHaveBeenLastCalledWith({ limit: 15 });
  });

  it('restarts from page 1 when the page size changes', async () => {
    const { result } = renderHook(() => useCursorPagedList(fetchPage));
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    await act(async () => result.current.onPageChange(2));
    await act(async () => result.current.onPageSizeChange(25));

    expect(result.current.page).toBe(1);
    expect(fetchPage).toHaveBeenLastCalledWith({ limit: 25 });
  });

  it('ignores a slower earlier response once a newer request was made', async () => {
    let resolveFirst: ((value: unknown) => void) | undefined;
    const slowFirst = jest
      .fn()
      .mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            resolveFirst = resolve;
          })
      )
      .mockResolvedValue({ data: ['new'], paging: { total: 1 } });

    const { result, rerender } = renderHook(
      ({ fetcher }) => useCursorPagedList(fetcher),
      { initialProps: { fetcher: slowFirst } }
    );
    rerender({ fetcher: jest.fn(slowFirst) });

    await waitFor(() => expect(result.current.items).toEqual(['new']));

    await act(async () => {
      resolveFirst?.({ data: ['stale'], paging: { total: 1 } });
    });

    expect(result.current.items).toEqual(['new']);
  });

  it('jumps to a page it has not loaded by walking the cursors in between', async () => {
    fetchPage.mockImplementation(({ after }: { after?: string }) => {
      const pageNumber = after ? Number(after.replace('p', '')) : 1;

      return Promise.resolve({
        data: [`item-${pageNumber}`],
        paging: {
          total: 60,
          after: `p${pageNumber + 1}`,
          before: `b${pageNumber}`,
        },
      });
    });
    const { result } = renderHook(() => useCursorPagedList(fetchPage));
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    await act(async () => {
      await result.current.onPageChange(3);
    });

    expect(result.current.page).toBe(3);
    expect(result.current.items).toEqual(['item-3']);

    // Back to page 2 uses page 3's `before` cursor, no walking needed.
    fetchPage.mockClear();
    await act(async () => {
      await result.current.onPageChange(2);
    });

    expect(fetchPage).toHaveBeenCalledTimes(1);
    expect(fetchPage).toHaveBeenCalledWith({ before: 'b3', limit: 15 });
  });

  it('opens a far page of an offset-paged list with one request', async () => {
    const { result } = renderHook(() =>
      useCursorPagedList(fetchPage, [25], true)
    );
    await waitFor(() => expect(result.current.isLoading).toBe(false));
    fetchPage.mockClear();

    await act(async () => result.current.onPageChange(40));

    expect(fetchPage.mock.calls).toEqual([[{ after: '975', limit: 25 }]]);
    expect(result.current.page).toBe(40);
  });

  it('does not cache cursors from a response that arrives after the list restarted', async () => {
    let resolveOldPage2: ((value: unknown) => void) | undefined;
    const oldList = jest.fn(({ after }: { after?: string }) =>
      after
        ? new Promise((resolve) => {
            resolveOldPage2 = resolve;
          })
        : Promise.resolve({
            data: ['old-1'],
            paging: { total: 60, after: 'old-2' },
          })
    );
    const newList = jest.fn(({ after }: { after?: string }) =>
      Promise.resolve({
        data: [after ? `new-${after}` : 'new-1'],
        paging: { total: 60, after: after === 'new-2' ? 'new-3' : 'new-2' },
      })
    );
    const { result, rerender } = renderHook(
      ({ fetcher }) => useCursorPagedList(fetcher),
      { initialProps: { fetcher: oldList as typeof fetchPage } }
    );
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    // Page 2 of the old list is still loading when the filter changes.
    act(() => {
      void result.current.onPageChange(2);
    });
    rerender({ fetcher: newList as typeof fetchPage });
    await waitFor(() => expect(result.current.items).toEqual(['new-1']));
    await act(async () => {
      resolveOldPage2?.({
        data: ['old-2'],
        paging: { total: 60, after: 'old-3' },
      });
    });

    await act(async () => {
      await result.current.onPageChange(3);
    });

    expect(newList).toHaveBeenCalledWith({ after: 'new-2', limit: 15 });
    expect(newList).not.toHaveBeenCalledWith({ after: 'old-3', limit: 15 });
    expect(result.current.items).toEqual(['new-new-3']);
  });

  it('drops a slow jump when a newer page change happens before it lands', async () => {
    let releaseWalk: ((value: unknown) => void) | undefined;
    fetchPage.mockImplementation(({ after }: { after?: string }) => {
      if (after === 'p2') {
        // The walk's first skipped page is slow.
        return new Promise((resolve) => {
          releaseWalk = resolve;
        });
      }
      const pageNumber = after ? Number(after.replace('p', '')) : 1;

      return Promise.resolve({
        data: [`item-${pageNumber}`],
        paging: { total: 60, after: `p${pageNumber + 1}` },
      });
    });
    const { result } = renderHook(() => useCursorPagedList(fetchPage));
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    // Jump 1 -> 3 (walks through page 2), then pick page 1 again meanwhile.
    let jump: Promise<unknown> | undefined;
    act(() => {
      jump = result.current.onPageChange(3);
    });

    expect(result.current.isLoading).toBe(true);

    await act(async () => {
      await result.current.onPageChange(1);
    });
    await act(async () => {
      releaseWalk?.({ data: ['item-2'], paging: { total: 60, after: 'p3' } });
      await jump;
    });

    expect(result.current.page).toBe(1);
    expect(result.current.items).toEqual(['item-1']);
    expect(fetchPage).not.toHaveBeenCalledWith({ after: 'p3', limit: 15 });
  });

  it('keeps the pager for a single page of items at the default size', async () => {
    fetchPage.mockResolvedValue({ data: ['a', 'b'], paging: { total: 2 } });

    const { result } = renderHook(() =>
      useCursorPagedList(fetchPage, [12, 24, 48])
    );

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(result.current.pageSize).toBe(12);
    expect(result.current.showPagination).toBe(true);
  });

  it('hides the pager when the list is empty', async () => {
    fetchPage.mockResolvedValue({ data: [], paging: { total: 0 } });

    const { result } = renderHook(() =>
      useCursorPagedList(fetchPage, [12, 24, 48])
    );

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(result.current.showPagination).toBe(false);
  });

  it('keeps the rows of a load that ends after a jump to another page failed', async () => {
    const { result } = renderHook(() => useCursorPagedList(fetchPage));
    await waitFor(() => expect(result.current.isLoading).toBe(false));
    fetchPage.mockResolvedValueOnce({
      data: [],
      paging: { total: 40, after: 'next' },
    });
    await act(async () => result.current.onPageChange(2));
    let answerFirstPage: (page: unknown) => void = jest.fn();
    fetchPage.mockRejectedValue(new Error('offline')).mockReturnValueOnce(
      new Promise((resolve) => {
        answerFirstPage = resolve;
      })
    );

    await act(async () => {
      void result.current.onPageChange(1);
      await result.current.onPageChange(4);
    });

    expect(result.current.hasFailed).toBe(true);

    await act(async () =>
      answerFirstPage({ data: ['a'], paging: { total: 40 } })
    );

    expect(result.current.items).toEqual(['a']);
    expect(result.current.hasFailed).toBe(false);
  });
});
