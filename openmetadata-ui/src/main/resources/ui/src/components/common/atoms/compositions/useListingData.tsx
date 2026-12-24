/*
 *  Copyright 2024 Collate.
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

import { useCallback, useEffect, useRef, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { PAGE_SIZE_BASE } from '../../../../constants/constants';
import { useIsRouteVisible } from '../../../../context/RouteVisibilityProvider/RouteVisibilityProvider';
import { SearchIndex } from '../../../../enums/search.enum';
import { useQuickFilterLabels } from '../../../../hooks/useQuickFilterLabels';
import { useSearchStore } from '../../../../hooks/useSearchStore';
import {
  SearchIndexValue,
  SearchResponse,
} from '../../../../interface/search.interface';
import { getAggregations } from '../../../../utils/ExplorePureUtils';
import { ExploreQuickFilterField } from '../../../Explore/ExplorePage.interface';
import { useDataFetching } from '../data/useDataFetching';
import { useSelectionState } from '../data/useSelectionState';
import { useUrlState } from '../data/useUrlState';
import { usePaginationState } from '../pagination/usePaginationState';
import { CellRenderer, ColumnConfig, ListingData } from '../shared/types';
import { useActionHandlers } from './useActionHandlers';
interface UseListingDataProps<T, SI extends SearchIndex> {
  searchIndex: SI;
  transform: (data: SearchResponse<SearchIndexValue<SI>>) => T[];
  baseFilter?: string;
  pageSize?: number;
  pageSizeOptions?: number[];
  filterKeys: string[];
  filterConfigs?: ExploreQuickFilterField[];
  columns: ColumnConfig<T>[];
  renderers?: CellRenderer<T>;
  basePath?: string;
  getEntityPath?: (entity: T) => string;
  addPath?: string;
  onCustomEntityClick?: (entity: T) => void;
  onCustomAddClick?: () => void;
  searchKey?: string;
  /** Run the search as a natural-language query while the NLQ toggle is on. */
  enableNlq?: boolean;
  /** Apply the URL's Custom Properties filter. */
  enableCustomPropertyFilter?: boolean;
}

export const useListingData = <
  T extends { id: string; name?: string; fullyQualifiedName?: string },
  SI extends SearchIndex
>(
  props: UseListingDataProps<T, SI>
): ListingData<T> => {
  const {
    searchIndex,
    transform,
    baseFilter = '',
    pageSize = PAGE_SIZE_BASE,
    pageSizeOptions,
    filterKeys,
    filterConfigs,
    columns,
    renderers = {},
    basePath,
    getEntityPath,
    addPath,
    onCustomEntityClick,
    onCustomAddClick,
    searchKey,
    enableNlq = false,
    enableCustomPropertyFilter,
  } = props;

  const isNlqActive = useSearchStore(
    (state) => state.isNLPEnabled && state.isNLPActive
  );
  const useNlq = enableNlq && isNlqActive;

  const urlStateHook = useUrlState({
    searchKey,
    filterKeys,
    filterConfigs,
    defaultPageSize: pageSize,
    enableCustomPropertyFilter,
  });
  const {
    urlState,
    parsedFilters,
    setSearchQuery,
    setFilters,
    setCustomPropertyFilter,
    setCurrentPage,
    setPageSize,
    resetFilters,
    resetAll,
    resetPaging,
  } = urlStateHook;

  const isOffScaleUrlSize = Boolean(
    pageSizeOptions && !pageSizeOptions.includes(urlState.pageSize)
  );
  const effectivePageSize = isOffScaleUrlSize
    ? pageSize
    : urlState.pageSize || pageSize;
  const [searchParams] = useSearchParams();
  const hasUrlPageSize =
    Number(searchParams.get('size')) > 0 && !isOffScaleUrlSize;
  const [pagedAtSize, setPagedAtSize] = useState(pageSize);
  const isPageFromOtherSize = !hasUrlPageSize && pagedAtSize !== pageSize;
  const effectivePage =
    isOffScaleUrlSize || isPageFromOtherSize ? 1 : urlState.currentPage;

  // Keep-alive keeps a visited listing mounted while another is on screen, and
  // every listing reads the same `q` param — so without this a hidden page
  // re-queries its own index on each keystroke and throws the answer away.
  const isRouteVisible = useIsRouteVisible();

  useEffect(() => {
    if (isRouteVisible && isOffScaleUrlSize) {
      resetPaging();
    }
  }, [isRouteVisible, isOffScaleUrlSize, resetPaging]);

  useEffect(() => {
    if (!isRouteVisible || pagedAtSize === pageSize) {
      return;
    }
    if (isPageFromOtherSize && urlState.currentPage > 1) {
      setCurrentPage(1);
    } else {
      setPagedAtSize(pageSize);
    }
  }, [
    isRouteVisible,
    pagedAtSize,
    pageSize,
    isPageFromOtherSize,
    urlState.currentPage,
    setCurrentPage,
  ]);

  const dataFetching = useDataFetching<T, SI>({
    searchIndex,
    transform,
    baseFilter,
    customPropertyFilter: urlState.customPropertyFilter,
    pageSize: effectivePageSize,
    useNlq,
  });

  const paginationState = usePaginationState({
    currentPage: effectivePage,
    totalEntities: dataFetching.totalEntities,
    pageSize: effectivePageSize,
    onPageChange: setCurrentPage,
  });

  const selectionState = useSelectionState(dataFetching.entities);

  const actionHandlers = useActionHandlers<
    T & { name?: string; fullyQualifiedName?: string }
  >({
    basePath,
    getEntityPath,
    addPath,
    onCustomEntityClick,
    onCustomAddClick,
  });

  const lastFetchedRef = useRef<string>('');

  useEffect(() => {
    if (!isRouteVisible) {
      return;
    }
    // Becoming visible must not refetch what is already on screen, so compare
    // against what was actually last fetched rather than just reacting to the
    // visibility flip.
    const signature = JSON.stringify([
      effectivePage,
      urlState.searchQuery,
      urlState.filters,
      urlState.customPropertyFilter,
      effectivePageSize,
    ]);
    if (signature === lastFetchedRef.current) {
      return;
    }
    lastFetchedRef.current = signature;

    dataFetching.searchEntities(
      effectivePage,
      urlState.searchQuery,
      urlState.filters
    );
  }, [
    effectivePage,
    urlState.searchQuery,
    urlState.filters,
    urlState.customPropertyFilter,
    effectivePageSize,
    // `useNlq` is left out on purpose: flipping the NLQ toggle must not run a
    // query by itself. As on Explore, NLQ runs when the user submits.
    isRouteVisible,
    // Note: dataFetching.searchEntities intentionally excluded - we always want the latest version
  ]);

  useEffect(() => {
    selectionState.clearSelection();
  }, [
    urlState.currentPage,
    urlState.searchQuery,
    urlState.filters,
    urlState.customPropertyFilter,
  ]);
  // Note: selectionState.clearSelection intentionally excluded - we always want the latest version

  const handleSearchChange = useCallback(
    (query: string) => {
      setSearchQuery(query);
      // Selection will be cleared by the useEffect that watches these changes
    },
    [setSearchQuery]
  );

  const handleFilterChange = useCallback(
    (filters: ExploreQuickFilterField[]) => {
      setFilters(filters);
      // Selection will be cleared by the useEffect that watches these changes
    },
    [setFilters]
  );

  const handlePageChange = useCallback(
    (page: number) => {
      setCurrentPage(page);
      // Selection will be cleared by the useEffect that watches these changes
    },
    [setCurrentPage]
  );

  const handlePageSizeChange = useCallback(
    (size: number) => {
      setPageSize(size);
    },
    [setPageSize]
  );

  // selectedEntities should be an array of IDs, not entities
  const selectedEntities = selectionState.selectedEntities;

  // The URL carries only the lowercased aggregation key, so the chips and the
  // checked dropdown options get their casing restored here.
  const hydratedFilters = useQuickFilterLabels({
    fields: parsedFilters,
    sources: dataFetching.entities,
    index: searchIndex,
  });

  // Refetch function to reload data with current filters
  const refetch = useCallback(() => {
    dataFetching.searchEntities(
      effectivePage,
      urlState.searchQuery,
      urlState.filters
    );
  }, [effectivePage, urlState.searchQuery, urlState.filters, dataFetching]);

  return {
    entities: dataFetching.entities,
    loading: dataFetching.loading,
    totalEntities: dataFetching.totalEntities,
    currentPage: paginationState.currentPage,
    totalPages: paginationState.totalPages,
    pageSize: paginationState.pageSize,
    columns,
    renderers,
    selectedEntities,
    isAllSelected: selectionState.isAllSelected,
    isIndeterminate: selectionState.isIndeterminate,
    handleSelectAll: selectionState.handleSelectAll,
    handleSelect: selectionState.handleSelect,
    isSelected: selectionState.isSelected,
    clearSelection: selectionState.clearSelection,
    urlState,
    parsedFilters: hydratedFilters,
    actionHandlers,
    filterOptions: {},
    aggregations: getAggregations(dataFetching.aggregations || {}),
    baseFilter,
    handleSearchChange,
    handleFilterChange,
    handleCustomPropertyFilterChange: setCustomPropertyFilter,
    handleClearFilters: resetFilters,
    handleClearAll: resetAll,
    handlePageChange,
    handlePageSizeChange,
    resetPaging,
    refetch,
  };
};
