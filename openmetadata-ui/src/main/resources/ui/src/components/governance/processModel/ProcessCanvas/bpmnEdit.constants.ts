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
  task: [100, 80],
  exclusiveGateway: [50, 50],
  parallelGateway: [50, 50],
  inclusiveGateway: [50, 50],
  dataStoreReference: [50, 50],
  dataObjectReference: [36, 50],
  textAnnotation: [100, 30],
  participant: [600, 250],
  lane: [570, 125],
} as const;

export type AddKind = keyof typeof ADD_KIND_SIZES;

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

export const PALETTE_ITEMS: ReadonlyArray<{ kind: AddKind; label: string }> = [
  { kind: 'startEvent', label: 'label.start-event' },
  { kind: 'endEvent', label: 'label.end-event' },
  { kind: 'intermediateCatchEvent', label: 'label.intermediate-event' },
  { kind: 'task', label: 'label.task' },
  { kind: 'exclusiveGateway', label: 'label.exclusive-gateway' },
  { kind: 'parallelGateway', label: 'label.parallel-gateway' },
  { kind: 'inclusiveGateway', label: 'label.inclusive-gateway' },
  { kind: 'dataStoreReference', label: 'label.data-store' },
  { kind: 'dataObjectReference', label: 'label.data-object' },
  { kind: 'textAnnotation', label: 'label.annotation' },
  { kind: 'participant', label: 'label.pool' },
  { kind: 'lane', label: 'label.lane' },
];
