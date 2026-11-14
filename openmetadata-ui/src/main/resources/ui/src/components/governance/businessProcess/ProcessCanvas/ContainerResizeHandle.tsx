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
  useStore,
  useStoreApi,
} from 'reactflow';
import { ShapeInfo } from './bpmn.types';
import { MIN_LANE_HEIGHT, MIN_LANE_WIDTH } from './bpmnEdit.constants';
import { elementOn } from './ProcessCanvas.focus';
import { isContainerKind } from './ProcessCanvas.graph';
import { ProcessCanvasEdit } from './ProcessCanvas.types';
import { useShapeResize } from './useShapeResize';

/** WCAG 2.5.8 asks for 24 screen pixels; the extra one absorbs the zoom transform's rounding. */
const HIT_SIZE = 25;
/** The prototype's 12px square, centred 2px inside the corner. */
const DOT_SIZE = 12;
const DOT_INSET = 2;
/** Above every shape and flow, so no child of the container can cover the handle. */
const HANDLE_LAYER = 10000;

const zoomSelector = (state: ReactFlowState) => state.transform[2];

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
  const store = useStoreApi();
  const resize = useShapeResize(id, (move) => edit?.onMove([move]));
  const node = useStore(
    useCallback((state: ReactFlowState) => state.nodeInternals.get(id), [id])
  );
  const zoom = useStore(zoomSelector);
  const at = node?.positionAbsolute;
  if (!edit || !shape || !isContainerKind(shape.kind) || !at) {
    return null;
  }
  if (!node?.width || !node.height) {
    return null;
  }

  const handleResizeEnd = (event: unknown, size: ResizeParams) => {
    resize.onResizeEnd(event, size);
    // the press landed outside the node and left focus on the page, where the canvas keys do nothing;
    // without scrolling, since a large pool's corner can be the only part of it in view
    elementOn(store.getState().domNode, id)?.focus({ preventScroll: true });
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
          style={{
            width: HIT_SIZE / zoom,
            height: HIT_SIZE / zoom,
            border: 'none',
            background: 'transparent',
            pointerEvents: 'all',
          }}
          onResizeEnd={handleResizeEnd}
          onResizeStart={resize.onResizeStart}>
          <span
            className="tw:absolute tw:top-1/2 tw:left-1/2 tw:border-solid tw:border-utility-brand-600 tw:bg-primary tw:pointer-events-none"
            style={{
              borderRadius: 3 / zoom,
              borderWidth: 1.5 / zoom,
              boxSizing: 'border-box',
              height: DOT_SIZE / zoom,
              transform: `translate(calc(-50% - ${
                DOT_INSET / zoom
              }px), calc(-50% - ${DOT_INSET / zoom}px))`,
              width: DOT_SIZE / zoom,
            }}
          />
        </NodeResizeControl>
      </div>
    </EdgeLabelRenderer>
  );
};
