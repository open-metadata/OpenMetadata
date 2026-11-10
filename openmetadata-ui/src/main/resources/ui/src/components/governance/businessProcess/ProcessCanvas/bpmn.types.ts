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

export const EVENT_KINDS = [
  'startEvent',
  'endEvent',
  'intermediateCatchEvent',
  'intermediateThrowEvent',
  'boundaryEvent',
] as const;

export const TASK_KINDS = [
  'task',
  'userTask',
  'serviceTask',
  'scriptTask',
  'sendTask',
  'receiveTask',
  'manualTask',
  'businessRuleTask',
] as const;

export const SUB_PROCESS_KINDS = [
  'subProcess',
  'adHocSubProcess',
  'transaction',
] as const;

export const GATEWAY_KINDS = [
  'exclusiveGateway',
  'inclusiveGateway',
  'parallelGateway',
  'complexGateway',
  'eventBasedGateway',
] as const;

export const DATA_KINDS = [
  'dataObject',
  'dataObjectReference',
  'dataInput',
  'dataOutput',
  'dataStore',
  'dataStoreReference',
] as const;

export const SHAPE_KINDS = [
  ...EVENT_KINDS,
  ...TASK_KINDS,
  'callActivity',
  ...SUB_PROCESS_KINDS,
  ...GATEWAY_KINDS,
  ...DATA_KINDS,
  'participant',
  'lane',
  'textAnnotation',
  'group',
] as const;

export const EDGE_KINDS = [
  'sequenceFlow',
  'messageFlow',
  'association',
  'dataInputAssociation',
  'dataOutputAssociation',
] as const;

export const EVENT_DEFINITIONS = [
  'message',
  'timer',
  'error',
  'escalation',
  'compensate',
  'conditional',
  'link',
  'signal',
  'terminate',
  'cancel',
] as const;

export type EventKind = (typeof EVENT_KINDS)[number];
export type TaskKind = (typeof TASK_KINDS)[number];
export type SubProcessKind = (typeof SUB_PROCESS_KINDS)[number];
export type GatewayKind = (typeof GATEWAY_KINDS)[number];
export type DataKind = (typeof DATA_KINDS)[number];
export type ShapeKind = (typeof SHAPE_KINDS)[number];
export type EdgeKind = (typeof EDGE_KINDS)[number];

/** `none` is a plain event, `multiple` carries more than one definition. */
export type EventDefinitionKind =
  | (typeof EVENT_DEFINITIONS)[number]
  | 'none'
  | 'multiple';

export type LoopKind = 'none' | 'standard' | 'parallel' | 'sequential';

export interface Point {
  readonly x: number;
  readonly y: number;
}

export interface Bounds {
  readonly x: number;
  readonly y: number;
  readonly width: number;
  readonly height: number;
}

export interface ShapeMove {
  readonly id: string;
  /** absolute bounds in diagram coordinates */
  readonly bounds: Bounds;
}

export interface EventInfo {
  readonly definition: EventDefinitionKind;
  /** false draws the dashed ring of a non-interrupting event */
  readonly isInterrupting: boolean;
  readonly isParallelMultiple: boolean;
}

export interface ActivityInfo {
  readonly loop: LoopKind;
  readonly isForCompensation: boolean;
  readonly triggeredByEvent: boolean;
}

interface ElementBase {
  readonly id: string;
  readonly name?: string;
  readonly documentation?: string;
  readonly processId?: string;
}

export interface ShapeInfo extends ElementBase {
  readonly kind: ShapeKind;
  /** enclosing lanes, outermost first */
  readonly laneIds: readonly string[];
  /** enclosing sub-process, or the parent lane of a nested lane */
  readonly parentId?: string;
  readonly attachedToId?: string;
  readonly calledElement?: string;
  /** dataObjectRef or dataStoreRef of a data reference */
  readonly refId?: string;
  readonly isCollection: boolean;
  /** the data state of a data reference, shown as [state] under its name */
  readonly state?: string;
  readonly event?: EventInfo;
  readonly activity?: ActivityInfo;
  /** an event based gateway that starts a process and waits for all of its events */
  readonly isParallelEventGateway: boolean;
}

export interface EdgeInfo extends ElementBase {
  readonly kind: EdgeKind;
  readonly sourceId?: string;
  readonly targetId?: string;
  readonly isDefault: boolean;
  /** a conditional sequence flow that leaves an activity */
  readonly isConditionalFromActivity: boolean;
  readonly direction: 'none' | 'one' | 'both';
}

export interface DiShape {
  readonly elementId: string;
  readonly bounds: Bounds;
  readonly label?: Bounds;
  /** absent attribute: a sub-process counts as expanded when it has children, a call activity as collapsed */
  readonly isExpanded: boolean;
  readonly isHorizontal: boolean;
  readonly isMarkerVisible: boolean;
}

export interface DiEdge {
  readonly elementId: string;
  readonly points: readonly Point[];
  readonly label?: Bounds;
}

export interface BpmnDiagram {
  readonly id: string;
  readonly name?: string;
  readonly rootElementId?: string;
  readonly shapes: readonly DiShape[];
  readonly edges: readonly DiEdge[];
  readonly bounds: Bounds;
}

export type BpmnWarningCode =
  | 'unresolvedElement'
  | 'missingBounds'
  | 'missingWaypoints'
  | 'generatedLayout';

export interface BpmnWarning {
  readonly code: BpmnWarningCode;
  readonly message: string;
  readonly elementId?: string;
}

export interface BpmnModel {
  readonly diagrams: readonly BpmnDiagram[];
  readonly shapes: ReadonlyMap<string, ShapeInfo>;
  readonly edges: ReadonlyMap<string, EdgeInfo>;
  readonly warnings: readonly BpmnWarning[];
  /** true when the file had no BPMNDI and the diagram was laid out here */
  readonly generatedLayout: boolean;
}

export type BpmnParseResult =
  | { readonly ok: true; readonly doc: XMLDocument; readonly model: BpmnModel }
  | {
      readonly ok: false;
      /** `malformed` carries the browser parser's own detail; `notBpmn` carries a developer-facing message */
      readonly reason: 'malformed' | 'notBpmn';
      readonly error: string;
    };
