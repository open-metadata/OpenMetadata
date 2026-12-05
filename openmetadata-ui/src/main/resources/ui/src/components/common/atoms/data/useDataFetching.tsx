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

import { AxiosError } from 'axios';
import { useCallback, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { PAGE_SIZE_BASE } from '../../../../constants/constants';
import { SearchIndex } from '../../../../enums/search.enum';
import {
  Aggregations,
  SearchIndexValue,
  SearchResponse,
} from '../../../../interface/search.interface';
import { nlqSearch, searchQuery } from '../../../../rest/searchAPI';
import { domainBuildESQuery } from '../../../../utils/DomainFilterUtils';
import { showErrorToast } from '../../../../utils/ToastUtils';

export interface DataFetchingConfig<T, SI extends SearchIndex> {
  searchIndex: SI;
  baseFilter?: string;
  pageSize?: number;
  transform: (data: SearchResponse<SearchIndexValue<SI>>) => T[];
  /** Use the NLQ endpoint instead of plain ES. Ignored for an empty term. */
  useNlq?: boolean;
}

export interface DataFetchingResult<T> {
  entities: T[];
  loading: boolean;
  error: Error | null;
  totalEntities: number;
  aggregations: Aggregations | null;
  refetch: () => void;
  searchEntities: (
    page: number,
    searchTerm: string,
    filters: Record<string, string[]>
  ) => Promise<void>;
}

export const useDataFetching = <
  T extends { id: string },
  SI extends SearchIndex
>(
  config: DataFetchingConfig<T, SI>
): DataFetchingResult<T> => {
  const { t } = useTranslation();
  const [entities, setEntities] = useState<T[]>([]);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<Error | null>(null);
  const [totalEntities, setTotalEntities] = useState(0);
  const [aggregations, setAggregations] = useState<Aggregations | null>(null);

  const {
    searchIndex,
    baseFilter = '',
    pageSize = PAGE_SIZE_BASE,
    transform,
    useNlq = false,
  } = config;

  const buildESQuery = useCallback(
    (filters: Record<string, string[]>): Record<string, unknown> =>
      domainBuildESQuery(filters, baseFilter),
    [baseFilter]
  );

  // Only the newest request may write state: NLQ is slower and more variable
  // than plain ES, so a superseded response can otherwise land last and win.
  const requestIdRef = useRef(0);

  // Main search function with comprehensive handling
  const searchEntities = useCallback(
    async (
      page: number,
      searchTerm = '',
      filters: Record<string, string[]> = {}
    ) => {
      const requestId = ++requestIdRef.current;
      const isStale = () => requestId !== requestIdRef.current;
      try {
        setLoading(true);
        setError(null);

        const validPage = Math.max(1, page);

        // Build Elasticsearch query with filters
        const esQuery = buildESQuery(filters);

        const searchRequest = useNlq && searchTerm ? nlqSearch : searchQuery;

        const response = await searchRequest({
          query: searchTerm || '',
          pageNumber: validPage,
          pageSize,
          queryFilter: esQuery,
          searchIndex,
          includeDeleted: false,
        });

        if (isStale()) {
          return;
        }

        // Process response
        const transformedEntities = transform(response);
        const total = response?.hits?.total?.value || 0;
        const responseAggregations = response?.aggregations || null;

        // Update state
        setEntities(transformedEntities);
        setTotalEntities(total);
        // NLQ may omit aggregations; dropping them would empty the filters.
        setAggregations((previous) => responseAggregations ?? previous);
        setError(null);
      } catch (err) {
        if (isStale()) {
          return;
        }
        setError(err instanceof Error ? err : new Error('Search failed'));
        setEntities([]);
        setTotalEntities(0);
        setAggregations(null);
        showErrorToast(
          err as AxiosError,
          t('server.entity-fetch-error', {
            entity: t('label.search-result-plural'),
          })
        );
      } finally {
        if (!isStale()) {
          setLoading(false);
        }
      }
    },
    [searchIndex, pageSize, transform, buildESQuery, useNlq, t]
  );

  // Refetch function
  const refetch = useCallback(() => {
    searchEntities(1, '', {});
  }, [searchEntities]);

  return {
    entities,
    loading,
    error,
    totalEntities,
    aggregations,
    refetch,
    searchEntities,
  };
};
