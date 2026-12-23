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
import { renderHook } from '@testing-library/react';
import { ArchitectureLayer } from '../../generated/configuration/lineageSettings';
import { LineageLayer } from '../../generated/settings/settings';
import { useApplicationStore } from '../useApplicationStore';
import { useArchitectureLayers } from './useArchitectureLayers';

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

describe('useArchitectureLayers', () => {
  beforeEach(() => {
    mockLineageConfig = undefined;
    mockActiveLayer = [];
    (useApplicationStore as unknown as jest.Mock).mockImplementation(
      (selector) =>
        selector({ appPreferences: { lineageConfig: mockLineageConfig } })
    );
  });

  it('uses the layers loaded into app preferences', () => {
    mockLineageConfig = { architectureLayers: LAYERS };
    mockActiveLayer = [LineageLayer.ArchitectureLayer];

    const { result } = renderHook(() => useArchitectureLayers());

    expect(result.current.layers).toBe(LAYERS);
    expect(result.current.isEnabled).toBe(true);
    expect(
      result.current.matchLayer({ fullyQualifiedName: 'svc.db.bronze.orders' })
        ?.layer.name
    ).toBe('bronze');
  });

  it('is off while the overlay is not the active layer', () => {
    mockLineageConfig = { architectureLayers: LAYERS };

    const { result } = renderHook(() => useArchitectureLayers());

    expect(result.current.hasLayers).toBe(true);
    expect(result.current.isEnabled).toBe(false);
  });

  it('offers no layers before the settings are loaded', () => {
    mockActiveLayer = [LineageLayer.ArchitectureLayer];

    const { result } = renderHook(() => useArchitectureLayers());

    expect(result.current.layers).toEqual([]);
    expect(result.current.hasLayers).toBe(false);
    expect(result.current.isEnabled).toBe(false);
  });
});
