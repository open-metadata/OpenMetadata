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

import { act, renderHook, waitFor } from '@testing-library/react';
import { showErrorToast } from '../../../../../../utils/ToastUtils';
import { useSettingsFetch } from './useSettingsFetch';

jest.mock('../../../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

const ERROR = new Error('unavailable');

describe('useSettingsFetch', () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('flags and toasts a failed load, and clears the flag once a reload succeeds', async () => {
    const fetcher = jest
      .fn()
      .mockRejectedValueOnce(ERROR)
      .mockResolvedValueOnce('stored');
    const { result } = renderHook(() => useSettingsFetch(fetcher));

    expect(result.current).toMatchObject({
      isLoading: true,
      isFetchFailed: false,
    });

    await waitFor(() => expect(result.current.isFetchFailed).toBe(true));

    expect(result.current.isLoading).toBe(false);
    expect(showErrorToast).toHaveBeenCalledWith(ERROR);

    await act(() => result.current.reload());

    expect(result.current).toMatchObject({
      data: 'stored',
      isLoading: false,
      isFetchFailed: false,
    });
  });

  it('flags a failed reload and drops the data it was meant to replace', async () => {
    const fetcher = jest
      .fn()
      .mockResolvedValueOnce('stored')
      .mockRejectedValueOnce(ERROR);
    const { result } = renderHook(() => useSettingsFetch(fetcher));
    await waitFor(() => expect(result.current.data).toBe('stored'));

    await act(() => result.current.reload());

    expect(result.current).toMatchObject({
      data: undefined,
      isFetchFailed: true,
    });
  });

  it('does not flag a setting that loaded but has nothing stored', async () => {
    const { result } = renderHook(() =>
      useSettingsFetch(() => Promise.resolve(undefined))
    );
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(result.current.isFetchFailed).toBe(false);
  });
});
