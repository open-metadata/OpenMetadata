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
import type { ElkExtendedEdge, ElkNode } from 'elkjs/lib/elk.bundled.js';
import ELKLayout from './ELKUtil';

const NODE_WIDTH = 400;
const MAPPED_COLUMNS = 50;

// The column layer hands ELK one edge per mapped column. Routing every one of
// them separately stretched the gap between layers to thousands of pixels and,
// at 151 tables, exhausted the browser heap (#34904).
// jsdom has no Web Worker, so the first layout loads and transforms elkjs's
// 1.6 MB in-thread worker; shared CI runners exceed the 5 s default.
const ELK_LAYOUT_TIMEOUT_MS = 30000;

describe('ELKLayout with column-level edges', () => {
  beforeAll(() => {
    jest.useRealTimers();
  });

  afterAll(() => {
    jest.useFakeTimers();
  });

  it(
    'keeps the gap between layers of one edge per table pair however many columns two tables share',
    async () => {
      const layOut = async (mappedColumns: number) => {
        const nodes: ElkNode[] = [
          { id: 'root', width: NODE_WIDTH, height: 500 },
        ];
        const edges: ElkExtendedEdge[] = [];
        for (let i = 0; i < 10; i++) {
          nodes.push(
            { id: `upstream${i}`, width: NODE_WIDTH, height: 500 },
            { id: `downstream${i}`, width: NODE_WIDTH, height: 500 }
          );
          for (let column = 0; column < mappedColumns; column++) {
            edges.push(
              {
                id: `upstream${i}.c${column}->root.c${column}`,
                sources: [`upstream${i}`],
                targets: ['root'],
              },
              {
                id: `root.c${column}->downstream${i}.c${column}`,
                sources: ['root'],
                targets: [`downstream${i}`],
              }
            );
          }
        }
        const graph = await ELKLayout.layoutGraph(nodes, edges);
        const x = new Map(
          (graph.children ?? []).map((node) => [node.id, node.x ?? 0])
        );

        return {
          laidOut: graph.children?.length,
          upstreamGap: (x.get('root') ?? 0) - (x.get('upstream0') ?? 0),
          downstreamGap: (x.get('downstream0') ?? 0) - (x.get('root') ?? 0),
        };
      };

      const oneEdgePerPair = await layOut(1);
      const manyColumns = await layOut(MAPPED_COLUMNS);

      expect(manyColumns).toEqual(oneEdgePerPair);
      expect(manyColumns.upstreamGap).toBeGreaterThanOrEqual(
        NODE_WIDTH +
          Number(
            ELKLayout.layoutOptions['elk.layered.spacing.nodeNodeBetweenLayers']
          )
      );
    },
    ELK_LAYOUT_TIMEOUT_MS
  );
});
