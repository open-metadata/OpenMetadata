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
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, renderHook, waitFor } from '@testing-library/react';
import { ReactNode } from 'react';
import { Health } from '../generated/api/data/metricObservability';
import { getMetricObservabilitySummaries } from '../rest/metricsAPI';
import {
  METRIC_OBSERVABILITY_SUMMARY_BATCH_SIZE,
  useMetricObservabilitySummaries,
} from './useMetricObservabilitySummaries';

jest.mock('../rest/metricsAPI', () => ({
  getMetricObservabilitySummaries: jest.fn(),
}));

const mockGetSummaries = getMetricObservabilitySummaries as jest.Mock;

const summaryFor = (id: string, health = Health.Healthy) => ({
  metric: { id, type: 'metric' },
  health,
});

const renderSummaries = (ids: string[], enabled = true) => {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  const wrapper = ({ children }: { children: ReactNode }) => (
    <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>
  );

  return renderHook(
    ({ metricIds }) => useMetricObservabilitySummaries(metricIds, { enabled }),
    { wrapper, initialProps: { metricIds: ids } }
  );
};

describe('useMetricObservabilitySummaries', () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('fetches every metric in one request and maps the results by id', async () => {
    mockGetSummaries.mockImplementation(async (ids: string[]) =>
      ids.filter((id) => id !== 'hidden').map((id) => summaryFor(id))
    );

    const { result } = renderSummaries(['a', 'b', 'a', 'hidden']);

    await waitFor(() => expect(result.current.get('a')?.isLoading).toBe(false));

    expect(mockGetSummaries).toHaveBeenCalledTimes(1);
    expect(mockGetSummaries).toHaveBeenCalledWith(['a', 'b', 'hidden']);
    expect(result.current.get('b')?.observability?.health).toBe(Health.Healthy);
    expect(result.current.get('hidden')).toEqual(
      expect.objectContaining({
        observability: undefined,
        isLoading: false,
        hasError: false,
      })
    );
  });

  it('splits ids beyond the server cap into separate requests', async () => {
    mockGetSummaries.mockImplementation(async (ids: string[]) =>
      ids.map((id) => summaryFor(id))
    );
    const ids = Array.from(
      { length: METRIC_OBSERVABILITY_SUMMARY_BATCH_SIZE + 1 },
      (_, index) => `metric-${index}`
    );

    const { result } = renderSummaries(ids);

    await waitFor(() =>
      expect(
        result.current.get(`metric-${METRIC_OBSERVABILITY_SUMMARY_BATCH_SIZE}`)
          ?.observability
      ).toBeDefined()
    );

    expect(mockGetSummaries).toHaveBeenCalledTimes(2);
    expect(mockGetSummaries.mock.calls[1][0]).toEqual([
      `metric-${METRIC_OBSERVABILITY_SUMMARY_BATCH_SIZE}`,
    ]);
  });

  it('fetches only newly added ids and keeps loaded rows resolved', async () => {
    mockGetSummaries.mockImplementation(async (ids: string[]) =>
      ids.map((id) => summaryFor(id))
    );

    const { result, rerender } = renderSummaries(['a', 'b']);

    await waitFor(() => expect(result.current.get('b')?.isLoading).toBe(false));

    rerender({ metricIds: ['a', 'child', 'b'] });

    expect(result.current.get('a')).toEqual(
      expect.objectContaining({ isLoading: false })
    );
    expect(result.current.get('a')?.observability?.health).toBe(Health.Healthy);

    await waitFor(() =>
      expect(result.current.get('child')?.observability).toBeDefined()
    );

    expect(mockGetSummaries).toHaveBeenCalledTimes(2);
    expect(mockGetSummaries).toHaveBeenLastCalledWith(['child']);
  });

  it('marks a failed batch and retries it', async () => {
    mockGetSummaries.mockRejectedValueOnce(new Error('network'));

    const { result } = renderSummaries(['a']);

    await waitFor(() => expect(result.current.get('a')?.hasError).toBe(true));

    mockGetSummaries.mockResolvedValueOnce([summaryFor('a', Health.Degraded)]);

    act(() => {
      result.current.get('a')?.retry();
    });

    await waitFor(() =>
      expect(result.current.get('a')?.observability?.health).toBe(
        Health.Degraded
      )
    );

    expect(result.current.get('a')?.hasError).toBe(false);
  });

  it('does not fetch while disabled', () => {
    const { result } = renderSummaries(['a'], false);

    expect(mockGetSummaries).not.toHaveBeenCalled();
    expect(result.current.get('a')?.isLoading).toBe(true);
  });
});
