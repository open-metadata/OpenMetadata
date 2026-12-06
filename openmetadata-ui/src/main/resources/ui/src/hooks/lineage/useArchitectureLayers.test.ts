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
import { ArchitectureLayer } from '../../generated/configuration/lineageSettings';
import { LineageLayer } from '../../generated/settings/settings';
import { getSettingsByType } from '../../rest/settingConfigAPI';
import { useApplicationStore } from '../useApplicationStore';
import {
  resetArchitectureLayersRequest,
  useArchitectureLayers,
} from './useArchitectureLayers';

const LAYERS: ArchitectureLayer[] = [
  { name: 'bronze', fqnPatterns: ['*.*.bronze.*'] },
  { name: 'gold', tags: ['dbtTags.layer_gold'] },
];

let mockLineageConfig: { architectureLayers?: ArchitectureLayer[] } | undefined;
let mockActiveLayer: LineageLayer[] = [];

jest.mock('../useApplicationStore', () => ({
  useApplicationStore: jest.fn(),
}));

jest.mock('../useLineageStore', () => ({
  useLineageStore: jest.fn((selector) =>
    selector({ activeLayer: mockActiveLayer })
  ),
}));

jest.mock('../../rest/settingConfigAPI', () => ({
  getSettingsByType: jest.fn(),
}));

describe('useArchitectureLayers', () => {
  beforeEach(() => {
    resetArchitectureLayersRequest();
    mockLineageConfig = undefined;
    mockActiveLayer = [];
    (useApplicationStore as unknown as jest.Mock).mockImplementation(
      (selector) =>
        selector({ appPreferences: { lineageConfig: mockLineageConfig } })
    );
    (getSettingsByType as jest.Mock).mockResolvedValue({
      architectureLayers: LAYERS,
    });
  });

  it('uses the layers already loaded into app preferences', () => {
    mockLineageConfig = { architectureLayers: LAYERS };
    mockActiveLayer = [LineageLayer.ArchitectureLayer];

    const { result } = renderHook(() => useArchitectureLayers());

    expect(result.current.layers).toBe(LAYERS);
    expect(result.current.isEnabled).toBe(true);
    expect(getSettingsByType).not.toHaveBeenCalled();
  });

  it('fetches the layers once when app preferences have none, as in the app shell', async () => {
    const first = renderHook(() => useArchitectureLayers());
    const second = renderHook(() => useArchitectureLayers());

    await waitFor(() => expect(first.result.current.hasLayers).toBe(true));
    await waitFor(() => expect(second.result.current.hasLayers).toBe(true));

    expect(getSettingsByType).toHaveBeenCalledTimes(1);
    expect(
      first.result.current.matchLayer({
        fullyQualifiedName: 'svc.db.bronze.orders',
      })?.layer.name
    ).toBe('bronze');
  });

  it('offers no layers when the settings request fails', async () => {
    (getSettingsByType as jest.Mock).mockRejectedValue(new Error('offline'));

    const { result } = renderHook(() => useArchitectureLayers());

    await waitFor(() => expect(getSettingsByType).toHaveBeenCalled());

    expect(result.current.hasLayers).toBe(false);
    expect(result.current.isEnabled).toBe(false);
  });
});
