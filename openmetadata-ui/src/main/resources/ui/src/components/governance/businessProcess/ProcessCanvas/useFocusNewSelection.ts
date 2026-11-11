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

import { RefObject, useCallback, useEffect, useRef } from 'react';
import { BpmnModel } from './bpmn.types';
import { elementOn } from './ProcessCanvas.focus';

const MAX_FOCUS_FRAMES = 10;

/**
 * An add or an append selects the new element, but the click or drop that made it left focus on the
 * palette, the pad or the page, where Delete and the arrow keys are ignored. `focusNextSelection` arms
 * the move: once the selection differs from what it was and React Flow has drawn the element, focus goes
 * there. React Flow draws a frame late, so the wait is bounded.
 */
export const useFocusNewSelection = (
  hostRef: RefObject<HTMLElement>,
  model: BpmnModel,
  selectedElementId?: string
) => {
  const armedFrom = useRef<{ id?: string }>();
  const latestSelected = useRef(selectedElementId);
  latestSelected.current = selectedElementId;

  const focusNextSelection = useCallback(() => {
    armedFrom.current = { id: latestSelected.current };
  }, []);

  useEffect(() => {
    const armed = armedFrom.current;
    if (!armed || !selectedElementId || selectedElementId === armed.id) {
      return undefined;
    }
    armedFrom.current = undefined;
    let framesLeft = MAX_FOCUS_FRAMES;
    let frame = 0;
    const settle = () => {
      const element = elementOn(hostRef.current, selectedElementId);
      element?.focus();
      if (document.activeElement !== element && framesLeft-- > 0) {
        frame = requestAnimationFrame(settle);
      }
    };
    frame = requestAnimationFrame(settle);

    return () => cancelAnimationFrame(frame);
  }, [model, selectedElementId, hostRef]);

  return focusNextSelection;
};
