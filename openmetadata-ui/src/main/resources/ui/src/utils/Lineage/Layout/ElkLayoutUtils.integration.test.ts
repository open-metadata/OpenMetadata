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
import { LineageDirection } from '../../../generated/api/lineage/lineageDirection';
import { getELKLayoutedElements } from './ElkLayoutUtils';

const tableNode = (fqn: string, isRootNode = false): Node => ({
  id: fqn,
  type: EntityLineageNodeType.DEFAULT,
  position: { x: 0, y: 0 },
  data: {
    isRootNode,
    node: {
      id: fqn,
      name: fqn.split('.').pop(),
      fullyQualifiedName: fqn,
      entityType: EntityType.TABLE,
    },
  },
});

const loadMoreNode = (
  parent: string,
  direction = LineageDirection.Downstream
): Node => ({
  id: `loadmore_${parent}`,
  type: EntityLineageNodeType.LOAD_MORE,
  position: { x: 0, y: 0 },
  data: {
    node: {
      id: `loadmore_${parent}`,
      name: `load_more_${parent}`,
      fullyQualifiedName: `load_more_${parent}`,
      entityType: 'load_more',
      pagination_data: { parentId: parent },
      direction,
    },
  },
});

const edge = (source: string, target: string): Edge => ({
  id: `${source}->${target}`,
  source,
  target,
});

// A deterministic shuffle of the edges, which must not change the drawn order.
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
// anywhere among its children.
describe('getELKLayoutedElements "Load more" placement', () => {
  beforeAll(() => {
    jest.useRealTimers();
  });

  afterAll(() => {
    jest.useFakeTimers();
  });

  it(
    'keeps the input order of each parent\'s children and puts its "Load more" right below them',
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

      // "Load more" first in the input: where it is drawn must not depend on it.
      const nodes = [
        loadMoreNode('svc.db.root'),
        loadMoreNode(aggParent),
        loadMoreNode(baseParent),
        tableNode('svc.db.root', true),
        ...[...marts, ...aggs, ...bases].map((fqn) => tableNode(fqn)),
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
        nodes,
        shuffle(edges)
      );
      const sharedColumn = [
        ...aggs,
        `loadmore_${aggParent}`,
        ...bases,
        `loadmore_${baseParent}`,
      ];

      expect(
        columnOrder(layouted, new Set([...marts, 'loadmore_svc.db.root']))
      ).toEqual([...marts, 'loadmore_svc.db.root']);
      expect(columnOrder(layouted, new Set(sharedColumn))).toEqual(
        sharedColumn
      );

      const byId = new Map(layouted.map((node) => [node.id, node]));
      const column = sharedColumn.map((id) => byId.get(id) as Node);
      column.slice(1).forEach((node, index) => {
        const above = column[index];

        expect(node.position.x).toBe(above.position.x);
        expect(node.position.y).toBeGreaterThanOrEqual(
          above.position.y + (above.height ?? 0)
        );
      });
    },
    ELK_LAYOUT_TIMEOUT_MS
  );

  it(
    'puts a "Load more" one layer beside its parent when none of its children are drawn',
    async () => {
      const root = 'svc.db.root';
      const nodes = [
        tableNode(root, true),
        tableNode('svc.db.up'),
        loadMoreNode(root),
        loadMoreNode('svc.db.up', LineageDirection.Upstream),
      ];
      const edges = [
        edge('svc.db.up', root),
        edge(root, `loadmore_${root}`),
        edge('loadmore_svc.db.up', 'svc.db.up'),
      ];

      const { nodes: layouted } = await getELKLayoutedElements(nodes, edges);
      const byId = new Map(layouted.map((node) => [node.id, node.position]));
      const rootPosition = byId.get(root);
      const upPosition = byId.get('svc.db.up');

      expect(byId.get(`loadmore_${root}`)).toEqual({
        x:
          (rootPosition?.x ?? 0) +
          (rootPosition?.x ?? 0) -
          (upPosition?.x ?? 0),
        y: rootPosition?.y,
      });
      expect(byId.get('loadmore_svc.db.up')).toEqual({
        x:
          (upPosition?.x ?? 0) -
          ((rootPosition?.x ?? 0) - (upPosition?.x ?? 0)),
        y: upPosition?.y,
      });
    },
    ELK_LAYOUT_TIMEOUT_MS
  );

  it(
    'puts a childless "Load more" in the real next column when ELK widens the layer gap, clear of the nodes there',
    async () => {
      const root = 'svc.db.root';
      const sources = Array.from({ length: 8 }, (_, i) => `svc.db.s${i}`);
      const targets = Array.from({ length: 8 }, (_, i) => `svc.db.t${i}`);
      // Many crossing edges between the root's layer and the next make ELK
      // widen that gap beyond NODE_WIDTH + 280.
      const crossing = sources.flatMap((source, i) =>
        targets
          .filter((_, j) => (i + j) % 3 === 0)
          .map((target) => edge(source, target))
      );
      const nodes = [
        tableNode('svc.db.up'),
        tableNode(root, true),
        ...[...sources, ...targets].map((fqn) => tableNode(fqn)),
        loadMoreNode(root),
      ];
      const edges = [
        edge('svc.db.up', root),
        ...sources.map((source) => edge('svc.db.up', source)),
        ...crossing,
        edge(root, `loadmore_${root}`),
      ];

      const { nodes: layouted } = await getELKLayoutedElements(nodes, edges);
      const byId = new Map(layouted.map((node) => [node.id, node]));
      const loadMore = byId.get(`loadmore_${root}`) as Node;
      const column = [
        loadMore,
        ...targets.map((id) => byId.get(id) as Node),
      ].sort((a, b) => a.position.y - b.position.y);

      column.forEach((node) => {
        expect(node.position.x).toBe(loadMore.position.x);
      });
      column.slice(1).forEach((node, index) => {
        const above = column[index];

        expect(node.position.y).toBeGreaterThanOrEqual(
          above.position.y + (above.height ?? 0)
        );
      });
    },
    ELK_LAYOUT_TIMEOUT_MS
  );
});
