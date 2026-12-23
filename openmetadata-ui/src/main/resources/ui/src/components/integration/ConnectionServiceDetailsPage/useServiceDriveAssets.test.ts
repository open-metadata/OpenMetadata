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
import { EntityType } from '../../../enums/entity.enum';
import { CursorType } from '../../../enums/pagination.enum';
import { File } from '../../../generated/entity/data/file';
import { Spreadsheet } from '../../../generated/entity/data/spreadsheet';
import { getDriveAssets } from '../../../rest/driveAPI';
import {
  DISPLAY_NAME_SORT_BY,
  FILE_SORT_URL_KEY,
  SPREADSHEET_SORT_URL_KEY,
} from '../../../utils/EntitySortUtils';
import { useServiceDriveAssets } from './useServiceDriveAssets';

const mockFilters: Record<string, string | undefined> = {};
const mockPagingCursor: { cursorType?: string; cursorValue?: string } = {};
const mockHandlePageChange = jest.fn();
// Stable like the real hook's `setPaging`: a fresh function per render would refetch forever.
const mockHandlePagingChange = jest.fn();
const mockPaging = { after: 'next-cursor', before: 'prev-cursor', total: 30 };

jest.mock('../../../hooks/paging/usePaging', () => ({
  usePaging: () => ({
    paging: mockPaging,
    pageSize: 15,
    currentPage: 1,
    handlePagingChange: mockHandlePagingChange,
    handlePageChange: mockHandlePageChange,
    pagingCursor: mockPagingCursor,
  }),
}));

jest.mock('../../../hooks/useTableFilters', () => ({
  useTableFilters: () => ({ filters: mockFilters, setFilters: jest.fn() }),
}));

jest.mock('../../../rest/driveAPI', () => ({
  getDriveAssets: jest.fn(),
}));

jest.mock('../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

const ASSET_FIELDS = 'tags,owners,domains,dataProducts,certification';

const fileNamed = (name: string) => ({ name } as File);

// Holds each request open until the test resolves it — by index, in request order — so a request
// can be made to resolve after the one that followed it.
type ResolveList = (names: string[]) => void;

const deferResponses = (count: number): ResolveList[] => {
  const resolvers: ResolveList[] = [];
  const deferred = () =>
    new Promise((resolve) => {
      resolvers.push((names) =>
        resolve({ data: names.map(fileNamed), paging: { total: names.length } })
      );
    });
  for (let i = 0; i < count; i++) {
    (getDriveAssets as jest.Mock).mockImplementationOnce(deferred);
  }

  return resolvers;
};

const renderFiles = (showDeleted = false) =>
  renderHook(
    ({ deleted }) =>
      useServiceDriveAssets<File>(EntityType.FILE, 'drive-svc', deleted),
    { initialProps: { deleted: showDeleted } }
  );

const renderSpreadsheets = (showDeleted = false) =>
  renderHook(
    ({ deleted }) =>
      useServiceDriveAssets<Spreadsheet>(
        EntityType.SPREADSHEET,
        'drive-svc',
        deleted
      ),
    { initialProps: { deleted: showDeleted } }
  );

describe('useServiceDriveAssets', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    delete mockFilters.file;
    delete mockFilters[FILE_SORT_URL_KEY];
    delete mockFilters[SPREADSHEET_SORT_URL_KEY];
    delete mockPagingCursor.cursorType;
    delete mockPagingCursor.cursorValue;
    (getDriveAssets as jest.Mock).mockResolvedValue({
      data: [fileNamed('q3-budget.pdf')],
      paging: { total: 1 },
    });
  });

  it('lists the top-level assets of the service with the fields the table renders', async () => {
    const { result } = renderFiles();

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(getDriveAssets).toHaveBeenCalledWith(EntityType.FILE, {
      service: 'drive-svc',
      fields: ASSET_FIELDS,
      root: true,
      paging: { limit: 15 },
      include: 'non-deleted',
    });
    expect(result.current.items).toEqual([fileNamed('q3-budget.pdf')]);
    expect(mockHandlePagingChange).toHaveBeenCalledWith({ total: 1 });
  });

  it('lists deleted assets when the deleted switch is on', async () => {
    renderFiles(true);

    await waitFor(() =>
      expect(getDriveAssets).toHaveBeenCalledWith(
        EntityType.FILE,
        expect.objectContaining({ include: 'deleted' })
      )
    );
  });

  it('fetches the page the URL cursor points at', async () => {
    mockPagingCursor.cursorType = 'after';
    mockPagingCursor.cursorValue = 'cursor-2';
    renderFiles();

    await waitFor(() =>
      expect(getDriveAssets).toHaveBeenCalledWith(
        EntityType.FILE,
        expect.objectContaining({ paging: { after: 'cursor-2', limit: 15 } })
      )
    );
  });

  it('leaves the rows to the table while its search is active', () => {
    mockFilters.file = 'budget';
    renderFiles();

    expect(getDriveAssets).not.toHaveBeenCalled();
  });

  it('keeps the latest list when an earlier request resolves after it', async () => {
    const pending = deferResponses(2);
    const { result, rerender } = renderFiles();
    await waitFor(() => expect(getDriveAssets).toHaveBeenCalledTimes(1));

    rerender({ deleted: true });
    await waitFor(() => expect(getDriveAssets).toHaveBeenCalledTimes(2));

    await act(async () => pending[1](['deleted.pdf']));
    await act(async () => pending[0](['live.pdf']));

    expect(result.current.items).toEqual([fileNamed('deleted.pdf')]);
    expect(result.current.isLoading).toBe(false);
  });

  it('pages with the cursor of the direction asked for', async () => {
    const { result } = renderFiles();
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    act(() =>
      result.current.onPageChange({
        cursorType: CursorType.AFTER,
        currentPage: 2,
      })
    );

    expect(mockHandlePageChange).toHaveBeenCalledWith(
      2,
      { cursorType: 'after', cursorValue: 'next-cursor' },
      15
    );
  });

  it('pages by number while searching, as search results have no cursor', async () => {
    mockFilters.file = 'budget';
    const { result } = renderFiles();

    act(() =>
      result.current.onPageChange({
        cursorType: CursorType.AFTER,
        currentPage: 2,
      })
    );

    expect(mockHandlePageChange).toHaveBeenCalledWith(2);
  });

  it('empties the list and says why when the request fails', async () => {
    (getDriveAssets as jest.Mock).mockRejectedValueOnce(new Error('boom'));
    const { result } = renderFiles();

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(result.current.items).toEqual([]);
    expect(mockHandlePagingChange).toHaveBeenCalledWith(
      expect.objectContaining({ total: 0 })
    );
  });

  it('sends sortBy/sortOrder when the file Name sort is asc', async () => {
    mockFilters[FILE_SORT_URL_KEY] = 'asc';
    const { result } = renderFiles();

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(getDriveAssets).toHaveBeenCalledWith(EntityType.FILE, {
      service: 'drive-svc',
      fields: ASSET_FIELDS,
      root: true,
      paging: {
        limit: 15,
        sortBy: DISPLAY_NAME_SORT_BY,
        sortOrder: 'asc',
      },
      include: 'non-deleted',
    });
  });

  it('sends sortBy/sortOrder when the file Name sort is desc', async () => {
    mockFilters[FILE_SORT_URL_KEY] = 'desc';
    const { result } = renderFiles();

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(getDriveAssets).toHaveBeenCalledWith(
      EntityType.FILE,
      expect.objectContaining({
        paging: {
          limit: 15,
          sortBy: DISPLAY_NAME_SORT_BY,
          sortOrder: 'desc',
        },
      })
    );
  });

  it('sends no sort params when the file Name sort is unset', async () => {
    const { result } = renderFiles();

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(getDriveAssets).toHaveBeenCalledWith(EntityType.FILE, {
      service: 'drive-svc',
      fields: ASSET_FIELDS,
      root: true,
      paging: { limit: 15 },
      include: 'non-deleted',
    });
  });

  it('refetches with sort params when the Name sort changes on page 1', async () => {
    const { result, rerender } = renderFiles();
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(getDriveAssets).toHaveBeenCalledTimes(1);

    // Simulate the table's `useNameSort` writing `?fileSort=asc` to the URL.
    mockFilters[FILE_SORT_URL_KEY] = 'asc';
    rerender({ deleted: false });

    await waitFor(() => expect(getDriveAssets).toHaveBeenCalledTimes(2));

    expect(getDriveAssets).toHaveBeenLastCalledWith(EntityType.FILE, {
      service: 'drive-svc',
      fields: ASSET_FIELDS,
      root: true,
      paging: {
        limit: 15,
        sortBy: DISPLAY_NAME_SORT_BY,
        sortOrder: 'asc',
      },
      include: 'non-deleted',
    });
  });

  it('keeps the sort order while paging to the next cursor', async () => {
    mockPagingCursor.cursorType = 'after';
    mockPagingCursor.cursorValue = 'cursor-2';
    mockFilters[FILE_SORT_URL_KEY] = 'asc';
    const { result } = renderFiles();

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(getDriveAssets).toHaveBeenCalledWith(EntityType.FILE, {
      service: 'drive-svc',
      fields: ASSET_FIELDS,
      root: true,
      paging: {
        after: 'cursor-2',
        limit: 15,
        sortBy: DISPLAY_NAME_SORT_BY,
        sortOrder: 'asc',
      },
      include: 'non-deleted',
    });
  });

  it('sends the spreadsheet sort params when ?spreadsheetSort=desc is set', async () => {
    mockFilters[SPREADSHEET_SORT_URL_KEY] = 'desc';
    const { result } = renderSpreadsheets();

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(getDriveAssets).toHaveBeenCalledWith(EntityType.SPREADSHEET, {
      service: 'drive-svc',
      fields: ASSET_FIELDS,
      root: true,
      paging: {
        limit: 15,
        sortBy: DISPLAY_NAME_SORT_BY,
        sortOrder: 'desc',
      },
      include: 'non-deleted',
    });
  });

  it('leaves the rows to the table search even when a sort is set', () => {
    mockFilters.file = 'budget';
    mockFilters[FILE_SORT_URL_KEY] = 'asc';
    renderFiles();

    expect(getDriveAssets).not.toHaveBeenCalled();
  });
});
