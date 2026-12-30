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

interface PendingSummary {
  resolve: (summary: MetricObservability | null) => void;
  reject: (error: unknown) => void;
}

let pendingById = new Map<string, PendingSummary[]>();
let isFlushScheduled = false;

const fetchBatch = async (
  ids: string[],
  queued: Map<string, PendingSummary[]>
) => {
  try {
    const summaries = await getMetricObservabilitySummaries(ids);
    const summaryById = new Map(
      summaries.map((summary) => [summary.metric?.id, summary])
    );
    ids.forEach((id) =>
      queued
        .get(id)
        ?.forEach(({ resolve }) => resolve(summaryById.get(id) ?? null))
    );
  } catch (error) {
    ids.forEach((id) => queued.get(id)?.forEach(({ reject }) => reject(error)));
  }
};

const flushPendingSummaries = () => {
  const queued = pendingById;
  pendingById = new Map();
  isFlushScheduled = false;
  chunk([...queued.keys()], METRIC_OBSERVABILITY_SUMMARY_BATCH_SIZE).forEach(
    (ids) => fetchBatch(ids, queued)
  );
};

// Every id asked for in the same tick shares one request, so each id can keep its own cache
// entry: loading more rows fetches only the new ids and leaves resolved rows untouched.
const loadMetricSummary = (id: string) =>
  new Promise<MetricObservability | null>((resolve, reject) => {
    pendingById.set(id, [...(pendingById.get(id) ?? []), { resolve, reject }]);
    if (!isFlushScheduled) {
      isFlushScheduled = true;
      setTimeout(flushPendingSummaries, 0);
    }
  });

/**
 * One request per batch of metric ids instead of one per row. A metric the server omits (deleted,
 * or not visible to the caller) resolves with no observability and renders as Unknown.
 */
export const useMetricObservabilitySummaries = (
  metricIds: string[],
  { enabled = true }: UseMetricObservabilitySummariesOptions = {}
): Map<string, MetricHealthState> => {
  const ids = useMemo(() => [...new Set(metricIds)], [metricIds]);

  const combine = useCallback(
    (results: UseQueryResult<MetricObservability | null>[]) =>
      new Map(
        results.map((result, index): [string, MetricHealthState] => [
          ids[index],
          {
            observability: result.data ?? undefined,
            isLoading: result.isPending,
            hasError: result.isError,
            retry: () => {
              result.refetch();
            },
          },
        ])
      ),
    [ids]
  );

  return useQueries({
    queries: ids.map((id) => ({
      queryKey: [METRIC_OBSERVABILITY_SUMMARY_QUERY_KEY, id],
      queryFn: () => loadMetricSummary(id),
      enabled,
    })),
    combine,
  });
};
