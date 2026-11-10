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

import { BpmnModel } from './bpmn.types';
import { parseBpmnXml } from './bpmnParse.utils';
import { COLLABORATION_XML, NO_DI_XML, SIMPLE_XML } from './ProcessCanvas.mock';

const modelOf = (xml: string): BpmnModel => {
  const result = parseBpmnXml(xml);
  if (!result.ok) {
    throw new Error(result.error);
  }

  return result.model;
};

describe('parseBpmnXml', () => {
  it('reads kinds, DI bounds, labels and edge waypoints of a diagram', () => {
    const model = modelOf(SIMPLE_XML);
    const [diagram] = model.diagrams;

    expect(model.generatedLayout).toBe(false);
    expect(diagram.name).toBe('Main');
    expect(diagram.rootElementId).toBe('Process_1');
    expect(diagram.shapes.map((s) => [s.elementId, s.bounds])).toEqual([
      ['Start_1', { x: 10, y: 20, width: 36, height: 36 }],
      ['Gate_1', { x: 100, y: 13, width: 50, height: 50 }],
      ['Task_1', { x: 200, y: 0, width: 100, height: 80 }],
      ['End_1', { x: 200, y: 120, width: 36, height: 36 }],
    ]);
    expect(diagram.shapes[0].label).toEqual({
      x: 5,
      y: 60,
      width: 46,
      height: 14,
    });
    expect(diagram.shapes[1].isMarkerVisible).toBe(true);
    expect(diagram.edges.find((e) => e.elementId === 'Flow_2')?.points).toEqual(
      [
        { x: 125, y: 63 },
        { x: 125, y: 138 },
        { x: 200, y: 138 },
      ]
    );
    expect(diagram.bounds).toEqual({ x: 5, y: 0, width: 295, height: 156 });
  });

  it('classifies elements and resolves QName and default flow references', () => {
    const { shapes, edges, warnings } = modelOf(SIMPLE_XML);

    expect(shapes.get('Start_1')?.event).toEqual({
      definition: 'timer',
      isInterrupting: true,
      isParallelMultiple: false,
    });
    expect(shapes.get('Task_1')).toMatchObject({
      kind: 'serviceTask',
      name: 'Call API',
      processId: 'Process_1',
      activity: { loop: 'sequential', isForCompensation: false },
    });
    expect(edges.get('Flow_2')).toMatchObject({
      kind: 'sequenceFlow',
      sourceId: 'Gate_1',
      targetId: 'End_1',
      isDefault: true,
    });
    expect(edges.get('Flow_3')).toMatchObject({
      isDefault: false,
      isConditionalFromActivity: false,
    });
    expect(warnings).toEqual([
      {
        code: 'unresolvedElement',
        message: 'BPMNShape refers to unknown element Missing_1',
        elementId: 'Missing_1',
      },
    ]);
  });

  it('ignores ids inside extensionElements', () => {
    const { shapes, edges } = modelOf(SIMPLE_XML);

    expect(shapes.has('vendor_1')).toBe(false);
    expect(edges.has('vendor_1')).toBe(false);
    expect([...shapes.keys()]).toEqual([
      'Start_1',
      'Gate_1',
      'Task_1',
      'End_1',
    ]);
  });

  it('reads pools, lanes, an expanded sub-process and message flows', () => {
    const { shapes, edges, diagrams } = modelOf(COLLABORATION_XML);

    expect(shapes.get('poolA')).toMatchObject({
      kind: 'participant',
      name: 'Pool A',
      processId: 'proc_a',
    });
    expect(shapes.get('laneTop')).toMatchObject({
      kind: 'lane',
      processId: 'proc_a',
    });
    expect(shapes.get('startA')?.laneIds).toEqual(['laneTop']);
    expect(shapes.get('taskA')?.laneIds).toEqual(['laneTop']);
    expect(shapes.get('sub')?.laneIds).toEqual(['laneBottom']);
    expect(shapes.get('innerTask')).toMatchObject({
      parentId: 'sub',
      processId: 'proc_a',
    });
    expect(edges.get('mf1')).toMatchObject({
      kind: 'messageFlow',
      name: 'order',
      sourceId: 'taskA',
      targetId: 'taskB',
    });
    expect(
      diagrams[0].shapes.find((s) => s.elementId === 'sub')?.isExpanded
    ).toBe(true);
    expect(diagrams[0].edges.find((e) => e.elementId === 'mf1')?.label).toEqual(
      {
        x: 255,
        y: 330,
        width: 40,
        height: 14,
      }
    );
  });

  it('generates a layout when the document has no BPMNDI', () => {
    const model = modelOf(NO_DI_XML);
    const [diagram] = model.diagrams;

    expect(model.generatedLayout).toBe(true);
    expect(model.warnings.map((w) => w.code)).toEqual(['generatedLayout']);

    const byId = Object.fromEntries(
      diagram.shapes.map((s) => [s.elementId, s.bounds])
    );

    expect(byId.a).toEqual({ x: 0, y: 22, width: 36, height: 36 });
    expect(byId.b).toEqual({ x: 186, y: 0, width: 100, height: 80 });
    expect(byId.c).toEqual({ x: 436, y: 22, width: 36, height: 36 });
    expect(diagram.edges.find((e) => e.elementId === 'f1')?.points).toEqual([
      { x: 36, y: 40 },
      { x: 186, y: 40 },
    ]);
  });

  it('reports malformed XML and non BPMN roots as errors', () => {
    const malformed = parseBpmnXml('<a><b></a>');
    const wrongRoot = parseBpmnXml('<definitions xmlns="urn:other"/>');

    expect(malformed.ok).toBe(false);
    expect(wrongRoot).toEqual({
      ok: false,
      reason: 'notBpmn',
      error:
        'Not a BPMN 2.0 document: the root must be a definitions element in the BPMN MODEL namespace',
    });
  });

  it('returns a document that XMLSerializer round-trips for later edits', () => {
    const result = parseBpmnXml(SIMPLE_XML);
    if (!result.ok) {
      throw new Error(result.error);
    }
    const again = parseBpmnXml(
      new XMLSerializer().serializeToString(result.doc)
    );

    expect(again.ok && [...again.model.shapes.keys()]).toEqual([
      'Start_1',
      'Gate_1',
      'Task_1',
      'End_1',
    ]);
  });
});
