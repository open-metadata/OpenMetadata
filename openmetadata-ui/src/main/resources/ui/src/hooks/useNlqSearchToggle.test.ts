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
import { renderHook, waitFor } from '@testing-library/react';
import { getNLPEnabledStatus } from '../rest/searchAPI';
import {
  usePersistentStorage,
  UserPreferences,
} from './currentUserStore/useCurrentUserStore';
import { useNlqSearchToggle } from './useNlqSearchToggle';
import { useSearchStore } from './useSearchStore';

jest.mock('../rest/searchAPI', () => ({
  getNLPEnabledStatus: jest.fn(),
}));

jest.mock('./useApplicationStore', () => ({
  useApplicationStore: jest.fn((selector) =>
    selector({ currentUser: { name: 'aaron' } })
  ),
}));

describe('useNlqSearchToggle', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    useSearchStore.setState({
      isNLPEnabled: false,
      isNLPActive: false,
      isNLPInitialized: false,
    });
    usePersistentStorage.setState({
      preferences: { aaron: { isNLPActive: true } as UserPreferences },
    });
  });

  it('applies the saved choice when the server offers natural-language search', async () => {
    (getNLPEnabledStatus as jest.Mock).mockResolvedValue(true);

    const { result } = renderHook(() => useNlqSearchToggle());

    await waitFor(() => expect(result.current.isActive).toBe(true));

    expect(result.current.isEnabled).toBe(true);
    expect(getNLPEnabledStatus).toHaveBeenCalledTimes(1);
  });

  it('ignores a saved choice when the server has natural-language search off', async () => {
    (getNLPEnabledStatus as jest.Mock).mockResolvedValue(false);

    const { result } = renderHook(() => useNlqSearchToggle());

    await waitFor(() =>
      expect(useSearchStore.getState().isNLPInitialized).toBe(true)
    );

    expect(result.current.isEnabled).toBe(false);
    expect(result.current.isActive).toBe(false);
  });
});
