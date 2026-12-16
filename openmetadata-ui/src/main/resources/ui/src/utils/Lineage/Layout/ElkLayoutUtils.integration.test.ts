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
import { EntityLineageNodeType, EntityType } from '../../../enums/entity.enum';
import { getELKLayoutedElements } from './ElkLayoutUtils';

const tableNode = (
  fqn: string,
  isRootNode = false,
  fqnHash?: string
): Node => ({
  id: fqn,
  type: EntityLineageNodeType.DEFAULT,
  position: { x: 0, y: 0 },
  data: {
    isRootNode,
    node: {
      id: fqn,
      name: fqn.split('.').pop(),
      fullyQualifiedName: fqn,
      fqnHash,
      entityType: EntityType.TABLE,
    },
  },
});

const loadMoreNode = (parent: string): Node => ({
  id: `loadmore_${parent}`,
  type: EntityLineageNodeType.LOAD_MORE,
  position: { x: 0, y: 0 },
  data: {
    node: {
      id: `loadmore_${parent}`,
      name: `load_more_${parent}`,
      fullyQualifiedName: `load_more_${parent}`,
      entityType: 'load_more',
    },
  },
});

const edge = (source: string, target: string): Edge => ({
  id: `${source}->${target}`,
  source,
  target,
});

// A deterministic shuffle, so the order ELK sees is not the expected one.
const shuffle = <T>(items: T[]) =>
  items
    .map((item, index) => ({ item, key: (index * 7919) % items.length }))
    .sort((a, b) => a.key - b.key)
    .map(({ item }) => item);

const columnOrder = (nodes: Node[], memberIds: Set<string>) =>
  nodes
    .filter((node) => memberIds.has(node.id))
    .sort((a, b) => a.position.y - b.position.y)
    .map((node) => node.id);

// Real elkjs lays out ~70 nodes; shared CI runners exceed the 5 s default.
const ELK_LAYOUT_TIMEOUT_MS = 30000;

// #40431: ELK reordered each column freely, so a parent's "Load more" landed
// anywhere among its children and the children were in no particular order.
describe('getELKLayoutedElements ordering', () => {
  beforeAll(() => {
    jest.useRealTimers();
  });

  afterAll(() => {
    jest.useFakeTimers();
  });

  it(
    'draws the children of each parent by name with its "Load more" last in the group',
    async () => {
      const pad = (index: number) => String(index).padStart(2, '0');
      const marts = Array.from(
        { length: 20 },
        (_, i) => `svc.db.mart_${pad(i)}`
      );
      const aggs = Array.from({ length: 20 }, (_, i) => `svc.db.agg_${pad(i)}`);
      const bases = Array.from(
        { length: 5 },
        (_, i) => `svc.db.base_${pad(i)}`
      );
      const aggParent = marts[3];
      const baseParent = marts[12];

      const nodes = [
        tableNode('svc.db.root', true),
        ...[...marts, ...aggs, ...bases].map((fqn) => tableNode(fqn)),
        loadMoreNode('svc.db.root'),
        loadMoreNode(aggParent),
        loadMoreNode(baseParent),
      ];
      const edges = [
        ...marts.map((fqn) => edge('svc.db.root', fqn)),
        edge('svc.db.root', 'loadmore_svc.db.root'),
        ...aggs.map((fqn) => edge(aggParent, fqn)),
        edge(aggParent, `loadmore_${aggParent}`),
        ...bases.map((fqn) => edge(baseParent, fqn)),
        edge(baseParent, `loadmore_${baseParent}`),
      ];

      const { nodes: layouted } = await getELKLayoutedElements(
        shuffle(nodes),
        shuffle(edges)
      );

      expect(
        columnOrder(layouted, new Set([...marts, 'loadmore_svc.db.root']))
      ).toEqual([...marts, 'loadmore_svc.db.root']);
      expect(
        columnOrder(
          layouted,
          new Set([
            ...aggs,
            ...bases,
            `loadmore_${aggParent}`,
            `loadmore_${baseParent}`,
          ])
        )
      ).toEqual([
        ...aggs,
        `loadmore_${aggParent}`,
        ...bases,
        `loadmore_${baseParent}`,
      ]);
    },
    ELK_LAYOUT_TIMEOUT_MS
  );

  it(
    'orders children the way the server pages them: code points, then fqnHash',
    async () => {
      const root = 'svc.db.root';
      // Same-named siblings follow fqnHash, not FQN order; "zeta" comes before
      // "émile" in code-point order, as the server's keyword sort has it.
      const children = [
        tableNode('svc.raw.orders', false, 'b1'),
        tableNode('svc.staging.orders', false, 'a1'),
        tableNode('svc.db.émile'),
        tableNode('svc.db.zeta'),
      ];
      const nodes = [tableNode(root, true), ...children, loadMoreNode(root)];
      const edges = [...children, loadMoreNode(root)].map((child) =>
        edge(root, child.id)
      );

      const { nodes: layouted } = await getELKLayoutedElements(
        shuffle(nodes),
        edges
      );

      expect(
        columnOrder(layouted, new Set(nodes.slice(1).map((node) => node.id)))
      ).toEqual([
        'svc.staging.orders',
        'svc.raw.orders',
        'svc.db.zeta',
        'svc.db.émile',
        `loadmore_${root}`,
      ]);
    },
    ELK_LAYOUT_TIMEOUT_MS
  );

  it(
    'lays out a 2,551-node fan-in within seconds',
    async () => {
      const nodes = [tableNode('svc.db.root', true)];
      const edges: Edge[] = [];
      for (let i = 0; i < 50; i++) {
        const first = `svc.db.u${i}`;
        nodes.push(tableNode(first));
        edges.push(edge(first, 'svc.db.root'));
        for (let j = 0; j < 50; j++) {
          const second = `${first}_${j}`;
          nodes.push(tableNode(second));
          edges.push(edge(second, first));
        }
      }

      const { nodes: layouted } = await getELKLayoutedElements(nodes, edges);

      expect(layouted).toHaveLength(nodes.length);
    },
    ELK_LAYOUT_TIMEOUT_MS
  );
});
