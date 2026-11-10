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

import { RefObject, useEffect, useRef } from 'react';
import { BpmnModel } from './bpmn.types';
import { KeyAction, keyActionOf } from './ProcessCanvas.keys';
import { ProcessCanvasEdit } from './ProcessCanvas.types';

interface CanvasKeys {
  edit?: ProcessCanvasEdit;
  hostRef: RefObject<HTMLElement>;
  model: BpmnModel;
  selectedElementId?: string;
  onSelectElement?: (elementId: string | undefined) => void;
  onRename: (id: string) => void;
  onEscape: () => void;
}

const run = (
  action: KeyAction,
  { edit, onSelectElement, onRename, onEscape }: CanvasKeys
) => {
  if (!edit) {
    return;
  }
  switch (action.type) {
    case 'undo':
      return edit.onUndo();
    case 'redo':
      return edit.onRedo();
    case 'escape':
      onEscape();

      return onSelectElement?.(undefined);
    case 'select':
      return onSelectElement?.(action.id);
    case 'rename':
      return onRename(action.id);
    case 'delete':
      return edit.onDelete(action.id);
    case 'nudge':
      return edit.onNudge(action.id, action.dx, action.dy);
    default:
  }
};

/** Keyboard editing on the document, off while typing and outside the canvas; undo and redo work anywhere. */
export const useCanvasKeys = (props: CanvasKeys) => {
  const latest = useRef(props);
  latest.current = props;
  const isEditing = Boolean(props.edit);

  useEffect(() => {
    if (!isEditing) {
      return;
    }
    const listener = (event: KeyboardEvent) => {
      const { hostRef, model, selectedElementId } = latest.current;
      const action = keyActionOf(event, {
        host: hostRef.current,
        selectedId: selectedElementId,
        isShapeSelected: Boolean(
          selectedElementId && model.shapes.has(selectedElementId)
        ),
      });
      if (action) {
        if (action.type !== 'escape') {
          event.preventDefault();
        }
        run(action, latest.current);
      }
    };
    document.addEventListener('keydown', listener);

    return () => document.removeEventListener('keydown', listener);
  }, [isEditing]);
};
