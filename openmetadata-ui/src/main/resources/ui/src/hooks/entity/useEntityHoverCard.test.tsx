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
import { renderHook, waitFor } from '@testing-library/react';
import { ReactNode } from 'react';
import { EntityType } from '../../enums/entity.enum';
import {
  getLatestTableProfileByFqn,
  getTableDetailsByFQN,
} from '../../rest/tableAPI';
import { getTagByFqn } from '../../rest/tagAPI';
import { getTestCaseExecutionSummary } from '../../rest/testAPI';
import entityUtilClassBase from '../../utils/EntityUtilClassBase';
import { useEntityHoverCard } from './useEntityHoverCard';

jest.mock('../../rest/tableAPI', () => ({
  getTableDetailsByFQN: jest.fn(),
  getLatestTableProfileByFqn: jest.fn(),
  getColumnByFQN: jest.fn(),
}));

jest.mock('../../rest/incidentManagerAPI', () => ({
  getListTestCaseIncidentStatusFromSearch: jest
    .fn()
    .mockResolvedValue({ data: [] }),
}));

jest.mock('../../rest/testAPI', () => ({
  getTestCaseExecutionSummary: jest.fn(),
}));

jest.mock('../../rest/tagAPI', () => ({
  getTagByFqn: jest.fn(),
}));

const TABLE_FQN = 'sample_data.ecommerce_db.shopify.dim_address';
const TABLE = {
  id: 'table-id',
  name: 'dim_address',
  columns: [],
  testSuite: { id: 'suite-1', type: 'testSuite' },
};

let queryClient: QueryClient;

const wrapper = ({ children }: { children: ReactNode }) => (
  <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>
);

const cachedOptions = (queryKey: unknown[]) => {
  const query = queryClient.getQueryCache().find({ queryKey, exact: true });

  return query?.options as { staleTime?: number; gcTime?: number } | undefined;
};

describe('useEntityHoverCard', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    queryClient = new QueryClient({
      defaultOptions: { queries: { retry: false } },
    });
    (getTableDetailsByFQN as jest.Mock).mockResolvedValue(TABLE);
    (getLatestTableProfileByFqn as jest.Mock).mockResolvedValue(TABLE);
    (getTestCaseExecutionSummary as jest.Mock).mockResolvedValue({
      failed: 0,
      success: 3,
    });
  });

  afterEach(() => {
    queryClient.clear();
    jest.restoreAllMocks();
  });

  it('loads a type config once and reuses it for every card of that type', async () => {
    // The app's client retries failed queries; the config query must opt out.
    queryClient = new QueryClient({
      defaultOptions: { queries: { retry: 2 } },
    });
    const loadConfig = jest.spyOn(entityUtilClassBase, 'getHoverCardConfig');

    const first = renderHook(
      () => useEntityHoverCard(EntityType.TABLE, TABLE_FQN),
      { wrapper }
    );
    await waitFor(() =>
      expect(first.result.current.viewMoreHref).toBeDefined()
    );
    renderHook(() => useEntityHoverCard(EntityType.TABLE, `${TABLE_FQN}_v2`), {
      wrapper,
    });

    await waitFor(() => expect(getTableDetailsByFQN).toHaveBeenCalledTimes(2));

    expect(loadConfig).toHaveBeenCalledTimes(1);
    expect(
      cachedOptions(['entity-hover-card', 'config', EntityType.TABLE])
    ).toEqual(
      // No retry: a chunk that failed to load would keep the first card on
      // skeletons through the app client's backoff before the minimal card.
      expect.objectContaining({ staleTime: Infinity, retry: false })
    );
  });

  it('falls back to the minimal card when the config fails to load', async () => {
    jest
      .spyOn(entityUtilClassBase, 'getHoverCardConfig')
      .mockRejectedValueOnce(new Error('chunk failed to load'));

    const { result } = renderHook(
      () => useEntityHoverCard(EntityType.TABLE, TABLE_FQN),
      { wrapper }
    );

    await waitFor(() =>
      expect(getTableDetailsByFQN).toHaveBeenCalledWith(TABLE_FQN, {
        fields: 'tags,owners',
      })
    );
    await waitFor(() => expect(result.current.view.title).toBe('dim_address'));

    expect(getTestCaseExecutionSummary).not.toHaveBeenCalled();
    expect(result.current.view.pills).toEqual([]);
  });

  // ADR:2026-12-03-hover-card-data-lives-in-react-query: these keys are what a
  // caller invalidates after an edit, and these lifetimes are the decision.
  it('caches the entity for 5 minutes and each live fact for 1, under documented keys', async () => {
    renderHook(() => useEntityHoverCard(EntityType.TABLE, TABLE_FQN), {
      wrapper,
    });

    await waitFor(() =>
      expect(getTestCaseExecutionSummary).toHaveBeenCalledWith('suite-1')
    );

    expect(
      cachedOptions([
        'entity-hover-card',
        EntityType.TABLE,
        TABLE_FQN,
        'owners,tags,domains,testSuite',
      ])
    ).toEqual(expect.objectContaining({ staleTime: 300_000, gcTime: 600_000 }));

    for (const factId of ['tests', 'incidents', 'profile']) {
      expect(
        cachedOptions([
          'entity-hover-card',
          EntityType.TABLE,
          TABLE_FQN,
          'fact',
          factId,
        ])
      ).toEqual(
        expect.objectContaining({ staleTime: 60_000, gcTime: 600_000 })
      );
    }
  });

  it('marks a 403 as forbidden and any other failure as unavailable', async () => {
    (getTagByFqn as jest.Mock)
      .mockRejectedValueOnce({ response: { status: 403 } })
      .mockRejectedValueOnce({ response: { status: 404 } });

    const forbidden = renderHook(
      () => useEntityHoverCard(EntityType.TAG, 'Tier.Tier1'),
      { wrapper }
    );

    await waitFor(() =>
      expect(forbidden.result.current.isForbidden).toBe(true)
    );

    expect(forbidden.result.current.isUnavailable).toBe(false);

    const missing = renderHook(
      () => useEntityHoverCard(EntityType.TAG, 'Tier.Missing'),
      { wrapper }
    );

    await waitFor(() =>
      expect(missing.result.current.isUnavailable).toBe(true)
    );

    expect(missing.result.current.isForbidden).toBe(false);
    expect(missing.result.current.view.title).toBe('Missing');
  });

  it('keeps the loaded card when a background refetch fails', async () => {
    const { result } = renderHook(
      () => useEntityHoverCard(EntityType.TABLE, TABLE_FQN),
      { wrapper }
    );

    await waitFor(() =>
      expect(result.current.view.pills.some((pill) => pill.isLoading)).toBe(
        false
      )
    );
    const loaded = result.current.view;

    (getTableDetailsByFQN as jest.Mock).mockRejectedValue({
      response: { status: 500 },
    });
    (getTestCaseExecutionSummary as jest.Mock).mockRejectedValue({
      response: { status: 403 },
    });
    await queryClient.refetchQueries();

    await waitFor(() =>
      expect(
        queryClient
          .getQueryCache()
          .findAll()
          .filter((query) => query.state.status === 'error')
      ).toHaveLength(2)
    );

    expect(result.current.isUnavailable).toBe(false);
    expect(result.current.isForbidden).toBe(false);
    expect(result.current.view).toEqual(loaded);
  });

  it('does not load live facts until the entity has loaded', async () => {
    (getTableDetailsByFQN as jest.Mock).mockReturnValue(
      new Promise(() => undefined)
    );

    const { result } = renderHook(
      () => useEntityHoverCard(EntityType.TABLE, TABLE_FQN),
      { wrapper }
    );

    expect(result.current.view.pills.every((pill) => pill.isLoading)).toBe(
      true
    );
    expect(getTestCaseExecutionSummary).not.toHaveBeenCalled();
    expect(getLatestTableProfileByFqn).not.toHaveBeenCalled();
  });
});
