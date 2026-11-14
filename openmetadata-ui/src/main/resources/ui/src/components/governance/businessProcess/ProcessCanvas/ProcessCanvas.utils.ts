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
import { startCase } from 'lodash';
import {
  Bounds,
  BpmnDiagram,
  BpmnModel,
  BpmnParseResult,
  EdgeInfo,
  Point,
  ShapeInfo,
} from './bpmn.types';
import {
  AddKind,
  GRID_SIZE,
  MAX_FIT_ZOOM,
  MIN_FIT_ZOOM,
  PALETTE_GROUPS,
} from './bpmnEdit.constants';
import { polylineMidpoint } from './BpmnGlyphs.utils';

const KIND_LABELS: Record<string, string> = {
  startEvent: 'label.start-event',
  endEvent: 'label.end-event',
  intermediateCatchEvent: 'label.intermediate-event',
  intermediateThrowEvent: 'label.intermediate-event',
  task: 'label.task',
  userTask: 'label.user-task',
  serviceTask: 'label.service-task',
  scriptTask: 'label.script-task',
  sendTask: 'label.send-task',
  receiveTask: 'label.receive-task',
  manualTask: 'label.manual-task',
  businessRuleTask: 'label.business-rule',
  subProcess: 'label.sub-process',
  exclusiveGateway: 'label.exclusive-gateway',
  parallelGateway: 'label.parallel-gateway',
  inclusiveGateway: 'label.inclusive-gateway',
  eventBasedGateway: 'label.event-based-gateway',
  dataObjectReference: 'label.data-object',
  dataStoreReference: 'label.data-store',
  textAnnotation: 'label.annotation',
  lane: 'label.lane',
  participant: 'label.pool',
  sequenceFlow: 'label.sequence-flow',
};

const eventLabel = (info: ShapeInfo): string | undefined => {
  if (!info.kind.startsWith('intermediate')) {
    return undefined;
  }
  const definition = info.event?.definition;

  if (definition === 'timer') {
    return 'label.timer-event';
  }

  return definition === 'message' ? 'label.message-event' : undefined;
};

/** Why a document did not parse: our own finding in the user's language, or the browser parser's detail as it is. */
export const parseFailureText = (
  failure: Extract<BpmnParseResult, { ok: false }>,
  t: TFunction
): string =>
  failure.reason === 'notBpmn'
    ? t('message.bpmn-root-not-definitions')
    : failure.error;

/** "User task: Validate order", or the type alone for an element without a name. */
export const accessibleName = (
  info: ShapeInfo | EdgeInfo,
  t: TFunction
): string => {
  const key =
    ('event' in info ? eventLabel(info) : undefined) ?? KIND_LABELS[info.kind];
  const type = key ? t(key) : startCase(info.kind);

  return info.name ? `${type}: ${info.name}` : type;
};

export const snapTo = (value: number, isOn: boolean): number =>
  isOn ? Math.round(value / GRID_SIZE) * GRID_SIZE : Math.round(value);

export type Viewport = readonly [x: number, y: number, zoom: number];

export const toScreen = (point: Point, [x, y, zoom]: Viewport): Point => ({
  x: point.x * zoom + x,
  y: point.y * zoom + y,
});

export type RenamePlacement = 'center' | 'below' | 'lane' | 'edge';

const CENTERED_NAME_KINDS: ReadonlySet<string> = new Set([
  'task',
  'userTask',
  'serviceTask',
  'scriptTask',
  'sendTask',
  'receiveTask',
  'manualTask',
  'businessRuleTask',
  'callActivity',
  'subProcess',
  'adHocSubProcess',
  'transaction',
  'textAnnotation',
]);

const LANE_NAME_OFFSET: Point = { x: 36, y: 8 };

/** Where the rename field goes and how it hangs off that point: inside activities, below the rest. */
export const renameAnchor = (
  model: BpmnModel,
  diagram: BpmnDiagram,
  id: string
): { anchor: Point; placement: RenamePlacement; width: number } | undefined => {
  const shape = diagram.shapes.find((s) => s.elementId === id);
  const info = model.shapes.get(id);
  if (shape && info) {
    const { x, y, width, height } = shape.bounds;
    if (info.kind === 'lane' || info.kind === 'participant') {
      return {
        anchor: { x: x + LANE_NAME_OFFSET.x, y: y + LANE_NAME_OFFSET.y },
        placement: 'lane',
        width,
      };
    }

    return CENTERED_NAME_KINDS.has(info.kind)
      ? {
          anchor: { x: x + width / 2, y: y + height / 2 },
          placement: 'center',
          width,
        }
      : {
          anchor: { x: x + width / 2, y: y + height },
          placement: 'below',
          width,
        };
  }
  const edge = diagram.edges.find((e) => e.elementId === id);

  return edge && edge.points.length > 0
    ? { anchor: polylineMidpoint(edge.points), placement: 'edge', width: 0 }
    : undefined;
};

const UNNAMED_KINDS: ReadonlySet<AddKind> = new Set([
  'startEvent',
  'endEvent',
  'intermediateCatchEvent',
  'intermediateThrowEvent',
  'intermediateTimer',
  'intermediateMessage',
  'exclusiveGateway',
  'parallelGateway',
  'inclusiveGateway',
  'eventBasedGateway',
]);

/** A new element starts named by its type, except events and gateways, which start unnamed. */
export const defaultElementName = (
  kind: AddKind,
  t: TFunction
): string | undefined => {
  if (UNNAMED_KINDS.has(kind)) {
    return undefined;
  }
  const label =
    kind === 'participant'
      ? 'label.pool'
      : PALETTE_GROUPS.flatMap((g) => g.items).find((i) => i.kind === kind)
          ?.label;

  return label ? t(label) : undefined;
};

export interface ViewportBox {
  x: number;
  y: number;
  zoom: number;
}

/**
 * The viewport that shows every box with a margin of 90px left, 20px top and right, 26px below. The zoom stays
 * between 0.3 and 1.25, and the diagram sits centered across and in the area above a 40px strip at the bottom.
 */
export const fitViewport = (
  boxes: readonly Bounds[],
  size: { width: number; height: number }
): ViewportBox => {
  if (boxes.length === 0) {
    return { x: size.width / 2, y: size.height / 2, zoom: 1 };
  }
  const left = Math.min(...boxes.map((b) => b.x - 90));
  const top = Math.min(...boxes.map((b) => b.y - 20));
  const right = Math.max(...boxes.map((b) => b.x + b.width + 20));
  const bottom = Math.max(...boxes.map((b) => b.y + b.height + 26));
  const zoom = Math.max(
    MIN_FIT_ZOOM,
    Math.min(
      MAX_FIT_ZOOM,
      (size.width - 96) / (right - left),
      (size.height - 140) / (bottom - top)
    )
  );

  return {
    x: (size.width - (right - left) * zoom) / 2 - left * zoom,
    y: (size.height - 40 - (bottom - top) * zoom) / 2 - top * zoom,
    zoom,
  };
};

/** The shape under the pointer that a connection being drawn would end on: anything but its own source. */
export const connectTargetId = (
  connecting: { from: string } | undefined,
  hoveredId: string | undefined
): string | undefined =>
  connecting && hoveredId !== connecting.from ? hoveredId : undefined;
