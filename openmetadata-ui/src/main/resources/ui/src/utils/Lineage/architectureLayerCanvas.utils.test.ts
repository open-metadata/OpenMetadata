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
import type { Node } from 'reactflow';
import {
  ArchitectureLayer,
  LineageLayer,
} from '../../generated/configuration/lineageSettings';
import { useApplicationStore } from '../../hooks/useApplicationStore';
import { useLineageStore } from '../../hooks/useLineageStore';
import {
  drawArchitectureLayerBandsUnder,
  getArchitectureLayerBandsForExport,
} from './architectureLayerCanvas.utils';
import type { ArchitectureLayerBand } from './architectureLayerLayout.utils';

const LAYERS: ArchitectureLayer[] = [
  { name: 'bronze', fqnPatterns: ['*.raw_*'], color: 'rgb(1, 2, 3)' },
  { name: 'gold', fqnPatterns: ['*.mart_*'] },
];

const node = (name: string, x: number): Node => ({
  id: name,
  position: { x, y: 0 },
  width: 400,
  height: 100,
  data: { node: { fullyQualifiedName: `db.${name}` } },
});

const NODES = [node('raw_a', 0), node('mart_a', 600)];

describe('getArchitectureLayerBandsForExport', () => {
  const originalPreferences = useApplicationStore.getState().appPreferences;

  beforeEach(() => {
    useApplicationStore.setState({
      appPreferences: {
        ...originalPreferences,
        lineageConfig: { architectureLayers: LAYERS },
      },
    } as never);
    useLineageStore.setState({
      activeLayer: [LineageLayer.ArchitectureLayer],
      isGroupedByArchitectureLayer: true,
      architectureLayerPartitions: new Map([
        ['raw_a', 0],
        ['mart_a', 1],
      ]),
    });
  });

  afterAll(() => {
    useLineageStore.getState().reset();
    useApplicationStore.setState({ appPreferences: originalPreferences });
  });

  it('returns a band for each layer while the canvas is grouped', () => {
    expect(
      getArchitectureLayerBandsForExport(NODES).map((band) => band.layer.name)
    ).toEqual(['bronze', 'gold']);
  });

  it('returns no bands when the canvas is not grouped', () => {
    useLineageStore.setState({ isGroupedByArchitectureLayer: false });

    expect(getArchitectureLayerBandsForExport(NODES)).toEqual([]);
  });

  it('returns no bands when the Architecture Layer overlay is off', () => {
    useLineageStore.setState({ activeLayer: [] });

    expect(getArchitectureLayerBandsForExport(NODES)).toEqual([]);
  });
});

describe('drawArchitectureLayerBandsUnder', () => {
  const band: ArchitectureLayerBand = {
    index: 0,
    layer: LAYERS[0],
    x: 10,
    y: 20,
    width: 300,
    height: 200,
  };
  const viewport = { x: 5, y: 6, zoom: 0.5 };
  const edgesCanvas = Object.assign(document.createElement('canvas'), {
    width: 800,
    height: 600,
  });
  let ctx: Record<string, jest.Mock | string | number>;

  beforeEach(() => {
    ctx = Object.fromEntries(
      [
        'save',
        'restore',
        'scale',
        'translate',
        'beginPath',
        'rect',
        'roundRect',
        'fill',
        'stroke',
        'setLineDash',
        'arc',
        'fillText',
        'drawImage',
      ].map((name) => [name, jest.fn()])
    );
    jest
      .spyOn(HTMLCanvasElement.prototype, 'getContext')
      .mockReturnValue(ctx as unknown as CanvasRenderingContext2D);
  });

  afterEach(() => jest.restoreAllMocks());

  it('returns the edge layer as is when there are no bands', () => {
    expect(
      drawArchitectureLayerBandsUnder(edgesCanvas, [], viewport, 20, 2)
    ).toBe(edgesCanvas);
    expect(ctx.roundRect).not.toHaveBeenCalled();
  });

  it('draws each band in the export frame, then the edges on top', () => {
    const canvas = drawArchitectureLayerBandsUnder(
      edgesCanvas,
      [band],
      viewport,
      20,
      2
    );

    expect(canvas).not.toBe(edgesCanvas);
    expect(canvas.width).toBe(800);
    expect(canvas.height).toBe(600);
    // The same frame as drawEdgesForExport: pixel ratio, then viewport + padding, then zoom.
    expect(ctx.scale).toHaveBeenNthCalledWith(1, 2, 2);
    expect(ctx.translate).toHaveBeenCalledWith(25, 26);
    expect(ctx.scale).toHaveBeenNthCalledWith(2, 0.5, 0.5);
    expect(ctx.roundRect).toHaveBeenCalledWith(10, 20, 300, 200, 16);
    expect(ctx.fill).toHaveBeenCalled();
    expect(ctx.stroke).toHaveBeenCalled();
    expect(ctx.fillText).toHaveBeenCalledWith(
      'bronze',
      expect.any(Number),
      expect.any(Number)
    );
    // The edges go on top of the bands.
    expect(ctx.drawImage).toHaveBeenCalledWith(edgesCanvas, 0, 0);
    expect(
      (ctx.drawImage as jest.Mock).mock.invocationCallOrder[0]
    ).toBeGreaterThan((ctx.roundRect as jest.Mock).mock.invocationCallOrder[0]);
  });

  it('draws rectangular bands when roundRect is unavailable', () => {
    // Simulate older browsers (Safari <= 15, Chrome < 99, Firefox < 112) that
    // do not implement CanvasRenderingContext2D.roundRect.
    Object.defineProperty(ctx, 'roundRect', {
      configurable: true,
      value: undefined,
    });

    const canvas = drawArchitectureLayerBandsUnder(
      edgesCanvas,
      [band],
      viewport,
      20,
      2
    );

    // Must not throw and must still composite a new canvas with edges on top.
    expect(canvas).not.toBe(edgesCanvas);
    expect(ctx.rect).toHaveBeenCalledWith(10, 20, 300, 200);
    expect(ctx.roundRect).toBeUndefined();
    expect(ctx.fill).toHaveBeenCalled();
    expect(ctx.stroke).toHaveBeenCalled();
    expect(ctx.fillText).toHaveBeenCalledWith(
      'bronze',
      expect.any(Number),
      expect.any(Number)
    );
    expect(ctx.drawImage).toHaveBeenCalledWith(edgesCanvas, 0, 0);
  });
});
