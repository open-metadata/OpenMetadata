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
import { parseBpmnXml } from '../ProcessCanvas/bpmnParse.utils';
import {
  changeOfStep,
  countElements,
  countFlows,
  invertStep,
  linkChangeTo,
  storedStep,
} from './ProcessDesigner.utils';

const QUOTED = 'Q3 "close"';
const XML = `<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI" id="D"><bpmn:process id="P"><bpmn:task id="${QUOTED.replace(
  /"/g,
  '&quot;'
)}" name="Close"/></bpmn:process><bpmndi:BPMNDiagram id="Diagram_1"><bpmndi:BPMNPlane id="Plane_1" bpmnElement="P"/></bpmndi:BPMNDiagram></bpmn:definitions>`;
const link = (elementId: string, id: string) => ({
  elementId,
  entity: { id, type: 'table', fullyQualifiedName: `db.${id}` },
});

describe('linkChangeTo', () => {
  it('adds a link to an element whose id holds a double quote', () => {
    expect(
      linkChangeTo([link('Gone', 'old')], {
        xml: XML,
        links: [link(QUOTED, 'orders')],
      })
    ).toEqual({
      add: [{ elementId: QUOTED, entity: { id: 'orders', type: 'table' } }],
      remove: [{ elementId: 'Gone', entity: { id: 'old', type: 'table' } }],
    });
  });

  it('adds no link to an id only the diagram interchange has, nor to a deleted entity', () => {
    expect(
      linkChangeTo([], {
        xml: XML,
        links: [
          link('Plane_1', 'di'),
          { ...link(QUOTED, 'gone'), deleted: true },
        ],
      })
    ).toBeUndefined();
  });

  it('knows no change while either side of it did not load', () => {
    expect(linkChangeTo(undefined, { xml: XML, links: [] })).toBeUndefined();
    expect(
      linkChangeTo([link(QUOTED, 'orders')], { xml: XML })
    ).toBeUndefined();
  });
});

describe('storedStep', () => {
  const sent = (elementId: string, id: string) => ({
    elementId,
    entity: { id, type: 'table' },
  });

  it('holds only the links the change named that the server stored, not those of another editor', () => {
    expect(
      storedStep(
        {
          add: [sent(QUOTED, 'orders'), sent(QUOTED, 'refused')],
          remove: [sent(QUOTED, 'old')],
        },
        [link(QUOTED, 'old'), link(QUOTED, 'gone-elsewhere')],
        [link(QUOTED, 'orders'), link(QUOTED, 'theirs')]
      )
    ).toEqual({ add: [link(QUOTED, 'orders')], remove: [link(QUOTED, 'old')] });
  });

  it('is nothing when the change added a link that was there already', () => {
    expect(
      storedStep(
        { add: [sent(QUOTED, 'orders')] },
        [link(QUOTED, 'orders')],
        [link(QUOTED, 'orders')]
      )
    ).toBeUndefined();
  });
});

describe('changeOfStep', () => {
  it('sends the inverse of a step, re-adding only links the document can hold to live entities', () => {
    const step = {
      add: [link(QUOTED, 'orders')],
      remove: [
        link(QUOTED, 'old'),
        link('Gone', 'dangling'),
        { ...link(QUOTED, 'gone'), deleted: true },
      ],
    };

    expect(changeOfStep(invertStep(step), XML)).toEqual({
      add: [{ elementId: QUOTED, entity: { id: 'old', type: 'table' } }],
      remove: [{ elementId: QUOTED, entity: { id: 'orders', type: 'table' } }],
    });
  });
});

describe('countElements and countFlows', () => {
  const DEFINITIONS = `<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" id="D" targetNamespace="urn:t"><bpmn:dataStore id="Store_def" name="Orders"/><bpmn:process id="P"><bpmn:startEvent id="S"/><bpmn:task id="T"/><bpmn:dataStoreReference id="Store_ref" dataStoreRef="Store_def"/><bpmn:sequenceFlow id="F1" sourceRef="S" targetRef="T"/></bpmn:process></bpmn:definitions>`;

  it('counts the drawn shapes and flows, not the data definition a reference points to', () => {
    const parsed = parseBpmnXml(DEFINITIONS);
    if (!parsed.ok) {
      throw new Error(parsed.error);
    }

    expect(countElements(parsed.model)).toBe(3);
    expect(countFlows(parsed.model)).toBe(1);
  });

  it('counts nothing for no model', () => {
    expect(countElements(undefined)).toBe(0);
    expect(countFlows(undefined)).toBe(0);
  });
});
