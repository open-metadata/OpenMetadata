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

import { clamp } from 'lodash';

export interface ContentsEntry {
  /** Its place among the headings, since two may say the same. */
  id: string;
  text: string;
  level: 'heading' | 'smallHeading' | 'title';
}

const HEADINGS = '.ProseMirror :is(h1, h2, h3, h4, h5, h6)';
const LARGE_HEADINGS = new Set(['H1', 'H2']);
/** A heading counts as reached a little before it touches the top. */
const REACHED = 90;
const RAIL_HEIGHT = 420;
const LINE_HEIGHT = 2;

/** The headings that are on screen and say something, in the order they are read. */
export const findHeadings = (root: HTMLElement): HTMLElement[] =>
  [...root.querySelectorAll<HTMLElement>(HEADINGS)].filter(
    (heading) =>
      heading.offsetParent !== null && Boolean(heading.textContent?.trim())
  );

export const toEntry = (
  heading: HTMLElement,
  index: number
): ContentsEntry => ({
  id: `heading-${index}`,
  text: heading.textContent ?? '',
  level: LARGE_HEADINGS.has(heading.tagName) ? 'heading' : 'smallHeading',
});

/** How many headings were reached, which is also the place of the entry being read after the title. */
export const countReached = (tops: number[]): number =>
  tops.findLastIndex((top) => top <= REACHED) + 1;

/** The space between the lines, which get closer as there are more of them. */
export const getLineGap = (count: number): number =>
  clamp(Math.floor(RAIL_HEIGHT / count) - LINE_HEIGHT, 3, 9);
