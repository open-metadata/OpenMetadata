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
import { useSearchPicker } from './useSearchPicker';

const createWrapper = () => {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false, gcTime: 0 } },
  });

  return ({ children }: { children: ReactNode }) => (
    <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>
  );
};

describe('useSearchPicker', () => {
  it('searches what the user types even when the picker was never focused', async () => {
    const fetchOptions = jest.fn().mockResolvedValue(['orders']);
    const { result } = renderHook(
      () => useSearchPicker('test-picker', fetchOptions),
      { wrapper: createWrapper() }
    );

    expect(fetchOptions).not.toHaveBeenCalled();

    act(() => result.current.onSearchChange('ord'));

    expect(result.current.isFetching).toBe(true);

    await act(async () => {
      jest.advanceTimersByTime(250);
    });

    await waitFor(() => expect(fetchOptions).toHaveBeenCalledWith('ord'));
    await waitFor(() => expect(result.current.options).toEqual(['orders']));
  });
});
