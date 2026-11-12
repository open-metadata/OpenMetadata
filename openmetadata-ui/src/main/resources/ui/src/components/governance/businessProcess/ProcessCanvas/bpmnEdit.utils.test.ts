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
  appendElement,
  blankDiagramXml,
  connect,
  connectionRefusal,
  deleteElement,
  editXml,
  moveShape,
  nudgeShape,
  rename,
  rerouteAll,
  route,
  xmlParseError,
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
      x: 334,
      y: 262,
      width: 132,
      height: 76,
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

  it('changes nothing for a move that ends where the shape is, also once the lane minimum clamps it', () => {
    const moved = (id: string, bounds: Bounds) =>
      run(PROCESS_XML, (d) => moveShape(d, { id, bounds })).result;

    expect([
      moved('T', { x: 150, y: 20, width: 100, height: 80 }),
      moved('L2', { x: 0, y: 100, width: 600, height: 50 }),
      moved('T', { x: 150, y: 20, width: 101, height: 80 }),
    ]).toEqual([undefined, undefined, 'T']);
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

describe('addElement for every palette kind', () => {
  const ID = (type: string) => `${type}_00000000`;
  const added = (
    kind: Parameters<typeof addElement>[1]['kind'],
    name?: string
  ) => {
    const random = jest.spyOn(Math, 'random').mockReturnValue(0);
    const { out } = run(blankDiagramXml(), (d) =>
      addElement(d, { kind, at: { x: 200, y: 200 }, name })
    );
    random.mockRestore();

    return out;
  };

  it.each([
    ['userTask', 'UserTask', 'User task', 134, 162, 132, 76],
    ['serviceTask', 'ServiceTask', 'Service task', 134, 162, 132, 76],
    ['scriptTask', 'ScriptTask', 'Script task', 134, 162, 132, 76],
    ['sendTask', 'SendTask', 'Send task', 134, 162, 132, 76],
    ['receiveTask', 'ReceiveTask', 'Receive task', 134, 162, 132, 76],
    ['manualTask', 'ManualTask', 'Manual task', 134, 162, 132, 76],
    [
      'businessRuleTask',
      'BusinessRuleTask',
      'Business rule',
      134,
      162,
      132,
      76,
    ],
    ['eventBasedGateway', 'EventBasedGateway', '', 175, 175, 50, 50],
  ] as const)(
    'writes %s as a semantic element with its diagram shape',
    (kind, type, name, x, y, w, h) => {
      const out = added(kind, name || undefined);
      const label = name ? ` name="${name}"` : '';

      expect(out).toContain(
        `<bpmn:${kind} id="${ID(type)}"${label}/></bpmn:process>`
      );
      expect(out).toContain(
        `<bpmndi:BPMNShape id="${ID(type)}_di" bpmnElement="${ID(
          type
        )}"><dc:Bounds x="${x}" y="${y}" width="${w}" height="${h}"/></bpmndi:BPMNShape>`
      );
    }
  );

  it('writes a collapsed sub-process', () => {
    const out = added('subProcess', 'Sub-process');

    expect(out).toContain(
      `<bpmn:subProcess id="${ID('SubProcess')}" name="Sub-process"/>`
    );
    expect(out).toContain(
      `<bpmndi:BPMNShape id="${ID('SubProcess')}_di" bpmnElement="${ID(
        'SubProcess'
      )}" isExpanded="false"><dc:Bounds x="110" y="145" width="180" height="110"/></bpmndi:BPMNShape>`
    );
  });

  it('writes a timer catch event that waits one day', () => {
    const out = added('intermediateTimer', 'Wait');

    expect(out).toContain(
      `<bpmn:intermediateCatchEvent id="${ID(
        'IntermediateCatchEvent'
      )}" name="Wait"><bpmn:timerEventDefinition><bpmn:timeDuration>P1D</bpmn:timeDuration></bpmn:timerEventDefinition></bpmn:intermediateCatchEvent>`
    );
    expect(out).toContain(
      `<bpmndi:BPMNShape id="${ID(
        'IntermediateCatchEvent'
      )}_di" bpmnElement="${ID(
        'IntermediateCatchEvent'
      )}"><dc:Bounds x="182" y="182" width="36" height="36"/></bpmndi:BPMNShape>`
    );
  });

  it('writes a message catch event', () => {
    expect(added('intermediateMessage')).toContain(
      `<bpmn:intermediateCatchEvent id="${ID(
        'IntermediateCatchEvent'
      )}"><bpmn:messageEventDefinition/></bpmn:intermediateCatchEvent>`
    );
  });

  it('shows the exclusive gateway marker', () => {
    expect(added('exclusiveGateway')).toContain(
      `<bpmndi:BPMNShape id="${ID('ExclusiveGateway')}_di" bpmnElement="${ID(
        'ExclusiveGateway'
      )}" isMarkerVisible="true">`
    );
  });

  it('writes the text of an annotation from its name', () => {
    expect(added('textAnnotation', 'Annotation')).toContain(
      `<bpmn:textAnnotation id="${ID(
        'TextAnnotation'
      )}"><bpmn:text>Annotation</bpmn:text></bpmn:textAnnotation>`
    );
  });

  it('puts a lane into the process of a diagram without pools and gives it the nodes inside', () => {
    const start = run(blankDiagramXml(), (d) =>
      addElement(d, { kind: 'startEvent', at: { x: 100, y: 100 } })
    );
    const lane = run(start.out, (d) =>
      addElement(d, { kind: 'lane', at: { x: 480, y: 100 }, name: 'Sales' })
    );
    const laneEl = byId(lane.doc, lane.result ?? '');

    expect(laneEl?.parentElement?.localName).toBe('laneSet');
    expect(laneEl?.getAttribute('name')).toBe('Sales');
    expect(refs(laneEl, 'flowNodeRef')).toEqual([start.result]);
    expect(boundsOf(lane.doc, lane.result ?? '')).toEqual({
      x: 0,
      y: 15,
      width: 960,
      height: 170,
    });
  });
});

describe('appendElement', () => {
  it('places the element right of the source, connected, in the lane it lands in', () => {
    const { result: id, doc } = run(PROCESS_XML, (d) =>
      appendElement(d, { sourceId: 'S', kind: 'task' })
    );

    expect(boundsOf(doc, id ?? '')).toEqual({
      x: 156,
      y: 132,
      width: 132,
      height: 76,
    });
    expect(refs(byId(doc, 'L2'), 'flowNodeRef')).toEqual([id]);
    expect(
      Array.from(doc.getElementsByTagNameNS('*', 'sequenceFlow')).some(
        (f) =>
          f.getAttribute('sourceRef') === 'S' &&
          f.getAttribute('targetRef') === id
      )
    ).toBe(true);
  });

  it('moves down a row for as long as the spot next to the source is taken', () => {
    const start = run(blankDiagramXml(), (d) =>
      addElement(d, { kind: 'startEvent', at: { x: 100, y: 100 } })
    );
    const first = run(start.out, (d) =>
      appendElement(d, { sourceId: start.result ?? '', kind: 'task' })
    );
    const second = run(first.out, (d) =>
      appendElement(d, { sourceId: start.result ?? '', kind: 'userTask' })
    );

    expect(boundsOf(first.doc, first.result ?? '')).toEqual({
      x: 188,
      y: 62,
      width: 132,
      height: 76,
    });
    expect(boundsOf(second.doc, second.result ?? '')).toEqual({
      x: 188,
      y: 182,
      width: 132,
      height: 76,
    });
  });

  it('refuses to append after an end event or from a lane', () => {
    const { result } = run(PROCESS_XML, (d) => {
      const end = addElement(d, { kind: 'endEvent', at: { x: 0, y: 0 } }) ?? '';

      return [
        appendElement(d, { sourceId: end, kind: 'task' }),
        appendElement(d, { sourceId: 'L1', kind: 'task' }),
      ];
    });

    expect(result).toEqual([undefined, undefined]);
  });
});

describe('connectionRefusal', () => {
  it('names the reason for every refused connection', () => {
    const { result } = run(PROCESS_XML, (d) => {
      const end = addElement(d, { kind: 'endEvent', at: { x: 0, y: 0 } }) ?? '';
      const ask = (sourceId: string, targetId: string) =>
        connectionRefusal(d, { sourceId, targetId });

      return {
        self: ask('T', 'T'),
        intoLane: ask('T', 'L1'),
        outOfLane: ask('L1', 'T'),
        outOfStore: ask('D', 'T'),
        intoStore: ask('T', 'D'),
        outOfNote: ask('A', 'T'),
        intoNote: ask('T', 'A'),
        outOfEnd: ask(end, 'T'),
        intoStart: ask('T', 'S'),
        duplicate: ask('S', 'T'),
        allowed: ask('G', 'T'),
        unknown: ask('T', 'missing'),
      };
    });

    expect(result).toEqual({
      self: 'selfLoop',
      intoLane: 'unsupported',
      outOfLane: 'unsupported',
      outOfStore: 'unsupported',
      intoStore: 'unsupported',
      outOfNote: 'unsupported',
      intoNote: 'unsupported',
      outOfEnd: 'outOfEnd',
      intoStart: 'intoStart',
      duplicate: 'duplicate',
      allowed: undefined,
      unknown: 'unsupported',
    });
  });
});

describe('nudgeShape and lanes', () => {
  it('moves a shape by the step and re-routes its flows', () => {
    const { doc } = run(PROCESS_XML, (d) =>
      nudgeShape(d, { id: 'G', dx: 50, dy: 0 })
    );

    expect(boundsOf(doc, 'G')).toEqual({
      x: 400,
      y: 25,
      width: 50,
      height: 50,
    });
    expect(points(doc, 'F2')[3]).toEqual([400, 50]);
  });

  it('ignores a nudge of an element without a shape', () => {
    expect(
      run(PROCESS_XML, (d) => nudgeShape(d, { id: 'F1', dx: 10, dy: 0 })).result
    ).toBeUndefined();
  });

  it('carries the elements inside a lane when the lane moves', () => {
    const { doc } = run(PROCESS_XML, (d) =>
      nudgeShape(d, { id: 'L1', dx: 0, dy: 10 })
    );

    expect(boundsOf(doc, 'L1')).toEqual({
      x: 0,
      y: 10,
      width: 600,
      height: 100,
    });
    expect(boundsOf(doc, 'S')).toEqual({ x: 50, y: 42, width: 36, height: 36 });
    expect(boundsOf(doc, 'T')).toEqual({
      x: 150,
      y: 30,
      width: 100,
      height: 80,
    });
    expect(boundsOf(doc, 'L2').y).toBe(100);
  });

  it('never resizes a lane below 300 x 100', () => {
    const { doc } = run(PROCESS_XML, (d) =>
      moveShape(d, {
        id: 'L1',
        bounds: { x: 0, y: 0, width: 120, height: 40 },
      })
    );

    expect(boundsOf(doc, 'L1')).toEqual({
      x: 0,
      y: 0,
      width: 300,
      height: 100,
    });
  });

  it('keeps the size of a small lane that is only moved', () => {
    const small = PROCESS_XML.replace(
      'x="0" y="100" width="600" height="100"',
      'x="0" y="100" width="200" height="60"'
    );
    const { doc } = run(small, (d) =>
      nudgeShape(d, { id: 'L2', dx: 0, dy: 10 })
    );

    expect(boundsOf(doc, 'L2')).toEqual({
      x: 0,
      y: 110,
      width: 200,
      height: 60,
    });
  });
});

describe('routing', () => {
  const gateway = { x: 350, y: 25, width: 50, height: 50 };
  const below = { x: 500, y: 200, width: 100, height: 80 };
  const above = { x: 500, y: -150, width: 100, height: 80 };

  it('leaves a gateway from the bottom vertex for a row below', () => {
    expect(route(gateway, below, { fromGateway: true })).toEqual([
      { x: 375, y: 75 },
      { x: 375, y: 240 },
      { x: 500, y: 240 },
    ]);
  });

  it('leaves a gateway from the top vertex for a row above', () => {
    expect(route(gateway, above, { fromGateway: true })).toEqual([
      { x: 375, y: 25 },
      { x: 375, y: -110 },
      { x: 500, y: -110 },
    ]);
  });

  it('leaves a gateway from its side when the target is on the same row', () => {
    expect(
      route(
        gateway,
        { x: 500, y: 20, width: 100, height: 60 },
        { fromGateway: true }
      )
    ).toEqual([
      { x: 400, y: 50 },
      { x: 500, y: 50 },
    ]);
  });

  it('draws one line between the borders for the straight option', () => {
    expect(route(gateway, below, { style: 'straight' })).toEqual([
      { x: 398, y: 75 },
      { x: 513, y: 200 },
    ]);
  });

  it('writes the routing of a new flow from a gateway into the diagram', () => {
    const doc = run(PROCESS_XML, (d) => {
      const task =
        addElement(d, { kind: 'task', at: { x: 550, y: 240 } }) ?? '';

      return connect(d, { sourceId: 'G', targetId: task });
    }).doc;
    const flow = Array.from(doc.getElementsByTagNameNS('*', 'sequenceFlow')).at(
      -1
    );

    expect(points(doc, flow?.getAttribute('id') ?? '')).toEqual([
      [375, 75],
      [375, 240],
      [484, 240],
    ]);
  });

  it('redraws every flow straight on request', () => {
    const { doc, result } = run(PROCESS_XML, (d) => rerouteAll(d, 'straight'));

    expect(result).toBe(true);
    expect(points(doc, 'F1')).toEqual([
      [86, 51],
      [150, 56],
    ]);
  });
});

describe('editXml encoding and xmlParseError', () => {
  it('declares UTF-8 for a document that was declared another encoding', () => {
    const latin = PROCESS_XML.replace('UTF-8', 'ISO-8859-1');
    const { xml } = editXml(latin, (d) =>
      addElement(d, { kind: 'task', at: { x: 0, y: 0 } })
    );

    expect(xml.split('\n')[0]).toBe('<?xml version="1.0" encoding="UTF-8"?>');
  });

  it('writes one declaration when the serializer keeps the parsed one, as Chromium does', () => {
    const latinDeclaration = '<?xml version="1.0" encoding="ISO-8859-1"?>';
    const serialize = XMLSerializer.prototype.serializeToString;
    const chromium = jest
      .spyOn(XMLSerializer.prototype, 'serializeToString')
      .mockImplementation(function (this: XMLSerializer, node: Node) {
        return latinDeclaration + serialize.call(this, node);
      });

    const { xml } = editXml(
      PROCESS_XML.replace('UTF-8', 'ISO-8859-1'),
      () => undefined
    );
    chromium.mockRestore();

    expect(xml).toBe(PROCESS_XML);
  });

  it('reports malformed XML and accepts well-formed XML', () => {
    expect(xmlParseError('<a><b></a>')).toEqual(expect.stringMatching(/\S/));
    expect(xmlParseError(PROCESS_XML)).toBeUndefined();
  });
});

describe('editing a document without BPMNDI', () => {
  const NO_DI_XML = [
    `<bpmn:definitions ${NS} id="D" targetNamespace="urn:t"><bpmn:process id="P">`,
    '<bpmn:startEvent id="S"/><bpmn:task id="T"/><bpmn:endEvent id="E"/>',
    '<bpmn:sequenceFlow id="F1" sourceRef="S" targetRef="T"/>',
    '<bpmn:sequenceFlow id="F2" sourceRef="T" targetRef="E"/>',
    '</bpmn:process></bpmn:definitions>',
  ].join('');
  const reloaded = (xml: string) => {
    const parsed = parseBpmnXml(xml);
    if (!parsed.ok) {
      throw new Error(parsed.error);
    }

    return parsed;
  };
  const displayed = reloaded(NO_DI_XML).model.diagrams[0];
  const shownAt = (elementId: string) =>
    displayed.shapes.find((s) => s.elementId === elementId)?.bounds;

  it('keeps a moved shape and leaves the others where the canvas showed them', () => {
    const target = { x: 400, y: 300, width: 100, height: 80 };
    const { out } = run(NO_DI_XML, (d) =>
      moveShape(d, { id: 'T', bounds: target })
    );

    const { model } = reloaded(out);
    const after = (id: string) =>
      model.diagrams[0].shapes.find((s) => s.elementId === id)?.bounds;

    expect(model.generatedLayout).toBe(false);
    expect(after('T')).toEqual(target);
    expect(after('S')).toEqual(shownAt('S'));
    expect(after('E')).toEqual(shownAt('E'));
  });

  it('nudges a shape from where the canvas showed it and keeps the others there', () => {
    const shown = shownAt('T') as Bounds;
    const { out, result } = run(NO_DI_XML, (d) =>
      nudgeShape(d, { id: 'T', dx: 10, dy: -5 })
    );

    const { model } = reloaded(out);
    const after = (id: string) =>
      model.diagrams[0].shapes.find((s) => s.elementId === id)?.bounds;

    expect(result).toBe('T');
    expect(model.generatedLayout).toBe(false);
    expect(after('T')).toEqual({ ...shown, x: shown.x + 10, y: shown.y - 5 });
    expect(after('S')).toEqual(shownAt('S'));
    expect(after('E')).toEqual(shownAt('E'));
  });

  it('keeps a resized shape', () => {
    const resized = { ...(shownAt('T') as Bounds), width: 220 };
    const { out } = run(NO_DI_XML, (d) =>
      moveShape(d, { id: 'T', bounds: resized })
    );

    expect(
      reloaded(out).model.diagrams[0].shapes.find((s) => s.elementId === 'T')
        ?.bounds.width
    ).toBe(220);
  });

  it('keeps the other shapes and their flows when an element is added', () => {
    const { out } = run(NO_DI_XML, (d) =>
      addElement(d, { kind: 'task', at: { x: 900, y: 900 } })
    );

    const { model } = reloaded(out);

    expect(model.diagrams[0].shapes).toHaveLength(4);
    expect(model.diagrams[0].edges).toHaveLength(2);
    expect(
      model.diagrams[0].shapes.find((s) => s.elementId === 'T')?.bounds
    ).toEqual(shownAt('T'));
  });

  it('appends an element after a shape that only had a generated layout', () => {
    const { out, result } = run(NO_DI_XML, (d) =>
      appendElement(d, { sourceId: 'T', kind: 'task' })
    );

    expect(result).toBeDefined();
    expect(reloaded(out).model.diagrams[0].shapes).toHaveLength(4);
  });

  it('leaves a document that already has diagram information to the move alone', () => {
    const { doc } = run(PROCESS_XML, (d) =>
      moveShape(d, {
        id: 'T',
        bounds: { x: 150, y: 220, width: 100, height: 80 },
      })
    );

    expect(doc.getElementsByTagNameNS('*', 'BPMNDiagram')).toHaveLength(1);
  });
});
