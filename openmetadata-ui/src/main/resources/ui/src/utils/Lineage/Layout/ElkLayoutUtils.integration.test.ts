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
import type { LineageNodeType } from '../../../interface/lineage.interface';
import { createNodes } from '../../EntityLineageNodeUtils';
import { getELKLayoutedElements } from './ElkLayoutUtils';

const table = (fqn: string): LineageNodeType =>
  ({
    id: fqn,
    name: fqn.split('.').pop(),
    fullyQualifiedName: fqn,
    entityType: EntityType.TABLE,
  } as LineageNodeType);

const loadMore = (parent: string): LineageNodeType =>
  ({
    id: `loadmore_${parent}`,
    type: EntityLineageNodeType.LOAD_MORE,
    name: `load_more_${parent}`,
    fullyQualifiedName: `load_more_${parent}`,
    entityType: 'load_more',
  } as LineageNodeType);

const edge = (source: string, target: string): Edge => ({
  id: `${source}->${target}`,
  source,
  target,
});

// A deterministic shuffle, so neither input order matches the drawn one.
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
describe('createNodes + getELKLayoutedElements ordering', () => {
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
      const root = 'svc.db.root';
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

      const lineageNodes = shuffle([
        table(root),
        ...[...marts, ...aggs, ...bases].map(table),
        loadMore(root),
        loadMore(aggParent),
        loadMore(baseParent),
      ]);
      const edges = shuffle([
        ...marts.map((fqn) => edge(root, fqn)),
        edge(root, `loadmore_${root}`),
        ...aggs.map((fqn) => edge(aggParent, fqn)),
        edge(aggParent, `loadmore_${aggParent}`),
        ...bases.map((fqn) => edge(baseParent, fqn)),
        edge(baseParent, `loadmore_${baseParent}`),
      ]);

      const { nodes: layouted } = await getELKLayoutedElements(
        createNodes(lineageNodes, [], root, new Map(), new Map()),
        edges
      );
      const sharedColumn = [
        ...aggs,
        `loadmore_${aggParent}`,
        ...bases,
        `loadmore_${baseParent}`,
      ];

      expect(
        columnOrder(layouted, new Set([...marts, `loadmore_${root}`]))
      ).toEqual([...marts, `loadmore_${root}`]);
      expect(columnOrder(layouted, new Set(sharedColumn))).toEqual(
        sharedColumn
      );
    },
    ELK_LAYOUT_TIMEOUT_MS
  );

  it(
    "keeps each parent's children together when their names interleave with another parent's",
    async () => {
      const root = 'svc.db.root';
      const [first, second] = ['svc.db.parent_a', 'svc.db.parent_b'];
      const firstChildren = [
        'svc.x.orders_1',
        'svc.x.orders_3',
        'svc.x.orders_5',
      ];
      const secondChildren = ['svc.y.orders_2', 'svc.y.orders_4'];
      const lineageNodes = shuffle([
        table(root),
        table(first),
        table(second),
        ...[...firstChildren, ...secondChildren].map(table),
        loadMore(first),
        loadMore(second),
      ]);
      const edges = shuffle([
        edge(root, first),
        edge(root, second),
        ...firstChildren.map((fqn) => edge(first, fqn)),
        edge(first, `loadmore_${first}`),
        ...secondChildren.map((fqn) => edge(second, fqn)),
        edge(second, `loadmore_${second}`),
      ]);

      const { nodes: layouted } = await getELKLayoutedElements(
        createNodes(lineageNodes, [], root, new Map(), new Map()),
        edges
      );
      const column = [
        ...firstChildren,
        `loadmore_${first}`,
        ...secondChildren,
        `loadmore_${second}`,
      ];

      expect(columnOrder(layouted, new Set(column))).toEqual(column);
    },
    ELK_LAYOUT_TIMEOUT_MS
  );

  it(
    "lays out a 2,551-node upstream fan-in in seconds, each parent's children together and by name",
    async () => {
      const pad = (index: number) => String(index).padStart(2, '0');
      const root = 'svc.db.root';
      const parents = Array.from(
        { length: 50 },
        (_, i) => `svc.db.u_${pad(i)}`
      );
      const childrenOf = (parent: string) =>
        Array.from({ length: 50 }, (_, j) => `${parent}_${pad(j)}`);
      const lineageNodes = shuffle([
        table(root),
        ...parents
          .flatMap((parent) => [parent, ...childrenOf(parent)])
          .map(table),
      ]);
      const edges = parents.flatMap((parent) => [
        edge(parent, root),
        ...childrenOf(parent).map((child) => edge(child, parent)),
      ]);

      const startedAt = Date.now();
      const { nodes: layouted } = await getELKLayoutedElements(
        createNodes(lineageNodes, [], root, new Map(), new Map()),
        edges
      );

      expect(Date.now() - startedAt).toBeLessThan(15000);
      expect(columnOrder(layouted, new Set(parents))).toEqual(parents);
      expect(
        columnOrder(layouted, new Set(parents.flatMap(childrenOf)))
      ).toEqual(parents.flatMap(childrenOf));
    },
    ELK_LAYOUT_TIMEOUT_MS
  );

  // Warehouse and BI lineage is mostly nodes with several parents, which costs
  // ELK far more than a fan-in: the PREFER_NODES model order took about 11 s on
  // this graph and still broke the parents' order, which the last check catches.
  it(
    'lays out 631 nodes with 1-3 parents each in seconds, each column ordered by its parents',
    async () => {
      const pad = (index: number) => String(index).padStart(3, '0');
      const root = 'svc.db.root';
      const column = (depth: number, size: number) =>
        Array.from({ length: size }, (_, i) => `svc.db.d${depth}_${pad(i)}`);
      const columns = [column(1, 30), column(2, 150), column(3, 450)];
      const parentsOf = new Map<string, string[]>(
        columns[0].map((id) => [id, [root]])
      );
      columns.slice(1).forEach((ids, depth) => {
        const previous = columns[depth];
        ids.forEach((id, j) =>
          parentsOf.set(id, [
            ...new Set(
              [j * 7, j * 13 + 3, j * 31 + 11]
                .slice(0, 1 + (j % 3))
                .map((k) => previous[k % previous.length])
            ),
          ])
        );
      });
      const edges = [...parentsOf].flatMap(([child, parents]) =>
        parents.map((parent) => edge(parent, child))
      );

      const startedAt = Date.now();
      const { nodes: layouted } = await getELKLayoutedElements(
        createNodes(
          shuffle([root, ...columns.flat()].map(table)),
          [],
          root,
          new Map(),
          new Map()
        ),
        edges
      );

      expect(Date.now() - startedAt).toBeLessThan(15000);

      // Each column follows the mean drawn position of its nodes' parents.
      columns.slice(1).forEach((ids, depth) => {
        const parentIndex = new Map(
          columnOrder(layouted, new Set(columns[depth])).map((id, i) => [id, i])
        );
        const meanParentIndex = columnOrder(layouted, new Set(ids)).map(
          (id) => {
            const parents = parentsOf.get(id) ?? [];

            return (
              parents.reduce((sum, p) => sum + (parentIndex.get(p) ?? 0), 0) /
              parents.length
            );
          }
        );

        expect(meanParentIndex).toEqual(
          [...meanParentIndex].sort((a, b) => a - b)
        );
      });
    },
    ELK_LAYOUT_TIMEOUT_MS
  );
});
