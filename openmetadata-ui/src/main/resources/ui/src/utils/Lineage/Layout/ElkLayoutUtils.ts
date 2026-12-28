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

import type {
  ElkExtendedEdge,
  ElkNode,
  LayoutOptions,
} from 'elkjs/lib/elk.bundled.js';
import { LRUCache } from 'lru-cache';
import type { Edge, Node } from 'reactflow';
import { NODE_WIDTH } from '../../../constants/Lineage.constants';
import { LineageLayer } from '../../../generated/settings/settings';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { useLineageStore } from '../../../hooks/useLineageStore';
import { getNodeHeight } from '../../CanvasUtils';
import { getArchitectureLayerMatcher } from '../architectureLayer.utils';
import { getArchitectureLayerPartitions } from '../architectureLayerLayout.utils';
import type * as ELKUtil from './ELKUtil/ELKUtil';

/**
 * Lazy boundary for the ELK engine.
 *
 * elkjs is ~1.37MB in the built bundle and this is the only module that needs
 * it. Loading it here — rather than at module scope — keeps it out of whatever
 * chunk imports this file. `LineageProvider` is statically imported by eight
 * lineage components, so a top-level import would put the engine in the shared
 * chunk that every authenticated route pulls, including glossary pages that
 * render with G6/antv-dagre and never call ELK.
 */
let loadedElkUtil: typeof ELKUtil | undefined;
const loadElkUtil = async () =>
  (loadedElkUtil ??= await import('./ELKUtil/ELKUtil'));

/**
 * Only the newest `getELKLayoutedElements` call may start ELK: a redraw
 * replaces whatever an older one was still working on, including one still
 * waiting for ELK to load or reusing a cached layout.
 */
let latestLayoutCall = 0;

const addLink = <T>(linksByNode: Map<string, T[]>, from: string, to: T) => {
  const links = linksByNode.get(from);
  if (links) {
    links.push(to);
  } else {
    linksByNode.set(from, [to]);
  }
};

/**
 * Ranks nodes walking out from the root, one layer at a time and each direction
 * on its own: a layer is ordered by the mean rank of its parents, so siblings
 * stay together under their parent, and ties keep the input (`createNodes`)
 * order: name, then "Load more" last. Nodes the walk does not reach follow in
 * input order. `depths` holds how many layers each reached node is from the
 * root.
 */
const getLayoutRanks = (nodes: Node[], edges: Edge[]) => {
  const inputIndex = new Map(nodes.map((node, index) => [node.id, index]));
  const downstreamChildren = new Map<string, string[]>();
  const upstreamChildren = new Map<string, string[]>();
  edges.forEach(({ source, target }) => {
    addLink(downstreamChildren, source, target);
    addLink(upstreamChildren, target, source);
  });

  const ranks = new Map<string, number>();
  const depths = new Map<string, number>();
  const root = nodes.find((node) => node.data?.isRootNode);
  if (root) {
    ranks.set(root.id, 0);
    depths.set(root.id, 0);
  }

  [downstreamChildren, upstreamChildren].forEach((childrenByParent) => {
    let layer = root ? [root.id] : [];
    let depth = 0;
    while (layer.length > 0) {
      depth += 1;
      const parentRanks = new Map<string, number[]>();
      layer.forEach((parent) => {
        const parentRank = ranks.get(parent) ?? 0;
        childrenByParent.get(parent)?.forEach((child) => {
          if (!ranks.has(child)) {
            addLink(parentRanks, child, parentRank);
          }
        });
      });
      layer = [...parentRanks]
        .map(([id, placed]) => ({
          id,
          parentRank: placed.reduce((sum, r) => sum + r, 0) / placed.length,
          index: inputIndex.get(id) ?? 0,
        }))
        .sort((a, b) => a.parentRank - b.parentRank || a.index - b.index)
        .map(({ id }) => id);
      layer.forEach((id) => {
        ranks.set(id, ranks.size);
        depths.set(id, depth);
      });
    }
  });

  nodes.forEach((node) => {
    if (!ranks.has(node.id)) {
      ranks.set(node.id, ranks.size);
    }
  });

  return { ranks, depths };
};

/**
 * ELK's layout time grows with the links between nodes, not the node count: a
 * fan-in of 2,500 nodes lays out in under 2 s while 800 nodes with 1-3 parents
 * each take 3-5 s. Up to this many links the whole graph is laid out in one
 * pass; above it the layers nearest the root are laid out and drawn first.
 * Measurements: ADR:2026-12-23-large-lineage-draws-the-root-neighbourhood-first-and-reuses-layouts
 */
export const MAX_LINKS_IN_ONE_PASS = 800;

/** Unique source/target pairs; parallel column-level edges count once. */
const getLinks = (edges: Edge[]) => [
  ...new Set(edges.map(({ source, target }) => `${source}\u0000${target}`)),
];

/**
 * The deepest layers around the root, at least the first, whose links stay
 * within `MAX_LINKS_IN_ONE_PASS`.
 */
const getPreviewDepth = (links: string[], depths: Map<string, number>) => {
  const linksByDepth: number[] = [];
  links.forEach((link) => {
    const [source, target] = link.split('\u0000');
    const depth = Math.max(
      depths.get(source) ?? Infinity,
      depths.get(target) ?? Infinity
    );
    if (Number.isFinite(depth)) {
      linksByDepth[depth] = (linksByDepth[depth] ?? 0) + 1;
    }
  });
  let depth = 1;
  let total = linksByDepth[1] ?? 0;
  while (
    depth + 1 < linksByDepth.length &&
    total + (linksByDepth[depth + 1] ?? 0) <= MAX_LINKS_IN_ONE_PASS
  ) {
    depth += 1;
    total += linksByDepth[depth] ?? 0;
  }

  return depth;
};

type LayoutedNode = { x: number; y: number; height?: number };

/**
 * Recent layouts keyed by everything ELK reads (node ids, heights, order,
 * partitions, links), so a redraw that leaves those as they were (columns or
 * temp tables toggled back, a node collapsed and expanded again) skips ELK.
 */
const LAYOUT_CACHE_SIZE = 8;
const layoutCache = new LRUCache<string, Map<string, LayoutedNode>>({
  max: LAYOUT_CACHE_SIZE,
});

export const clearLayoutCache = () => layoutCache.clear();

const NO_PARTITIONS = new Map<string, number>();

/**
 * Each node's column when the canvas is grouped by architecture layer, or
 * `undefined` when it is not: grouping needs the toggle, the Architecture
 * Layer overlay and at least one configured layer.
 */
const getGroupingPartitions = (nodes: Node[], edges: Edge[]) => {
  const { isGroupedByArchitectureLayer, activeLayer } =
    useLineageStore.getState();
  const layers =
    useApplicationStore.getState().appPreferences?.lineageConfig
      ?.architectureLayers ?? [];

  if (
    !isGroupedByArchitectureLayer ||
    !activeLayer.includes(LineageLayer.ArchitectureLayer) ||
    layers.length === 0
  ) {
    return undefined;
  }

  return getArchitectureLayerPartitions(
    nodes,
    edges,
    getArchitectureLayerMatcher(layers)
  );
};

// ELK options for a grouped layout: partitions run left to right.
// Partitions make ELK's default network-simplex layering and its crossing
// minimization much slower: on a 500-node lineage graph the grouped layout
// took about 7 times as long as the plain one. Longest-path layering and a
// lower thoroughness bring it to about 2 times; partitions still keep the
// layers in order. Measurements:
// ADR:2026-12-20-lineage-layered-layout-places-each-architecture-layer-in-its-own-elk-partition
const GROUPED_LAYOUT_OPTIONS: LayoutOptions = {
  'elk.partitioning.activate': 'true',
  'elk.layered.layering.strategy': 'LONGEST_PATH',
  'elk.layered.thoroughness': '2',
};

type Layout = { nodes: Node[]; edges: Edge[] };

/** Gap between columns, as ELK's `nodeNodeBetweenLayers`. */
const COLUMN_GAP = 280;

/**
 * Maps each column's ELK x to a fixed spacing. React Flow draws its own edges,
 * but ELK's polyline router widens a gap with the steepest edge crossing it:
 * a 2,500-node fan-in put the root 11,000 px right of its parents, past the
 * edge of a fitted view.
 */
const getColumnX = (children: ElkNode[]) => {
  const xs = [...new Set(children.map((n) => Math.round(n.x ?? 0)))].sort(
    (a, b) => a - b
  );
  const columnXs = new Map(
    xs.map((x, column) => [x, xs[0] + column * (NODE_WIDTH + COLUMN_GAP)])
  );

  return (x = 0) => columnXs.get(Math.round(x)) ?? x;
};

/**
 * Whether `error` is ELKUtil's `LayoutCancelledError`, checked by name so this
 * module does not import ELKUtil eagerly.
 */
const isLayoutCancelled = (error: unknown) =>
  error instanceof Error && error.name === 'LayoutCancelledError';

/**
 * Lays out the lineage graph with ELK. Only the newest call is laid out: a
 * call still running when a newer one starts rejects with an error
 * `isLayoutCancelled` accepts. When the graph has more than
 * `MAX_LINKS_IN_ONE_PASS` links and `onPreview` is given, the layers nearest
 * the root are laid out first and passed to `onPreview` with every other node
 * and edge hidden, so a large graph shows its neighbourhood within about 2 s
 * while the whole graph is still being laid out.
 */
export const getELKLayoutedElements = async (
  nodes: Node[],
  edges: Edge[],
  columnsHavingLineage: Map<string, Set<string>> = new Map(),
  onPreview?: (preview: Layout) => void
): Promise<Layout> => {
  const { nodeFilterState, isColumnLevelLineage } = useLineageStore.getState();
  const call = ++latestLayoutCall;
  const { ranks, depths } = getLayoutRanks(nodes, edges);
  const partitions = getGroupingPartitions(nodes, edges);
  const elkNodes: ElkNode[] = nodes.map((node) => {
    const isColumnOnlyFilterActive =
      (isColumnLevelLineage || nodeFilterState.get(node.id)) ?? false;
    const columns = columnsHavingLineage.get(node.id)?.size ?? 0;

    const nodeHeight = getNodeHeight(node, isColumnOnlyFilterActive, columns);

    return {
      id: node.id,
      width: NODE_WIDTH,
      height: nodeHeight,
      layoutOptions: {
        // semiInteractive crossing minimisation keeps each layer in this order
        // (ADR:2026-12-15-lineage-children-page-and-draw-in-name-then-fqnhash-order).
        'elk.position': `(0, ${ranks.get(node.id) ?? 0})`,
        ...(partitions && {
          'elk.partitioning.partition': String(partitions.get(node.id) ?? 0),
        }),
      },
    };
  });
  const links = getLinks(edges);
  const cacheKey = [
    ...elkNodes.map(
      ({ id, height, layoutOptions }) =>
        `${id}|${height}|${layoutOptions?.['elk.position']}|${
          layoutOptions?.['elk.partitioning.partition'] ?? ''
        }`
    ),
    ...links,
  ].join('\n');

  const runElk = async (
    nodesToLayout: ElkNode[],
    edgesToLayout: Edge[]
  ): Promise<Map<string, LayoutedNode>> => {
    const { default: ELKLayout, LayoutCancelledError } = await loadElkUtil();
    if (call !== latestLayoutCall) {
      throw new LayoutCancelledError();
    }
    const layoutedGraph = await ELKLayout.layoutLatestGraph(
      nodesToLayout,
      edgesToLayout.map(
        (edge): ElkExtendedEdge => ({
          id: edge.id,
          sources: [edge.source],
          targets: [edge.target],
        })
      ),
      partitions ? GROUPED_LAYOUT_OPTIONS : undefined
    );

    const children = layoutedGraph?.children ?? [];
    const columnX = getColumnX(children);

    return new Map(
      children.map((n) => [
        n.id,
        { x: columnX(n.x), y: n.y ?? 0, height: n.height },
      ])
    );
  };

  const placeNodes = (layouted: Map<string, LayoutedNode>, hideRest: boolean) =>
    nodes.map((node) => {
      const layoutedNode = layouted.get(node.id);

      return {
        ...node,
        position: { x: layoutedNode?.x ?? 0, y: layoutedNode?.y ?? 0 },
        height: layoutedNode?.height ?? node.height,
        hidden: hideRest && !layoutedNode,
      };
    });

  try {
    let layouted = layoutCache.get(cacheKey);
    if (layouted) {
      // A layout still running is for an older redraw; left alone, it would
      // write its architecture-layer partitions over this one's. A cache hit
      // means ELK is already loaded.
      loadedElkUtil?.default.cancelRunning();
      // A worker answers in a later task; callers that unmount and remount
      // the canvas around a redraw rely on that, so a reused layout does too.
      await new Promise((resolve) => setTimeout(resolve, 0));
    } else {
      if (onPreview && links.length > MAX_LINKS_IN_ONE_PASS) {
        const previewDepth = getPreviewDepth(links, depths);
        const isInPreview = (id: string) =>
          (depths.get(id) ?? Infinity) <= previewDepth;
        const isEdgeInPreview = (edge: Edge) =>
          isInPreview(edge.source) && isInPreview(edge.target);
        const preview = await runElk(
          elkNodes.filter((node) => isInPreview(node.id)),
          edges.filter(isEdgeInPreview)
        );
        useLineageStore
          .getState()
          .setArchitectureLayerPartitions(partitions ?? NO_PARTITIONS);
        onPreview({
          nodes: placeNodes(preview, true),
          edges: edges.map((edge) =>
            isEdgeInPreview(edge) ? edge : { ...edge, hidden: true }
          ),
        });
      }
      layouted = await runElk(elkNodes, edges);
      layoutCache.set(cacheKey, layouted);
    }
    useLineageStore
      .getState()
      .setArchitectureLayerPartitions(partitions ?? NO_PARTITIONS);

    return { nodes: placeNodes(layouted, false), edges: edges ?? [] };
  } catch (error) {
    // A newer layout replaced this one; its redraw draws the canvas.
    if (isLayoutCancelled(error)) {
      throw error;
    }
    // eslint-disable-next-line no-console
    console.error('Error occurred while layouting graph:', error);
    // Nothing is drawn, so no layer columns either.
    useLineageStore.getState().setArchitectureLayerPartitions(NO_PARTITIONS);

    return { nodes: [], edges: [] };
  }
};

/**
 * `getELKLayoutedElements` for the Lineage tab: `undefined` when a newer
 * layout replaced this one before it finished.
 */
export const positionNodesUsingElk = async (
  nodes: Node[],
  edges: Edge[],
  columnsHavingLineage: Map<string, Set<string>>,
  onPreview?: (preview: Layout) => void
): Promise<Layout | undefined> => {
  try {
    return await getELKLayoutedElements(
      nodes,
      edges,
      columnsHavingLineage,
      onPreview
    );
  } catch (error) {
    if (isLayoutCancelled(error)) {
      return undefined;
    }

    throw error;
  }
};
