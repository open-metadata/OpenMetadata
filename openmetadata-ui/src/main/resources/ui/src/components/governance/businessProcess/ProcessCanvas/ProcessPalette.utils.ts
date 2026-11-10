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
import {
  DiShape,
  EventDefinitionKind,
  ShapeInfo,
  ShapeKind,
} from './bpmn.types';
import {
  AddKind,
  ADD_KIND_SIZES,
  CATCH_EVENT_DEFINITIONS,
  PaletteGroup,
} from './bpmnEdit.constants';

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

const GLYPH_SIZES: Partial<Record<AddKind, readonly [number, number]>> = {
  lane: [110, 44],
  subProcess: [88, 56],
  textAnnotation: [80, 40],
};

const CATCH_DEFINITION_OF: Partial<Record<AddKind, EventDefinitionKind>> = {
  intermediateTimer: 'timer',
  intermediateMessage: 'message',
};

const catchDefinition = (kind: AddKind) => CATCH_DEFINITION_OF[kind] ?? 'none';

/** What the shape glyph needs to draw a palette entry as a small icon. */
export const paletteGlyph = (
  kind: AddKind
): { info: ShapeInfo; shape: DiShape } => {
  const [width, height] = GLYPH_SIZES[kind] ?? ADD_KIND_SIZES[kind];
  const shapeKind = (
    kind in CATCH_EVENT_DEFINITIONS ? 'intermediateCatchEvent' : kind
  ) as ShapeKind;
  const isEvent = shapeKind.endsWith('Event');

  return {
    info: {
      id: kind,
      kind: shapeKind,
      laneIds: [],
      isCollection: false,
      isParallelEventGateway: false,
      event: isEvent
        ? {
            definition: catchDefinition(kind),
            isInterrupting: true,
            isParallelMultiple: false,
          }
        : undefined,
    },
    shape: {
      elementId: kind,
      bounds: { x: 0, y: 0, width, height },
      isExpanded: false,
      isHorizontal: true,
      isMarkerVisible: kind === 'exclusiveGateway',
    },
  };
};
