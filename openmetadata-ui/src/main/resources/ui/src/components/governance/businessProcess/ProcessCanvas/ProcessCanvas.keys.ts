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

import { NUDGE_STEP, NUDGE_STEP_LARGE } from './bpmnEdit.constants';

export type KeyAction =
  | { type: 'undo' | 'redo' | 'escape' | 'none' }
  | { type: 'select' | 'rename' | 'delete' | 'connect'; id: string }
  | { type: 'nudge'; id: string; dx: number; dy: number };

export interface KeyScope {
  host?: HTMLElement | null;
  selectedId?: string;
  isShapeSelected: boolean;
  /** Connect was started and the next activated node is its target */
  isConnecting?: boolean;
}

const TYPING_TARGETS =
  'input, textarea, select, [contenteditable], [role="dialog"], [role="textbox"], [role="combobox"], [role="listbox"]';
const CANVAS_TARGETS =
  '.react-flow__node, .react-flow__edge, .react-flow__pane, .react-flow__renderer';
const DELETE_KEYS = ['Delete', 'Backspace'];

const historyAction = (event: KeyboardEvent): KeyAction | undefined => {
  const key = event.key.toLowerCase();
  if (!(event.metaKey || event.ctrlKey) || !['z', 'y'].includes(key)) {
    return undefined;
  }

  return { type: key === 'y' || event.shiftKey ? 'redo' : 'undo' };
};

const isInCanvas = (target: HTMLElement, host?: HTMLElement | null) =>
  Boolean(host?.contains(target) && target.closest(CANVAS_TARGETS));

/** After a rename or a click on empty space the browser leaves focus on the body, where nudging still applies. */
const isOnCanvas = (target: HTMLElement, host?: HTMLElement | null) =>
  target === document.body || isInCanvas(target, host);

const nudgeAction = (event: KeyboardEvent, id: string): KeyAction => {
  const step = event.shiftKey ? NUDGE_STEP_LARGE : NUDGE_STEP;

  return {
    type: 'nudge',
    id,
    dx: { ArrowLeft: -step, ArrowRight: step }[event.key] ?? 0,
    dy: { ArrowUp: -step, ArrowDown: step }[event.key] ?? 0,
  };
};

const activateAction = (
  event: KeyboardEvent,
  focusedId: string | undefined,
  selectedId: string | undefined
): KeyAction | undefined => {
  const id = focusedId ?? selectedId;
  if (!id) {
    return undefined;
  }
  if (id !== selectedId) {
    return { type: 'select', id };
  }

  return event.key === 'Enter' ? { type: 'rename', id } : { type: 'none' };
};

const activationAction = (
  event: KeyboardEvent,
  target: HTMLElement,
  { selectedId, isConnecting }: KeyScope
): KeyAction | undefined => {
  const focusedId =
    target.closest<HTMLElement>('.react-flow__node')?.dataset.id;
  if (isConnecting && focusedId) {
    return { type: 'connect', id: focusedId };
  }

  return activateAction(event, focusedId, selectedId);
};

const selectionAction = (
  event: KeyboardEvent,
  target: HTMLElement,
  { host, selectedId, isShapeSelected }: KeyScope
): KeyAction | undefined => {
  if (!selectedId) {
    return undefined;
  }
  if (DELETE_KEYS.includes(event.key)) {
    return isInCanvas(target, host)
      ? { type: 'delete', id: selectedId }
      : undefined;
  }

  return isShapeSelected && event.key.startsWith('Arrow')
    ? nudgeAction(event, selectedId)
    : undefined;
};

const canvasAction = (
  event: KeyboardEvent,
  target: HTMLElement,
  scope: KeyScope
): KeyAction | undefined => {
  if (event.key === 'Escape') {
    return { type: 'escape' };
  }

  return event.key === 'Enter' || event.key === ' '
    ? activationAction(event, target, scope)
    : selectionAction(event, target, scope);
};

/** What a key press means: nothing while typing; off the canvas only undo and redo; Delete needs focus in it. */
export const keyActionOf = (
  event: KeyboardEvent,
  scope: KeyScope
): KeyAction | undefined => {
  const target = event.target as HTMLElement;
  if (target.closest(TYPING_TARGETS)) {
    return undefined;
  }
  const history = historyAction(event);
  if (history) {
    return history;
  }
  const isPlain = !(event.metaKey || event.ctrlKey || event.altKey);

  return isPlain && isOnCanvas(target, scope.host)
    ? canvasAction(event, target, scope)
    : undefined;
};
