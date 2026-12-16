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
import { Edge, getIncomers, getOutgoers, Node } from 'reactflow';
import { NODE_WIDTH } from '../../../constants/Lineage.constants';
import { EntityLineageNodeType } from '../../../enums/entity.enum';
import { LineageDirection } from '../../../generated/api/lineage/lineageDirection';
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

// Mirror ELK's layered spacing, so a "Load more" placed after the layout sits
// where ELK would have put a node of the next layer.
const LAYER_GAP = 280;
const LOAD_MORE_GAP = 24;

type Box = { x: number; y: number; height: number };

const isLoadMoreNode = (node: Node) =>
  node.type === EntityLineageNodeType.LOAD_MORE;

/**
 * The x of the column next to `x` on one side. ELK widens a layer gap when it
 * needs room for edges, so a fixed offset is used only when no column exists.
 */
const getNextColumnX = (
  x: number,
  isDownstream: boolean,
  boxes: Map<string, Box>
) => {
  const nextX = [...boxes.values()].reduce<number | undefined>(
    (nearest, { x: boxX }) => {
      const isOnSide = isDownstream ? boxX > x : boxX < x;
      const isNearer =
        nearest === undefined ||
        (isDownstream ? boxX < nearest : boxX > nearest);

      return isOnSide && isNearer ? boxX : nearest;
    },
    undefined
  );
  const offset = NODE_WIDTH + LAYER_GAP;

  return nextX ?? x + (isDownstream ? offset : -offset);
};

/**
 * Where a "Load more" goes: below the lowest of its parent's drawn children,
 * in the child column nearest the parent, or one layer beside the parent when
 * none of its children are drawn yet.
 */
const getLoadMoreBox = (
  loadMore: Node,
  height: number,
  nodes: Node[],
  edges: Edge[],
  boxes: Map<string, Box>
): Box | undefined => {
  const { pagination_data, direction } = loadMore.data.node;
  const parentNode = nodes.find(
    (node) => node.id === pagination_data?.parentId
  );
  const parent = parentNode ? boxes.get(parentNode.id) : undefined;
  if (!parentNode || !parent) {
    return undefined;
  }

  const isDownstream = direction === LineageDirection.Downstream;
  const children = (isDownstream ? getOutgoers : getIncomers)(
    parentNode,
    nodes,
    edges
  ).reduce<Box[]>((drawn, child) => {
    const box = boxes.get(child.id);
    if (box) {
      drawn.push(box);
    }

    return drawn;
  }, []);
  if (children.length === 0) {
    return {
      x: getNextColumnX(parent.x, isDownstream, boxes),
      y: parent.y,
      height,
    };
  }

  const columnX = children.reduce(
    (x, child) => (isDownstream ? Math.min(x, child.x) : Math.max(x, child.x)),
    children[0].x
  );
  const bottom = children.reduce(
    (lowest, child) =>
      child.x === columnX ? Math.max(lowest, child.y + child.height) : lowest,
    -Infinity
  );

  return { x: columnX, y: bottom + LOAD_MORE_GAP, height };
};

/** Pushes nodes down in each column so an added "Load more" overlaps none. */
const resolveColumnOverlaps = (boxes: Map<string, Box>) => {
  const columns = new Map<number, Box[]>();
  boxes.forEach((box) => {
    columns.set(box.x, [...(columns.get(box.x) ?? []), box]);
  });
  columns.forEach((column) => {
    column.sort((a, b) => a.y - b.y);
    column.slice(1).forEach((box, index) => {
      const above = column[index];
      box.y = Math.max(box.y, above.y + above.height + LOAD_MORE_GAP);
    });
  });
};

export const getELKLayoutedElements = async (
  nodes: Node[],
  edges: Edge[],
  columnsHavingLineage: Map<string, Set<string>> = new Map()
) => {
  const { nodeFilterState, isColumnLevelLineage } = useLineageStore.getState();
  const heightOf = (node: Node) =>
    getNodeHeight(
      node,
      (isColumnLevelLineage || nodeFilterState.get(node.id)) ?? false,
      columnsHavingLineage.get(node.id)?.size ?? 0
    );
  const loadMoreIds = new Set(nodes.filter(isLoadMoreNode).map((n) => n.id));

  // "Load more" nodes are placed after the layout, so ELK cannot move them
  // into the middle of their parent's children (#40431).
  const elkNodes = nodes.reduce<ElkNode[]>((laidOut, node) => {
    if (!loadMoreIds.has(node.id)) {
      laidOut.push({ id: node.id, width: NODE_WIDTH, height: heightOf(node) });
    }

    return laidOut;
  }, []);

  const elkEdges = edges.reduce<ElkExtendedEdge[]>((laidOut, edge) => {
    if (!loadMoreIds.has(edge.source) && !loadMoreIds.has(edge.target)) {
      laidOut.push({
        id: edge.id,
        sources: [edge.source],
        targets: [edge.target],
      });
    }

    return laidOut;
  }, []);

  try {
    const ELKLayout = await loadElkLayout();
    const layoutedGraph = await ELKLayout.layoutGraph(elkNodes, elkEdges);
    const boxes = new Map<string, Box>(
      (layoutedGraph?.children ?? []).map((n) => [
        n.id,
        { x: n.x ?? 0, y: n.y ?? 0, height: n.height ?? 0 },
      ])
    );
    nodes.filter(isLoadMoreNode).forEach((node) => {
      const box = getLoadMoreBox(node, heightOf(node), nodes, edges, boxes);
      if (box) {
        boxes.set(node.id, box);
      }
    });
    resolveColumnOverlaps(boxes);

    const updatedNodes: Node[] = nodes.map((node) => {
      const box = boxes.get(node.id);

      return {
        ...node,
        position: { x: box?.x ?? 0, y: box?.y ?? 0 },
        height: box?.height ?? node.height,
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
