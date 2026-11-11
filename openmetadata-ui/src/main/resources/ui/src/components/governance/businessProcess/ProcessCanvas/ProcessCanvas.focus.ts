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

const ELEMENTS = '.react-flow__node, .react-flow__edge';
const EDGE_TEST_ID_PREFIX = 'rf__edge-';
const CONTROLS = '.react-flow__panel button:not([disabled])';

type CanvasElement = HTMLElement | SVGElement;

const idOf = (el: CanvasElement) => {
  const edgeTestId = el.getAttribute('data-testid') ?? '';

  return (
    el.dataset.id ??
    (edgeTestId.startsWith(EDGE_TEST_ID_PREFIX)
      ? edgeTestId.slice(EDGE_TEST_ID_PREFIX.length)
      : undefined)
  );
};

const allElements = (host: HTMLElement | null) =>
  Array.from(host?.querySelectorAll<CanvasElement>(ELEMENTS) ?? []);

/** Compared, not put in a selector: a BPMN id read from a file may hold characters a selector cannot. */
export const elementOn = (host: HTMLElement | null, id: string) =>
  allElements(host).find((el) => idOf(el) === id);

/** The canvas elements in DOM order and where the one being deleted sits, read before it goes. */
export interface FocusSnapshot {
  ids: string[];
  index: number;
  deletedId: string;
}

export const snapshotBeforeDelete = (
  host: HTMLElement | null,
  deletedId: string
): FocusSnapshot => {
  const ids = allElements(host).flatMap((el) => idOf(el) ?? []);

  return { ids, index: ids.indexOf(deletedId), deletedId };
};

/**
 * Where focus goes once the deleted element and anything deleted with it are gone: the next element
 * left in DOM order, else the previous one, else a canvas control, so focus never falls to `<body>`.
 */
export const focusAfterDelete = (
  host: HTMLElement | null,
  { ids, index }: FocusSnapshot
) => {
  const after = ids.slice(index + 1);
  const before = ids.slice(0, Math.max(index, 0)).reverse();
  const neighbour = [...after, ...before]
    .map((id) => elementOn(host, id))
    .find(Boolean);

  (
    neighbour ??
    host?.querySelector<HTMLElement>(CONTROLS) ??
    undefined
  )?.focus();
};

/** React Flow drops an element a render after the model does, so wait for it to go; the wait is bounded. */
export const isDeleteRendered = (
  host: HTMLElement | null,
  { deletedId }: FocusSnapshot
) => !elementOn(host, deletedId);
