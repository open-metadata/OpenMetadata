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
import { useCallback, useEffect, useRef } from 'react';
import { SearchIndex } from '../../../../enums/search.enum';
import { ContextFile } from '../../../../generated/entity/data/contextFile';
import { useContextCenterMenuStore } from '../../../../hooks/useContextCenterMenuStore';
import { CursorPageParams } from '../../../../hooks/useCursorPagedList';
import { useReloadablePagedList } from '../../../../hooks/useReloadablePagedList';
import { ExploreQuickFilterField } from '../../../../interface/quickFilter.interface';
import { listContextFiles } from '../../../../rest/assetAPI';
import { getCombinedQueryFilterObject } from '../../../../utils/ExplorePage/ExplorePageUtils';
import { getQuickFilterQuery } from '../../../../utils/ExplorePureUtils';
import {
  fetchSearchPage,
  SearchPageRequest,
} from '../../../../utils/SearchPagedList.utils';
import { useReadOnReturn } from '../useReadOnReturn';

// ADR:2026-10-16-cursor-paged-lists-jump-by-walking
const MAX_WALKED_PAGES = 10;

export interface DocumentsListFilters {
  folderId?: string;
  searchText: string;
  quickFilters: ExploreQuickFilterField[];
}

export const getFolderQueryFilter = (folderId?: string) =>
  folderId
    ? { query: { bool: { must: [{ term: { 'folder.id': folderId } }] } } }
    : undefined;

export const getDocumentsSearch = ({
  folderId,
  searchText,
  quickFilters,
}: DocumentsListFilters): SearchPageRequest => ({
  query: searchText,
  queryFilter: getCombinedQueryFilterObject(
    getQuickFilterQuery(quickFilters),
    getFolderQueryFilter(folderId)
  ),
  searchIndex: SearchIndex.DRIVE_FILE,
  sortField: 'updatedAt',
  sortOrder: 'desc',
});

/**
 * One numbered page of documents: read from the database, or from search once a search text or
 * filter is set.
 */
export const useDocumentsList = ({
  folderId,
  searchText,
  quickFilters,
}: DocumentsListFilters) => {
  const hasActiveFilters = quickFilters.some((field) => field.value?.length);
  const isSearch = Boolean(searchText) || hasActiveFilters;
  const isNarrowed = isSearch || Boolean(folderId);

  const fetchPage = useCallback(
    (params: CursorPageParams) =>
      isSearch
        ? fetchSearchPage<ContextFile>(
            getDocumentsSearch({ folderId, searchText, quickFilters }),
            params
          )
        : listContextFiles({ ...params, folderId }),
    [folderId, isSearch, quickFilters, searchText]
  );

  const { rows, ...list } = useReloadablePagedList(
    fetchPage,
    undefined,
    isSearch
  );
  useReadOnReturn(list.refresh);

  const { reload } = list;
  const uploadCount = useContextCenterMenuStore((state) => state.uploadCount);
  const shownUploadCount = useRef(uploadCount);
  useEffect(() => {
    if (shownUploadCount.current !== uploadCount) {
      shownUploadCount.current = uploadCount;
      void reload();
    }
  }, [reload, uploadCount]);

  return {
    ...list,
    documents: rows,
    hasActiveFilters,
    /**
     * Whether any page can be opened by its number. Outside search a far page is reached through
     * the ones before it, which only a short list can afford.
     */
    hasPageNumbers: isSearch || list.totalPages <= MAX_WALKED_PAGES,
    /** There is no document at all, rather than none that match or a load that failed. */
    isEmpty:
      !list.isLoading && !list.hasFailed && !isNarrowed && list.total === 0,
  };
};
