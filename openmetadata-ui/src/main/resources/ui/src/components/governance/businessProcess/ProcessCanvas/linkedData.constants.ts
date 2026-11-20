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

import { createContext } from 'react';
import { DataHealth, LinkedDataMark } from './ProcessCanvas.types';

/** The marks the canvas draws, for its nodes to read without a graph rebuild when health arrives. */
export const LinkedDataContext = createContext<
  ReadonlyMap<string, LinkedDataMark> | undefined
>(undefined);

export const LINKED_DATA_HEALTHS: readonly DataHealth[] = [
  'pass',
  'warn',
  'fail',
];

export const HEALTH_LABEL_KEYS: Record<DataHealth, string> = {
  pass: 'label.passing',
  warn: 'label.warning',
  fail: 'label.failing',
};

export const HEALTH_BADGE_COLORS = {
  pass: 'success',
  warn: 'warning',
  fail: 'error',
} as const satisfies Record<DataHealth, string>;

/** Classes for each health: a solid dot, the ring around a step, and a tinted chip or callout. */
export const HEALTH_CLASSES: Record<
  DataHealth,
  { dot: string; ring: string; border: string; text: string; tint: string }
> = {
  pass: {
    dot: 'tw:bg-utility-success-500',
    ring: 'tw:border-transparent',
    border: 'tw:border-secondary',
    text: 'tw:text-secondary',
    tint: 'tw:bg-utility-success-50',
  },
  warn: {
    dot: 'tw:bg-utility-warning-500',
    ring: 'tw:border-utility-warning-400',
    border: 'tw:border-utility-warning-200',
    text: 'tw:text-utility-warning-700',
    tint: 'tw:bg-utility-warning-50',
  },
  fail: {
    dot: 'tw:bg-utility-error-500',
    ring: 'tw:border-utility-error-500',
    border: 'tw:border-utility-error-200',
    text: 'tw:text-utility-error-700',
    tint: 'tw:bg-utility-error-50',
  },
};

/** How many of an element's assets are named under it on the canvas. */
export const MAX_CANVAS_CHIPS = 3;
