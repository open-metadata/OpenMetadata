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

import { useCallback, useMemo } from 'react';
import { useSearchParams } from 'react-router-dom';
import { PAGE_SIZE_BASE } from '../../../../constants/constants';
import { getCustomPropertyQueryFilter } from '../../../../utils/ExplorePureUtils';
import { ExploreQuickFilterField } from '../../../Explore/ExplorePage.interface';
import { UrlState, UrlStateConfig, UrlStateHook } from '../shared/types';

// The parameter Explore uses, so the value reads the same on every page.
const CUSTOM_PROPERTY_FILTER_KEY = 'customPropertyFilter';

export const useUrlState = (
  config: UrlStateConfig & { filterConfigs?: ExploreQuickFilterField[] }
): UrlStateHook => {
  const [searchParams, setSearchParams] = useSearchParams();

  const {
    searchKey = 'q',
    filterKeys,
    pageKey = 'page',
    pageSizeKey = 'size',
    defaultPageSize = PAGE_SIZE_BASE,
    filterConfigs,
    enableCustomPropertyFilter = false,
  } = config;

  const urlState: UrlState = useMemo(() => {
    const searchQuery = searchParams.get(searchKey) || '';
    const currentPage = Number.parseInt(searchParams.get(pageKey) || '1', 10);
    const pageSize = Number.parseInt(
      searchParams.get(pageSizeKey) || String(defaultPageSize),
      10
    );

    const filters: Record<string, string[]> = {};
    filterKeys.forEach((key: string) => {
      const filterValue = searchParams.get(key);
      filters[key] = filterValue ? filterValue.split(',').filter(Boolean) : [];
    });

    const customPropertyFilter =
      searchParams.get(CUSTOM_PROPERTY_FILTER_KEY) ?? '';

    return {
      searchQuery,
      filters,
      ...(enableCustomPropertyFilter && {
        // A value the search cannot apply reads as no filter, so nothing downstream treats the list as filtered.
        customPropertyFilter: getCustomPropertyQueryFilter(customPropertyFilter)
          ? customPropertyFilter
          : '',
      }),
      currentPage,
      pageSize,
    };
  }, [
    searchParams,
    searchKey,
    pageKey,
    pageSizeKey,
    defaultPageSize,
    filterKeys,
    enableCustomPropertyFilter,
  ]);

  const parsedFilters: ExploreQuickFilterField[] = useMemo(() => {
    if (!filterConfigs) {
      return [];
    }

    return filterConfigs.map((filterConfig) => {
      const values = urlState.filters[filterConfig.key] || [];

      return {
        ...filterConfig,
        value: values.map((v) => ({ key: v, label: v })),
      };
    });
  }, [urlState.filters, filterConfigs]);

  const updateUrlParams = useCallback(
    (updates: Record<string, string | null>) => {
      setSearchParams((current) => {
        const newParams = new URLSearchParams(current);

        Object.entries(updates).forEach(([key, value]) => {
          if (value === null || value === '' || value === undefined) {
            newParams.delete(key);
          } else {
            newParams.set(key, value);
          }
        });

        return newParams;
      });
    },
    [setSearchParams]
  );

  const setSearchQuery = useCallback(
    (query: string) => {
      const updates: Record<string, string | null> = {
        [searchKey]: query || null,
        [pageKey]: '1',
      };
      updateUrlParams(updates);
    },
    [searchKey, pageKey, updateUrlParams]
  );

  const setFilters = useCallback(
    (filters: ExploreQuickFilterField[]) => {
      const updates: Record<string, string | null> = {
        [pageKey]: '1',
      };

      // Clear all existing filter keys first
      filterKeys.forEach((key: string) => {
        updates[key] = null;
      });

      // Then set the new filter values
      filters.forEach((filter) => {
        const { key, value } = filter;
        const values = value?.map((v) => v.key) || [];
        if (values.length > 0) {
          updates[key] = values.join(',');
        }
      });

      updateUrlParams(updates);
    },
    [pageKey, filterKeys, updateUrlParams]
  );

  const setCustomPropertyFilter = useCallback(
    (value: string) =>
      updateUrlParams({
        [CUSTOM_PROPERTY_FILTER_KEY]: value || null,
        [pageKey]: '1',
      }),
    [pageKey, updateUrlParams]
  );

  const setCurrentPage = useCallback(
    (page: number) => {
      const updates: Record<string, string | null> = {
        [pageKey]: page > 1 ? page.toString() : null,
      };
      updateUrlParams(updates);
    },
    [pageKey, updateUrlParams]
  );

  const setPageSize = useCallback(
    (size: number) => {
      const updates: Record<string, string | null> = {
        [pageSizeKey]: size === defaultPageSize ? null : size.toString(),
        [pageKey]: '1', // Reset to first page when changing page size
      };
      updateUrlParams(updates);
    },
    [pageSizeKey, pageKey, defaultPageSize, updateUrlParams]
  );

  const resetFilters = useCallback(() => {
    const updates: Record<string, string | null> = {};
    filterKeys.forEach((key: string) => {
      updates[key] = null;
    });
    updates[pageKey] = null;
    if (enableCustomPropertyFilter) {
      updates[CUSTOM_PROPERTY_FILTER_KEY] = null;
    }
    updateUrlParams(updates);
  }, [filterKeys, pageKey, enableCustomPropertyFilter, updateUrlParams]);

  const resetAll = useCallback(() => {
    const updates: Record<string, string | null> = {
      [searchKey]: null,
      [pageKey]: null,
    };
    filterKeys.forEach((key: string) => {
      updates[key] = null;
    });
    if (enableCustomPropertyFilter) {
      updates[CUSTOM_PROPERTY_FILTER_KEY] = null;
    }
    updateUrlParams(updates);
  }, [
    searchKey,
    pageKey,
    filterKeys,
    enableCustomPropertyFilter,
    updateUrlParams,
  ]);

  const resetPaging = useCallback(() => {
    updateUrlParams({ [pageKey]: null, [pageSizeKey]: null });
  }, [pageKey, pageSizeKey, updateUrlParams]);

  return {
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
  };
};
