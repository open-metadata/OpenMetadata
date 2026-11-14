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

import { TFunction } from 'i18next';
import { AddKind, AppendKind, PaletteGroup } from './bpmnEdit.constants';

/** The groups with only the items whose label or hint contains the query, ignoring case. */
export const filterPalette = (
  groups: readonly PaletteGroup[],
  query: string,
  t: TFunction
): PaletteGroup[] => {
  const needle = query.trim().toLowerCase();
  if (!needle) {
    return [...groups];
  }

  return groups
    .map((group) => ({
      ...group,
      items: group.items.filter(({ label, hint }) =>
        `${t(label)} ${t(hint)}`.toLowerCase().includes(needle)
      ),
    }))
    .filter((group) => group.items.length > 0);
};

export interface PaletteGlyph {
  d: string;
  /** stroke width in the 24 box */
  strokeWidth: number;
  /** a complete tailwind stroke class, spelled out so the compiler finds it */
  strokeClass: string;
  /** places a 16 box task marker in the 24 box */
  transform?: string;
}

const GRAY = 'tw:stroke-utility-gray-700';
const SUCCESS = 'tw:stroke-utility-success-600';
const ERROR = 'tw:stroke-utility-error-600';
const WARNING = 'tw:stroke-utility-warning-600';
const GATEWAY_DIAMOND = 'M12 2.5L21.5 12 12 21.5 2.5 12z';
const MARKER_TRANSFORM = 'translate(2 2) scale(1.25)';

const glyph = (
  d: string,
  strokeWidth: number,
  strokeClass = GRAY
): PaletteGlyph => ({ d, strokeWidth, strokeClass });

const marker = (d: string): PaletteGlyph => ({
  d,
  strokeWidth: 1.3,
  strokeClass: GRAY,
  transform: MARKER_TRANSFORM,
});

const TASK_BODY =
  'M4 6h16a2.5 2.5 0 0 1 2.5 2.5v7A2.5 2.5 0 0 1 20 18H4a2.5 2.5 0 0 1-2.5-2.5v-7A2.5 2.5 0 0 1 4 6z';

/** The prototype's 24 box icons for the palette, the context pad and the properties panel. */
const PALETTE_GLYPHS: Record<AddKind, PaletteGlyph> = {
  startEvent: glyph('M12 4a8 8 0 1 1 0 16 8 8 0 0 1 0-16z', 1.6, SUCCESS),
  intermediateTimer: glyph(
    'M12 3a9 9 0 1 1 0 18 9 9 0 0 1 0-18zM12 5.5a6.5 6.5 0 1 1 0 13 6.5 6.5 0 0 1 0-13zM12 8.5V12l2.2 1.4',
    1.3
  ),
  intermediateMessage: glyph(
    'M12 3a9 9 0 1 1 0 18 9 9 0 0 1 0-18zM12 5.5a6.5 6.5 0 1 1 0 13 6.5 6.5 0 0 1 0-13zM8.8 9.8h6.4v4.6H8.8zM8.8 9.8l3.2 2.5 3.2-2.5',
    1.2
  ),
  endEvent: glyph('M12 5a7 7 0 1 1 0 14 7 7 0 0 1 0-14z', 3, ERROR),
  intermediateCatchEvent: glyph(
    'M12 3a9 9 0 1 1 0 18 9 9 0 0 1 0-18zM12 5.5a6.5 6.5 0 1 1 0 13 6.5 6.5 0 0 1 0-13z',
    1.3
  ),
  intermediateThrowEvent: glyph(
    'M12 3a9 9 0 1 1 0 18 9 9 0 0 1 0-18zM12 5.5a6.5 6.5 0 1 1 0 13 6.5 6.5 0 0 1 0-13z',
    1.3
  ),
  task: glyph(TASK_BODY, 1.5),
  userTask: marker(
    'M8 7.5a2.75 2.75 0 1 0 0-5.5 2.75 2.75 0 0 0 0 5.5zM2.5 14.5c.5-2.7 2.7-4.3 5.5-4.3s5 1.6 5.5 4.3'
  ),
  serviceTask: marker(
    'M8 5.5a2.5 2.5 0 1 0 0 5 2.5 2.5 0 0 0 0-5zM8 1.5v2M8 12.5v2M1.5 8h2M12.5 8h2M3.4 3.4l1.4 1.4M11.2 11.2l1.4 1.4M3.4 12.6l1.4-1.4M11.2 4.8l1.4-1.4'
  ),
  scriptTask: marker('M4.5 1.5h7l2 2v11h-9zM6.5 5.5h5M6.5 8.5h5M6.5 11.5h3'),
  businessRuleTask: marker('M1.5 2.5h13v11h-13zM1.5 6h13M5.5 6v7.5'),
  manualTask: marker(
    'M4.5 8V4a1 1 0 0 1 2 0v3.5M6.5 7V2.8a1 1 0 0 1 2 0V7M8.5 7V3.5a1 1 0 0 1 2 0V8M10.5 8V5.5a1 1 0 0 1 2 0V10c0 2.6-1.9 4.5-4.5 4.5S3.5 12.6 3.5 10V8.5a1 1 0 0 1 1-1'
  ),
  sendTask: marker('M1.5 4h13v9h-13zM1.5 4L8 9l6.5-5'),
  receiveTask: marker(
    'M1.5 4h13v9h-13zM1.5 4L8 9l6.5-5M1.5 13l5-4.3M14.5 13l-5-4.3'
  ),
  subProcess: glyph(
    'M4 4h16a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2zM9.5 13h5v5h-5zM12 14v3M10.5 15.5h3',
    1.4
  ),
  exclusiveGateway: glyph(
    `${GATEWAY_DIAMOND}M9.6 9.6l4.8 4.8M14.4 9.6l-4.8 4.8`,
    1.5,
    WARNING
  ),
  parallelGateway: glyph(`${GATEWAY_DIAMOND}M12 8.5v7M8.5 12h7`, 1.5, WARNING),
  inclusiveGateway: glyph(
    `${GATEWAY_DIAMOND}M12 8.8a3.2 3.2 0 1 1 0 6.4 3.2 3.2 0 0 1 0-6.4z`,
    1.5,
    WARNING
  ),
  eventBasedGateway: glyph(
    `${GATEWAY_DIAMOND}M12 8.3a3.7 3.7 0 1 1 0 7.4 3.7 3.7 0 0 1 0-7.4z`,
    1.5,
    WARNING
  ),
  dataObjectReference: glyph('M6 2.5h8.5L19 7v14.5H6zM14.5 2.5V7H19', 1.5),
  dataStoreReference: glyph(
    'M4 6c0-3 16-3 16 0v12c0 3-16 3-16 0zM4 6c0 3 16 3 16 0',
    1.5
  ),
  textAnnotation: glyph('M9 4H5v16h4M12 9h7M12 13h7M12 17h4', 1.5),
  participant: glyph('M2 5h20v14H2zM6 5v14', 1.5),
  lane: glyph('M2 5h20v14H2zM6 5v14M6 12h16', 1.5),
};

/** What a palette entry, a context pad action or the panel header draws for an element kind. */
export const paletteGlyph = (kind: AddKind): PaletteGlyph =>
  PALETTE_GLYPHS[kind];

/** The prototype's context pad draws heavier task and gateway strokes, and its user task inside a task body. */
const PAD_GLYPHS: Record<AppendKind, PaletteGlyph> = {
  task: { ...PALETTE_GLYPHS.task, strokeWidth: 1.6 },
  userTask: glyph(
    `${TASK_BODY}M12 11.2a1.7 1.7 0 1 0 0-3.4 1.7 1.7 0 0 0 0 3.4zM9 15.5c.4-1.5 1.5-2.4 3-2.4s2.6.9 3 2.4`,
    1.5
  ),
  exclusiveGateway: { ...PALETTE_GLYPHS.exclusiveGateway, strokeWidth: 1.6 },
  endEvent: PALETTE_GLYPHS.endEvent,
};

export const padGlyph = (kind: AppendKind): PaletteGlyph => PAD_GLYPHS[kind];
