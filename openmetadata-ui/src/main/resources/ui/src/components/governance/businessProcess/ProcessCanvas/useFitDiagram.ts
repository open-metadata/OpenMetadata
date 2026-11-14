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

import { RefObject, useCallback } from 'react';
import { ReactFlowInstance, useReactFlow } from 'reactflow';
import { BpmnDiagram } from './bpmn.types';
import { fitViewport } from './ProcessCanvas.utils';

/**
 * Brings the diagram into view with the prototype's margins. A browser that has laid nothing out gives
 * the host no size, and the view then stays where it is. React Flow hands its own instance to `onInit`,
 * which is ready before the hook's.
 */
export const useFitDiagram = (
  hostRef: RefObject<HTMLElement>,
  diagram: BpmnDiagram
) => {
  const { setViewport } = useReactFlow();

  return useCallback(
    (flow: Pick<ReactFlowInstance, 'setViewport'> = { setViewport }) => {
      const rect = hostRef.current?.getBoundingClientRect();
      if (rect?.width && rect.height) {
        flow.setViewport(
          fitViewport(
            diagram.shapes.map((s) => s.bounds),
            rect
          )
        );
      }
    },
    [diagram, hostRef, setViewport]
  );
};
