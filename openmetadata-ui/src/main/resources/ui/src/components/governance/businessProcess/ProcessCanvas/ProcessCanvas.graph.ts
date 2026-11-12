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

import { TFunction } from 'i18next';
import { Node, NodeChange, ResizeParams, XYPosition } from 'reactflow';
import { Bounds, BpmnDiagram, BpmnModel, ShapeMove } from './bpmn.types';
import { absolutePosition, ShapeNodeData, toFlowGraph } from './bpmnFlow.utils';
import { ProcessCanvasEdit } from './ProcessCanvas.types';
import { accessibleName, snapTo } from './ProcessCanvas.utils';

export const isContainerKind = (kind: string) =>
  kind === 'lane' || kind === 'participant';

type HeaderDown = NonNullable<ShapeNodeData['onHeaderDown']>;

const withEditing = (
  node: Node<ShapeNodeData>,
  edit: ProcessCanvasEdit,
  onHeaderDown: HeaderDown
): Node<ShapeNodeData> => ({
  ...node,
  draggable: !isContainerKind(node.data.info.kind),
  data: {
    ...node.data,
    isEditable: true,
    onHeaderDown,
    onResize: (move: ShapeMove) => edit.onMove([move]),
  },
});

/** The reactflow nodes and edges of a diagram, named for assistive technology and editable given `edit`. */
export const buildGraph = (
  model: BpmnModel,
  diagram: BpmnDiagram,
  linkCounts: Readonly<Record<string, number>>,
  edit: ProcessCanvasEdit | undefined,
  onHeaderDown: HeaderDown,
  t: TFunction
) => {
  const flow = toFlowGraph(model, diagram, linkCounts);

  return {
    edges: flow.edges.map((e) => ({
      ...e,
      ariaLabel: e.data ? accessibleName(e.data.info, t) : undefined,
    })),
    nodes: flow.nodes.map((n) => {
      const named = { ...n, ariaLabel: accessibleName(n.data.info, t) };

      return edit ? withEditing(named, edit, onHeaderDown) : named;
    }),
  };
};

export const isLayoutChange = (change: NodeChange) =>
  change.type === 'position' || change.type === 'dimensions';

const snapToGrid = (at: XYPosition): XYPosition => ({
  x: snapTo(at.x, true),
  y: snapTo(at.y, true),
});

const parentOrigin = (id: string, nodes: readonly Node[]): XYPosition => {
  const parentId = nodes.find((n) => n.id === id)?.parentNode;
  const parent = nodes.find((n) => n.id === parentId);

  return parent ? absolutePosition(parent, nodes) : { x: 0, y: 0 };
};

/** A drag keeps absolute positions on the grid, even for a child positioned relative to its container. */
export const snapChange = (
  change: NodeChange,
  nodes: readonly Node[],
  isSnapOn: boolean
): NodeChange => {
  // React Flow marks a drag's moves with `dragging`. A resize from the top or left moves the shape too, but
  // it stores the bounds it was dragged to, so a snapped preview would show bounds it does not store.
  if (
    change.type !== 'position' ||
    !change.position ||
    change.dragging === undefined ||
    !isSnapOn
  ) {
    return change;
  }
  const origin = parentOrigin(change.id, nodes);
  const snapped = snapToGrid({
    x: origin.x + change.position.x,
    y: origin.y + change.position.y,
  });

  return {
    ...change,
    position: { x: snapped.x - origin.x, y: snapped.y - origin.y },
  };
};

/**
 * The moves a finished drag amounts to: top-level dragged nodes that left the diagram's position, snapped.
 * reactflow ends a press without movement as a drag too, and that click must not pull an off-grid shape onto the grid.
 */
export const dragMoves = (
  dragged: Node<ShapeNodeData>[],
  nodes: readonly Node[],
  isSnapOn: boolean
): ShapeMove[] =>
  dragged
    .filter((n) => !dragged.some((p) => p.id === n.parentNode))
    .flatMap((n) => {
      const { x, y, width, height } = n.data.shape.bounds;
      const at = absolutePosition(n, nodes);
      const snapped = { x: snapTo(at.x, isSnapOn), y: snapTo(at.y, isSnapOn) };
      const isUnmoved =
        (at.x === x && at.y === y) || (snapped.x === x && snapped.y === y);

      return isUnmoved
        ? []
        : [{ id: n.id, bounds: { ...snapped, width, height } }];
    });

/**
 * The diagram's bounds after a resize from `from` to `to`. React Flow sizes a resize from the browser's whole-pixel
 * measure of the node, so the diagram takes only the change. A dragged edge moves by as much as it was dragged, and an
 * edge left alone stays where the diagram has it, also the right or bottom edge when the left or top one moves.
 */
export const resizedBounds = (
  bounds: Bounds,
  from: ResizeParams,
  to: ResizeParams
): Bounds => {
  const grownBy = {
    width: to.width - from.width,
    height: to.height - from.height,
  };

  return {
    x: to.x === from.x ? bounds.x : bounds.x - grownBy.width,
    y: to.y === from.y ? bounds.y : bounds.y - grownBy.height,
    width: bounds.width + grownBy.width,
    height: bounds.height + grownBy.height,
  };
};
