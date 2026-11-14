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

import { PointerEvent as ReactPointerEvent } from 'react';
import { Edge, Node, XYPosition } from 'reactflow';
import {
  Bounds,
  BpmnDiagram,
  BpmnModel,
  DiEdge,
  DiShape,
  EdgeInfo,
  GATEWAY_KINDS,
  Point,
  ShapeInfo,
  ShapeMove,
  SUB_PROCESS_KINDS,
} from './bpmn.types';

export interface ShapeNodeData {
  info: ShapeInfo;
  shape: DiShape;
  linkCount: number;
  isEditable?: boolean;
  /** the pointer is over this shape while a connection is drawn */
  isConnectTarget?: boolean;
  /** called when a resize of this node ends */
  onResize?: (move: ShapeMove) => void;
  /** a press on the header band of a pool or lane, which moves it with its contents */
  onHeaderDown?: (id: string, event: ReactPointerEvent<SVGRectElement>) => void;
}

export interface FlowEdgeData {
  info: EdgeInfo;
  points: readonly Point[];
  /** the flow leaves a gateway */
  isFromGateway: boolean;
}

export const SHAPE_NODE_TYPE = 'bpmnShape';
export const FLOW_EDGE_TYPE = 'bpmnFlow';

/** An expanded sub-process or call activity shows its contents inside its own frame. */
export const isOpenActivity = (info: ShapeInfo, shape: DiShape): boolean =>
  shape.isExpanded &&
  (info.kind === 'callActivity' ||
    (SUB_PROCESS_KINDS as readonly string[]).includes(info.kind));

export const isContainerShape = (info: ShapeInfo, shape: DiShape): boolean =>
  info.kind === 'participant' ||
  info.kind === 'lane' ||
  isOpenActivity(info, shape);

export const area = (b: Bounds) => b.width * b.height;

export const containsCenter = (outer: Bounds, inner: Bounds): boolean => {
  const cx = inner.x + inner.width / 2;
  const cy = inner.y + inner.height / 2;

  return (
    cx >= outer.x &&
    cx <= outer.x + outer.width &&
    cy >= outer.y &&
    cy <= outer.y + outer.height
  );
};

/** Shapes of a diagram that carry semantic info, containers first (largest first) so they paint underneath. */
export const paintOrder = (
  model: BpmnModel,
  diagram: BpmnDiagram
): Array<{ info: ShapeInfo; shape: DiShape }> => {
  const items = diagram.shapes.flatMap((shape) => {
    const info = model.shapes.get(shape.elementId);

    return info ? [{ info, shape }] : [];
  });
  const containers = items
    .filter((i) => isContainerShape(i.info, i.shape))
    .sort((a, b) => area(b.shape.bounds) - area(a.shape.bounds));

  return [
    ...containers,
    ...items.filter((i) => !isContainerShape(i.info, i.shape)),
  ];
};

/** The smallest pool, lane or open activity around a point. */
export const containerAt = (
  model: BpmnModel,
  diagram: BpmnDiagram,
  point: Point
): string | undefined =>
  paintOrder(model, diagram)
    .filter(
      (i) =>
        isContainerShape(i.info, i.shape) &&
        containsCenter(i.shape.bounds, { ...point, width: 0, height: 0 })
    )
    .sort((a, b) => area(a.shape.bounds) - area(b.shape.bounds))[0]?.info.id;

export interface DrawableEdge {
  info: EdgeInfo;
  di: DiEdge;
  /** shape ids at both ends; an association that ends on a flow resolves to that flow's source shape */
  sourceNode: string;
  targetNode: string;
  isFromGateway: boolean;
}

/** Edges whose two ends are drawn; files that omit a shape's DI leave its edges dangling. */
export const drawableEdges = (
  model: BpmnModel,
  diagram: BpmnDiagram
): DrawableEdge[] => {
  const drawn = new Set(diagram.shapes.map((s) => s.elementId));
  const endNode = (id?: string) => {
    const viaFlow = id ? model.edges.get(id)?.sourceId : undefined;
    const node = id && drawn.has(id) ? id : viaFlow;

    return node && drawn.has(node) ? node : undefined;
  };

  return diagram.edges.flatMap((di) => {
    const info = model.edges.get(di.elementId);
    const sourceNode = endNode(info?.sourceId);
    const targetNode = endNode(info?.targetId);

    const sourceKind = sourceNode && model.shapes.get(sourceNode)?.kind;
    const isFromGateway = Boolean(
      sourceKind && (GATEWAY_KINDS as readonly string[]).includes(sourceKind)
    );

    return info && sourceNode && targetNode
      ? [{ info, di, sourceNode, targetNode, isFromGateway }]
      : [];
  });
};

/**
 * The reactflow v11 graph of one diagram. Pools, lanes and expanded
 * sub-processes become parents of the smallest container around their center;
 * children carry positions relative to the parent and follow it in the array.
 * Edges keep their absolute waypoints in `data`.
 */
/** Each container depth owns two z levels: its own, and one above for a selected container. */
export const CONTAINER_LAYER_STEP = 2;

export const toFlowGraph = (
  model: BpmnModel,
  diagram: BpmnDiagram,
  linkCounts: Readonly<Record<string, number>> = {}
): { nodes: Node<ShapeNodeData>[]; edges: Edge<FlowEdgeData>[] } => {
  const items = paintOrder(model, diagram);
  const containers = items.filter((i) => isContainerShape(i.info, i.shape));
  const absolute = new Map(items.map((i) => [i.info.id, i.shape.bounds]));

  const parentOf = new Map<string, string>();
  items.forEach(({ info, shape }) => {
    const parent = containers
      .filter(
        (c) =>
          c.info.id !== info.id &&
          area(c.shape.bounds) > area(shape.bounds) &&
          containsCenter(c.shape.bounds, shape.bounds)
      )
      .sort((a, b) => area(a.shape.bounds) - area(b.shape.bounds))[0];
    if (parent) {
      parentOf.set(info.id, parent.info.id);
    }
  });

  const depthOf = (id: string): number => {
    const parent = parentOf.get(id);

    return parent === undefined ? 0 : depthOf(parent) + 1;
  };
  const depths = new Map(items.map((i) => [i.info.id, depthOf(i.info.id)]));
  const deepestContainer = Math.max(
    -1,
    ...containers.map((c) => depths.get(c.info.id) ?? 0)
  );
  const edgeLayer = (deepestContainer + 1) * CONTAINER_LAYER_STEP;

  const nodes = [...items]
    .sort((a, b) => (depths.get(a.info.id) ?? 0) - (depths.get(b.info.id) ?? 0))
    .map(({ info, shape }): Node<ShapeNodeData> => {
      const parentId = parentOf.get(info.id);
      const parent = parentId ? absolute.get(parentId) : undefined;
      const { x, y, width, height } = shape.bounds;

      return {
        id: info.id,
        type: SHAPE_NODE_TYPE,
        position: { x: x - (parent?.x ?? 0), y: y - (parent?.y ?? 0) },
        parentNode: parentId,
        // React Flow 11 hides a node that has no width and height until it measures it again, so a rebuilt
        // graph would blank every shape for a frame and drop focus from the one being edited.
        width,
        height,
        style: { width, height },
        zIndex: isContainerShape(info, shape)
          ? (depths.get(info.id) ?? 0) * CONTAINER_LAYER_STEP
          : edgeLayer + 1,
        draggable: false,
        data: { info, shape, linkCount: linkCounts[info.id] ?? 0 },
      };
    });

  const edges = drawableEdges(model, diagram).map(
    ({
      info,
      di,
      sourceNode,
      targetNode,
      isFromGateway,
    }): Edge<FlowEdgeData> => ({
      id: info.id,
      type: FLOW_EDGE_TYPE,
      source: sourceNode,
      target: targetNode,
      zIndex: edgeLayer,
      data: { info, points: di.points, isFromGateway },
    })
  );

  return { nodes, edges };
};

/** Absolute diagram position of a node whose `position` is relative to its parent chain. */
export const absolutePosition = (
  node: Node,
  nodes: readonly Node[]
): XYPosition => {
  const parent = nodes.find((n) => n.id === node.parentNode);

  return (
    node.positionAbsolute ??
    (parent
      ? {
          x: node.position.x + absolutePosition(parent, nodes).x,
          y: node.position.y + absolutePosition(parent, nodes).y,
        }
      : node.position)
  );
};
