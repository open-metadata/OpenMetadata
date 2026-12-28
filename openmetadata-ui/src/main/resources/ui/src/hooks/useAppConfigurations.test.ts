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
import { getLimitConfig } from '../rest/limitsAPI';
import { getNLPEnabledStatus } from '../rest/searchAPI';
import { getBootstrapSettingsByType } from '../rest/settingConfigAPI';
import {
  usePersistentStorage,
  UserPreferences,
} from './currentUserStore/useCurrentUserStore';
import { useAppConfigurations } from './useAppConfigurations';
import { useSearchStore } from './useSearchStore';

const mockSetAppPreferences = jest.fn();
const mockSetConfig = jest.fn();
const mockSetSavedLineageConfig = jest.fn();
let mockUserId: string | undefined;

jest.mock('./useApplicationStore', () => ({
  useApplicationStore: jest.fn((selector) =>
    selector({
      currentUser: mockUserId ? { id: mockUserId, name: 'aaron' } : undefined,
      setAppPreferences: mockSetAppPreferences,
    })
  ),
}));

jest.mock('../context/LimitsProvider/useLimitsStore', () => ({
  useLimitStore: jest.fn(() => ({ setConfig: mockSetConfig })),
}));

jest.mock('./useLineageStore', () => ({
  useLineageStore: jest.fn(() => ({
    setSavedLineageConfig: mockSetSavedLineageConfig,
  })),
}));

jest.mock('../rest/searchAPI', () => ({
  getNLPEnabledStatus: jest.fn(),
}));

jest.mock('../rest/limitsAPI', () => ({
  getLimitConfig: jest.fn(),
}));

jest.mock('../rest/settingConfigAPI', () => ({
  getBootstrapSettingsByType: jest.fn(),
}));

const LINEAGE_SETTINGS = {
  upstreamDepth: 2,
  downstreamDepth: 3,
  architectureLayers: [{ name: 'bronze', fqnPatterns: ['*.bronze.*'] }],
};

describe('useAppConfigurations', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockUserId = 'user-1';
    usePersistentStorage.setState({ preferences: {} });
    useSearchStore.setState({
      isNLPEnabled: false,
      isNLPActive: false,
      isNLPInitialized: false,
    });
    (getNLPEnabledStatus as jest.Mock).mockResolvedValue(true);
    (getLimitConfig as jest.Mock).mockResolvedValue({ enable: false });
    (getBootstrapSettingsByType as jest.Mock).mockResolvedValue(
      LINEAGE_SETTINGS
    );
  });

  it('loads lineage settings into app preferences once the user is known', async () => {
    renderHook(() => useAppConfigurations());

    await waitFor(() =>
      expect(mockSetAppPreferences).toHaveBeenCalledWith({
        lineageConfig: LINEAGE_SETTINGS,
      })
    );

    expect(mockSetConfig).toHaveBeenCalledWith({ enable: false });
    expect(mockSetSavedLineageConfig).toHaveBeenCalledWith(
      expect.objectContaining({ upstreamDepth: 2, downstreamDepth: 3 })
    );
  });

  it('waits for the user before loading', () => {
    mockUserId = undefined;

    renderHook(() => useAppConfigurations());

    expect(getBootstrapSettingsByType).not.toHaveBeenCalled();
    expect(getLimitConfig).not.toHaveBeenCalled();
    expect(getNLPEnabledStatus).not.toHaveBeenCalled();
  });

  it('loads whether the server offers natural-language search once the user is known', async () => {
    renderHook(() => useAppConfigurations());

    await waitFor(() =>
      expect(useSearchStore.getState().isNLPEnabled).toBe(true)
    );

    expect(getNLPEnabledStatus).toHaveBeenCalledTimes(1);
  });

  it('applies the saved natural-language search choice', async () => {
    usePersistentStorage.setState({
      preferences: { aaron: { isNLPActive: true } as UserPreferences },
    });

    renderHook(() => useAppConfigurations());

    await waitFor(() =>
      expect(useSearchStore.getState().isNLPActive).toBe(true)
    );
  });

  it('ignores a saved natural-language search choice when the server has it off', async () => {
    (getNLPEnabledStatus as jest.Mock).mockResolvedValue(false);
    usePersistentStorage.setState({
      preferences: { aaron: { isNLPActive: true } as UserPreferences },
    });

    renderHook(() => useAppConfigurations());

    await waitFor(() =>
      expect(useSearchStore.getState().isNLPInitialized).toBe(true)
    );

    expect(useSearchStore.getState().isNLPActive).toBe(false);
  });
});
