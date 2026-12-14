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
import { useQueries, UseQueryResult } from '@tanstack/react-query';
import { chunk } from 'lodash';
import { useCallback, useMemo } from 'react';
import { MetricObservability } from '../generated/api/data/metricObservability';
import { getMetricObservabilitySummaries } from '../rest/metricsAPI';

export const METRIC_OBSERVABILITY_SUMMARY_QUERY_KEY =
  'metric-observability-summary';

// ADR:2026-12-14-metric-list-health-loads-in-one-batched-request: the server's per-request cap.
export const METRIC_OBSERVABILITY_SUMMARY_BATCH_SIZE = 100;

export interface MetricHealthState {
  observability?: MetricObservability;
  isLoading: boolean;
  hasError: boolean;
  retry: () => void;
}

interface UseMetricObservabilitySummariesOptions {
  enabled?: boolean;
}

/**
 * One request per batch of metric ids instead of one per row. A metric the server omits (deleted,
 * or not visible to the caller) resolves with no observability and renders as Unknown.
 */
export const useMetricObservabilitySummaries = (
  metricIds: string[],
  { enabled = true }: UseMetricObservabilitySummariesOptions = {}
): Map<string, MetricHealthState> => {
  const batches = useMemo(
    () =>
      chunk([...new Set(metricIds)], METRIC_OBSERVABILITY_SUMMARY_BATCH_SIZE),
    [metricIds]
  );

  const combine = useCallback(
    (results: UseQueryResult<MetricObservability[]>[]) => {
      const healthById = new Map<string, MetricHealthState>();
      results.forEach((result, index) => {
        const summaryById = new Map(
          (result.data ?? []).map((summary) => [summary.metric?.id, summary])
        );
        const retry = () => {
          result.refetch();
        };
        batches[index]?.forEach((id) =>
          healthById.set(id, {
            observability: summaryById.get(id),
            isLoading: result.isPending,
            hasError: result.isError,
            retry,
          })
        );
      });

      return healthById;
    },
    [batches]
  );

  return useQueries({
    queries: batches.map((ids) => ({
      queryKey: [METRIC_OBSERVABILITY_SUMMARY_QUERY_KEY, ids],
      queryFn: () => getMetricObservabilitySummaries(ids),
      enabled,
    })),
    combine,
  });
};
