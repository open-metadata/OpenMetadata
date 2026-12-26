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
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Paging } from '../generated/type/paging';
import { CursorPageParams, useCursorPagedList } from './useCursorPagedList';

/**
 * A numbered list that is read again after a write. Search answers from its index a moment behind
 * the write, so rows known to have left are held back here until the filters change.
 */
export const useReloadablePagedList = <T extends { id: string }>(
  fetchPage: (params: CursorPageParams) => Promise<{
    data: T[];
    paging: Paging;
  }>,
  pageSizeOptions?: number[],
  isOffsetPaged?: boolean
) => {
  const { items, page, onPageChange, ...list } = useCursorPagedList(
    fetchPage,
    pageSizeOptions,
    isOffsetPaged
  );
  const [removedIds, setRemovedIds] = useState<ReadonlySet<string>>(new Set());

  useEffect(() => setRemovedIds(new Set()), [fetchPage]);

  const rows = useMemo(
    () => items.filter(({ id }) => !removedIds.has(id)),
    [items, removedIds]
  );

  const shown = useRef({ onPageChange, page, rows });
  shown.current = { onPageChange, page, rows };

  /**
   * Reads the list again; `removed` are the rows that no longer belong in it, `returned` the ones
   * that do again. It reads what the list shows when it is called: an Undo can come after someone
   * went on to another folder.
   */
  const reload = useCallback(
    (removed: string[] = [], returned: string[] = []) => {
      setRemovedIds(
        (current) =>
          new Set(
            [...current, ...removed].filter((id) => !returned.includes(id))
          )
      );
      const current = shown.current;
      const isPageEmptied =
        removed.length > 0 &&
        current.rows.every(({ id }) => removed.includes(id));

      return current.onPageChange(
        isPageEmptied ? Math.max(1, current.page - 1) : current.page
      );
    },
    []
  );

  /** Reads the list again after changes made elsewhere, which can have brought back any row. */
  const refresh = useCallback(() => {
    setRemovedIds(new Set());

    return shown.current.onPageChange(shown.current.page);
  }, []);

  // Rows removed elsewhere can leave the open page past the end of the list.
  const isEmptyPage = !list.isLoading && !list.hasFailed && items.length === 0;
  const isPastTheEnd = isEmptyPage && page > 1 && list.total > 0;
  const lastPage = Math.max(1, Math.min(page - 1, list.totalPages));

  useEffect(() => {
    if (isPastTheEnd) {
      void shown.current.onPageChange(lastPage);
    }
  }, [isPastTheEnd, lastPage]);

  return {
    ...list,
    isLoading: list.isLoading || isPastTheEnd,
    onPageChange,
    page,
    refresh,
    reload,
    rows,
  };
};
