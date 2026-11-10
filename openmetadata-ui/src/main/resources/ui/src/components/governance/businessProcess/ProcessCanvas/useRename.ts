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

import { RefObject, useCallback, useState } from 'react';
import { BpmnModel } from './bpmn.types';
import { ProcessCanvasEdit, Renaming } from './ProcessCanvas.types';

/** Compared, not put in a selector: a BPMN id read from a file may hold characters a selector cannot. */
const elementOn = (host: HTMLElement | null, id: string) =>
  Array.from(
    host?.querySelectorAll<HTMLElement | SVGElement>(
      '.react-flow__node, .react-flow__edge'
    ) ?? []
  ).find(
    (el) =>
      el.dataset.id === id ||
      el.getAttribute('data-testid') === `rf__edge-${id}`
  );

/** The element being renamed inline, started from its current name. */
export const useRename = (
  model: BpmnModel,
  hostRef: RefObject<HTMLElement>,
  edit?: ProcessCanvasEdit
) => {
  const [renaming, setRenaming] = useState<Renaming>();

  const startRename = useCallback(
    (id: string) => {
      if (edit) {
        setRenaming({
          id,
          name: (model.shapes.get(id) ?? model.edges.get(id))?.name ?? '',
        });
      }
    },
    [edit, model]
  );

  const stopRename = useCallback(() => setRenaming(undefined), []);

  const focusRenamed = useCallback(
    (id: string) => elementOn(hostRef.current, id)?.focus(),
    [hostRef]
  );

  return { renaming, startRename, stopRename, focusRenamed };
};
