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

import { Box, Typography } from '@openmetadata/ui-core-components';
import classNames from 'classnames';
import { get, isEmpty, isNil, isString } from 'lodash';
import Qs from 'qs';
import React, {
  FC,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { Link, useNavigate } from 'react-router-dom';
import { withAdvanceSearch } from '../../components/AppRouter/withAdvanceSearch';
import withSuspenseFallback from '../../components/AppRouter/withSuspenseFallback';
import { useAdvanceSearch } from '../../components/Explore/AdvanceSearchProvider/AdvanceSearchProvider.component';
import {
  ExploreProps,
  ExploreQuickFilterField,
  SearchHitCounts,
  UrlParams,
} from '../../components/Explore/ExplorePage.interface';
import ExploreV1 from '../../components/ExploreV1/ExploreV1.component';
import {
  LIST_PAGE_SIZE_OPTIONS,
  PAGE_SIZE_BASE,
  ROUTES,
} from '../../constants/constants';
import {
  COMMON_FILTERS_FOR_DIFFERENT_TABS,
  SORT_ORDER_OPTIONS,
} from '../../constants/explore.constants';
import { SORT_ORDER } from '../../enums/common.enum';
import { EntityType } from '../../enums/entity.enum';
import { SearchIndex } from '../../enums/search.enum';
import { Table } from '../../generated/entity/data/table';
import { withPageLayout } from '../../hoc/withPageLayout';
import { useCurrentUserPreferences } from '../../hooks/currentUserStore/useCurrentUserStore';
import { usePaging } from '../../hooks/paging/usePaging';
import { useApplicationStore } from '../../hooks/useApplicationStore';
import { useIsAiMode } from '../../hooks/useAppMode';
import useCustomLocation from '../../hooks/useCustomLocation/useCustomLocation';
import { useExploreCache } from '../../hooks/useExploreCache';
import { useSearchStore } from '../../hooks/useSearchStore';
import { ExploreSearchIndex } from '../../interface/discovery/explore.interface';
import { Aggregations, SearchResponse } from '../../interface/search.interface';
import { getCombinedQueryFilterObject } from '../../utils/ExplorePage/ExplorePageUtils';
import {
  extractTermKeys,
  findActiveSearchIndex,
  getBrowsePathQueryFilter,
  getCustomPropertyQueryFilter,
  parseSearchParams,
} from '../../utils/ExplorePureUtils';
import { fetchEntityData, generateTabItems } from '../../utils/ExploreUtils';
import { getExplorePath, getExploreTabPath } from '../../utils/RouterUtils';
import searchClassBase from '../../utils/SearchClassBase';
import { findShardedFamilies } from '../../utils/TableShardingUtils';
import { useRequiredParams } from '../../utils/useRequiredParams';
import {
  QueryFieldInterface,
  QueryFilterInterface,
} from './ExplorePage.interface';

const ExplorePageV1: FC<unknown> = () => {
  const { t } = useTranslation();
  const tabsInfo = searchClassBase.getTabsInfo();
  const EntityTypeSearchIndexMapping =
    searchClassBase.getEntityTypeSearchIndexMapping();
  const location = useCustomLocation();
  const navigate = useNavigate();
  const TABS_SEARCH_INDEXES = Object.keys(tabsInfo) as ExploreSearchIndex[];
  const { isNLPActive, isNLPEnabled } = useSearchStore();
  const isNLPRequestEnabled = isNLPEnabled && isNLPActive;
  const {
    preferences: { globalPageSize },
  } = useCurrentUserPreferences();
  const defaultPageSize = LIST_PAGE_SIZE_OPTIONS.includes(globalPageSize)
    ? globalPageSize
    : PAGE_SIZE_BASE;
  // Handed to usePaging rather than corrected afterwards: correcting wrote the size back to the
  // shared URL, and this page stays mounted in app mode (KeepAliveRoutes), so it overwrote the
  // selection of whichever page the user was actually on.
  const { currentPage, handlePageChange, handlePageSizeChange, pageSize } =
    usePaging(defaultPageSize, LIST_PAGE_SIZE_OPTIONS);

  const { tab } = useRequiredParams<UrlParams>();

  const { searchCriteria } = useApplicationStore();

  const [searchResults, setSearchResults] =
    useState<SearchResponse<ExploreSearchIndex>>();

  const [showIndexNotFoundAlert, setShowIndexNotFoundAlert] =
    useState<boolean>(false);

  useEffect(() => {
    setShowIndexNotFoundAlert(false);
    setSearchResults(undefined);
  }, [tab]);

  const [updatedAggregations, setUpdatedAggregations] =
    useState<Aggregations>();

  const [advancedSearchQuickFilters, setAdvancedSearchQuickFilters] =
    useState<QueryFilterInterface>();

  const [searchHitCounts, setSearchHitCounts] = useState<SearchHitCounts>();
  const [autoSelectedSearchIndex, setAutoSelectedSearchIndex] =
    useState<ExploreSearchIndex>();

  const [isLoading, setIsLoading] = useState(true);
  const [showRankingDetails, setShowRankingDetails] = useState(false);

  const { queryFilter } = useAdvanceSearch();

  // Use the utility function to parse search parameters
  const {
    parsedSearch,
    searchQueryParam,
    browseFields,
    sortValue,
    sortOrder,
    showDeleted,
  } = useMemo(() => {
    return parseSearchParams(location.search, queryFilter);
  }, [location.search, queryFilter]);

  // ES filter contributed by the browse-tree location. It ANDs with the
  // dropdown quickFilter so browsing never clears filters and vice versa.
  // The Custom Properties quick filter scopes the same way, so it rides along with the browse location everywhere that
  // filter is applied: results, counts, export and the other quick filters' options
  // (ADR:2026-12-09-explore-custom-property-filter-is-its-own-url-param).
  const browseQueryFilter = useMemo(
    () =>
      getCombinedQueryFilterObject(
        getBrowsePathQueryFilter(browseFields),
        getCustomPropertyQueryFilter(parsedSearch.customPropertyFilter)
      ),
    [browseFields, parsedSearch.customPropertyFilter]
  );

  // Field and order land in one navigate: two navigates against the same
  // memoized parsedSearch would clobber each other.
  const handleSortChange: ExploreProps['onChangeSort'] = (
    sortVal,
    sortOrderVal
  ) => {
    navigate({
      // When tab is present, build the pathname from the route param rather
      // than the router's current location: a search-only navigate is *relative*
      // and can resolve against a stale route-match context if another component
      // fired a pushState moments earlier.  When tab is absent (bare /explore
      // route) fall back to the static ROUTES.EXPLORE constant so the pathname
      // is never derived from any router state.
      pathname: tab ? getExploreTabPath(tab) : ROUTES.EXPLORE,
      search: Qs.stringify({
        ...parsedSearch,
        currentPage: 1,
        sort: sortVal,
        sortOrder: sortOrderVal,
      }),
    });
  };

  const handleSearchIndexChange: (nSearchIndex: ExploreSearchIndex) => void =
    useCallback(
      (nSearchIndex) => {
        // Carry a common filter (owner, tag) over only when the target tab offers it as a quick
        // filter: otherwise its index may lack the field (Columns has no ownerDisplayName) and the
        // user could neither see nor clear the filter that empties the results.
        const targetFilterKeys = new Set(
          searchClassBase.getDropDownItems(nSearchIndex).map((item) => item.key)
        );
        const rawMustField = get(
          advancedSearchQuickFilters,
          'query.bool.must',
          []
        );
        const mustField: QueryFieldInterface[] = Array.isArray(rawMustField)
          ? (rawMustField as QueryFieldInterface[])
          : [];

        // Getting the filters that can be common for all the Entities
        const must = mustField.filter((filterCategory: QueryFieldInterface) => {
          const rawShouldField = get(filterCategory, 'bool.should', []);
          const shouldField: QueryFieldInterface[] = Array.isArray(
            rawShouldField
          )
            ? (rawShouldField as QueryFieldInterface[])
            : [];

          const terms = extractTermKeys(shouldField);

          // check if the filter category is present in the common filters array
          const isCommonFieldPresent =
            !isEmpty(shouldField) &&
            COMMON_FILTERS_FOR_DIFFERENT_TABS.some(
              (value) => targetFilterKeys.has(value) && terms.includes(value)
            );

          return isCommonFieldPresent;
        });

        const commonQuickFilters = isEmpty(must)
          ? undefined
          : {
              query: {
                bool: {
                  must,
                },
              },
            };

        navigate(
          getExplorePath({
            tab: tabsInfo[nSearchIndex].path,
            extraParameters: {
              sort: searchQueryParam
                ? '_score'
                : tabsInfo[nSearchIndex].sortField,
              currentPage: '1',
              quickFilter: commonQuickFilters
                ? JSON.stringify(commonQuickFilters)
                : undefined,
              sortOrder: tabsInfo[nSearchIndex]?.sortOrder ?? SORT_ORDER.DESC,
            },
            isPersistFilters: true,
          })
        );
      },
      [advancedSearchQuickFilters, searchQueryParam]
    );

  const handleQuickFilterChange = useCallback(
    (quickFilter?: QueryFilterInterface) => {
      navigate({
        pathname: tab ? getExploreTabPath(tab) : ROUTES.EXPLORE,
        search: Qs.stringify({
          ...parsedSearch,
          quickFilter: quickFilter ? JSON.stringify(quickFilter) : undefined,
        }),
      });
    },
    [parsedSearch, tab]
  );

  // A tree click may update the browse location AND the Type quick filter
  // (leaf rows). Both params must land in one navigate — two sequential
  // navigates against the same memoized parsedSearch clobber each other.
  const handleTreeSelect = useCallback(
    (payload: {
      browseFields: ExploreQuickFilterField[];
      quickFilter?: QueryFilterInterface;
    }) => {
      const { browseFields: updatedBrowseFields, quickFilter } = payload;
      if (quickFilter) {
        setAdvancedSearchQuickFilters(quickFilter);
      }
      navigate({
        pathname: tab ? getExploreTabPath(tab) : ROUTES.EXPLORE,
        search: Qs.stringify({
          ...parsedSearch,
          browsePath: isEmpty(updatedBrowseFields)
            ? undefined
            : JSON.stringify(updatedBrowseFields),
          ...(quickFilter ? { quickFilter: JSON.stringify(quickFilter) } : {}),
        }),
      });
    },
    [parsedSearch, tab]
  );

  const handleCustomPropertyFilterChange: ExploreProps['onChangeCustomPropertyFilter'] =
    (customPropertyFilter) => {
      navigate({
        pathname: tab ? getExploreTabPath(tab) : ROUTES.EXPLORE,
        search: Qs.stringify({
          ...parsedSearch,
          currentPage: 1,
          customPropertyFilter: customPropertyFilter || undefined,
        }),
      });
    };

  const handleShowDeletedChange: ExploreProps['onChangeShowDeleted'] = (
    showDeleted
  ) => {
    navigate({
      pathname: tab ? getExploreTabPath(tab) : ROUTES.EXPLORE,
      search: Qs.stringify({
        ...parsedSearch,
        currentPage: 1,
        showDeleted: showDeleted ? true : undefined,
      }),
    });
  };

  const searchIndex = useMemo(() => {
    const tabInfo = Object.entries(tabsInfo).find(
      ([, tabInfo]) => tabInfo.path === tab
    );
    if (!searchQueryParam) {
      return SearchIndex.DATA_ASSET as unknown as ExploreSearchIndex;
    }
    if (searchHitCounts && isNil(tabInfo)) {
      const activeKey = findActiveSearchIndex(
        searchHitCounts,
        tabsInfo,
        autoSelectedSearchIndex
      );

      return (
        activeKey ?? (SearchIndex.DATA_ASSET as unknown as ExploreSearchIndex)
      );
    }

    return !isNil(tabInfo)
      ? (tabInfo[0] as ExploreSearchIndex)
      : (SearchIndex.DATA_ASSET as unknown as ExploreSearchIndex);
  }, [autoSelectedSearchIndex, tab, searchHitCounts, searchQueryParam]);

  // parseSearchParams defaults the sort to INITIAL_SORT_FIELD regardless of tab, but each
  // tab exposes its own sortingFields. When the URL sort is not selectable on the active tab
  // (e.g. 'totalVotes' on the Columns tab), fall back to that tab's default so the sort sent
  // to the search request and the label shown in the dropdown stay in agreement.
  const effectiveSortValue = useMemo(() => {
    const sortingFields = tabsInfo[searchIndex]?.sortingFields ?? [];
    const isSupported = sortingFields.some(
      (field) => field.value === sortValue
    );

    return isSupported
      ? sortValue
      : tabsInfo[searchIndex]?.sortField ?? sortValue;
  }, [tabsInfo, searchIndex, sortValue]);

  // The sort menu only offers some orders per field (Relevance is best-match first only),
  // and a header search keeps the previous sortOrder in the URL. Normalise it the same way
  // so the request never sorts in an order the menu does not show.
  const effectiveSortOrder = useMemo(() => {
    const options = SORT_ORDER_OPTIONS[effectiveSortValue];
    if (!options || options.some((option) => option.order === sortOrder)) {
      return sortOrder;
    }

    return options[0].order;
  }, [effectiveSortValue, sortOrder]);

  // Use the utility function to generate tab items
  const tabItems = useMemo(() => {
    const items = generateTabItems(tabsInfo, searchHitCounts);

    // Keep the active tab even at zero hits: react-aria Tabs auto-select the
    // first tab (and fire onSelectionChange) when the selected key is missing.
    return searchQueryParam
      ? items.filter(
          (tabItem) =>
            tabItem.count > 0 ||
            tabItem.key === searchCriteria ||
            tabItem.key === searchIndex
        )
      : items;
  }, [
    tabsInfo,
    searchHitCounts,
    searchQueryParam,
    searchCriteria,
    searchIndex,
  ]);

  const getAdvancedSearchQuickFilters = useCallback(() => {
    if (!isString(parsedSearch.quickFilter)) {
      setAdvancedSearchQuickFilters(undefined);

      return undefined;
    } else {
      try {
        const parsedQueryFilter = JSON.parse(parsedSearch.quickFilter);
        setAdvancedSearchQuickFilters(parsedQueryFilter);

        return parsedQueryFilter;
      } catch {
        setAdvancedSearchQuickFilters(undefined);

        return undefined;
      }
    }
  }, [parsedSearch]);

  // Per-function selectors — without these, every cache write (including the SWR background
  // refresh on tab switch) would re-render ExplorePageV1 even though the cache is not part of
  // its render output. The function refs are stable, so the selectors never trigger re-renders.
  const getCached = useExploreCache((s) => s.getCached);
  const setCached = useExploreCache((s) => s.setCached);

  // Create a dependency string to trigger fetch only when dependencies actually change. Also
  // doubles as the SWR cache key for {@link useExploreCache}.
  const fetchDependencies = useMemo(() => {
    return JSON.stringify({
      quickFilter: parsedSearch.quickFilter,
      browsePath: parsedSearch.browsePath,
      customPropertyFilter: parsedSearch.customPropertyFilter,
      queryFilter,
      searchQueryParam,
      sortValue: effectiveSortValue,
      sortOrder: effectiveSortOrder,
      showDeleted,
      page: currentPage,
      size: pageSize,
      searchIndex: tab
        ? searchIndex
        : (SearchIndex.DATA_ASSET as unknown as ExploreSearchIndex),
      showRankingDetails,
    });
  }, [
    parsedSearch.quickFilter,
    parsedSearch.browsePath,
    parsedSearch.customPropertyFilter,
    queryFilter,
    searchQueryParam,
    effectiveSortValue,
    effectiveSortOrder,
    showDeleted,
    currentPage,
    pageSize,
    searchIndex,
    tab,
    showRankingDetails,
  ]);

  // Latest-key ref drives the stale-response guard below. The cache-hit path fires a
  // background `fetchEntityData` that resolves asynchronously; if the user changes any of the
  // search dependencies (tab, query, filters, page) before it resolves, the in-flight response
  // is for the OLD query and must not overwrite the new state. We compare each setter callback
  // against this ref at fire time and drop the write if it no longer matches.
  const latestFetchDepsRef = useRef(fetchDependencies);
  useEffect(() => {
    latestFetchDepsRef.current = fetchDependencies;
  }, [fetchDependencies]);

  // Counts on screen and the count scope they belong to. A cache miss starts from them so that a
  // failed count request keeps the other badges, but only within that scope: a tab, page or sort
  // change leaves every tab's count as is, while a new query, filter or deleted flag does not.
  const shownCountsRef = useRef<{
    scope: string;
    hitCounts?: SearchHitCounts;
  }>();

  const performFetch = async () => {
    // Tab-switch on Explore (Tables → Dashboards → …) re-runs the same shape of search-fetch
    // with a different `searchIndex`. Within a session most users flip back and forth without
    // changing the underlying query; keying a 30s SWR cache by the same dependency string the
    // page already uses to detect "should I refetch?" lets the second visit render synchronously.
    type CachedSearchState = {
      searchResults: SearchResponse<ExploreSearchIndex> | undefined;
      aggregations: Aggregations | undefined;
      hitCounts: SearchHitCounts | undefined;
      autoSelectedSearchIndex: ExploreSearchIndex | undefined;
      indexNotFound: boolean;
    };
    const cacheKey = fetchDependencies;
    const cached = getCached<CachedSearchState>(cacheKey);
    const countScope = JSON.stringify({
      quickFilter: parsedSearch.quickFilter,
      browsePath: parsedSearch.browsePath,
      customPropertyFilter: parsedSearch.customPropertyFilter,
      queryFilter,
      searchQueryParam,
      showDeleted,
      isNLPRequestEnabled,
    });
    const shownCounts = shownCountsRef.current;
    const sameScopeShownCounts =
      shownCounts?.scope === countScope ? shownCounts.hitCounts : undefined;

    // Single injection point for the browse-tree location: pre-combining here
    // scopes the tab counts, search and NLQ queries inside fetchEntityData
    // without leaking browse terms into the dropdown chip state.
    const updatedQuickFilters = getCombinedQueryFilterObject(
      getAdvancedSearchQuickFilters(),
      browseQueryFilter
    );

    // Setters wrapped to (a) capture the resolved values for the eventual cache write and
    // (b) drop the update entirely if the user has navigated to a different search since the
    // request was issued. Without (b) a slow in-flight response can overwrite freshly-set
    // state for a different searchIndex/filters, presenting stale data to the user.
    const captured: {
      searchResults?: typeof searchResults;
      aggregations?: Aggregations;
      hitCounts?: SearchHitCounts;
      autoSelectedSearchIndex?: ExploreSearchIndex;
      indexNotFound?: boolean;
    } = {
      hitCounts: cached ? cached.data.hitCounts : sameScopeShownCounts,
    };
    const isStale = () => latestFetchDepsRef.current !== cacheKey;
    const handleNlqAppliedFilters = (
      appliedQuickFilters?: QueryFilterInterface
    ) => {
      if (isStale()) {
        return;
      }
      setAdvancedSearchQuickFilters(
        getCombinedQueryFilterObject(
          getAdvancedSearchQuickFilters(),
          appliedQuickFilters
        )
      );
    };
    const finishResultsLoading = () => {
      if (!isStale()) {
        setIsLoading(false);
      }
    };
    const captureSetSearchResults: typeof setSearchResults = (value) => {
      if (isStale()) {
        return;
      }
      captured.searchResults =
        typeof value === 'function' ? value(captured.searchResults) : value;
      setSearchResults(value);
    };
    const captureSetUpdatedAggregations: typeof setUpdatedAggregations = (
      value
    ) => {
      if (isStale()) {
        return;
      }
      captured.aggregations =
        typeof value === 'function' ? value(captured.aggregations) : value;
      setUpdatedAggregations(value);
    };
    const showHitCounts = (hitCounts?: SearchHitCounts) => {
      shownCountsRef.current = { scope: countScope, hitCounts };
      setSearchHitCounts(hitCounts);
    };
    const captureSetSearchHitCounts: typeof setSearchHitCounts = (value) => {
      if (isStale()) {
        return;
      }
      captured.hitCounts =
        typeof value === 'function' ? value(captured.hitCounts) : value;
      showHitCounts(captured.hitCounts);
    };
    const captureSetAutoSelectedSearchIndex: typeof setAutoSelectedSearchIndex =
      (value) => {
        if (isStale()) {
          return;
        }
        captured.autoSelectedSearchIndex =
          typeof value === 'function'
            ? value(captured.autoSelectedSearchIndex)
            : value;
        setAutoSelectedSearchIndex(value);
      };
    const captureSetShowIndexNotFoundAlert: typeof setShowIndexNotFoundAlert = (
      value
    ) => {
      if (isStale()) {
        return;
      }
      captured.indexNotFound =
        typeof value === 'function'
          ? value(captured.indexNotFound ?? false)
          : value;
      setShowIndexNotFoundAlert(value);
    };

    // Commit `captured` to the cache only if the fetch actually produced results AND the
    // key is still current. Skipping when `searchResults` is undefined avoids overwriting a
    // previously-good cache entry with empty data from an error path inside fetchEntityData
    // (where some setters may not get called).
    const commitCacheIfFresh = () => {
      // An incomplete NLQ answer is shown once with a warning, never replayed from cache.
      if (
        isStale() ||
        captured.searchResults === undefined ||
        captured.searchResults.isIncomplete
      ) {
        return;
      }
      setCached<CachedSearchState>(cacheKey, {
        searchResults: captured.searchResults,
        aggregations: captured.aggregations,
        hitCounts: captured.hitCounts,
        autoSelectedSearchIndex: captured.autoSelectedSearchIndex,
        indexNotFound: captured.indexNotFound ?? false,
      });
    };

    if (cached) {
      // Synchronous render from cache, then silently revalidate. We do NOT toggle isLoading on a
      // cache hit — the user sees no spinner.
      setSearchResults(cached.data.searchResults);
      setUpdatedAggregations(cached.data.aggregations);
      showHitCounts(cached.data.hitCounts);
      setAutoSelectedSearchIndex(cached.data.autoSelectedSearchIndex);
      setShowIndexNotFoundAlert(cached.data.indexNotFound);
      setIsLoading(false);
      // Background refresh — fire-and-forget. Errors fall through to the existing toast layer
      // inside fetchEntityData, same as the foreground path. The captured setters above drop
      // writes if the user has moved on by the time the response resolves.
      void fetchEntityData({
        searchQueryParam,
        tabsInfo,
        updatedQuickFilters,
        queryFilter,
        searchIndex,
        showDeleted,
        sortValue: effectiveSortValue,
        sortOrder: effectiveSortOrder,
        page: currentPage,
        size: pageSize,
        isNLPRequestEnabled,
        tab,
        TABS_SEARCH_INDEXES,
        EntityTypeSearchIndexMapping: EntityTypeSearchIndexMapping as Record<
          EntityType,
          ExploreSearchIndex
        >,
        setSearchHitCounts: captureSetSearchHitCounts,
        setAutoSelectedSearchIndex: captureSetAutoSelectedSearchIndex,
        setSearchResults: captureSetSearchResults,
        setUpdatedAggregations: captureSetUpdatedAggregations,
        setShowIndexNotFoundAlert: captureSetShowIndexNotFoundAlert,
        onNlqAppliedFilters: handleNlqAppliedFilters,
        onResultsSettled: finishResultsLoading,
        showRankingDetails,
      }).then(commitCacheIfFresh);

      return;
    }

    setIsLoading(true);
    try {
      await fetchEntityData({
        searchQueryParam,
        tabsInfo,
        updatedQuickFilters,
        queryFilter,
        searchIndex,
        showDeleted,
        sortValue: effectiveSortValue,
        sortOrder: effectiveSortOrder,
        page: currentPage,
        size: pageSize,
        isNLPRequestEnabled,
        tab,
        TABS_SEARCH_INDEXES,
        EntityTypeSearchIndexMapping: EntityTypeSearchIndexMapping as Record<
          EntityType,
          ExploreSearchIndex
        >,
        setSearchHitCounts: captureSetSearchHitCounts,
        setAutoSelectedSearchIndex: captureSetAutoSelectedSearchIndex,
        setSearchResults: captureSetSearchResults,
        setUpdatedAggregations: captureSetUpdatedAggregations,
        setShowIndexNotFoundAlert: captureSetShowIndexNotFoundAlert,
        onNlqAppliedFilters: handleNlqAppliedFilters,
        onResultsSettled: finishResultsLoading,
        showRankingDetails,
      });
      // A failed search must not leave the previous query's rows under the new query.
      if (!isStale() && captured.searchResults === undefined) {
        setSearchResults(undefined);
      }
      commitCacheIfFresh();
    } finally {
      if (!isStale()) {
        setIsLoading(false);
      }
    }
  };

  useEffect(() => {
    performFetch();
  }, [fetchDependencies]);

  const [shardedFamilies, setShardedFamilies] = useState<Table[]>([]);
  useEffect(() => {
    const controller = new AbortController();
    setShardedFamilies([]);
    const combined = getCombinedQueryFilterObject(
      advancedSearchQuickFilters,
      browseQueryFilter
    );
    findShardedFamilies(
      searchQueryParam ?? '',
      queryFilter,
      combined,
      showDeleted,
      controller.signal
    )
      .then((tables) => {
        if (!controller.signal.aborted) {
          setShardedFamilies(tables);
        }
      })
      .catch(() => {
        if (!controller.signal.aborted) {
          setShardedFamilies([]);
        }
      });

    return () => {
      controller.abort();
    };
  }, [
    searchQueryParam,
    queryFilter,
    advancedSearchQuickFilters,
    browseQueryFilter,
    showDeleted,
  ]);

  const handleAdvanceSearchQuickFiltersChange = useCallback(
    (filter?: QueryFilterInterface) => {
      setAdvancedSearchQuickFilters(filter);
      handleQuickFilterChange(filter);
    },
    [setAdvancedSearchQuickFilters, handleQuickFilterChange]
  );

  return (
    <ExploreV1
      activeTabKey={searchIndex}
      additionalSearchResults={
        shardedFamilies.length > 0 && (
          <section aria-label={t('label.matching-sharded-families')}>
            <Box className="tw:mb-4" direction="col" gap={3}>
              <Typography size="text-sm" weight="semibold">
                {t('label.matching-sharded-families')}
              </Typography>
              <Box direction="col" gap={2}>
                {shardedFamilies.map((table) => (
                  <Link
                    key={table.id}
                    to={`/table/${encodeURIComponent(
                      table.fullyQualifiedName ?? ''
                    )}`}>
                    <Typography
                      as="span"
                      className="tw:break-all"
                      color="brand"
                      size="text-sm">
                      {table.fullyQualifiedName}
                    </Typography>
                  </Link>
                ))}
              </Box>
            </Box>
          </section>
        )
      }
      aggregations={updatedAggregations}
      browseFields={browseFields}
      browseQueryFilter={browseQueryFilter}
      currentPage={currentPage}
      isElasticSearchIssue={showIndexNotFoundAlert}
      loading={isLoading}
      pageSize={pageSize}
      quickFilters={advancedSearchQuickFilters}
      searchIndex={searchIndex}
      searchResults={searchResults}
      showDeleted={showDeleted}
      showRankingDetails={showRankingDetails}
      sortOrder={effectiveSortOrder}
      sortValue={effectiveSortValue}
      tabItems={tabItems}
      onChangeAdvancedSearchQuickFilters={handleAdvanceSearchQuickFiltersChange}
      onChangeCustomPropertyFilter={handleCustomPropertyFilterChange}
      onChangePage={handlePageChange}
      onChangePageSize={handlePageSizeChange}
      onChangeSearchIndex={handleSearchIndexChange}
      onChangeShowDeleted={handleShowDeletedChange}
      onChangeShowRankingDetails={setShowRankingDetails}
      onChangeSort={handleSortChange}
      onTreeSelect={handleTreeSelect}
    />
  );
};

const ExplorePageV1WithAdvanceSearch = withAdvanceSearch(ExplorePageV1);

// Both modes pin the page to the available height so the results panel fills
// what the filters leave and scrolls inside it; the shell around it never scrolls.
const ExplorePageV1WithFullHeightLayout = withPageLayout(
  ExplorePageV1WithAdvanceSearch,
  { fullHeight: true }
);

// AI-mode presentation: an AI search header rendered above the shared Explore
// page, with layout overrides that keep the embedded page in the AI flow.
const EXPLORE_MODE_PAGE_CLASS_NAME =
  'tw:flex tw:h-full tw:flex-col tw:overflow-hidden tw:bg-primary tw:dark:bg-secondary';

const EXPLORE_MODE_SEARCH_CARD_WRAPPER_CLASS_NAME =
  'tw:mt-2 tw:w-full tw:shrink-0 tw:px-2';

// The full-height page fills what the search card leaves: `--om-page-height`
// is the viewport calc everywhere else, so it is rebound to this box.
const EXPLORE_MODE_CONTENT_CLASS_NAME = classNames(
  'tw:flex tw:min-h-0 tw:flex-1 tw:flex-col tw:bg-primary tw:dark:bg-secondary tw:[--om-page-height:100%]',
  'tw:[&_.explore-page]:!bg-primary tw:dark:[&_.explore-page]:!bg-secondary',
  "tw:[&>[data-testid='loader']]:tw:m-auto"
);

const ExploreSearchCard = withSuspenseFallback(
  React.lazy(() =>
    import(
      '../../components/discovery/explore/ExploreHeader/ExploreSearchCard'
    ).then((module) => ({ default: module.ExploreSearchCard }))
  )
);

// Single Explore entry for every app mode. Classic mode renders the shared page
// unchanged; AI mode wraps it with the AI search header. The route is the same
// (`/explore`) in both modes — the presentation is selected by app mode here.
const ExplorePageV1WithMode: FC<{ pageTitle?: string }> = ({
  pageTitle = '',
}) => {
  const isAiMode = useIsAiMode();

  if (!isAiMode) {
    return <ExplorePageV1WithFullHeightLayout pageTitle={pageTitle} />;
  }

  return (
    <Box
      className={EXPLORE_MODE_PAGE_CLASS_NAME}
      data-testid="explore-page"
      direction="col">
      <Box className={EXPLORE_MODE_SEARCH_CARD_WRAPPER_CLASS_NAME}>
        <ExploreSearchCard />
      </Box>
      <Box
        className={EXPLORE_MODE_CONTENT_CLASS_NAME}
        data-testid="explore-content">
        <ExplorePageV1WithFullHeightLayout pageTitle={pageTitle} />
      </Box>
    </Box>
  );
};

export default ExplorePageV1WithMode;
