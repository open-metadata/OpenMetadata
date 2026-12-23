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
import type { Edge, Node } from 'reactflow';
import { NODE_WIDTH } from '../../../constants/Lineage.constants';
import { LineageLayer } from '../../../generated/settings/settings';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { useLineageStore } from '../../../hooks/useLineageStore';
import { getNodeHeight } from '../../CanvasUtils';
import { getArchitectureLayerMatcher } from '../architectureLayer.utils';
import { getArchitectureLayerPartitions } from '../architectureLayerLayout.utils';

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
const loadElkLayout = async () => (await import('./ELKUtil/ELKUtil')).default;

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
 * input order.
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
  const root = nodes.find((node) => node.data?.isRootNode);
  if (root) {
    ranks.set(root.id, 0);
  }

  [downstreamChildren, upstreamChildren].forEach((childrenByParent) => {
    let layer = root ? [root.id] : [];
    while (layer.length > 0) {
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
      layer.forEach((id) => ranks.set(id, ranks.size));
    }
  });

  nodes.forEach((node) => {
    if (!ranks.has(node.id)) {
      ranks.set(node.id, ranks.size);
    }
  });

  return ranks;
};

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

export const getELKLayoutedElements = async (
  nodes: Node[],
  edges: Edge[],
  columnsHavingLineage: Map<string, Set<string>> = new Map()
) => {
  const { nodeFilterState, isColumnLevelLineage } = useLineageStore.getState();
  const ranks = getLayoutRanks(nodes, edges);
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

  const elkEdges: ElkExtendedEdge[] = edges.map((edge) => ({
    id: edge.id,
    sources: [edge.source],
    targets: [edge.target],
  }));

  try {
    const ELKLayout = await loadElkLayout();
    const layoutedGraph = await ELKLayout.layoutGraph(
      elkNodes,
      elkEdges,
      partitions ? GROUPED_LAYOUT_OPTIONS : undefined
    );
    useLineageStore
      .getState()
      .setArchitectureLayerPartitions(partitions ?? NO_PARTITIONS);
    const layoutedMap = new Map(
      (layoutedGraph?.children ?? []).map((n) => [n.id, n])
    );
    const updatedNodes: Node[] = nodes.map((node) => {
      const layoutedNode = layoutedMap.get(node.id);

      return {
        ...node,
        position: { x: layoutedNode?.x ?? 0, y: layoutedNode?.y ?? 0 },
        height: layoutedNode?.height ?? node.height,
        hidden: false,
      };
    });

    return { nodes: updatedNodes, edges: edges ?? [] };
  } catch (error) {
    // eslint-disable-next-line no-console
    console.error('Error occurred while layouting graph:', error);
    // Nothing is drawn, so no layer columns either.
    useLineageStore.getState().setArchitectureLayerPartitions(NO_PARTITIONS);

    return { nodes: [], edges: [] };
  }
};

export const positionNodesUsingElk = async (
  nodes: Node[],
  edges: Edge[],
  columnsHavingLineage: Map<string, Set<string>>
) => {
  const obj = await getELKLayoutedElements(nodes, edges, columnsHavingLineage);

  return obj;
};
