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
import type { Edge, Node } from 'reactflow';
import { NODE_WIDTH } from '../../../constants/Lineage.constants';
import { useLineageStore } from '../../../hooks/useLineageStore';
import { getNodeHeight } from '../../CanvasUtils';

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

const addChild = (
  childrenByParent: Map<string, Set<string>>,
  parent: string,
  child: string
) => {
  childrenByParent.set(
    parent,
    (childrenByParent.get(parent) ?? new Set()).add(child)
  );
};

/**
 * Ranks nodes walking out from the root, one layer at a time and each direction
 * on its own: a layer is ordered by the mean rank of its parents, so siblings
 * stay together under their parent, and ties keep the input (`createNodes`)
 * order: name, then "Load more" last. Nodes the walk does not reach follow in
 * input order. Each layer visits only its own nodes' children, so the walk
 * costs one pass over the edges per direction.
 */
const getLayoutRanks = (nodes: Node[], edges: Edge[]) => {
  const inputIndex = new Map(nodes.map((node, index) => [node.id, index]));
  const downstreamChildren = new Map<string, Set<string>>();
  const upstreamChildren = new Map<string, Set<string>>();
  edges.forEach(({ source, target }) => {
    addChild(downstreamChildren, source, target);
    addChild(upstreamChildren, target, source);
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
          const placed = parentRanks.get(child);
          if (placed) {
            placed.push(parentRank);
          } else if (!ranks.has(child)) {
            parentRanks.set(child, [parentRank]);
          }
        });
      });
      layer = [...parentRanks]
        .map(([id, placed]) => ({
          id,
          parentRank:
            placed.reduce((sum, rank) => sum + rank, 0) / placed.length,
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

export const getELKLayoutedElements = async (
  nodes: Node[],
  edges: Edge[],
  columnsHavingLineage: Map<string, Set<string>> = new Map()
) => {
  const { nodeFilterState, isColumnLevelLineage } = useLineageStore.getState();
  const ranks = getLayoutRanks(nodes, edges);
  const elkNodes: ElkNode[] = nodes.map((node) => {
    const isColumnOnlyFilterActive =
      (isColumnLevelLineage || nodeFilterState.get(node.id)) ?? false;
    const columns = columnsHavingLineage.get(node.id)?.size ?? 0;

    const nodeHeight = getNodeHeight(node, isColumnOnlyFilterActive, columns);

    return {
      id: node.id,
      width: NODE_WIDTH,
      height: nodeHeight,
      // semiInteractive crossing minimisation keeps each layer in this order
      // (ADR:2026-12-15-lineage-children-page-and-draw-in-name-then-fqnhash-order).
      layoutOptions: { 'elk.position': `(0, ${ranks.get(node.id) ?? 0})` },
    };
  });

  const elkEdges: ElkExtendedEdge[] = edges.map((edge) => ({
    id: edge.id,
    sources: [edge.source],
    targets: [edge.target],
  }));

  try {
    const ELKLayout = await loadElkLayout();
    const layoutedGraph = await ELKLayout.layoutGraph(elkNodes, elkEdges);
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
