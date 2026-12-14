/*
 *  Copyright 2023 Collate.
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

import { Typography } from 'antd';
import { AxiosError } from 'axios';
import classNames from 'classnames';
import { isEmpty, isNil, lowerCase } from 'lodash';
import React from 'react';
import {
  ExploreSearchIndex,
  SearchHitCounts,
} from '../components/Explore/ExplorePage.interface';
import { PostAggregation } from '../components/Explore/ExploreQuickFilters.interface';
import { EntityType } from '../enums/entity.enum';
import { SearchIndex } from '../enums/search.enum';
import { useExploreCache } from '../hooks/useExploreCache';
import { Aggregations, SearchResponse } from '../interface/search.interface';
import {
  QueryFilterInterface,
  TabsInfoData,
} from '../pages/ExplorePage/ExplorePage.interface';
import {
  getAggregateFieldOptions,
  postAggregateFieldOptions,
} from '../rest/miscAPI';
import {
  nlqSearch,
  searchEntityTypeCounts,
  searchQuery,
} from '../rest/searchAPI';
import { getCountBadge } from './EntityDisplayPureUtils';
import { getCombinedQueryFilterObject } from './ExplorePage/ExplorePageUtils';
import {
  findActiveSearchIndex,
  isElasticsearchError,
} from './ExplorePureUtils';
import { escapeESReservedCharacters } from './StringUtils';
import { showErrorToast } from './ToastUtils';

export {
  extractTermKeys,
  findActiveSearchIndex,
  findTreeNodeKeyByBrowsePath,
  getAggregations,
  getBrowsePathQueryFilter,
  getCanonicalEntityType,
  getDisabledExploreTreeKeys,
  getExploreQueryFilterMust,
  getParseValueFromLocation,
  getQuickFilterObject,
  getQuickFilterObjectForEntities,
  getQuickFilterQuery,
  getSelectedValuesFromQuickFilter,
  getSubLevelHierarchyKey,
  isElasticsearchError,
  parseBrowsePathFields,
  parseSearchParams,
  truncateBrowsePath,
  updateCountsInTreeData,
  updateTreeData,
  updateTreeDataWithCounts,
} from './ExplorePureUtils';

export const getAggregationOptions = async (
  index: SearchIndex | SearchIndex[],
  key: string,
  value: string,
  filter: string,
  isIndependent: boolean,
  deleted = false,
  size = 10,
  isNLPEnabled = false,
  queryText?: string,
  sourceFields?: string,
  postAggregation: PostAggregation = postAggregateFieldOptions
) => {
  return isIndependent
    ? postAggregation({
        index: Array.isArray(index) ? index.join(',') : index,
        fieldName: key,
        fieldValue: value,
        query: filter,
        ...(queryText ? { queryText } : {}),
        size,
        ...(sourceFields ? { topHits: { size: 1 } } : {}),
      })
    : getAggregateFieldOptions(
        index,
        key,
        value,
        filter,
        sourceFields,
        deleted,
        isNLPEnabled,
        queryText
      );
};

/** getAggregationOptions, with independent filters posted through postAggregation. */
export const getAggregationOptionsWith =
  (postAggregation: PostAggregation): typeof getAggregationOptions =>
  (
    index,
    key,
    value,
    filter,
    isIndependent,
    deleted,
    size,
    isNLPEnabled,
    queryText,
    sourceFields
  ) =>
    getAggregationOptions(
      index,
      key,
      value,
      filter,
      isIndependent,
      deleted,
      size,
      isNLPEnabled,
      queryText,
      sourceFields,
      postAggregation
    );

/**
 * Generate tab items for explore page
 */
export const generateTabItems = (
  tabsInfo: Record<string, TabsInfoData>,
  searchHitCounts: SearchHitCounts | undefined,
  searchIndex: ExploreSearchIndex
) => {
  return Object.entries(tabsInfo).map(([tabSearchIndex, tabDetail]) => {
    const Icon = tabDetail.icon as React.FC<{ className?: string }>;

    return {
      key: tabSearchIndex,
      label: (
        <div
          className="d-flex items-center justify-between"
          data-testid={`${lowerCase(tabDetail.label)}-tab`}>
          <div className="explore-tab-label">
            <span className="d-flex m-r-xs">
              <Icon
                className={classNames(
                  'tw:h-4 tw:w-4',
                  tabDetail.iconClassName,
                  {
                    'text-primary': tabSearchIndex === searchIndex,
                  }
                )}
              />
            </span>
            <Typography.Text
              className={tabSearchIndex === searchIndex ? 'text-primary' : ''}
              ellipsis={{ tooltip: true }}>
              {tabDetail.label}
            </Typography.Text>
          </div>
          <span>
            {!isNil(searchHitCounts)
              ? getCountBadge(
                  searchHitCounts[tabSearchIndex as ExploreSearchIndex],
                  '',
                  tabSearchIndex === searchIndex
                )
              : getCountBadge()}
          </span>
        </div>
      ),
      count: searchHitCounts
        ? searchHitCounts[tabSearchIndex as ExploreSearchIndex]
        : 0,
    };
  });
};

/**
 * Common function to fetch entity count and search results
 */
export const fetchEntityData = async ({
  searchQueryParam,
  tabsInfo,
  updatedQuickFilters,
  queryFilter,
  searchIndex,
  showDeleted,
  sortValue,
  sortOrder,
  page,
  size,
  isNLPRequestEnabled,
  tab = '',
  TABS_SEARCH_INDEXES,
  EntityTypeSearchIndexMapping,
  setSearchHitCounts,
  setAutoSelectedSearchIndex,
  setSearchResults,
  setUpdatedAggregations,
  setShowIndexNotFoundAlert,
  onNlqAppliedFilters,
  onResultsSettled,
  showRankingDetails,
}: {
  searchQueryParam: string;
  tabsInfo: Record<ExploreSearchIndex, TabsInfoData>;
  updatedQuickFilters: QueryFilterInterface | undefined;
  queryFilter: unknown;
  searchIndex: ExploreSearchIndex;
  showDeleted?: boolean;
  sortValue: string;
  sortOrder: string;
  page: number;
  size: number;
  isNLPRequestEnabled: boolean;
  tab: string;
  TABS_SEARCH_INDEXES: ExploreSearchIndex[];
  EntityTypeSearchIndexMapping: Record<EntityType, ExploreSearchIndex>;
  setSearchHitCounts: (counts: SearchHitCounts) => void;
  setAutoSelectedSearchIndex: (
    searchIndex: ExploreSearchIndex | undefined
  ) => void;
  setSearchResults: (results: SearchResponse<ExploreSearchIndex>) => void;
  setUpdatedAggregations: (aggs: Aggregations) => void;
  setShowIndexNotFoundAlert: (show: boolean) => void;
  onNlqAppliedFilters?: (filters?: QueryFilterInterface) => void;
  onResultsSettled?: () => void;
  showRankingDetails?: boolean;
}) => {
  const combinedQueryFilter = getCombinedQueryFilterObject(
    updatedQuickFilters,
    queryFilter as QueryFilterInterface
  );

  const isNlqSearch = isNLPRequestEnabled && !isEmpty(searchQueryParam);
  const searchRequest = isNlqSearch ? nlqSearch : searchQuery;

  try {
    if (searchQueryParam) {
      const countPayload = {
        query: escapeESReservedCharacters(searchQueryParam),
        pageNumber: 1,
        pageSize: 1,
        queryFilter: combinedQueryFilter,
        searchIndex: SearchIndex.DATA_ASSET as const,
        includeDeleted: showDeleted,
        filters: '',
      };
      const normalizedCountPayload = {
        query: countPayload.query,
        queryFilter: combinedQueryFilter,
        searchIndex: TABS_SEARCH_INDEXES,
        includeDeleted: showDeleted,
        includeTopHit: !tab.trim(),
      };
      const runCountSearch = () =>
        isNlqSearch
          ? nlqSearch({ ...countPayload, fetchSource: false })
          : useExploreCache
              .getState()
              .getOrLoad(
                `counts:${JSON.stringify(normalizedCountPayload)}`,
                () => searchEntityTypeCounts(normalizedCountPayload)
              );

      const handleSearchError = (error: unknown) => {
        if (isElasticsearchError(error)) {
          setShowIndexNotFoundAlert(true);
        } else {
          showErrorToast(error as AxiosError);
        }
      };

      let currentCounts: SearchHitCounts | undefined;
      let resultCount: { index: ExploreSearchIndex; total: number } | undefined;
      const publishCounts = () => {
        if (currentCounts || resultCount) {
          const counts = { ...currentCounts } as SearchHitCounts;
          if (resultCount) {
            counts[resultCount.index] = resultCount.total;
          }
          setSearchHitCounts(counts);
        }
      };

      const applyHitCounts = (res: SearchResponse<ExploreSearchIndex>) => {
        const buckets = res.aggregations['entityType'].buckets;
        const counts: Record<string, number> = {};
        buckets.forEach((item) => {
          const searchIndexKey =
            item && EntityTypeSearchIndexMapping[item.key as EntityType];

          if (TABS_SEARCH_INDEXES.includes(searchIndexKey)) {
            counts[searchIndexKey ?? ''] = item.doc_count;
          }
        });
        currentCounts = counts as SearchHitCounts;
        publishCounts();

        const topHitEntityType = res.hits.hits[0]?._source?.entityType;
        const topHitSearchIndex = topHitEntityType
          ? EntityTypeSearchIndexMapping[topHitEntityType as EntityType]
          : undefined;

        return {
          counts: counts as SearchHitCounts,
          topHitSearchIndex:
            topHitSearchIndex && TABS_SEARCH_INDEXES.includes(topHitSearchIndex)
              ? topHitSearchIndex
              : undefined,
        };
      };

      const runResultsSearch = async (
        effectiveSearchIndex: ExploreSearchIndex
      ) => {
        const updatedSearchPayload = {
          query: !isEmpty(searchQueryParam)
            ? escapeESReservedCharacters(searchQueryParam)
            : '',
          searchIndex: effectiveSearchIndex,
          queryFilter: combinedQueryFilter,
          sortField: sortValue,
          sortOrder: sortOrder,
          pageNumber: page,
          pageSize: size,
          includeDeleted: showDeleted,
          // Results query backs the count badge and pagination total
          // (searchResults.hits.total.value); without this ES caps it at 10000.
          trackTotalHits: true,
          explain: showRankingDetails,
          excludeSourceFields: [
            'columns',
            'queries',
            'columnNames',
            'dataModel',
          ],
        };

        try {
          const searchRes = await searchRequest(updatedSearchPayload);
          setSearchResults(searchRes as SearchResponse<ExploreSearchIndex>);
          setUpdatedAggregations(searchRes.aggregations);
          // A write can land inside the count-cache TTL. The visible tab must always
          // show the total returned with its rows, whichever request finishes first.
          resultCount = {
            index: effectiveSearchIndex,
            total: searchRes.hits.total.value,
          };
          publishCounts();

          // For NLQ searches, surface the backend-detected filters so the Explore
          // filters tab can mark them. Non-NLQ responses omit applied_quick_filters.
          if (searchRequest === nlqSearch) {
            onNlqAppliedFilters?.(
              (searchRes as SearchResponse<ExploreSearchIndex>)
                .applied_quick_filters
            );
          }
        } catch (error) {
          handleSearchError(error);
        } finally {
          onResultsSettled?.();
        }
      };

      const hasExplicitTab = Boolean(tab && tab.trim() !== '');

      if (hasExplicitTab) {
        // The active tab fixes the results index, so it does not depend on the
        // count response — run both concurrently to avoid serializing two
        // round-trips. Each leg handles its own error (a failed count still
        // lets results render, and vice-versa).
        await Promise.all([
          runCountSearch()
            .then((res) =>
              applyHitCounts(res as SearchResponse<ExploreSearchIndex>)
            )
            .catch(handleSearchError),
          runResultsSearch(searchIndex),
        ]);
      } else {
        // No tab: the count decides which index actually has results, so the
        // count must complete before the results query can be issued.
        try {
          const { counts, topHitSearchIndex } = applyHitCounts(
            (await runCountSearch()) as SearchResponse<ExploreSearchIndex>
          );
          const effectiveSearchIndex =
            findActiveSearchIndex(counts, tabsInfo, topHitSearchIndex) ||
            searchIndex;
          setAutoSelectedSearchIndex(effectiveSearchIndex);
          await runResultsSearch(effectiveSearchIndex);
        } catch (error) {
          handleSearchError(error);
        }
      }
    } else {
      // If no searchQueryParam, make searchAPICall with current searchIndex
      const searchPayload = {
        query: '',
        searchIndex,
        queryFilter: combinedQueryFilter,
        sortField: sortValue,
        sortOrder: sortOrder,
        pageNumber: page,
        pageSize: size,
        includeDeleted: showDeleted,
        trackTotalHits: true,
        explain: showRankingDetails,
        excludeSourceFields: ['columns', 'queries', 'columnNames', 'dataModel'],
      };

      try {
        const res = await searchRequest(searchPayload);
        setSearchResults(res as SearchResponse<ExploreSearchIndex>);
        setUpdatedAggregations(res.aggregations);
      } catch (error) {
        if (isElasticsearchError(error)) {
          setShowIndexNotFoundAlert(true);
        } else {
          showErrorToast(error as AxiosError);
        }
      }
    }

    return true;
  } catch (error) {
    showErrorToast(error as AxiosError);

    return false;
  }
};
