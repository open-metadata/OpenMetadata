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
import { getGlossaryTermPendingAssets } from '../rest/glossaryAPI';
import {
  PENDING_ASSETS_POLL_INTERVAL_MS,
  useGlossaryTermPendingAssets,
} from './useGlossaryTermPendingAssets';

jest.mock('../rest/glossaryAPI', () => ({
  getGlossaryTermPendingAssets: jest.fn(),
}));

const mockPending = getGlossaryTermPendingAssets as jest.Mock;
const ORDERS = { id: 'orders', type: 'table', name: 'orders' };

const wrapper = ({ children }: { children: ReactNode }) => (
  <QueryClientProvider
    client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
    {children}
  </QueryClientProvider>
);

describe('useGlossaryTermPendingAssets', () => {
  beforeEach(() => {
    mockPending.mockReset();
  });

  it('returns the held assets and whether more than the first page are held', async () => {
    mockPending.mockResolvedValue({
      data: [ORDERS],
      paging: { after: 'cursor' },
    });

    const { result } = renderHook(
      () => useGlossaryTermPendingAssets('term-id', false),
      { wrapper }
    );

    await waitFor(() => expect(result.current.pendingAssets).toEqual([ORDERS]));

    expect(result.current.hasMorePendingAssets).toBe(true);
  });

  it('reads nothing without a term', () => {
    renderHook(() => useGlossaryTermPendingAssets(undefined, false), {
      wrapper,
    });

    expect(mockPending).not.toHaveBeenCalled();
  });

  it('polls an approved term until its held assets are applied', async () => {
    mockPending
      .mockResolvedValueOnce({ data: [ORDERS], paging: {} })
      .mockResolvedValue({ data: [], paging: {} });

    const { result } = renderHook(
      () => useGlossaryTermPendingAssets('term-id', true),
      { wrapper }
    );

    await waitFor(() => expect(result.current.pendingAssets).toEqual([ORDERS]));
    await waitFor(() => expect(result.current.pendingAssets).toEqual([]), {
      timeout: PENDING_ASSETS_POLL_INTERVAL_MS * 3,
    });

    expect(mockPending.mock.calls.length).toBeGreaterThanOrEqual(2);
  }, 10_000);
});
