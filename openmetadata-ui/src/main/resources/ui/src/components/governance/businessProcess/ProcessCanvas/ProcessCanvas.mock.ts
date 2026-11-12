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

import { DiShape, EdgeInfo, ShapeInfo } from './bpmn.types';
import { ProcessCanvasEdit } from './ProcessCanvas.types';

const NAMESPACES = `xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI"
  xmlns:dc="http://www.omg.org/spec/DD/20100524/DC"
  xmlns:di="http://www.omg.org/spec/DD/20100524/DI"
  xmlns:vendor="urn:vendor"`;

/** Default prefix, QName refs, a default flow and a vendor id inside extensionElements. */
export const SIMPLE_XML = `<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" ${NAMESPACES} id="defs">
  <bpmn:process id="Process_1">
    <bpmn:startEvent id="Start_1" name="Begin">
      <bpmn:extensionElements><vendor:meta id="vendor_1"/></bpmn:extensionElements>
      <bpmn:timerEventDefinition id="timer_1"/>
    </bpmn:startEvent>
    <bpmn:exclusiveGateway id="Gate_1" default="Flow_2"/>
    <bpmn:serviceTask id="Task_1" name="Call API"><bpmn:multiInstanceLoopCharacteristics isSequential="true"/></bpmn:serviceTask>
    <bpmn:endEvent id="End_1"/>
    <bpmn:sequenceFlow id="Flow_1" sourceRef="Start_1" targetRef="Gate_1"/>
    <bpmn:sequenceFlow id="Flow_2" sourceRef="bpmn:Gate_1" targetRef="End_1"/>
    <bpmn:sequenceFlow id="Flow_3" sourceRef="Gate_1" targetRef="Task_1"><bpmn:conditionExpression>x</bpmn:conditionExpression></bpmn:sequenceFlow>
  </bpmn:process>
  <bpmndi:BPMNDiagram id="Diagram_1" name="Main">
    <bpmndi:BPMNPlane id="Plane_1" bpmnElement="Process_1">
      <bpmndi:BPMNShape id="s1" bpmnElement="Start_1"><dc:Bounds x="10" y="20" width="36" height="36"/>
        <bpmndi:BPMNLabel><dc:Bounds x="5" y="60" width="46" height="14"/></bpmndi:BPMNLabel></bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="s2" bpmnElement="Gate_1" isMarkerVisible="true"><dc:Bounds x="100" y="13" width="50" height="50"/></bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="s3" bpmnElement="Task_1"><dc:Bounds x="200" y="0" width="100" height="80"/></bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="s4" bpmnElement="End_1"><dc:Bounds x="200" y="120" width="36" height="36"/></bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="s5" bpmnElement="Missing_1"><dc:Bounds x="0" y="0" width="1" height="1"/></bpmndi:BPMNShape>
      <bpmndi:BPMNEdge id="e1" bpmnElement="Flow_1"><di:waypoint x="46" y="38"/><di:waypoint x="100" y="38"/></bpmndi:BPMNEdge>
      <bpmndi:BPMNEdge id="e2" bpmnElement="Flow_2"><di:waypoint x="125" y="63"/><di:waypoint x="125" y="138"/><di:waypoint x="200" y="138"/></bpmndi:BPMNEdge>
      <bpmndi:BPMNEdge id="e3" bpmnElement="Flow_3"><di:waypoint x="150" y="38"/><di:waypoint x="200" y="40"/></bpmndi:BPMNEdge>
    </bpmndi:BPMNPlane>
  </bpmndi:BPMNDiagram>
</bpmn:definitions>`;

/** Two pools, two lanes, an expanded sub-process and a message flow, with a non default prefix. */
export const COLLABORATION_XML = `<?xml version="1.0" encoding="UTF-8"?>
<semantic:definitions xmlns:semantic="http://www.omg.org/spec/BPMN/20100524/MODEL" ${NAMESPACES} id="defs">
  <semantic:collaboration id="collab">
    <semantic:participant id="poolA" name="Pool A" processRef="proc_a"/>
    <semantic:participant id="poolB" name="Pool B" processRef="proc_b"/>
    <semantic:messageFlow id="mf1" name="order" sourceRef="taskA" targetRef="taskB"/>
  </semantic:collaboration>
  <semantic:process id="proc_a">
    <semantic:laneSet id="ls">
      <semantic:lane id="laneTop" name="Top"><semantic:flowNodeRef>startA</semantic:flowNodeRef><semantic:flowNodeRef>taskA</semantic:flowNodeRef></semantic:lane>
      <semantic:lane id="laneBottom" name="Bottom"><semantic:flowNodeRef>sub</semantic:flowNodeRef></semantic:lane>
    </semantic:laneSet>
    <semantic:startEvent id="startA" name="Go"/>
    <semantic:userTask id="taskA" name="Review"/>
    <semantic:subProcess id="sub" name="Inner">
      <semantic:startEvent id="innerStart"/>
      <semantic:task id="innerTask"/>
      <semantic:sequenceFlow id="innerFlow" sourceRef="innerStart" targetRef="innerTask"/>
    </semantic:subProcess>
    <semantic:sequenceFlow id="f1" sourceRef="startA" targetRef="taskA"/>
    <semantic:sequenceFlow id="f2" sourceRef="taskA" targetRef="sub"/>
  </semantic:process>
  <semantic:process id="proc_b"><semantic:task id="taskB" name="Fulfil"/></semantic:process>
  <bpmndi:BPMNDiagram id="d1">
    <bpmndi:BPMNPlane id="p1" bpmnElement="collab">
      <bpmndi:BPMNShape id="x1" bpmnElement="poolA" isHorizontal="true"><dc:Bounds x="0" y="0" width="500" height="300"/></bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="x2" bpmnElement="laneTop" isHorizontal="true"><dc:Bounds x="30" y="0" width="470" height="100"/></bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="x3" bpmnElement="laneBottom" isHorizontal="true"><dc:Bounds x="30" y="100" width="470" height="200"/></bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="x4" bpmnElement="startA"><dc:Bounds x="60" y="32" width="36" height="36"/></bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="x5" bpmnElement="taskA"><dc:Bounds x="140" y="20" width="100" height="80"/></bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="x6" bpmnElement="sub" isExpanded="true"><dc:Bounds x="140" y="130" width="300" height="150"/></bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="x7" bpmnElement="innerStart"><dc:Bounds x="160" y="200" width="36" height="36"/></bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="x8" bpmnElement="innerTask"><dc:Bounds x="220" y="180" width="100" height="80"/></bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="x9" bpmnElement="poolB"><dc:Bounds x="0" y="340" width="500" height="100"/></bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="x10" bpmnElement="taskB"><dc:Bounds x="200" y="360" width="100" height="60"/></bpmndi:BPMNShape>
      <bpmndi:BPMNEdge id="y1" bpmnElement="f1"><di:waypoint x="96" y="50"/><di:waypoint x="140" y="60"/></bpmndi:BPMNEdge>
      <bpmndi:BPMNEdge id="y2" bpmnElement="f2"><di:waypoint x="190" y="100"/><di:waypoint x="190" y="130"/></bpmndi:BPMNEdge>
      <bpmndi:BPMNEdge id="y3" bpmnElement="innerFlow"><di:waypoint x="196" y="218"/><di:waypoint x="220" y="218"/></bpmndi:BPMNEdge>
      <bpmndi:BPMNEdge id="y4" bpmnElement="mf1"><di:waypoint x="240" y="60"/><di:waypoint x="250" y="360"/>
        <bpmndi:BPMNLabel><dc:Bounds x="255" y="330" width="40" height="14"/></bpmndi:BPMNLabel></bpmndi:BPMNEdge>
    </bpmndi:BPMNPlane>
  </bpmndi:BPMNDiagram>
</semantic:definitions>`;

/** A pool and a task whose stored sizes have fractions, as files from modelling tools do. */
export const FRACTIONAL_XML = `<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" ${NAMESPACES} id="defs">
  <bpmn:collaboration id="collab"><bpmn:participant id="pool" name="Pool" processRef="proc"/></bpmn:collaboration>
  <bpmn:process id="proc"><bpmn:task id="task" name="Check"/></bpmn:process>
  <bpmndi:BPMNDiagram id="d1">
    <bpmndi:BPMNPlane id="p1" bpmnElement="collab">
      <bpmndi:BPMNShape id="x1" bpmnElement="pool" isHorizontal="true"><dc:Bounds x="0" y="0" width="300.5" height="200.25"/></bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="x2" bpmnElement="task"><dc:Bounds x="100.5" y="60.25" width="100.4" height="80.6"/></bpmndi:BPMNShape>
    </bpmndi:BPMNPlane>
  </bpmndi:BPMNDiagram>
</bpmn:definitions>`;

/** A process without any BPMNDI. */
export const NO_DI_XML = `<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" id="defs">
  <bpmn:process id="P">
    <bpmn:startEvent id="a"/>
    <bpmn:task id="b" name="Work"/>
    <bpmn:endEvent id="c"/>
    <bpmn:sequenceFlow id="f1" sourceRef="a" targetRef="b"/>
    <bpmn:sequenceFlow id="f2" sourceRef="b" targetRef="c"/>
  </bpmn:process>
</bpmn:definitions>`;

export const shapeInfo = (
  overrides: Partial<ShapeInfo> & Pick<ShapeInfo, 'kind'>
): ShapeInfo => ({
  id: 'el',
  laneIds: [],
  isCollection: false,
  isParallelEventGateway: false,
  ...overrides,
});

export const edgeInfo = (
  overrides: Partial<EdgeInfo> & Pick<EdgeInfo, 'kind'>
): EdgeInfo => ({
  id: 'edge',
  isDefault: false,
  isConditionalFromActivity: false,
  direction: 'none',
  ...overrides,
});

export const diShape = (overrides: Partial<DiShape> = {}): DiShape => ({
  elementId: 'el',
  bounds: { x: 0, y: 0, width: 100, height: 80 },
  isExpanded: false,
  isHorizontal: true,
  isMarkerVisible: false,
  ...overrides,
});

export const makeEdit = (): ProcessCanvasEdit => ({
  canRedo: false,
  canUndo: true,
  routing: 'orthogonal',
  onAdd: jest.fn(),
  onAppend: jest.fn(),
  onConnect: jest.fn(),
  onDelete: jest.fn(),
  onMove: jest.fn(),
  onNudge: jest.fn(),
  onRedo: jest.fn(),
  onRename: jest.fn(),
  onRoutingChange: jest.fn(),
  onUndo: jest.fn(),
});
