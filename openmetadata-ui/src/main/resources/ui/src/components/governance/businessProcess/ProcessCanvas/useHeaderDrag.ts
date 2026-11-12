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

import {
  Dispatch,
  MutableRefObject,
  PointerEvent as ReactPointerEvent,
  SetStateAction,
  useCallback,
} from 'react';
import { Node, useStoreApi } from 'reactflow';
import { ShapeNodeData } from './bpmnFlow.utils';
import { trackPointer } from './ProcessCanvas.pointer';
import { ProcessCanvasEdit } from './ProcessCanvas.types';
import { snapTo } from './ProcessCanvas.utils';

const CLICK_TOLERANCE = 3;

interface HeaderDrag {
  editRef: MutableRefObject<ProcessCanvasEdit | undefined>;
  isSnapOnRef: MutableRefObject<boolean>;
  stopTracking: MutableRefObject<(() => void) | undefined>;
  setFlowNodes: Dispatch<SetStateAction<Node<ShapeNodeData>[]>>;
  onSelectElement?: (elementId: string | undefined) => void;
}

const moveNode =
  (id: string, position: { x: number; y: number }) =>
  (nodes: Node<ShapeNodeData>[]) =>
    nodes.map((n) => (n.id === id ? { ...n, position } : n));

/** Dragging a lane or pool by its header band moves it with its contents; the move is reported on release. */
export const useHeaderDrag = ({
  editRef,
  isSnapOnRef,
  stopTracking,
  setFlowNodes,
  onSelectElement,
}: HeaderDrag) => {
  const store = useStoreApi();

  return useCallback(
    (id: string, event: ReactPointerEvent<SVGRectElement>) => {
      const node: Node<ShapeNodeData> | undefined = store
        .getState()
        .nodeInternals.get(id);
      if (event.button !== 0 || !node) {
        return;
      }
      event.stopPropagation();
      onSelectElement?.(id);
      const zoom = store.getState().transform[2];
      // the diagram's own bounds, since React Flow's are the browser's measure of the node in whole pixels
      const { bounds } = node.data.shape;
      const start = { x: event.clientX, y: event.clientY };
      const drag = { delta: { x: 0, y: 0 }, moved: false };
      stopTracking.current = trackPointer(
        (move) => {
          const dx = (move.clientX - start.x) / zoom;
          const dy = (move.clientY - start.y) / zoom;
          if (!drag.moved && Math.abs(dx) + Math.abs(dy) < CLICK_TOLERANCE) {
            return;
          }
          drag.moved = true;
          drag.delta = {
            x: snapTo(dx, isSnapOnRef.current),
            y: snapTo(dy, isSnapOnRef.current),
          };
          setFlowNodes(
            moveNode(id, {
              x: node.position.x + drag.delta.x,
              y: node.position.y + drag.delta.y,
            })
          );
        },
        () => {
          if (drag.moved) {
            editRef.current?.onMove([
              {
                id,
                bounds: {
                  ...bounds,
                  x: bounds.x + drag.delta.x,
                  y: bounds.y + drag.delta.y,
                },
              },
            ]);
          }
        }
      );
    },
    [editRef, isSnapOnRef, onSelectElement, setFlowNodes, stopTracking, store]
  );
};
