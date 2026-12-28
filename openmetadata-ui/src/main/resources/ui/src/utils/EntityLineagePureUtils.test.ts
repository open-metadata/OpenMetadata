/*
 *  Copyright 2024 Collate.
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
import type { EdgeData } from '../components/Entity/EntityLineage/EntityLineage.interface';
import { EntityLineageNodeType, EntityType } from '../enums/entity.enum';
import type { AddLineage } from '../generated/api/lineage/addLineage';
import type {
  EdgeDetails,
  LineageData,
  NodeData,
} from '../interface/lineage.interface';
import { queryClient } from '../queryClient';
import { addLineage, deleteLineageEdge } from '../rest/miscAPI';
import {
  addLineageHandler,
  parseLineageData,
  removeLineageHandler,
  withoutLineageEdges,
} from './EntityLineagePureUtils';

jest.mock('../rest/miscAPI', () => ({
  addLineage: jest.fn(),
  deleteLineageEdge: jest.fn(),
}));

jest.mock('./ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

jest.mock('./i18next/LocalUtil', () => ({
  t: (key: string, options?: { count?: number }) =>
    options?.count === undefined ? key : `${key}:${options.count}`,
}));

const ROOT = 'svc.db.schema.root';

const tableNode = (
  fqn: string,
  nodeDepth: number,
  paging: NodeData['paging'] = {}
): NodeData => ({
  entity: {
    id: `id-${fqn}`,
    type: EntityType.TABLE,
    name: fqn,
    fullyQualifiedName: fqn,
    entityType: EntityType.TABLE,
    columns: [],
  } as NodeData['entity'],
  paging,
  nodeDepth,
});

const lineageEdge = (
  from: string,
  to: string,
  extra: Partial<EdgeDetails> = {}
): EdgeDetails => ({
  fromEntity: {
    id: `id-${from}`,
    type: EntityType.TABLE,
    fullyQualifiedName: from,
  },
  toEntity: { id: `id-${to}`, type: EntityType.TABLE, fullyQualifiedName: to },
  ...extra,
});

const lineage = (
  nodes: NodeData[],
  downstream: EdgeDetails[] = [],
  upstream: EdgeDetails[] = []
): LineageData => ({
  nodes: Object.fromEntries(
    nodes.map((node, index) => [
      `${node.entity.fullyQualifiedName}-${index}`,
      node,
    ])
  ),
  downstreamEdges: Object.fromEntries(
    downstream.map((e, index) => [`down-${index}`, e])
  ),
  upstreamEdges: Object.fromEntries(
    upstream.map((e, index) => [`up-${index}`, e])
  ),
});

describe('parseLineageData', () => {
  it('keeps one copy of deep-equal nodes and every node that differs', () => {
    const root = tableNode(ROOT, 0);
    const renamed = tableNode(ROOT, 0);
    renamed.entity = { ...renamed.entity, displayName: 'renamed' };

    const { nodes } = parseLineageData(
      lineage([root, tableNode(ROOT, 0), renamed, tableNode('svc.a', 1)]),
      ROOT,
      ROOT
    );

    expect(nodes.map((node) => node.displayName)).toEqual([
      undefined,
      'renamed',
      undefined,
    ]);
    expect(nodes.map((node) => node.fullyQualifiedName)).toEqual([
      ROOT,
      ROOT,
      'svc.a',
    ]);
  });

  it('routes an edge through its pipeline node only when that node was returned', () => {
    const pipeline = {
      id: 'id-svc.pipeline',
      type: EntityType.PIPELINE,
      fullyQualifiedName: 'svc.pipeline',
    };
    const pipelineNode: NodeData = {
      entity: {
        ...pipeline,
        name: 'pipeline',
        entityType: EntityType.PIPELINE,
      } as NodeData['entity'],
      paging: {},
      nodeDepth: 1,
    };

    const { edges } = parseLineageData(
      lineage(
        [tableNode(ROOT, 0), tableNode('svc.a', 1), pipelineNode],
        [
          lineageEdge(ROOT, 'svc.a', { pipeline }),
          lineageEdge(ROOT, 'svc.b', {
            pipeline: { ...pipeline, fullyQualifiedName: 'svc.missing' },
          }),
        ]
      ),
      ROOT,
      ROOT
    );

    expect(
      edges.map(
        (e) =>
          `${e.fromEntity.fullyQualifiedName}->${e.toEntity.fullyQualifiedName}`
      )
    ).toEqual([
      `${ROOT}->svc.pipeline`,
      'svc.pipeline->svc.a',
      `${ROOT}->svc.b`,
    ]);
  });

  it('does not count an edge a search revealed as a loaded child', () => {
    const { nodes } = parseLineageData(
      lineage(
        [
          tableNode(ROOT, 0, { entityDownstreamCount: 3 }),
          tableNode('svc.a', 1),
          tableNode('svc.far', 1),
        ],
        [
          lineageEdge(ROOT, 'svc.a'),
          lineageEdge(ROOT, 'svc.far', { revealed: true }),
        ]
      ),
      ROOT,
      ROOT
    );

    const loadMore = nodes.find(
      (node) => node.type === EntityLineageNodeType.LOAD_MORE
    );

    expect(loadMore?.pagination_data).toEqual({
      index: 1,
      parentId: `id-${ROOT}`,
      childrenLength: 2,
    });
  });

  it('draws a cross edge once both its ends are loaded, without counting it as a child', () => {
    // a has one child not loaded yet; a -> b is a cross edge, which must not
    // stand in for that child and hide a's Load more.
    const { nodes, edges } = parseLineageData(
      {
        ...lineage(
          [
            tableNode(ROOT, 0, { entityDownstreamCount: 2 }),
            tableNode('svc.a', 1, { entityDownstreamCount: 1 }),
            tableNode('svc.b', 1),
          ],
          [lineageEdge(ROOT, 'svc.a'), lineageEdge(ROOT, 'svc.b')]
        ),
        crossEdges: {
          ab: lineageEdge('svc.a', 'svc.b'),
          fromOtherPage: lineageEdge('svc.notLoaded', 'svc.b'),
        },
      },
      ROOT,
      ROOT
    );

    expect(
      edges
        .filter((e) => e.toEntity.fullyQualifiedName === 'svc.b')
        .map((e) => e.fromEntity.fullyQualifiedName)
    ).toEqual([ROOT, 'svc.a']);
    expect(
      nodes
        .filter((node) => node.type === EntityLineageNodeType.LOAD_MORE)
        .map((node) => node.pagination_data)
    ).toEqual([{ index: 0, parentId: 'id-svc.a', childrenLength: 1 }]);
  });

  it('adds a load-more node for each side that has fewer edges than its paging count', () => {
    const { nodes, edges } = parseLineageData(
      lineage(
        [
          tableNode(ROOT, 0, {
            entityDownstreamCount: 3,
            entityUpstreamCount: 1,
          }),
          tableNode('svc.a', 1, { entityDownstreamCount: 1 }),
          tableNode('svc.u', -1),
        ],
        [lineageEdge(ROOT, 'svc.a'), lineageEdge('svc.a', 'svc.b')],
        [lineageEdge('svc.u', ROOT)]
      ),
      ROOT,
      ROOT
    );

    const loadMoreNodes = nodes.filter(
      (node) => node.type === EntityLineageNodeType.LOAD_MORE
    );

    expect(loadMoreNodes).toHaveLength(1);
    expect(loadMoreNodes[0].pagination_data).toEqual({
      index: 1,
      parentId: `id-${ROOT}`,
      childrenLength: 2,
    });
    expect(loadMoreNodes[0].displayName).toBe('label.load-more-count:2');
    expect(
      edges.some(
        (e) =>
          e.fromEntity.id === `id-${ROOT}` &&
          e.toEntity.id === loadMoreNodes[0].id
      )
    ).toBe(true);
  });

  describe('at the size a busy table returns', () => {
    beforeAll(() => {
      jest.useRealTimers();
    });

    afterAll(() => {
      jest.useFakeTimers();
    });

    // Upstream depth 2 with 50 nodes per layer returns 50 + 2,500 nodes, and
    // the last layer's own upstream edges point at nodes never fetched. The
    // quadratic parse took ~30 s on this input; the budget leaves wide margin
    // for slow CI machines while still failing on any quadratic regression.
    it('parses 2,551 nodes and 52,550 edges within a couple of seconds', () => {
      const nodes = [tableNode(ROOT, 0, { entityUpstreamCount: 50 })];
      const upstream: EdgeDetails[] = [];
      for (let i = 0; i < 50; i++) {
        const first = `svc.u${i}`;
        nodes.push(tableNode(first, -1, { entityUpstreamCount: 50 }));
        upstream.push(lineageEdge(first, ROOT));
        for (let j = 0; j < 50; j++) {
          const second = `svc.u${i}.u${j}`;
          nodes.push(tableNode(second, -2, { entityUpstreamCount: 20 }));
          upstream.push(lineageEdge(second, first));
          for (let k = 0; k < 20; k++) {
            upstream.push(
              lineageEdge(`svc.unfetched.u${i}.u${j}.u${k}`, second)
            );
          }
        }
      }

      const started = performance.now();
      const result = parseLineageData(lineage(nodes, [], upstream), ROOT, ROOT);
      const elapsedMs = performance.now() - started;

      expect(result.nodes).toHaveLength(2551);
      expect(result.edges).toHaveLength(52550);
      expect(result.entity.fullyQualifiedName).toBe(ROOT);
      expect(elapsedMs).toBeLessThan(3000);
    });
  });
});

const edge = (from: string, to: string) =>
  ({
    fromEntity: { id: from, type: 'table' },
    toEntity: { id: to, type: 'table' },
  } as EdgeDetails);

describe('withoutLineageEdges', () => {
  it('drops every removed edge of a node with upstream and downstream links', () => {
    const edges = [edge('a', 'x'), edge('x', 'b'), edge('a', 'b')];

    expect(
      withoutLineageEdges(edges, [
        { fromId: 'a', toId: 'x' },
        { fromId: 'x', toId: 'b' },
      ])
    ).toEqual([edge('a', 'b')]);
  });

  it('keeps the list unchanged when nothing is removed', () => {
    const edges = [edge('a', 'x')];

    expect(withoutLineageEdges(edges, [])).toEqual(edges);
  });
});

describe('lineage writes and the lineage cache', () => {
  const cachedGraphKey = ['lineage', 'graph', { fqn: ROOT }];
  const isCachedGraphInvalidated = () =>
    queryClient.getQueryState(cachedGraphKey)?.isInvalidated;
  const edgeData: EdgeData = {
    fromEntity: 'table',
    fromId: 'id-a',
    toEntity: 'table',
    toId: 'id-b',
  };
  const newEdge = {
    edge: {
      fromEntity: { id: 'id-a', type: 'table' },
      toEntity: { id: 'id-b', type: 'table' },
    },
  } as AddLineage;

  beforeEach(() => {
    queryClient.setQueryData(cachedGraphKey, { nodes: {} });
  });

  it('invalidates cached lineage after an edge is added', async () => {
    (addLineage as jest.Mock).mockResolvedValueOnce({});

    await addLineageHandler(newEdge);

    expect(isCachedGraphInvalidated()).toBe(true);
  });

  it('invalidates cached lineage after an edge is removed', async () => {
    (deleteLineageEdge as jest.Mock).mockResolvedValueOnce({});

    await removeLineageHandler(edgeData);

    expect(isCachedGraphInvalidated()).toBe(true);
  });

  it('keeps cached lineage when the write fails', async () => {
    (addLineage as jest.Mock).mockRejectedValueOnce(new Error('denied'));
    (deleteLineageEdge as jest.Mock).mockRejectedValueOnce(new Error('denied'));

    await expect(addLineageHandler(newEdge)).rejects.toThrow('denied');
    await expect(removeLineageHandler(edgeData)).rejects.toThrow('denied');

    expect(isCachedGraphInvalidated()).toBe(false);
  });
});
