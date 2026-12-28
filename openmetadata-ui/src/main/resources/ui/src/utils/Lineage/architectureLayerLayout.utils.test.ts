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
import type { Edge, Node } from 'reactflow';
import type { ArchitectureLayer } from '../../generated/configuration/lineageSettings';
import { createArchitectureLayerMatcher } from './architectureLayer.utils';
import {
  ARCHITECTURE_LAYER_BAND_HEADER,
  ARCHITECTURE_LAYER_BAND_PADDING,
  getArchitectureLayerBands,
  getArchitectureLayerPartitions,
  getLayerIndexById,
  hasAssetChangedLayer,
} from './architectureLayerLayout.utils';

const LAYERS: ArchitectureLayer[] = [
  { name: 'bronze', fqnPatterns: ['*.raw_*'] },
  { name: 'silver', fqnPatterns: ['*.stg_*'] },
  { name: 'gold', fqnPatterns: ['*.mart_*'] },
];
const matchLayer = createArchitectureLayerMatcher(LAYERS);

const node = (
  name: string,
  position = { x: 0, y: 0 },
  size = { width: 400, height: 100 }
): Node => ({
  id: name,
  position,
  ...size,
  data: { node: { fullyQualifiedName: `db.${name}` } },
});

const edge = (source: string, target: string, isColumnLineage = false) =>
  ({
    id: `${source}->${target}`,
    source,
    target,
    data: { isColumnLineage },
  } as Edge);

const partitionsOf = (nodes: Node[], edges: Edge[]) =>
  Object.fromEntries(getArchitectureLayerPartitions(nodes, edges, matchLayer));

describe('getArchitectureLayerPartitions', () => {
  it('puts a node with a layer in its layer column', () => {
    expect(
      partitionsOf([node('raw_a'), node('stg_a'), node('mart_a')], [])
    ).toEqual({ raw_a: 0, stg_a: 1, mart_a: 2 });
  });

  it('puts a node with no layer in the column of its nearest layered upstream node', () => {
    // raw_a -> tmp_1 -> tmp_2 -> mart_a: both temps follow raw_a.
    expect(
      partitionsOf(
        [node('raw_a'), node('tmp_1'), node('tmp_2'), node('mart_a')],
        [
          edge('raw_a', 'tmp_1'),
          edge('tmp_1', 'tmp_2'),
          edge('tmp_2', 'mart_a'),
        ]
      )
    ).toMatchObject({ tmp_1: 0, tmp_2: 0 });
  });

  it('takes the nearer upstream node, and the lower column at equal distance', () => {
    // stg_a is one hop up from tmp, raw_a two hops; mart_a and stg_b tie.
    const nodes = [
      node('raw_a'),
      node('x'),
      node('stg_a'),
      node('tmp'),
      node('mart_a'),
      node('stg_b'),
      node('tie'),
    ];
    const edges = [
      edge('raw_a', 'x'),
      edge('x', 'tmp'),
      edge('stg_a', 'tmp'),
      edge('mart_a', 'tie'),
      edge('stg_b', 'tie'),
    ];

    expect(partitionsOf(nodes, edges)).toMatchObject({ tmp: 1, tie: 1 });
  });

  it('falls back to the nearest layered downstream node, then the first column', () => {
    expect(
      partitionsOf(
        [node('source'), node('mart_a'), node('alone')],
        [edge('source', 'mart_a')]
      )
    ).toMatchObject({ source: 2, alone: 0 });
  });

  it('ignores column edges and edges to nodes not on the canvas', () => {
    expect(
      partitionsOf(
        [node('mart_a'), node('tmp')],
        [edge('mart_a', 'tmp', true), edge('gone', 'tmp')]
      )
    ).toMatchObject({ tmp: 0 });
  });

  it('stops on a cycle', () => {
    expect(
      partitionsOf(
        [node('stg_a'), node('a'), node('b')],
        [edge('stg_a', 'a'), edge('a', 'b'), edge('b', 'a')]
      )
    ).toEqual({ stg_a: 1, a: 1, b: 1 });
  });
});

describe('getArchitectureLayerBands', () => {
  const nodes = [
    node('raw_a', { x: 0, y: 0 }),
    node('tmp', { x: 0, y: 300 }),
    node('mart_a', { x: 1000, y: 100 }, { width: 400, height: 150 }),
  ];
  const partitions = new Map([
    ['raw_a', 0],
    ['tmp', 0],
    ['mart_a', 2],
  ]);

  it('spans each column over its nodes and the full graph height', () => {
    const bands = getArchitectureLayerBands(
      nodes,
      partitions,
      LAYERS,
      matchLayer
    );
    const top =
      -ARCHITECTURE_LAYER_BAND_PADDING - ARCHITECTURE_LAYER_BAND_HEADER;
    const height =
      400 +
      2 * ARCHITECTURE_LAYER_BAND_PADDING +
      ARCHITECTURE_LAYER_BAND_HEADER;

    expect(bands).toEqual([
      {
        index: 0,
        layer: LAYERS[0],
        x: -ARCHITECTURE_LAYER_BAND_PADDING,
        y: top,
        width: 400 + 2 * ARCHITECTURE_LAYER_BAND_PADDING,
        height,
      },
      {
        index: 2,
        layer: LAYERS[2],
        x: 1000 - ARCHITECTURE_LAYER_BAND_PADDING,
        y: top,
        width: 400 + 2 * ARCHITECTURE_LAYER_BAND_PADDING,
        height,
      },
    ]);
  });

  it('draws no column that holds only nodes without its layer', () => {
    const onlyTemp = new Map([['tmp', 1]]);

    expect(
      getArchitectureLayerBands([nodes[1]], onlyTemp, LAYERS, matchLayer)
    ).toEqual([]);
  });

  it('draws nothing before a grouped layout', () => {
    expect(
      getArchitectureLayerBands(nodes, new Map(), LAYERS, matchLayer)
    ).toEqual([]);
  });
});

describe('getLayerIndexById and hasAssetChangedLayer', () => {
  const TAG_LAYERS: ArchitectureLayer[] = [
    { name: 'bronze', tags: ['Tier.Bronze'] },
    { name: 'gold', tags: ['Tier.Gold'] },
  ];
  const matchByTag = createArchitectureLayerMatcher(TAG_LAYERS);
  const asset = (id: string, tagFQN?: string) => ({
    id,
    fullyQualifiedName: `db.${id}`,
    tags: tagFQN ? [{ tagFQN }] : [],
  });

  it('maps each asset to its layer position, -1 for none', () => {
    const byId = getLayerIndexById(
      [asset('a', 'Tier.Bronze'), asset('b', 'Tier.Gold'), asset('c')],
      matchByTag
    );

    expect([...byId]).toEqual([
      ['a', 0],
      ['b', 1],
      ['c', -1],
    ]);
  });

  it('sees an asset whose edited tags move it to another layer', () => {
    const before = getLayerIndexById([asset('a', 'Tier.Bronze')], matchByTag);
    const after = getLayerIndexById([asset('a', 'Tier.Gold')], matchByTag);

    expect(hasAssetChangedLayer(before, after)).toBe(true);
  });

  it('skips a missing asset, such as the entity of an empty response', () => {
    expect([
      ...getLayerIndexById([undefined, asset('a', 'Tier.Gold')], matchByTag),
    ]).toEqual([['a', 1]]);
  });

  it('ignores assets that were added or removed', () => {
    const before = getLayerIndexById(
      [asset('a', 'Tier.Bronze'), asset('b')],
      matchByTag
    );
    const after = getLayerIndexById(
      [asset('a', 'Tier.Bronze'), asset('c', 'Tier.Gold')],
      matchByTag
    );

    expect(hasAssetChangedLayer(before, after)).toBe(false);
  });
});
