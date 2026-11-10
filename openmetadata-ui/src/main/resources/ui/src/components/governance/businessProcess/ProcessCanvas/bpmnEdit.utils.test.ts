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

import { Bounds } from './bpmn.types';
import {
  addElement,
  blankDiagramXml,
  connect,
  deleteElement,
  editXml,
  moveShape,
  rename,
} from './bpmnEdit.utils';
import { parseBpmnXml } from './bpmnParse.utils';

const NS = [
  'xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"',
  'xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI"',
  'xmlns:dc="http://www.omg.org/spec/DD/20100524/DC"',
  'xmlns:di="http://www.omg.org/spec/DD/20100524/DI"',
  'xmlns:vendor="urn:vendor"',
].join(' ');
const shape = (id: string, b: string, attrs = '') =>
  `<bpmndi:BPMNShape id="${id}_di" bpmnElement="${id}"${attrs}><dc:Bounds ${b}/></bpmndi:BPMNShape>`;

const EXTENSION = `<bpmn:extensionElements><vendor:meta id="V1" key="a"/></bpmn:extensionElements>`;
const UNKNOWN = `<vendor:unknown id="U1">keep me</vendor:unknown>`;

const PROCESS_XML = `<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions ${NS} id="Defs" targetNamespace="urn:t">
  <bpmn:process id="P">
    <bpmn:laneSet id="LS"><bpmn:lane id="L1"><bpmn:flowNodeRef>S</bpmn:flowNodeRef><bpmn:flowNodeRef>T</bpmn:flowNodeRef></bpmn:lane><bpmn:lane id="L2"/></bpmn:laneSet>
    <bpmn:startEvent id="S"><bpmn:outgoing>F1</bpmn:outgoing></bpmn:startEvent>
    <bpmn:task id="T" name="Work">${EXTENSION}<bpmn:incoming>F1</bpmn:incoming><bpmn:outgoing>F2</bpmn:outgoing></bpmn:task>
    <bpmn:exclusiveGateway id="G" default="F2"><bpmn:incoming>F2</bpmn:incoming></bpmn:exclusiveGateway>
    <bpmn:boundaryEvent id="B" attachedToRef="T"/>
    <bpmn:dataStoreReference id="D"/>
    <bpmn:textAnnotation id="A"><bpmn:text>note</bpmn:text></bpmn:textAnnotation>
    ${UNKNOWN}
    <bpmn:sequenceFlow id="F1" sourceRef="S" targetRef="T"/>
    <bpmn:sequenceFlow id="F2" sourceRef="T" targetRef="G"/>
  </bpmn:process>
  <bpmndi:BPMNDiagram id="Di">
    <bpmndi:BPMNPlane id="Pl" bpmnElement="P">
      ${shape(
        'L1',
        'x="0" y="0" width="600" height="100"',
        ' isHorizontal="true"'
      )}
      ${shape(
        'L2',
        'x="0" y="100" width="600" height="100"',
        ' isHorizontal="true"'
      )}
      ${shape('S', 'x="50" y="32" width="36" height="36"')}
      ${shape('T', 'x="150" y="20" width="100" height="80"')}
      ${shape('G', 'x="350" y="25" width="50" height="50"')}
      ${shape('B', 'x="232" y="82" width="36" height="36"')}
      ${shape('D', 'x="450" y="120" width="50" height="50"')}
      ${shape('A', 'x="500" y="20" width="100" height="30"')}
      <bpmndi:BPMNEdge id="F1_di" bpmnElement="F1"><di:waypoint x="86" y="50"/><di:waypoint x="150" y="60"/></bpmndi:BPMNEdge>
      <bpmndi:BPMNEdge id="F2_di" bpmnElement="F2">
        <di:waypoint x="250" y="60"/><di:waypoint x="350" y="50"/>
        <bpmndi:BPMNLabel><dc:Bounds x="280" y="40" width="20" height="14"/></bpmndi:BPMNLabel></bpmndi:BPMNEdge>
    </bpmndi:BPMNPlane>
  </bpmndi:BPMNDiagram>
</bpmn:definitions>`;

const POOLS_XML = `<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions ${NS} id="Defs" targetNamespace="urn:t">
  <bpmn:collaboration id="C"><bpmn:participant id="PA" processRef="PrA"/><bpmn:participant id="PB" processRef="PrB"/><bpmn:messageFlow id="M" sourceRef="A1" targetRef="B1"/></bpmn:collaboration>
  <bpmn:process id="PrA"><bpmn:task id="A1"/><bpmn:task id="A2"/></bpmn:process>
  <bpmn:process id="PrB"><bpmn:task id="B1"/></bpmn:process>
  <bpmndi:BPMNDiagram id="Di">
    <bpmndi:BPMNPlane id="Pl" bpmnElement="C">
      ${shape(
        'PA',
        'x="0" y="0" width="400" height="200"',
        ' isHorizontal="true"'
      )}
      ${shape(
        'PB',
        'x="0" y="250" width="400" height="200"',
        ' isHorizontal="true"'
      )}
      ${shape('A1', 'x="50" y="50" width="100" height="80"')}
      ${shape('A2', 'x="250" y="50" width="100" height="80"')}
      ${shape('B1', 'x="50" y="300" width="100" height="80"')}
      <bpmndi:BPMNEdge id="M_di" bpmnElement="M"><di:waypoint x="100" y="130"/><di:waypoint x="100" y="300"/></bpmndi:BPMNEdge>
    </bpmndi:BPMNPlane>
  </bpmndi:BPMNDiagram>
</bpmn:definitions>`;

const run = <T>(xml: string, edit: (doc: XMLDocument) => T) => {
  const { xml: out, result } = editXml(xml, edit);

  return {
    result,
    out,
    doc: new DOMParser().parseFromString(out, 'application/xml'),
  };
};

const byId = (doc: Document, id: string) =>
  doc.querySelector(`[id="${id}"]`) ?? undefined;
const di = (doc: Document, id: string) =>
  doc.querySelector(`[bpmnElement="${id}"]`) ?? undefined;
const refs = (el: Element | undefined, name: string) =>
  Array.from(el?.children ?? [])
    .filter((c) => c.localName === name)
    .map((c) => c.textContent);
const boundsOf = (doc: Document, id: string): Bounds => {
  const b = di(doc, id)?.getElementsByTagNameNS('*', 'Bounds')[0];

  return {
    x: Number(b?.getAttribute('x')),
    y: Number(b?.getAttribute('y')),
    width: Number(b?.getAttribute('width')),
    height: Number(b?.getAttribute('height')),
  };
};
const points = (doc: Document, id: string) =>
  Array.from(di(doc, id)?.getElementsByTagNameNS('*', 'waypoint') ?? []).map(
    (w) => [Number(w.getAttribute('x')), Number(w.getAttribute('y'))]
  );

describe('editXml', () => {
  it('returns a document it did not change exactly as it came in', () => {
    expect(editXml(PROCESS_XML, () => undefined).xml).toBe(PROCESS_XML);
  });

  it('keeps vendor extension elements and unknown elements untouched through an edit', () => {
    const { out, doc } = run(PROCESS_XML, (d) =>
      moveShape(d, {
        id: 'T',
        bounds: { x: 160, y: 30, width: 100, height: 80 },
      })
    );

    expect(out).toContain(EXTENSION);
    expect(out).toContain(UNKNOWN);
    expect(out.startsWith('<?xml version="1.0" encoding="UTF-8"?>\n')).toBe(
      true
    );
    expect(boundsOf(doc, 'S')).toEqual({ x: 50, y: 32, width: 36, height: 36 });
  });
});

describe('addElement', () => {
  it('adds a task to the process with a centered shape in the diagram', () => {
    const { result: id, doc } = run(PROCESS_XML, (d) =>
      addElement(d, { kind: 'task', at: { x: 400, y: 300 } })
    );

    expect(id).toMatch(/^Task_[0-9a-z]{8}$/);
    expect(byId(doc, id ?? '')?.parentElement?.getAttribute('id')).toBe('P');
    expect(boundsOf(doc, id ?? '')).toEqual({
      x: 350,
      y: 260,
      width: 100,
      height: 80,
    });
    expect(di(doc, id ?? '')?.parentElement?.getAttribute('id')).toBe('Pl');
  });

  it('puts a node dropped in a lane into the process and the lane flowNodeRef', () => {
    const { result: id, doc } = run(PROCESS_XML, (d) =>
      addElement(d, {
        kind: 'startEvent',
        at: { x: 50, y: 150 },
        containerId: 'L2',
      })
    );

    expect(byId(doc, id ?? '')?.parentElement?.getAttribute('id')).toBe('P');
    expect(refs(byId(doc, 'L2'), 'flowNodeRef')).toEqual([id]);
  });

  it('adds an annotation with an empty text child', () => {
    const { result: id, doc } = run(PROCESS_XML, (d) =>
      addElement(d, { kind: 'textAnnotation', at: { x: 0, y: 0 } })
    );

    expect(refs(byId(doc, id ?? ''), 'text')).toEqual(['']);
  });

  it('adds a pool with its own process and moves the plane to a new collaboration', () => {
    const { result: id, doc } = run(PROCESS_XML, (d) =>
      addElement(d, { kind: 'participant', at: { x: 300, y: 600 } })
    );
    const participant = byId(doc, id ?? '');
    const collaboration = participant?.parentElement;

    expect(collaboration?.localName).toBe('collaboration');
    expect(
      byId(doc, participant?.getAttribute('processRef') ?? '')?.localName
    ).toBe('process');
    expect(byId(doc, 'Pl')?.getAttribute('bpmnElement')).toBe(
      collaboration?.getAttribute('id')
    );
    expect(di(doc, id ?? '')?.getAttribute('isHorizontal')).toBe('true');
    expect(boundsOf(doc, id ?? '')).toEqual({
      x: 0,
      y: 475,
      width: 600,
      height: 250,
    });
  });

  it('adds a lane to a pool and a nested lane to a lane, and refuses a lane elsewhere', () => {
    const {
      result: lane,
      doc,
      out,
    } = run(POOLS_XML, (d) =>
      addElement(d, { kind: 'lane', at: { x: 200, y: 100 }, containerId: 'PA' })
    );
    const { result: nested, doc: nestedDoc } = run(out, (d) =>
      addElement(d, { kind: 'lane', at: { x: 200, y: 100 }, containerId: lane })
    );
    const refused = run(POOLS_XML, (d) =>
      addElement(d, { kind: 'lane', at: { x: 0, y: 0 } })
    );

    expect(byId(doc, lane ?? '')?.parentElement?.localName).toBe('laneSet');
    expect(
      byId(doc, lane ?? '')?.parentElement?.parentElement?.getAttribute('id')
    ).toBe('PrA');
    expect(byId(nestedDoc, nested ?? '')?.parentElement?.localName).toBe(
      'childLaneSet'
    );
    expect(refused.result).toBeUndefined();
  });

  it('starts a diagram from the blank document', () => {
    const { result: id, doc } = run(blankDiagramXml(), (d) =>
      addElement(d, { kind: 'startEvent', at: { x: 100, y: 100 } })
    );

    expect(byId(doc, id ?? '')?.parentElement?.localName).toBe('process');
    expect(boundsOf(doc, id ?? '')).toEqual({
      x: 82,
      y: 82,
      width: 36,
      height: 36,
    });
    expect(parseBpmnXml(editXml(blankDiagramXml(), () => 1).xml).ok).toBe(true);
  });

  it('draws a diagram when a document without one gets its first element', () => {
    const { result: id, doc } = run(
      `<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" id="D"><bpmn:process id="P"/></bpmn:definitions>`,
      (d) => addElement(d, { kind: 'endEvent', at: { x: 50, y: 50 } })
    );

    expect(byId(doc, 'P')?.firstElementChild?.getAttribute('id')).toBe(id);
    expect(
      doc
        .getElementsByTagNameNS('*', 'BPMNPlane')[0]
        .getAttribute('bpmnElement')
    ).toBe('P');
    expect(boundsOf(doc, id ?? '')).toEqual({
      x: 32,
      y: 32,
      width: 36,
      height: 36,
    });
  });

  it('never reuses an id that is already in the document', () => {
    const random = jest.spyOn(Math, 'random').mockReturnValue(0);
    const first = run(PROCESS_XML, (d) =>
      addElement(d, { kind: 'task', at: { x: 0, y: 0 } })
    );
    random.mockReset();
    Array.from({ length: 8 }).forEach(() => random.mockReturnValueOnce(0));
    random.mockReturnValue(0.5);
    const second = run(first.out, (d) =>
      addElement(d, { kind: 'task', at: { x: 0, y: 0 } })
    );
    random.mockRestore();

    expect(first.result).toBe('Task_00000000');
    expect(second.result).toBe('Task_iiiiiiii');
  });
});

describe('moveShape', () => {
  it('moves the shape and label, re-routes the edges that end on it and drops stale labels', () => {
    const { doc } = run(PROCESS_XML, (d) =>
      moveShape(d, {
        id: 'T',
        bounds: { x: 150, y: 220, width: 100, height: 80 },
      })
    );

    expect(boundsOf(doc, 'T')).toEqual({
      x: 150,
      y: 220,
      width: 100,
      height: 80,
    });
    expect(points(doc, 'F1')).toEqual([
      [68, 68],
      [68, 144],
      [200, 144],
      [200, 220],
    ]);
    expect(points(doc, 'F2')[0]).toEqual([200, 220]);
    expect(
      di(doc, 'F2')?.getElementsByTagNameNS('*', 'BPMNLabel')
    ).toHaveLength(0);
  });

  it('carries attached boundary events along with their host', () => {
    const { doc } = run(PROCESS_XML, (d) =>
      moveShape(d, {
        id: 'T',
        bounds: { x: 170, y: 40, width: 100, height: 80 },
      })
    );

    expect(boundsOf(doc, 'B')).toEqual({
      x: 252,
      y: 102,
      width: 36,
      height: 36,
    });
  });

  it('keeps boundary events at the same relative place when the host is resized', () => {
    const { doc } = run(PROCESS_XML, (d) =>
      moveShape(d, {
        id: 'T',
        bounds: { x: 150, y: 20, width: 200, height: 80 },
      })
    );

    expect(boundsOf(doc, 'B')).toEqual({
      x: 314,
      y: 82,
      width: 36,
      height: 36,
    });
  });

  it('moves the shapes inside a container and shifts the edges whose both ends moved', () => {
    const { doc } = run(PROCESS_XML, (d) =>
      moveShape(d, {
        id: 'L1',
        bounds: { x: 100, y: 10, width: 600, height: 100 },
      })
    );

    expect(boundsOf(doc, 'T')).toEqual({
      x: 250,
      y: 30,
      width: 100,
      height: 80,
    });
    expect(boundsOf(doc, 'D')).toEqual({
      x: 450,
      y: 120,
      width: 50,
      height: 50,
    });
    expect(points(doc, 'F1')).toEqual([
      [186, 60],
      [250, 70],
    ]);
    expect(
      di(doc, 'F2')
        ?.getElementsByTagNameNS('*', 'BPMNLabel')[0]
        .firstElementChild?.getAttribute('x')
    ).toBe('380');
  });

  it('moves a node into the lane it lands in', () => {
    const { doc } = run(PROCESS_XML, (d) =>
      moveShape(d, {
        id: 'T',
        bounds: { x: 150, y: 120, width: 100, height: 80 },
      })
    );

    expect(refs(byId(doc, 'L1'), 'flowNodeRef')).toEqual(['S']);
    expect(refs(byId(doc, 'L2'), 'flowNodeRef')).toEqual(['T']);
  });

  it('ignores an element without a shape', () => {
    expect(
      run(PROCESS_XML, (d) =>
        moveShape(d, { id: 'F1', bounds: { x: 0, y: 0, width: 1, height: 1 } })
      ).result
    ).toBeUndefined();
  });
});

describe('connect', () => {
  it('joins two flow nodes with a sequence flow, references on both and an edge', () => {
    const { result: id, doc } = run(PROCESS_XML, (d) =>
      connect(d, { sourceId: 'G', targetId: 'T' })
    );
    const flow = byId(doc, id ?? '');

    expect(flow?.localName).toBe('sequenceFlow');
    expect(flow?.parentElement?.getAttribute('id')).toBe('P');
    expect([
      flow?.getAttribute('sourceRef'),
      flow?.getAttribute('targetRef'),
    ]).toEqual(['G', 'T']);
    expect(refs(byId(doc, 'G'), 'outgoing')).toEqual([id]);
    expect(refs(byId(doc, 'T'), 'incoming')).toEqual(['F1', id]);
    expect(points(doc, id ?? '')).toEqual([
      [350, 50],
      [300, 50],
      [300, 60],
      [250, 60],
    ]);
  });

  it('refuses a flow out of an end event or into a start event', () => {
    const withEnd = run(PROCESS_XML, (d) => {
      const end = addElement(d, { kind: 'endEvent', at: { x: 0, y: 0 } }) ?? '';

      return [
        connect(d, { sourceId: end, targetId: 'T' }),
        connect(d, { sourceId: 'T', targetId: 'S' }),
      ];
    });

    expect(withEnd.result).toEqual([undefined, undefined]);
  });

  it('joins nodes of two pools with a message flow in the collaboration', () => {
    const { result: id, doc } = run(POOLS_XML, (d) =>
      connect(d, { sourceId: 'B1', targetId: 'A2' })
    );
    const same = run(POOLS_XML, (d) =>
      connect(d, { sourceId: 'A1', targetId: 'PA' })
    );

    expect(byId(doc, id ?? '')?.localName).toBe('messageFlow');
    expect(byId(doc, id ?? '')?.parentElement?.getAttribute('id')).toBe('C');
    expect(refs(byId(doc, 'B1'), 'outgoing')).toEqual([]);
    expect(points(doc, id ?? '')).toEqual([
      [100, 300],
      [100, 215],
      [300, 215],
      [300, 130],
    ]);
    expect(same.result).toBeUndefined();
  });

  it('associates an annotation with an element whichever way it is dragged', () => {
    const { result: id, doc } = run(PROCESS_XML, (d) =>
      connect(d, { sourceId: 'A', targetId: 'T' })
    );
    const flow = byId(doc, id ?? '');

    expect(flow?.localName).toBe('association');
    expect([
      flow?.getAttribute('sourceRef'),
      flow?.getAttribute('targetRef'),
    ]).toEqual(['T', 'A']);
    expect(di(doc, id ?? '')?.localName).toBe('BPMNEdge');
  });

  it('writes data associations into the task, in schema order', () => {
    const output = run(PROCESS_XML, (d) =>
      connect(d, { sourceId: 'T', targetId: 'D' })
    );
    const input = run(PROCESS_XML, (d) =>
      connect(d, { sourceId: 'D', targetId: 'T' })
    );
    const out = byId(output.doc, output.result ?? '');
    const inn = byId(input.doc, input.result ?? '');

    expect(out?.localName).toBe('dataOutputAssociation');
    expect(out?.parentElement?.getAttribute('id')).toBe('T');
    expect(refs(out, 'targetRef')).toEqual(['D']);
    expect(
      Array.from(out?.parentElement?.children ?? []).map((c) => c.localName)
    ).toEqual([
      'extensionElements',
      'incoming',
      'outgoing',
      'dataOutputAssociation',
    ]);
    expect(refs(inn, 'sourceRef')).toEqual(['D']);
  });
});

describe('rename', () => {
  it('sets and clears the name attribute', () => {
    const named = run(PROCESS_XML, (d) => rename(d, { id: 'T', name: 'Ship' }));
    const cleared = run(PROCESS_XML, (d) => rename(d, { id: 'T', name: '' }));

    expect(byId(named.doc, 'T')?.getAttribute('name')).toBe('Ship');
    expect(byId(cleared.doc, 'T')?.hasAttribute('name')).toBe(false);
  });

  it('writes the text of an annotation', () => {
    const { doc } = run(PROCESS_XML, (d) =>
      rename(d, { id: 'A', name: 'Read me' })
    );

    expect(refs(byId(doc, 'A'), 'text')).toEqual(['Read me']);
    expect(byId(doc, 'A')?.hasAttribute('name')).toBe(false);
  });
});

describe('deleteElement', () => {
  it('removes a node with its flows, references, default, boundary events and diagram', () => {
    const { doc, out } = run(PROCESS_XML, (d) => deleteElement(d, { id: 'T' }));

    ['T', 'B', 'F1', 'F2'].forEach((id) => {
      expect(byId(doc, id)).toBeUndefined();
      expect(di(doc, id)).toBeUndefined();
    });

    expect(refs(byId(doc, 'L1'), 'flowNodeRef')).toEqual(['S']);
    expect(refs(byId(doc, 'S'), 'outgoing')).toEqual([]);
    expect(refs(byId(doc, 'G'), 'incoming')).toEqual([]);
    expect(byId(doc, 'G')?.hasAttribute('default')).toBe(false);
    expect(out).toContain(UNKNOWN);
    expect(di(doc, 'G')).toBeDefined();
  });

  it('removes a flow and the references to it', () => {
    const { doc } = run(PROCESS_XML, (d) => deleteElement(d, { id: 'F2' }));

    expect(byId(doc, 'F2')).toBeUndefined();
    expect(refs(byId(doc, 'T'), 'outgoing')).toEqual([]);
    expect(byId(doc, 'G')?.hasAttribute('default')).toBe(false);
    expect(byId(doc, 'T')).toBeDefined();
  });

  it('removes data associations that point at a deleted data reference', () => {
    const connected = run(PROCESS_XML, (d) =>
      connect(d, { sourceId: 'T', targetId: 'D' })
    );
    const { doc } = run(connected.out, (d) => deleteElement(d, { id: 'D' }));

    expect(byId(doc, connected.result ?? '')).toBeUndefined();
    expect(di(doc, connected.result ?? '')).toBeUndefined();
    expect(byId(doc, 'T')).toBeDefined();
  });

  it('removes a pool with its process, contents and message flows', () => {
    const { doc } = run(POOLS_XML, (d) => deleteElement(d, { id: 'PA' }));

    ['PA', 'PrA', 'A1', 'A2', 'M'].forEach((id) => {
      expect(byId(doc, id)).toBeUndefined();
      expect(di(doc, id)).toBeUndefined();
    });

    expect(byId(doc, 'B1')).toBeDefined();
    expect(di(doc, 'PB')).toBeDefined();
  });

  it('removes a lane but keeps its nodes, and the laneSet once it is empty', () => {
    const { doc } = run(PROCESS_XML, (d) => {
      deleteElement(d, { id: 'L1' });

      return deleteElement(d, { id: 'L2' });
    });

    expect(byId(doc, 'L1')).toBeUndefined();
    expect(byId(doc, 'LS')).toBeUndefined();
    expect(byId(doc, 'T')).toBeDefined();
    expect(di(doc, 'T')).toBeDefined();
  });

  it('does nothing for an unknown id', () => {
    expect(
      run(PROCESS_XML, (d) => deleteElement(d, { id: 'nope' })).result
    ).toBeUndefined();
  });
});

describe('a diagram built from the blank document', () => {
  it('reads back as the elements, names and flow that were drawn', () => {
    const start = run(blankDiagramXml(), (d) =>
      addElement(d, { kind: 'startEvent', at: { x: 100, y: 100 } })
    );
    const task = run(start.out, (d) =>
      addElement(d, { kind: 'task', at: { x: 300, y: 100 } })
    );
    const flow = run(task.out, (d) =>
      connect(d, { sourceId: start.result ?? '', targetId: task.result ?? '' })
    );
    const named = run(flow.out, (d) =>
      rename(d, { id: task.result ?? '', name: 'Review' })
    );
    const parsed = parseBpmnXml(named.out);
    const model = parsed.ok ? parsed.model : undefined;

    expect(model?.shapes.get(task.result ?? '')).toMatchObject({
      kind: 'task',
      name: 'Review',
    });
    expect(model?.edges.get(flow.result ?? '')).toMatchObject({
      kind: 'sequenceFlow',
      sourceId: start.result,
      targetId: task.result,
    });
    expect(model?.generatedLayout).toBe(false);
    expect(model?.diagrams[0].shapes).toHaveLength(2);
    expect(model?.diagrams[0].edges).toHaveLength(1);
  });
});
