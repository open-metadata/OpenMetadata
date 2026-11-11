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
import { useCallback } from 'react';
import {
  EdgeLabelRenderer,
  NodeResizeControl,
  ReactFlowState,
  ResizeParams,
  useReactFlow,
  useStore,
} from 'reactflow';
import { ShapeInfo } from './bpmn.types';
import { MIN_LANE_HEIGHT, MIN_LANE_WIDTH } from './bpmnEdit.constants';
import { isContainerKind } from './ProcessCanvas.graph';
import { ProcessCanvasEdit } from './ProcessCanvas.types';

/** Above every shape and flow, so no child of the container can cover the handle. */
const HANDLE_LAYER = 10000;

interface ContainerResizeHandleProps {
  /** The selected shape; the handle shows only for a pool or lane, and only when the canvas is editable. */
  shape?: ShapeInfo;
  edit?: ProcessCanvasEdit;
}

/**
 * The bottom-right resize handle of the selected pool or lane. It lives in the viewport layer rather
 * than inside the node: a node's children stack above the node itself, so inside it the handle of a
 * pool or of a lane with child lanes sat under its own last child.
 */
export const ContainerResizeHandle = ({
  shape,
  edit,
}: ContainerResizeHandleProps) => {
  const id = shape?.id ?? '';
  const { getNode } = useReactFlow();
  const node = useStore(
    useCallback((state: ReactFlowState) => state.nodeInternals.get(id), [id])
  );
  const at = node?.positionAbsolute;
  if (!edit || !shape || !isContainerKind(shape.kind) || !at) {
    return null;
  }
  if (!node?.width || !node.height) {
    return null;
  }

  const handleResizeEnd = (_: unknown, size: ResizeParams) => {
    const origin = getNode(id)?.positionAbsolute;
    if (origin) {
      edit.onMove([{ id, bounds: { ...origin, ...size } }]);
    }
  };

  return (
    <EdgeLabelRenderer>
      <div
        className="nopan tw:absolute tw:pointer-events-none"
        data-testid={`bpmn-resize-${id}`}
        style={{
          width: node.width,
          height: node.height,
          transform: `translate(${at.x}px, ${at.y}px)`,
          zIndex: HANDLE_LAYER,
        }}>
        <NodeResizeControl
          minHeight={MIN_LANE_HEIGHT}
          minWidth={MIN_LANE_WIDTH}
          nodeId={id}
          position="bottom-right"
          style={{ pointerEvents: 'all' }}
          onResizeEnd={handleResizeEnd}
        />
      </div>
    </EdgeLabelRenderer>
  );
};
