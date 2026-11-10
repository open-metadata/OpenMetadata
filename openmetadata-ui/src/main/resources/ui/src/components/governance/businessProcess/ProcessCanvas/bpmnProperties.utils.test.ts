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

import { AddKind } from './bpmnEdit.constants';
import { editXml } from './bpmnEdit.utils';
import {
  addKindOf,
  familyOf,
  isXmlName,
  setCondition,
  setDefaultFlow,
  setDocumentation,
  setMessageRef,
  setOmProperty,
  setProcessMeta,
  setScript,
  setTimerDuration,
  switchKind,
} from './bpmnProperties.utils';
import { parseBpmnXml } from './bpmnParse.utils';
import { readDetails } from './bpmnRead.utils';

const OPEN =
  '<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI" xmlns:dc="http://www.omg.org/spec/DD/20100524/DC" id="D" targetNamespace="urn:t">';
const DEFINITIONS_OM =
  '<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI" xmlns:dc="http://www.omg.org/spec/DD/20100524/DC" id="D" targetNamespace="urn:t" xmlns:om="https://open-metadata.org/schema/bpmn">';
const shape = (id: string, attrs = '') =>
  `<bpmndi:BPMNShape id="${id}_di" bpmnElement="${id}"${attrs}><dc:Bounds x="0" y="0" width="10" height="10"/></bpmndi:BPMNShape>`;
const plane = (di: string) =>
  di
    ? `<bpmndi:BPMNPlane id="Pl" bpmnElement="P">${di}</bpmndi:BPMNPlane>`
    : '<bpmndi:BPMNPlane id="Pl" bpmnElement="P"/>';
const wrap = (process: string, di = '', root = '') =>
  `${OPEN}${root}<bpmn:process id="P" name="Old">${process}</bpmn:process><bpmndi:BPMNDiagram id="Dg">${plane(
    di
  )}</bpmndi:BPMNDiagram></bpmn:definitions>`;
const edit = (xml: string, change: (doc: XMLDocument) => unknown) =>
  editXml(xml, change).xml.replace(/^<\?xml[^>]*\?>\n?/, '');
const detailsOf = (xml: string, id: string) => {
  const parsed = parseBpmnXml(xml);
  if (!parsed.ok) {
    throw new Error(parsed.error);
  }

  return readDetails(parsed.doc, id);
};

describe('setOmProperty', () => {
  const task = wrap('<bpmn:userTask id="T" name="Review"/>', shape('T'));

  it('adds the first property inside a new extensionElements and declares the om prefix', () => {
    expect(
      edit(task, (d) =>
        setOmProperty(d, { id: 'T', name: 'performer', value: 'Sales' })
      )
    ).toBe(
      wrap(
        '<bpmn:userTask id="T" name="Review"><bpmn:extensionElements><om:property name="performer" value="Sales"/></bpmn:extensionElements></bpmn:userTask>',
        shape('T')
      ).replace(OPEN, DEFINITIONS_OM)
    );
  });

  it('changes a property in place and keeps vendor extension content', () => {
    const before = wrap(
      '<bpmn:userTask id="T"><bpmn:documentation>doc</bpmn:documentation><bpmn:extensionElements><x:v xmlns:x="urn:x"/>' +
        '<om:property xmlns:om="https://open-metadata.org/schema/bpmn" name="performer" value="Sales"/></bpmn:extensionElements></bpmn:userTask>'
    );

    expect(
      edit(before, (d) =>
        setOmProperty(d, { id: 'T', name: 'performer', value: 'Finance' })
      )
    ).toBe(
      wrap(
        '<bpmn:userTask id="T"><bpmn:documentation>doc</bpmn:documentation><bpmn:extensionElements><x:v xmlns:x="urn:x"/>' +
          '<om:property xmlns:om="https://open-metadata.org/schema/bpmn" name="performer" value="Finance"/></bpmn:extensionElements></bpmn:userTask>'
      )
    );
  });

  it('removes the last property together with its empty extensionElements', () => {
    const before = wrap(
      '<bpmn:userTask id="T"><bpmn:extensionElements><om:property xmlns:om="https://open-metadata.org/schema/bpmn" name="performer" value="Sales"/></bpmn:extensionElements></bpmn:userTask>'
    );

    expect(
      edit(before, (d) =>
        setOmProperty(d, { id: 'T', name: 'performer', value: '' })
      )
    ).toBe(wrap('<bpmn:userTask id="T"/>'));
  });

  it('reports no change for an equal value and for an unknown element', () => {
    const before = wrap(
      '<bpmn:userTask id="T"><bpmn:extensionElements><om:property xmlns:om="https://open-metadata.org/schema/bpmn" name="targetTime" value="PT4H"/></bpmn:extensionElements></bpmn:userTask>'
    );
    const { result } = editXml(before, (d) => [
      setOmProperty(d, { id: 'T', name: 'targetTime', value: 'PT4H' }),
      setOmProperty(d, { id: 'Nope', name: 'targetTime', value: 'PT4H' }),
      setOmProperty(d, { id: 'T', name: 'performer', value: '' }),
    ]);

    expect(result).toEqual([false, false, false]);
    expect(detailsOf(before, 'T').properties).toEqual({ targetTime: 'PT4H' });
  });
});

describe('documentation, timer and script', () => {
  it('writes, changes and clears documentation as the first child', () => {
    const task = wrap(
      '<bpmn:task id="T"><bpmn:incoming>F</bpmn:incoming></bpmn:task>'
    );
    const written = edit(task, (d) =>
      setDocumentation(d, { id: 'T', text: 'Check it' })
    );

    expect(written).toBe(
      wrap(
        '<bpmn:task id="T"><bpmn:documentation>Check it</bpmn:documentation><bpmn:incoming>F</bpmn:incoming></bpmn:task>'
      )
    );
    expect(
      edit(written, (d) => setDocumentation(d, { id: 'T', text: '' }))
    ).toBe(task);
  });

  it('sets the duration of a timer and replaces a date or cycle', () => {
    const timer = wrap(
      '<bpmn:intermediateCatchEvent id="E"><bpmn:timerEventDefinition><bpmn:timeCycle>R3/PT1H</bpmn:timeCycle></bpmn:timerEventDefinition></bpmn:intermediateCatchEvent>'
    );

    expect(
      edit(timer, (d) => setTimerDuration(d, { id: 'E', value: 'PT30M' }))
    ).toBe(
      wrap(
        '<bpmn:intermediateCatchEvent id="E"><bpmn:timerEventDefinition><bpmn:timeDuration>PT30M</bpmn:timeDuration></bpmn:timerEventDefinition></bpmn:intermediateCatchEvent>'
      )
    );
  });

  it('writes the script and its format on a script task only', () => {
    const task = wrap('<bpmn:scriptTask id="S"/><bpmn:task id="T"/>');
    const { xml, result } = editXml(task, (d) => [
      setScript(d, { id: 'S', script: 'x = 1', format: 'groovy' }),
      setScript(d, { id: 'T', script: 'x = 1' }),
    ]);

    expect(result).toEqual([true, false]);
    expect(xml).toContain(
      '<bpmn:scriptTask id="S" scriptFormat="groovy"><bpmn:script>x = 1</bpmn:script></bpmn:scriptTask><bpmn:task id="T"/>'
    );
    expect(detailsOf(xml, 'S')).toMatchObject({
      script: 'x = 1',
      scriptFormat: 'groovy',
    });
  });
});

describe('setMessageRef', () => {
  const event = (ref = '') =>
    `<bpmn:intermediateCatchEvent id="E"><bpmn:messageEventDefinition${ref}/></bpmn:intermediateCatchEvent>`;

  it('creates a bpmn:message and points the event at it', () => {
    const out = edit(wrap(event()), (d) =>
      setMessageRef(d, { id: 'E', name: 'Order received' })
    );

    expect(out).toMatch(
      /<bpmn:messageEventDefinition messageRef="(Message_[a-z0-9]{8})"\/><\/bpmn:intermediateCatchEvent><\/bpmn:process><bpmn:message id="\1" name="Order received"\/><bpmndi:BPMNDiagram/
    );
  });

  it('renames a message used by this event only', () => {
    const before = wrap(
      event(' messageRef="M1"'),
      '',
      '<bpmn:message id="M1" name="Old"/>'
    );

    expect(
      edit(before, (d) => setMessageRef(d, { id: 'E', name: 'New' }))
    ).toBe(
      wrap(event(' messageRef="M1"'), '', '<bpmn:message id="M1" name="New"/>')
    );
  });

  it('gives a message shared by two events a copy instead of renaming both', () => {
    const before = wrap(
      `${event(' messageRef="M1"')}${event(' messageRef="M1"').replace(
        '"E"',
        '"E2"'
      )}`,
      '',
      '<bpmn:message id="M1" name="Shared"/>'
    );
    const { xml } = editXml(before, (d) =>
      setMessageRef(d, { id: 'E', name: 'Mine' })
    );

    expect(detailsOf(xml, 'E').messageName).toBe('Mine');
    expect(detailsOf(xml, 'E2').messageName).toBe('Shared');
  });

  it('drops the reference and its unshared message when the name is cleared', () => {
    const before = wrap(
      event(' messageRef="M1"'),
      '',
      '<bpmn:message id="M1" name="Old"/>'
    );

    expect(edit(before, (d) => setMessageRef(d, { id: 'E', name: '' }))).toBe(
      wrap(event())
    );
  });
});

describe('default flow and condition', () => {
  const gateway = (attrs = '', cond = '') =>
    wrap(
      `<bpmn:exclusiveGateway id="G"${attrs}/><bpmn:sequenceFlow id="F1" sourceRef="G" targetRef="A"${
        cond ? `>${cond}</bpmn:sequenceFlow>` : '/>'
      }<bpmn:sequenceFlow id="F2" sourceRef="G" targetRef="B"/>`
    );

  it('sets one default flow per gateway and clears it', () => {
    const first = edit(gateway(), (d) =>
      setDefaultFlow(d, { gatewayId: 'G', flowId: 'F1' })
    );
    const second = edit(first, (d) =>
      setDefaultFlow(d, { gatewayId: 'G', flowId: 'F2' })
    );

    expect(first).toBe(gateway(' default="F1"'));
    expect(second).toBe(gateway(' default="F2"'));
    expect(edit(second, (d) => setDefaultFlow(d, { gatewayId: 'G' }))).toBe(
      gateway()
    );
  });

  it('refuses a flow that does not leave the gateway', () => {
    const { result } = editXml(gateway(), (d) =>
      setDefaultFlow(d, { gatewayId: 'G', flowId: 'Nope' })
    );

    expect(result).toBe(false);
  });

  it('writes a condition and takes the default marker off that flow', () => {
    const before = gateway(' default="F1"');

    expect(
      edit(before, (d) =>
        setCondition(d, { flowId: 'F1', expression: '${total > 100}' })
      )
    ).toBe(
      gateway(
        '',
        '<bpmn:conditionExpression>${total &gt; 100}</bpmn:conditionExpression>'
      )
    );
  });

  it('removes the condition when the flow becomes the default', () => {
    const before = gateway(
      '',
      '<bpmn:conditionExpression>x</bpmn:conditionExpression>'
    );

    expect(
      edit(before, (d) => setDefaultFlow(d, { gatewayId: 'G', flowId: 'F1' }))
    ).toBe(gateway(' default="F1"'));
  });
});

describe('switchKind', () => {
  it('turns a user task into a service task keeping id, name, flows, documentation, extension and DI', () => {
    const before = wrap(
      '<bpmn:userTask id="T" name="Check"><bpmn:documentation>d</bpmn:documentation><bpmn:extensionElements><x:v xmlns:x="urn:x"/>' +
        '</bpmn:extensionElements><bpmn:incoming>F1</bpmn:incoming><bpmn:outgoing>F2</bpmn:outgoing></bpmn:userTask>',
      shape('T')
    );

    expect(
      edit(before, (d) => switchKind(d, { id: 'T', kind: 'serviceTask' }))
    ).toBe(
      wrap(
        '<bpmn:serviceTask id="T" name="Check"><bpmn:documentation>d</bpmn:documentation><bpmn:extensionElements>' +
          '<x:v xmlns:x="urn:x"/></bpmn:extensionElements><bpmn:incoming>F1</bpmn:incoming><bpmn:outgoing>F2</bpmn:outgoing></bpmn:serviceTask>',
        shape('T')
      )
    );
  });

  it('drops the script when a script task becomes a manual task', () => {
    const before = wrap(
      '<bpmn:scriptTask id="T" scriptFormat="js"><bpmn:script>x</bpmn:script></bpmn:scriptTask>'
    );

    expect(
      edit(before, (d) => switchKind(d, { id: 'T', kind: 'manualTask' }))
    ).toBe(wrap('<bpmn:manualTask id="T"/>'));
  });

  it('turns a start event into a timer catch event with a duration', () => {
    const before = wrap(
      '<bpmn:startEvent id="S"><bpmn:outgoing>F</bpmn:outgoing></bpmn:startEvent>'
    );

    expect(
      edit(before, (d) => switchKind(d, { id: 'S', kind: 'intermediateTimer' }))
    ).toBe(
      wrap(
        '<bpmn:intermediateCatchEvent id="S"><bpmn:outgoing>F</bpmn:outgoing><bpmn:timerEventDefinition><bpmn:timeDuration>P1D</bpmn:timeDuration>' +
          '</bpmn:timerEventDefinition></bpmn:intermediateCatchEvent>'
      )
    );
  });

  it('drops the default attribute when an exclusive gateway becomes parallel and fixes the marker', () => {
    const before = wrap(
      '<bpmn:exclusiveGateway id="G" default="F1"/>',
      shape('G', ' isMarkerVisible="true"')
    );

    expect(
      edit(before, (d) => switchKind(d, { id: 'G', kind: 'parallelGateway' }))
    ).toBe(wrap('<bpmn:parallelGateway id="G"/>', shape('G')));
  });

  it('does nothing when the element already is the kind', () => {
    const xml = wrap('<bpmn:task id="T"/>');

    expect(
      editXml(xml, (d) => switchKind(d, { id: 'T', kind: 'task' })).result
    ).toBe(false);
  });

  it('lists the family and the current kind of a parsed element', () => {
    const xml = wrap(
      '<bpmn:intermediateCatchEvent id="E"><bpmn:messageEventDefinition/></bpmn:intermediateCatchEvent>',
      shape('E')
    );
    const parsed = parseBpmnXml(xml);
    const info = parsed.ok ? parsed.model.shapes.get('E') : undefined;

    expect(info && addKindOf(info)).toBe(
      'intermediateMessage' satisfies AddKind
    );
    expect(info && familyOf(info)).toEqual([
      'startEvent',
      'intermediateTimer',
      'intermediateMessage',
      'endEvent',
    ]);
  });
});

describe('setProcessMeta', () => {
  const xml =
    `${OPEN}<bpmn:process id="P" name="Old"><bpmn:task id="T"/></bpmn:process><bpmndi:BPMNDiagram id="Dg">` +
    `<bpmndi:BPMNPlane id="Pl" bpmnElement="P"/></bpmndi:BPMNDiagram></bpmn:definitions>`;

  it('writes the name and the description and renames the id with its references', () => {
    expect(
      edit(xml, (d) =>
        setProcessMeta(d, {
          name: 'Order to cash',
          documentation: 'From order to payment.',
          id: 'orderToCash',
        })
      )
    ).toBe(
      `${OPEN}<bpmn:process id="orderToCash" name="Order to cash"><bpmn:documentation>From order to payment.</bpmn:documentation>` +
        `<bpmn:task id="T"/></bpmn:process><bpmndi:BPMNDiagram id="Dg"><bpmndi:BPMNPlane id="Pl" bpmnElement="orderToCash"/></bpmndi:BPMNDiagram></bpmn:definitions>`
    );
  });

  it('refuses an id another element already has', () => {
    const { xml: out, result } = editXml(xml, (d) =>
      setProcessMeta(d, { id: 'T', name: 'X' })
    );

    expect(result).toBe(false);
    expect(out).not.toContain('name="X"');
  });

  it('checks the process id is an XML name', () => {
    expect(['order_to-cash.2', '_a', '1abc', 'a b', ''].map(isXmlName)).toEqual(
      [true, true, false, false, false]
    );
  });
});
