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
import {
  focusAfterDelete,
  FocusSnapshot,
  isDeleteRendered,
  snapshotBeforeDelete,
} from './ProcessCanvas.focus';
import { KeyAction, keyActionOf } from './ProcessCanvas.keys';
import { ProcessCanvasEdit } from './ProcessCanvas.types';

interface CanvasKeys {
  edit?: ProcessCanvasEdit;
  hostRef: RefObject<HTMLElement>;
  model: BpmnModel;
  selectedElementId?: string;
  isConnecting: boolean;
  onConnect: (targetId: string) => void;
  onSelectElement?: (elementId: string | undefined) => void;
  onRename: (id: string) => void;
  onEscape: () => void;
}

const MAX_FOCUS_FRAMES = 10;

const isFocusLost = () =>
  !document.activeElement || document.activeElement === document.body;

const run = (
  action: KeyAction,
  { edit, onSelectElement, onRename, onEscape, onConnect }: CanvasKeys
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
    case 'connect':
      return onConnect(action.id);
    case 'nudge':
      return edit.onNudge(action.id, action.dx, action.dy);
    default:
  }
};

/** Keyboard editing on the document; off while typing or with focus outside the canvas, except undo and redo. */
/** Returns the delete that keeps focus on the canvas, which the context pad calls as the Delete key does. */
export const useCanvasKeys = (props: CanvasKeys) => {
  const latest = useRef(props);
  latest.current = props;
  const isEditing = Boolean(props.edit);
  const pendingFocus = useRef<FocusSnapshot>();

  const deleteElement = useCallback((id: string) => {
    const { edit, hostRef } = latest.current;
    pendingFocus.current = snapshotBeforeDelete(hostRef.current, id);
    edit?.onDelete(id);
  }, []);

  // The deleted element unmounts with the model change and focus falls to <body>; move it after the re-render.
  useEffect(() => {
    const snapshot = pendingFocus.current;
    if (!snapshot) {
      return undefined;
    }
    pendingFocus.current = undefined;
    let framesLeft = MAX_FOCUS_FRAMES;
    // React Flow drops the element, then shows the rest only once it has measured them, and a hidden node
    // cannot take focus; so retry each frame, bounded, until focus has left <body>.
    const settle = () => {
      const host = latest.current.hostRef.current;
      if (isDeleteRendered(host, snapshot) && isFocusLost()) {
        focusAfterDelete(host, snapshot);
      }
      const isSettled = isDeleteRendered(host, snapshot) && !isFocusLost();
      if (!isSettled && framesLeft-- > 0) {
        requestAnimationFrame(settle);
      }
    };
    requestAnimationFrame(settle);

    return undefined;
  }, [props.model]);

  useEffect(() => {
    if (!isEditing) {
      return;
    }
    const listener = (event: KeyboardEvent) => {
      pendingFocus.current = undefined;
      const { hostRef, isConnecting, model, selectedElementId } =
        latest.current;
      const action = keyActionOf(event, {
        host: hostRef.current,
        selectedId: selectedElementId,
        isConnecting,
        isShapeSelected: Boolean(
          selectedElementId && model.shapes.has(selectedElementId)
        ),
      });
      if (action) {
        if (action.type !== 'escape') {
          event.preventDefault();
        }
        if (action.type === 'delete') {
          deleteElement(action.id);
        } else {
          run(action, latest.current);
        }
      }
    };
    document.addEventListener('keydown', listener);

    return () => document.removeEventListener('keydown', listener);
  }, [isEditing, deleteElement]);

  return { deleteElement };
};
