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
  exportFileName,
  ExportSource,
  toBpmnFile,
  toJsonFile,
} from './bpmnExport.utils';
import { toSvgFile } from './bpmnExportSvg';
import { parseImport } from './bpmnImport.utils';

const OM = 'https://open-metadata.org/schema/bpmn';

const XML = `<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/BPMNDI" xmlns:dc="http://www.omg.org/spec/DD/20100524/DC" xmlns:di="http://www.omg.org/spec/DD/20100524/DI" id="Defs" targetNamespace="urn:t">
  <bpmn:process id="Process_1" name="Pay invoice">
    <bpmn:startEvent id="Start_1" name="Invoice received"><bpmn:outgoing>Flow_1</bpmn:outgoing></bpmn:startEvent>
    <bpmn:serviceTask id="Task_1" name="Match order"><bpmn:incoming>Flow_1</bpmn:incoming></bpmn:serviceTask>
    <bpmn:sequenceFlow id="Flow_1" sourceRef="Start_1" targetRef="Task_1"/>
  </bpmn:process>
  <bpmndi:BPMNDiagram id="D1"><bpmndi:BPMNPlane id="P1" bpmnElement="Process_1">
    <bpmndi:BPMNShape id="S1" bpmnElement="Start_1"><dc:Bounds x="100" y="100" width="36" height="36"/></bpmndi:BPMNShape>
    <bpmndi:BPMNShape id="S2" bpmnElement="Task_1"><dc:Bounds x="200" y="78" width="100" height="80"/></bpmndi:BPMNShape>
    <bpmndi:BPMNEdge id="E1" bpmnElement="Flow_1"><di:waypoint x="136" y="118"/><di:waypoint x="200" y="118"/></bpmndi:BPMNEdge>
  </bpmndi:BPMNPlane></bpmndi:BPMNDiagram>
</bpmn:definitions>`;

const source = (overrides: Partial<ExportSource> = {}): ExportSource => ({
  xml: XML,
  businessProcess: {
    name: 'Process_1',
    displayName: 'Pay invoice',
    description: 'Pays what we owe',
    domains: [
      {
        id: 'd1',
        type: 'domain',
        name: 'Finance',
        fullyQualifiedName: 'Finance',
      },
    ],
    owners: [{ id: 'o1', type: 'team', name: 'finance-team' }],
    processCategory:
      'Core' as ExportSource['businessProcess']['processCategory'],
    document: { revision: 3 } as ExportSource['businessProcess']['document'],
  },
  links: [
    {
      elementId: 'Task_1',
      entity: { type: 'table', fullyQualifiedName: 'svc.db.sch.orders' },
    },
  ],
  ...overrides,
});

describe('exportFileName', () => {
  it('slugifies the display name and falls back to the name', () => {
    expect(
      exportFileName(
        { name: 'Process_1', displayName: 'Order to Cash!' },
        'bpmn'
      )
    ).toBe('order-to-cash.bpmn');
    expect(exportFileName({ name: 'Process_1' }, 'json')).toBe(
      'process-1.json'
    );
  });
});

describe('toBpmnFile', () => {
  it('writes the entity fields on the process and one dataAsset per visible link', () => {
    const xml = toBpmnFile(source());
    const doc = new DOMParser().parseFromString(xml, 'application/xml');
    const process = doc.getElementsByTagNameNS(
      'http://www.omg.org/spec/BPMN/20100524/MODEL',
      'process'
    )[0];
    const assets = Array.from(doc.getElementsByTagNameNS(OM, 'dataAsset'));

    expect(process.getAttributeNS(OM, 'domain')).toBe('Finance');
    expect(process.getAttributeNS(OM, 'owner')).toBe('finance-team');
    expect(process.getAttributeNS(OM, 'category')).toBe('Core');
    expect(assets).toHaveLength(1);
    expect(assets[0].getAttribute('type')).toBe('table');
    expect(assets[0].getAttribute('fullyQualifiedName')).toBe(
      'svc.db.sch.orders'
    );
    expect(assets[0].parentElement?.parentElement?.getAttribute('id')).toBe(
      'Task_1'
    );
  });

  it('leaves out a link whose entity has no name the caller may see', () => {
    const xml = toBpmnFile(
      source({ links: [{ elementId: 'Task_1', entity: { type: 'table' } }] })
    );

    expect(xml).not.toContain('dataAsset');
  });

  it('round-trips through the importer to the same fields and links', () => {
    const result = parseImport(toBpmnFile(source()));

    expect(result.ok && result.process).toMatchObject({
      domain: 'Finance',
      owner: 'finance-team',
      category: 'Core',
      assets: [
        {
          elementId: 'Task_1',
          type: 'table',
          fullyQualifiedName: 'svc.db.sch.orders',
        },
      ],
    });
  });
});

describe('toJsonFile', () => {
  it('has the literal keys of the business process JSON and the whole document as bpmnXml', () => {
    const json = JSON.parse(toJsonFile(source()));

    expect(Object.keys(json)).toEqual([
      'name',
      'displayName',
      'description',
      'domain',
      'owners',
      'processCategory',
      'version',
      'lanes',
      'steps',
      'flows',
      'dataAssets',
      'bpmnXml',
    ]);
    expect(json).toMatchObject({
      name: 'Process_1',
      displayName: 'Pay invoice',
      domain: 'Finance',
      owners: ['finance-team'],
      processCategory: 'Core',
      version: 3,
      dataAssets: [{ type: 'table', fullyQualifiedName: 'svc.db.sch.orders' }],
    });
    expect(json.steps).toEqual([
      { id: 'Start_1', type: 'startEvent', name: 'Invoice received' },
      {
        id: 'Task_1',
        type: 'serviceTask',
        name: 'Match order',
        dataAssets: [
          { type: 'table', fullyQualifiedName: 'svc.db.sch.orders' },
        ],
      },
    ]);
    expect(json.bpmnXml).toContain('<bpmndi:BPMNDiagram');
  });
});

describe('toSvgFile', () => {
  it('draws the diagram without handles or external styles', () => {
    const svg = toSvgFile(XML) ?? '';
    const doc = new DOMParser().parseFromString(svg, 'image/svg+xml');

    expect(doc.documentElement.nodeName).toBe('svg');
    expect(svg).toContain('Match order');
    expect(svg).not.toMatch(
      /data-testid|class="|var\(--|<style|href="http|handle/i
    );
    expect(parseBpmnXml(XML).ok).toBe(true);
  });

  describe('theme colours', () => {
    const STEP = '--tw-color-utility-success-50';

    afterEach(() => {
      document.documentElement.removeAttribute('style');
    });

    it('carries the colour the page resolves for a theme variable', () => {
      document.documentElement.style.setProperty(STEP, 'rgb(236, 253, 243)');

      expect(toSvgFile(XML)).toContain('rgb(236, 253, 243)');
    });

    it('keeps the fallback colour when the variable resolves to nothing', () => {
      const svg = toSvgFile(XML) ?? '';

      expect(svg).toContain('green');
      expect(svg).not.toContain('rgb(236, 253, 243)');
    });
  });

  it('gives nothing for a document that does not parse', () => {
    expect(toSvgFile('<nope')).toBeUndefined();
  });
});
