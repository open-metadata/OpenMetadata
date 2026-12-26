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
import { LineageLayer } from '../../../generated/settings/settings';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { useLineageStore } from '../../../hooks/useLineageStore';
import type { LineageNodeType } from '../../../interface/lineage.interface';
import { createNodes } from '../../EntityLineageNodeUtils';
import {
  clearLayoutCache,
  getELKLayoutedElements,
  MAX_LINKS_IN_ONE_PASS,
  positionNodesUsingElk,
} from './ElkLayoutUtils';
import ELKLayout from './ELKUtil/ELKUtil';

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

/** 631 nodes in columns of 30, 150 and 450, each with 1-3 parents. */
const buildMultiParentGraph = ({ upstream = false } = {}) => {
  const pad = (index: number) => String(index).padStart(3, '0');
  const root = 'svc.db.root';
  const prefix = upstream ? 'u' : 'd';
  const column = (depth: number, size: number) =>
    Array.from(
      { length: size },
      (_, i) => `svc.db.${prefix}${depth}_${pad(i)}`
    );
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
    parents.map((parent) =>
      upstream ? edge(child, parent) : edge(parent, child)
    )
  );

  return { root, columns, parentsOf, edges };
};

beforeEach(() => {
  clearLayoutCache();
});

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

      // ELK's polyline router put the root 8,800 px right of its parents.
      const columnXs = [
        ...new Set(layouted.map((node) => node.position.x)),
      ].sort((a, b) => a - b);

      expect(columnXs).toEqual([0, 1, 2].map((i) => columnXs[0] + i * 680));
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
      const { root, columns, parentsOf, edges } = buildMultiParentGraph();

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

describe('getELKLayoutedElements on a redraw and on a large graph', () => {
  beforeAll(() => {
    jest.useRealTimers();
  });

  afterAll(() => {
    jest.useFakeTimers();
  });

  afterEach(() => {
    jest.restoreAllMocks();
  });

  it(
    'reuses the layout of a graph drawn again unchanged, and lays out a changed one',
    async () => {
      const layoutGraph = jest.spyOn(ELKLayout, 'layoutLatestGraph');
      const root = 'svc.db.root';
      const children = ['svc.db.a', 'svc.db.b', 'svc.db.c'];
      const nodes = [
        tableNode(root, true),
        ...children.map((c) => tableNode(c)),
      ];
      const edges = children.map((child) => edge(root, child));

      const first = await getELKLayoutedElements(nodes, edges);
      const again = await getELKLayoutedElements(nodes, edges);

      expect(layoutGraph).toHaveBeenCalledTimes(1);
      expect(again.nodes.map((node) => node.position)).toEqual(
        first.nodes.map((node) => node.position)
      );

      await getELKLayoutedElements(
        [...nodes, tableNode('svc.db.d')],
        [...edges, edge(root, 'svc.db.d')]
      );

      expect(layoutGraph).toHaveBeenCalledTimes(2);
    },
    ELK_LAYOUT_TIMEOUT_MS
  );

  it(
    'draws the layers nearest the root first when the graph has more links than one pass takes',
    async () => {
      const { root, columns, edges } = buildMultiParentGraph();
      const nodes = createNodes(
        shuffle([root, ...columns.flat()].map(table)),
        [],
        root,
        new Map(),
        new Map()
      );
      const previews: { nodes: Node[]; edges: Edge[] }[] = [];

      expect(new Set(edges.map((e) => e.id)).size).toBeGreaterThan(
        MAX_LINKS_IN_ONE_PASS
      );

      const { nodes: layouted } = await getELKLayoutedElements(
        nodes,
        edges,
        new Map(),
        (preview) => previews.push(preview)
      );

      expect(previews).toHaveLength(1);

      const [preview] = previews;
      const shown = new Set(
        preview.nodes.filter((node) => !node.hidden).map((node) => node.id)
      );
      const outerColumn = new Set(columns[2]);

      // The first two columns' 330 links fit in one pass; the third's do not.
      expect(shown).toEqual(new Set([root, ...columns[0], ...columns[1]]));
      expect(
        preview.edges
          .filter((e) => !e.hidden)
          .some((e) => outerColumn.has(e.source))
      ).toBe(false);

      // The full layout keeps the order the preview drew.
      [columns[0], columns[1]].forEach((ids) =>
        expect(columnOrder(layouted, new Set(ids))).toEqual(
          columnOrder(preview.nodes, new Set(ids))
        )
      );

      expect(layouted.every((node) => !node.hidden)).toBe(true);
    },
    ELK_LAYOUT_TIMEOUT_MS
  );

  it(
    'rejects a layout still running when a newer one starts, and the newer one draws',
    async () => {
      const errorLog = jest
        .spyOn(console, 'error')
        .mockImplementation(() => undefined);
      const root = 'svc.db.root';
      const older = getELKLayoutedElements(
        [tableNode(root, true), tableNode('svc.db.old')],
        [edge(root, 'svc.db.old')]
      );
      const newer = getELKLayoutedElements(
        [tableNode(root, true), tableNode('svc.db.new')],
        [edge(root, 'svc.db.new')]
      );

      await expect(older).rejects.toMatchObject({
        name: 'LayoutCancelledError',
      });
      expect((await newer).nodes.map((node) => node.id)).toEqual([
        root,
        'svc.db.new',
      ]);
      // Being replaced is not a layout error.
      expect(errorLog).not.toHaveBeenCalled();
    },
    ELK_LAYOUT_TIMEOUT_MS
  );

  it(
    'answers no layout to the Lineage tab for a layout a newer one replaced',
    async () => {
      const root = 'svc.db.root';
      const older = positionNodesUsingElk(
        [tableNode(root, true), tableNode('svc.db.old')],
        [edge(root, 'svc.db.old')],
        new Map()
      );
      const newer = positionNodesUsingElk(
        [tableNode(root, true), tableNode('svc.db.new')],
        [edge(root, 'svc.db.new')],
        new Map()
      );

      await expect(older).resolves.toBeUndefined();
      await expect(newer).resolves.toMatchObject({
        nodes: [{ id: root }, { id: 'svc.db.new' }],
      });
    },
    ELK_LAYOUT_TIMEOUT_MS
  );

  it(
    'draws the nearest layers on both sides of the root first',
    async () => {
      const downstream = buildMultiParentGraph();
      const upstream = buildMultiParentGraph({ upstream: true });
      const { root } = downstream;
      const nodes = createNodes(
        shuffle(
          [root, ...downstream.columns.flat(), ...upstream.columns.flat()].map(
            table
          )
        ),
        [],
        root,
        new Map(),
        new Map()
      );
      const previews: { nodes: Node[]; edges: Edge[] }[] = [];

      await getELKLayoutedElements(
        nodes,
        [...downstream.edges, ...upstream.edges],
        new Map(),
        (preview) => previews.push(preview)
      );

      expect(previews).toHaveLength(1);

      const shown = previews[0].nodes.filter((node) => !node.hidden);
      const xOf = (id: string) =>
        shown.find((node) => node.id === id)?.position.x ?? Number.NaN;

      expect(new Set(shown.map((node) => node.id))).toEqual(
        new Set([
          root,
          ...downstream.columns[0],
          ...downstream.columns[1],
          ...upstream.columns[0],
          ...upstream.columns[1],
        ])
      );
      expect(xOf(upstream.columns[0][0])).toBeLessThan(xOf(root));
      expect(xOf(downstream.columns[0][0])).toBeGreaterThan(xOf(root));
    },
    ELK_LAYOUT_TIMEOUT_MS
  );

  it(
    'lays out a graph within one pass without a preview',
    async () => {
      const onPreview = jest.fn();
      const root = 'svc.db.root';

      await getELKLayoutedElements(
        [tableNode(root, true), tableNode('svc.db.a')],
        [edge(root, 'svc.db.a')],
        new Map(),
        onPreview
      );

      expect(onPreview).not.toHaveBeenCalled();
    },
    ELK_LAYOUT_TIMEOUT_MS
  );
});

// #40236 part 2: "Group by layer" gives each architecture layer its own column.
describe('getELKLayoutedElements grouped by architecture layer', () => {
  const layers = [
    { name: 'bronze', fqnPatterns: ['*.raw_*'] },
    { name: 'silver', fqnPatterns: ['*.stg_*'] },
    { name: 'gold', fqnPatterns: ['*.mart_*'] },
  ];
  // gold -> silver goes backwards: by depth alone silver is drawn right of gold.
  const nodes = [
    tableNode('svc.db.raw_orders', true),
    tableNode('svc.db.mart_orders'),
    tableNode('svc.db.stg_orders'),
  ];
  const edges = [
    edge('svc.db.raw_orders', 'svc.db.mart_orders'),
    edge('svc.db.mart_orders', 'svc.db.stg_orders'),
  ];
  const xOf = (laidOut: Node[], id: string) =>
    laidOut.find((node) => node.id === id)?.position.x ?? Number.NaN;

  const originalPreferences = useApplicationStore.getState().appPreferences;

  beforeAll(() => {
    jest.useRealTimers();
    useApplicationStore.setState({
      appPreferences: {
        ...useApplicationStore.getState().appPreferences,
        lineageConfig: { architectureLayers: layers },
      },
    } as never);
  });

  afterAll(() => {
    jest.useFakeTimers();
    useLineageStore.getState().reset();
    useApplicationStore.setState({ appPreferences: originalPreferences });
  });

  it(
    'keeps the depth layout while the toggle is off',
    async () => {
      useLineageStore.setState({
        activeLayer: [LineageLayer.ArchitectureLayer],
        isGroupedByArchitectureLayer: false,
      });
      const { nodes: laidOut } = await getELKLayoutedElements(nodes, edges);

      expect(xOf(laidOut, 'svc.db.stg_orders')).toBeGreaterThan(
        xOf(laidOut, 'svc.db.mart_orders')
      );
      expect(useLineageStore.getState().architectureLayerPartitions.size).toBe(
        0
      );
    },
    ELK_LAYOUT_TIMEOUT_MS
  );

  it(
    'puts the layers left to right in layer order while grouped',
    async () => {
      useLineageStore.setState({
        activeLayer: [LineageLayer.ArchitectureLayer],
        isGroupedByArchitectureLayer: true,
      });
      const { nodes: laidOut } = await getELKLayoutedElements(nodes, edges);
      const bronze = xOf(laidOut, 'svc.db.raw_orders');
      const silver = xOf(laidOut, 'svc.db.stg_orders');
      const gold = xOf(laidOut, 'svc.db.mart_orders');

      expect(bronze).toBeLessThan(silver);
      expect(silver).toBeLessThan(gold);
      expect(
        Object.fromEntries(
          useLineageStore.getState().architectureLayerPartitions
        )
      ).toEqual({
        'svc.db.raw_orders': 0,
        'svc.db.stg_orders': 1,
        'svc.db.mart_orders': 2,
      });
    },
    ELK_LAYOUT_TIMEOUT_MS
  );

  it(
    'keeps the columns when grouping comes back on before the ungrouped layout finishes',
    async () => {
      const group = (isGroupedByArchitectureLayer: boolean) =>
        useLineageStore.setState({
          activeLayer: [LineageLayer.ArchitectureLayer],
          isGroupedByArchitectureLayer,
        });
      group(true);
      await getELKLayoutedElements(nodes, edges);

      group(false);
      const ungrouped = getELKLayoutedElements(nodes, edges);
      group(true);
      // Reuses the first layout, so it never reaches ELK itself.
      const regrouped = getELKLayoutedElements(nodes, edges);

      await expect(ungrouped).rejects.toMatchObject({
        name: 'LayoutCancelledError',
      });

      await regrouped;

      expect(useLineageStore.getState().architectureLayerPartitions.size).toBe(
        3
      );
    },
    ELK_LAYOUT_TIMEOUT_MS
  );

  it(
    'keeps the columns when grouping comes back on while the ungrouped layout runs in ELK',
    async () => {
      const group = (isGroupedByArchitectureLayer: boolean) =>
        useLineageStore.setState({
          activeLayer: [LineageLayer.ArchitectureLayer],
          isGroupedByArchitectureLayer,
        });
      group(true);
      await getELKLayoutedElements(nodes, edges);

      const layoutLatestGraph = ELKLayout.layoutLatestGraph.bind(ELKLayout);
      let reachedElk = () => undefined as void;
      const inElk = new Promise<void>((resolve) => (reachedElk = resolve));
      const spy = jest
        .spyOn(ELKLayout, 'layoutLatestGraph')
        .mockImplementation((...args) => {
          reachedElk();

          return layoutLatestGraph(...args);
        });

      group(false);
      const ungrouped = getELKLayoutedElements(nodes, edges);
      await inElk;
      group(true);
      const regrouped = getELKLayoutedElements(nodes, edges);

      await expect(ungrouped).rejects.toMatchObject({
        name: 'LayoutCancelledError',
      });

      await regrouped;
      spy.mockRestore();

      expect(useLineageStore.getState().architectureLayerPartitions.size).toBe(
        3
      );
    },
    ELK_LAYOUT_TIMEOUT_MS
  );

  it(
    'lays out a redraw made right after one that reuses a cached layout',
    async () => {
      useLineageStore.setState({
        activeLayer: [LineageLayer.ArchitectureLayer],
        isGroupedByArchitectureLayer: true,
      });
      await getELKLayoutedElements(nodes, edges);

      const cached = getELKLayoutedElements(nodes, edges);
      const changed = getELKLayoutedElements(
        [...nodes, tableNode('svc.db.raw_items')],
        [...edges, edge('svc.db.raw_items', 'svc.db.mart_orders')]
      );

      await cached;

      expect((await changed).nodes).toHaveLength(4);
    },
    ELK_LAYOUT_TIMEOUT_MS
  );

  it(
    'does not group while the Architecture Layer overlay is off',
    async () => {
      useLineageStore.setState({
        activeLayer: [],
        isGroupedByArchitectureLayer: true,
      });
      const { nodes: laidOut } = await getELKLayoutedElements(nodes, edges);

      expect(xOf(laidOut, 'svc.db.stg_orders')).toBeGreaterThan(
        xOf(laidOut, 'svc.db.mart_orders')
      );
    },
    ELK_LAYOUT_TIMEOUT_MS
  );

  it(
    'clears the columns when the layout fails',
    async () => {
      useLineageStore.setState({
        activeLayer: [LineageLayer.ArchitectureLayer],
        isGroupedByArchitectureLayer: true,
        architectureLayerPartitions: new Map([['svc.db.raw_orders', 0]]),
      });
      const consoleError = jest
        .spyOn(console, 'error')
        .mockImplementation(() => undefined);
      // ELK throws on an edge to a node that is not in the graph.
      const { nodes: laidOut } = await getELKLayoutedElements(nodes, [
        edge('svc.db.raw_orders', 'svc.db.missing'),
      ]);

      expect(laidOut).toEqual([]);
      expect(useLineageStore.getState().architectureLayerPartitions.size).toBe(
        0
      );

      consoleError.mockRestore();
    },
    ELK_LAYOUT_TIMEOUT_MS
  );
});
