/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { computed, onMounted, ref, type ComputedRef, type Ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { apiRequest } from '@/api/client';
import { mapSearchResponse } from '@/catalog/searchHits';
import type { SearchHit } from '@/types/api';
import { TABLE_CARD_PAGE_SIZE } from '@/catalog/marketplaceTabs';
import {
  domainBuildESQuery,
  hasActiveSearchOrFilter,
  mapListingAggregations,
  type ListingAggregationBucket,
  type ListingFilterConfig,
} from '@/catalog/marketplaceListingFilters';

export interface MarketplaceListingResult {
  hits: SearchHit[];
  total: number;
  aggregations: Record<string, ListingAggregationBucket[]>;
}

/**
 * Official useDataFetching searchQuery against GET /v1/search/query, keeping
 * raw aggregations for the official listing chip bar.
 */
export async function searchMarketplaceListing(options: {
  query: string;
  from: number;
  size: number;
  index: string;
  queryFilter: Record<string, unknown>;
}): Promise<MarketplaceListingResult> {
  const q = options.query.trim().length > 0 ? options.query.trim() : '*';
  const payload = await apiRequest<unknown>('/v1/search/query', {
    query: {
      q,
      index: options.index,
      from: options.from,
      size: options.size,
      include_aggregations: true,
      deleted: false,
      query_filter: JSON.stringify(options.queryFilter),
    },
  });
  const page = mapSearchResponse(payload);
  return {
    hits: page.hits,
    total: page.total,
    aggregations: mapListingAggregations(payload),
  };
}

interface UseMarketplaceListingOptions<T> {
  searchIndex: string;
  filterKeys: string[];
  filterConfigs: ListingFilterConfig[];
  baseFilter?: string;
  searchKey?: string;
  pageSize?: number;
  mapHits: (hits: SearchHit[]) => T[];
}

/**
 * Official useListingData / useDataFetching / useUrlState for marketplace
 * list pages: always ES, official page size, q/page/filter keys in the URL.
 */
export function useMarketplaceListing<T>(options: UseMarketplaceListingOptions<T>): {
  items: Ref<T[]>;
  loading: Ref<boolean>;
  errorMessage: Ref<string>;
  total: Ref<number | undefined>;
  currentPage: Ref<number>;
  pageSize: number;
  searchInput: Ref<string>;
  /** Official urlState.searchQuery: applied / debounced q, not the live input. */
  appliedSearch: Ref<string>;
  filters: Ref<Record<string, string[]>>;
  aggregations: Ref<Record<string, ListingAggregationBucket[]>>;
  defaultQueryFilter: string | undefined;
  isSearchOrFilterActive: ComputedRef<boolean>;
  load: () => Promise<void>;
  onSearchInput: (value: string) => void;
  onSearchEnter: () => void;
  handleFilterChange: (next: Record<string, string[]>) => void;
  handleClearAll: () => void;
  handlePageChange: (page: number) => void;
} {
  const route = useRoute();
  const router = useRouter();
  const pageSize = options.pageSize ?? TABLE_CARD_PAGE_SIZE;
  const searchKey = options.searchKey ?? 'q';

  const items = ref<T[]>([]) as Ref<T[]>;
  const loading = ref(false);
  const errorMessage = ref('');
  const total = ref<number | undefined>();
  const aggregations = ref<Record<string, ListingAggregationBucket[]>>({});
  const searchInput = ref('');
  const debouncedSearch = ref('');
  const currentPage = ref(1);
  const filters = ref<Record<string, string[]>>(emptyFilterMap(options.filterKeys));
  let searchTimer: ReturnType<typeof setTimeout> | undefined;
  let loadGeneration = 0;

  function emptyFilterMap(keys: string[]): Record<string, string[]> {
    const next: Record<string, string[]> = {};
    for (const key of keys) {
      next[key] = [];
    }
    return next;
  }

  function readFiltersFromQuery(query: Record<string, unknown>): Record<string, string[]> {
    const next = emptyFilterMap(options.filterKeys);
    for (const key of options.filterKeys) {
      const raw = query[key];
      if (typeof raw === 'string' && raw.length > 0) {
        next[key] = raw.split(',').filter(Boolean);
      } else if (Array.isArray(raw)) {
        next[key] = raw.flatMap((item) => (item == null ? [] : [String(item)])).filter(Boolean);
      }
    }
    return next;
  }

  function applyUrlState(): void {
    const query = route.query as Record<string, unknown>;
    const q = typeof query[searchKey] === 'string' ? (query[searchKey] as string) : '';
    searchInput.value = q;
    debouncedSearch.value = q;
    const pageRaw = typeof query.page === 'string' ? Number.parseInt(query.page, 10) : 1;
    currentPage.value = Number.isFinite(pageRaw) && pageRaw > 0 ? pageRaw : 1;
    filters.value = readFiltersFromQuery(query);
  }

  async function writeUrlState(): Promise<void> {
    const next: Record<string, string> = {};
    for (const [key, value] of Object.entries(route.query)) {
      if (key === searchKey || key === 'page' || options.filterKeys.includes(key)) {
        continue;
      }
      if (typeof value === 'string' && value.length > 0) {
        next[key] = value;
      }
    }
    if (debouncedSearch.value.trim()) {
      next[searchKey] = debouncedSearch.value.trim();
    }
    if (currentPage.value > 1) {
      next.page = String(currentPage.value);
    }
    for (const key of options.filterKeys) {
      const values = filters.value[key] ?? [];
      if (values.length > 0) {
        next[key] = values.join(',');
      }
    }
    await router.replace({ query: next });
  }

  const isSearchOrFilterActive = computed(() =>
    hasActiveSearchOrFilter(debouncedSearch.value, filters.value),
  );

  const defaultQueryFilter = options.baseFilter;

  async function load(): Promise<void> {
    const generation = ++loadGeneration;
    loading.value = true;
    errorMessage.value = '';
    try {
      const result = await searchMarketplaceListing({
        query: debouncedSearch.value,
        from: (currentPage.value - 1) * pageSize,
        size: pageSize,
        index: options.searchIndex,
        queryFilter: domainBuildESQuery(filters.value, options.baseFilter),
      });
      if (generation !== loadGeneration) {
        return;
      }
      items.value = options.mapHits(result.hits);
      total.value = result.total;
      if (Object.keys(result.aggregations).length > 0) {
        aggregations.value = result.aggregations;
      }
    } catch (error) {
      if (generation !== loadGeneration) {
        return;
      }
      items.value = [];
      total.value = 0;
      errorMessage.value = error instanceof Error ? error.message : 'load-failed';
    } finally {
      if (generation === loadGeneration) {
        loading.value = false;
      }
    }
  }

  function runSearch(immediate: boolean): void {
    const apply = () => {
      searchTimer = undefined;
      debouncedSearch.value = searchInput.value.trim();
      currentPage.value = 1;
      void writeUrlState().then(() => load());
    };
    if (searchTimer !== undefined) {
      clearTimeout(searchTimer);
    }
    if (immediate) {
      apply();
      return;
    }
    searchTimer = setTimeout(apply, 300);
  }

  function onSearchInput(value: string): void {
    searchInput.value = value;
    runSearch(false);
  }

  function onSearchEnter(): void {
    runSearch(true);
  }

  function handleFilterChange(next: Record<string, string[]>): void {
    filters.value = next;
    currentPage.value = 1;
    void writeUrlState().then(() => load());
  }

  function handleClearAll(): void {
    searchInput.value = '';
    debouncedSearch.value = '';
    filters.value = emptyFilterMap(options.filterKeys);
    currentPage.value = 1;
    void writeUrlState().then(() => load());
  }

  function handlePageChange(page: number): void {
    currentPage.value = page;
    void writeUrlState().then(() => load());
  }

  onMounted(() => {
    applyUrlState();
    void load();
  });

  return {
    items,
    loading,
    errorMessage,
    total,
    currentPage,
    pageSize,
    searchInput,
    appliedSearch: debouncedSearch,
    filters,
    aggregations,
    defaultQueryFilter,
    isSearchOrFilterActive,
    load,
    onSearchInput,
    onSearchEnter,
    handleFilterChange,
    handleClearAll,
    handlePageChange,
  };
}

