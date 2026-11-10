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
import { linkChangeTo } from './ProcessDesigner.utils';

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
