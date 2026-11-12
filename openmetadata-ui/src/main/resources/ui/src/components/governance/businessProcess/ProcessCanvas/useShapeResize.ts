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
import { isEqual } from 'lodash';
import { useRef } from 'react';
import { ResizeParams, useReactFlow } from 'reactflow';
import { ShapeMove } from './bpmn.types';
import { ShapeNodeData } from './bpmnFlow.utils';
import { resizedBounds } from './ProcessCanvas.graph';

/**
 * The handlers of a shape's resize handle. React Flow ends every press on a handle with a resize, so only a resize
 * that ends elsewhere than it started is reported, as its change to the diagram's own bounds.
 */
export const useShapeResize = (
  id: string,
  onResize: ((move: ShapeMove) => void) | undefined
) => {
  const { getNode } = useReactFlow<ShapeNodeData>();
  const start = useRef<ResizeParams>();

  return {
    onResizeStart: (_: unknown, params: ResizeParams) => {
      start.current = params;
    },
    onResizeEnd: (_: unknown, params: ResizeParams) => {
      const bounds = getNode(id)?.data.shape.bounds;
      if (bounds && start.current && !isEqual(params, start.current)) {
        onResize?.({
          id,
          bounds: resizedBounds(bounds, start.current, params),
        });
      }
    },
  };
};
