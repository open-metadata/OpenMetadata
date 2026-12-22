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
import { queryOptions } from '@tanstack/react-query';
import { queryClient } from '../../queryClient';
import {
  getDataQualityLineage,
  getLineageByEntityCount,
  getLineageDataByFQN,
  getLineagePagingData,
} from '../lineageAPI';

/**
 * A remount (back navigation, Impact Analysis ↔ Lineage) within 5 minutes
 * reuses the response instead of refetching. Lineage edits in the UI call
 * {@link invalidateLineageQueries}; other changes (an ingestion run, a node's
 * owner or deletion) show once the window ends: ADR:2026-12-22-lineage-responses-stay-fresh-for-five-minutes.
 * No retry: every caller toasts and falls back on failure, as it did before
 * the cache, and the app default would hold that error back by seconds.
 */
export const LINEAGE_STALE_TIME = 5 * 60 * 1000;

export const LINEAGE_QUERY_KEY = ['lineage'] as const;

type LineageGraphParams = Parameters<typeof getLineageDataByFQN>[0];
type LineageByEntityCountParams = Parameters<typeof getLineageByEntityCount>[0];
type LineagePagingParams = Parameters<typeof getLineagePagingData>[0];

export const lineageGraphQuery = (params: LineageGraphParams) =>
  queryOptions({
    queryKey: [...LINEAGE_QUERY_KEY, 'graph', params] as const,
    queryFn: () => getLineageDataByFQN(params),
    staleTime: LINEAGE_STALE_TIME,
    retry: false,
  });

export const lineageByEntityCountQuery = (params: LineageByEntityCountParams) =>
  queryOptions({
    queryKey: [...LINEAGE_QUERY_KEY, 'byEntityCount', params] as const,
    queryFn: () => getLineageByEntityCount(params),
    staleTime: LINEAGE_STALE_TIME,
    retry: false,
  });

export const lineagePagingQuery = (params: LineagePagingParams) =>
  queryOptions({
    queryKey: [...LINEAGE_QUERY_KEY, 'paging', params] as const,
    queryFn: () => getLineagePagingData(params),
    staleTime: LINEAGE_STALE_TIME,
    retry: false,
  });

// Keyed on what the request sends, not the whole config: callers pass their
// full lineage config, and only these fields reach the server. Stale at once:
// it follows test results, which change without a lineage edit. Callers asking
// at the same time (the table page and its header) still share one request.
export const dataQualityLineageQuery = ({
  fqn,
  type,
  upstreamDepth = 1,
  queryFilter,
  startTime,
  endTime,
}: {
  fqn: string;
  type?: string;
  upstreamDepth?: number;
  queryFilter?: string;
  startTime?: number;
  endTime?: number;
}) =>
  queryOptions({
    queryKey: [
      ...LINEAGE_QUERY_KEY,
      'dataQuality',
      { fqn, type, upstreamDepth, queryFilter, startTime, endTime },
    ] as const,
    queryFn: () =>
      getDataQualityLineage(
        fqn,
        { upstreamDepth, type },
        queryFilter,
        startTime,
        endTime
      ),
    staleTime: 0,
    retry: false,
  });

/** Marks every cached lineage response stale; call after any lineage write. */
export const invalidateLineageQueries = () =>
  queryClient.invalidateQueries({ queryKey: LINEAGE_QUERY_KEY });
