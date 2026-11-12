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
import { resizedShape } from './ProcessCanvas.graph';

/**
 * The handlers of a shape's resize handle. React Flow ends every press on a handle with a resize, and
 * sizes it from the browser's whole-pixel measure of the node, so a press that moved nothing would
 * store a fractional size rounded. Only a resize that ends elsewhere than it started is reported.
 */
export const useShapeResize = (
  id: string,
  onResize: ((move: ShapeMove) => void) | undefined
) => {
  const { getNodes } = useReactFlow();
  const start = useRef<ResizeParams>();

  return {
    onResizeStart: (_: unknown, params: ResizeParams) => {
      start.current = params;
    },
    onResizeEnd: (_: unknown, params: ResizeParams) => {
      if (!isEqual(params, start.current)) {
        onResize?.(resizedShape(id, params, getNodes()));
      }
    },
  };
};
