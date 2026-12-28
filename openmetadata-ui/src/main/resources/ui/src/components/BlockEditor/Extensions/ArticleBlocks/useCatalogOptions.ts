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

import {
  keepPreviousData,
  useInfiniteQuery,
  useQuery,
} from '@tanstack/react-query';
import { useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { useDebouncedValue } from '../../../../hooks/common/useDebouncedValue';
import { AssetType, CatalogKind, CatalogOption } from './catalogItem.types';
import {
  CATALOG_PAGE_SIZE,
  findAssetTypes,
  findCatalogOptions,
  hasAssetTypes,
  searchCatalog,
  toCatalogQuery,
} from './catalogSearch.utils';

/** How long someone stops typing before the catalog is searched. */
const SEARCH_DELAY = 250;
const NOTHING: CatalogOption[] = [];
const NO_TYPES: AssetType[] = [];

interface CatalogOptionsRequest {
  kind: CatalogKind;
  text: string;
  /** The tab that is open, if it is not the one with everything. */
  type?: AssetType;
  /** The items the article already uses, offered first until something is typed. */
  usedIds: string[];
}

interface FoundOptions {
  query: string;
  /** The types that match, one for each tab. */
  types: AssetType[];
  type?: AssetType;
  used: CatalogOption[];
  others: CatalogOption[];
  total: number;
  error: Error | null;
  isLoading: boolean;
  /** Whether the list is for what is typed now, so that Enter picks what someone sees. */
  isCurrent: boolean;
  loadMore: () => void;
}

/** What the catalog has for a block, a page at a time. */
export const useCatalogOptions = ({
  kind,
  text,
  type,
  usedIds,
}: CatalogOptionsRequest): FoundOptions => {
  const { t } = useTranslation();
  const wanted = toCatalogQuery(text);
  const query = useDebouncedValue(wanted, SEARCH_DELAY);

  const { data: types = NO_TYPES, isLoading: areTypesLoading } = useQuery({
    queryKey: ['catalogTypes', hasAssetTypes(kind), query],
    queryFn: () => findAssetTypes(query),
    enabled: hasAssetTypes(kind),
    placeholderData: keepPreviousData,
  });
  // Another search can leave the open tab without anything to show.
  const shownType = types.find((found) => found === type);

  const hasUsed = !query && usedIds.length > 0 && kind !== 'quality';
  const { data: found = NOTHING, isLoading: isLoadingUsed } = useQuery({
    queryKey: ['catalogUsed', kind, shownType, usedIds],
    queryFn: () => findCatalogOptions(kind, usedIds, shownType),
    enabled: hasUsed,
  });
  const used = hasUsed ? found : NOTHING;

  const { data, error, isLoading, isPlaceholderData, ...pages } =
    useInfiniteQuery({
      queryKey: ['catalogOptions', kind, shownType, query],
      queryFn: ({ pageParam }) =>
        searchCatalog({ kind, query, type: shownType, page: pageParam }, t),
      initialPageParam: 1,
      getNextPageParam: ({ total }, _all, page) =>
        page * CATALOG_PAGE_SIZE < total ? page + 1 : undefined,
      placeholderData: keepPreviousData,
    });

  const others = useMemo(() => {
    const usedAlready = new Set(used.map(({ id }) => id));

    return (data?.pages ?? [])
      .flatMap(({ options }) => options)
      .filter(({ id }) => !usedAlready.has(id));
  }, [data, used]);

  return {
    query,
    types,
    type: shownType,
    used,
    others,
    total: data?.pages[0]?.total ?? 0,
    error,
    isLoading: isLoading || isLoadingUsed || areTypesLoading,
    isCurrent: query === wanted && !isPlaceholderData,
    loadMore: () => {
      if (pages.hasNextPage && !pages.isFetchingNextPage) {
        void pages.fetchNextPage();
      }
    },
  };
};
