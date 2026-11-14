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

import {
  EVENT_KINDS,
  GATEWAY_KINDS,
  SUB_PROCESS_KINDS,
  TASK_KINDS,
} from './bpmn.types';

export const ADD_KIND_SIZES = {
  startEvent: [36, 36],
  endEvent: [36, 36],
  intermediateCatchEvent: [36, 36],
  intermediateThrowEvent: [36, 36],
  intermediateTimer: [36, 36],
  intermediateMessage: [36, 36],
  task: [132, 76],
  userTask: [132, 76],
  serviceTask: [132, 76],
  scriptTask: [132, 76],
  sendTask: [132, 76],
  receiveTask: [132, 76],
  manualTask: [132, 76],
  businessRuleTask: [132, 76],
  subProcess: [180, 110],
  exclusiveGateway: [50, 50],
  parallelGateway: [50, 50],
  inclusiveGateway: [50, 50],
  eventBasedGateway: [50, 50],
  dataStoreReference: [50, 50],
  dataObjectReference: [36, 46],
  textAnnotation: [160, 56],
  participant: [600, 250],
  lane: [960, 170],
} as const;

export type AddKind = keyof typeof ADD_KIND_SIZES;

/** Palette entries that are an intermediate catch event with one event definition. */
export const CATCH_EVENT_DEFINITIONS = {
  intermediateTimer: 'timerEventDefinition',
  intermediateMessage: 'messageEventDefinition',
} as const;

export const TIMER_DEFAULT_DURATION = 'P1D';

export const GRID_SIZE = 10;
/** Pointer travel in pixels before a press on a shape becomes a drag, so a click with a shaky hand only selects. */
export const DRAG_THRESHOLD = 4;
export const NUDGE_STEP = GRID_SIZE;
export const NUDGE_STEP_LARGE = 50;
export const MIN_LANE_WIDTH = 300;
export const MIN_LANE_HEIGHT = 100;

export const MIN_ZOOM = 0.2;
export const MAX_ZOOM = 3;
export const MAX_FIT_ZOOM = 1.25;
export const MIN_FIT_ZOOM = 0.3;

export const FLOW_NODE_KINDS: ReadonlySet<string> = new Set([
  ...EVENT_KINDS,
  ...TASK_KINDS,
  'callActivity',
  ...SUB_PROCESS_KINDS,
  ...GATEWAY_KINDS,
]);

export const ACTIVITY_KINDS: ReadonlySet<string> = new Set([
  ...TASK_KINDS,
  'callActivity',
  ...SUB_PROCESS_KINDS,
]);

export const LINK_ELEMENTS: ReadonlySet<string> = new Set([
  'sequenceFlow',
  'messageFlow',
  'association',
  'dataInputAssociation',
  'dataOutputAssociation',
]);

/** Children that precede `incoming`, `outgoing` and the data associations in the BPMN schema. */
export const HEADER_CHILDREN = [
  'documentation',
  'extensionElements',
  'auditing',
  'monitoring',
  'categoryValueRef',
];

export interface PaletteItem {
  kind: AddKind;
  label: string;
  hint: string;
}

export interface PaletteGroup {
  title: string;
  items: readonly PaletteItem[];
}

const item = (kind: AddKind, label: string, hint: string): PaletteItem => ({
  kind,
  label: `label.${label}`,
  hint: `message.bpmn-hint-${hint}`,
});

export const PALETTE_GROUPS: readonly PaletteGroup[] = [
  { title: 'label.swimlanes', items: [item('lane', 'lane', 'lane')] },
  {
    title: 'label.events',
    items: [
      item('startEvent', 'start-event', 'start-event'),
      item('intermediateTimer', 'timer-event', 'timer-event'),
      item('intermediateMessage', 'message-event', 'message-event'),
      item('endEvent', 'end-event', 'end-event'),
    ],
  },
  {
    title: 'label.activities',
    items: [
      item('task', 'task', 'task'),
      item('userTask', 'user-task', 'user-task'),
      item('serviceTask', 'service-task', 'service-task'),
      item('manualTask', 'manual-task', 'manual-task'),
      item('sendTask', 'send-task', 'send-task'),
      item('receiveTask', 'receive-task', 'receive-task'),
      item('scriptTask', 'script-task', 'script-task'),
      item('businessRuleTask', 'business-rule', 'business-rule'),
      item('subProcess', 'sub-process', 'sub-process'),
    ],
  },
  {
    title: 'label.gateways',
    items: [
      item('exclusiveGateway', 'exclusive-gateway', 'exclusive-gateway'),
      item('parallelGateway', 'parallel-gateway', 'parallel-gateway'),
      item('inclusiveGateway', 'inclusive-gateway', 'inclusive-gateway'),
      item('eventBasedGateway', 'event-based-gateway', 'event-based-gateway'),
    ],
  },
  {
    title: 'label.data-and-notes',
    items: [
      item('dataObjectReference', 'data-object', 'data-object'),
      item('dataStoreReference', 'data-store', 'data-store'),
      item('textAnnotation', 'annotation', 'annotation'),
    ],
  },
];

/** The context pad's append actions, in the order they are shown. */
export const APPEND_ACTIONS = [
  { kind: 'task', label: 'label.append-task' },
  { kind: 'userTask', label: 'label.append-user-task' },
  { kind: 'exclusiveGateway', label: 'label.append-exclusive-gateway' },
  { kind: 'endEvent', label: 'label.append-end-event' },
] as const satisfies ReadonlyArray<{ kind: AddKind; label: string }>;

export type AppendKind = (typeof APPEND_ACTIONS)[number]['kind'];

export type ConnectionRefusal =
  | 'selfLoop'
  | 'unsupported'
  | 'outOfEnd'
  | 'intoStart'
  | 'duplicate';

export const CONNECTION_REFUSAL_MESSAGES: Record<ConnectionRefusal, string> = {
  selfLoop: 'message.bpmn-connect-self',
  unsupported: 'message.bpmn-connect-unsupported',
  outOfEnd: 'message.bpmn-connect-out-of-end',
  intoStart: 'message.bpmn-connect-into-start',
  duplicate: 'message.bpmn-connect-duplicate',
};

/** Where flows are drawn when an element is added or moved. */
export type Routing = 'orthogonal' | 'straight';

export const OM_NS = 'https://open-metadata.org/schema/bpmn';
export const XMLNS_NS = 'http://www.w3.org/2000/xmlns/';

/** The palette kinds an element can be switched between without leaving its family. */
export const KIND_FAMILIES: ReadonlyArray<readonly AddKind[]> = [
  ['startEvent', 'intermediateTimer', 'intermediateMessage', 'endEvent'],
  [
    'task',
    'userTask',
    'serviceTask',
    'manualTask',
    'sendTask',
    'receiveTask',
    'scriptTask',
    'businessRuleTask',
    'subProcess',
  ],
  [
    'exclusiveGateway',
    'parallelGateway',
    'inclusiveGateway',
    'eventBasedGateway',
  ],
  ['dataObjectReference', 'dataStoreReference'],
];

/** Properties edited as `om:property` on an element, and the activity kinds that show each. */
export const OM_PROPERTIES = {
  performer: 'performer',
  targetTime: 'targetTime',
  implementationType: 'implementationType',
  implementation: 'implementation',
  decisionRef: 'decisionRef',
} as const;

export const IMPLEMENTATION_TYPES = [
  'class',
  'expression',
  'external',
] as const;
