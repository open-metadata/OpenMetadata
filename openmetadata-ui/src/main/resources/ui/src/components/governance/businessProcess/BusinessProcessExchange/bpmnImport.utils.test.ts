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
import { readFileSync } from 'fs';
import { join } from 'path';
import { decodeBpmnBytes } from '../../../../utils/BpmnDocumentUtils';
import { parseBpmnXml } from '../ProcessCanvas/bpmnParse.utils';
import { MAX_IMPORT_BYTES } from './bpmnExchange.constants';
import { parseImport, readImportFile, resultOf } from './bpmnImport.utils';

const OM = 'https://open-metadata.org/schema/bpmn';
const MIWG_A_1_0 = join(
  process.cwd(),
  'playwright/test-data/business-process/miwg-a-1-0.bpmn'
);

const definitions = (body: string, extra = '') =>
  `<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:om="${OM}" id="Defs" targetNamespace="urn:t">${body}</bpmn:definitions>${extra}`;

const NO_DIAGRAM = definitions(
  `<bpmn:process id="Process_1" name="Pay invoice" om:domain="Finance" om:owner="finance-team" om:category="Core">
    <bpmn:startEvent id="Start_1" name="Invoice received"><bpmn:outgoing>Flow_1</bpmn:outgoing></bpmn:startEvent>
    <bpmn:serviceTask id="Task_1" name="Match order">
      <bpmn:extensionElements><om:dataAsset type="table" fullyQualifiedName="svc.db.sch.orders"/></bpmn:extensionElements>
    </bpmn:serviceTask>
    <bpmn:endEvent id="End_1"/>
    <bpmn:sequenceFlow id="Flow_1" sourceRef="Start_1" targetRef="Task_1"/>
    <bpmn:sequenceFlow id="Flow_2" sourceRef="Task_1" targetRef="End_1"/>
  </bpmn:process>`
);

const WITH_KEPT_ELEMENTS = definitions(
  `<bpmn:process id="Process_2">
    <bpmn:startEvent id="Start_1"/>
    <bpmn:userTask id="Task_1" name="Review"/>
    <bpmn:complexGateway id="Gate_1"/>
    <bpmn:endEvent id="End_1"/>
    <bpmn:sequenceFlow id="F1" sourceRef="Start_1" targetRef="Task_1"/>
    <bpmn:sequenceFlow id="F2" sourceRef="Task_1" targetRef="Gate_1"/>
    <bpmn:sequenceFlow id="F3" sourceRef="Gate_1" targetRef="End_1"/>
  </bpmn:process>`
);

const imported = (text: string) => {
  const result = parseImport(text);
  if (!result.ok) {
    throw new Error(`expected a parse, got ${result.error.code}`);
  }

  return result.process;
};

describe('parseImport', () => {
  it('previews a MIWG reference file with its own layout', () => {
    const { summary } = imported(decodeBpmnBytes(readFileSync(MIWG_A_1_0)));

    expect(summary).toEqual({
      elements: 5,
      flows: 4,
      hasLayout: true,
      keptElements: 0,
    });
  });

  it('counts elements the canvas keeps but the palette cannot edit', () => {
    const { summary } = imported(WITH_KEPT_ELEMENTS);

    expect(summary.keptElements).toBe(1);
    expect(summary.elements).toBe(4);
  });

  it('generates a diagram for a file without BPMNDI', () => {
    const { xml, summary } = imported(NO_DIAGRAM);
    const reparsed = parseBpmnXml(xml);

    expect(summary.hasLayout).toBe(false);
    expect(xml).toContain('BPMNShape');
    expect(reparsed.ok && reparsed.model.shapes.size).toBe(3);
    expect(reparsed.ok && reparsed.model.edges.size).toBe(2);
  });

  it('lays generated shapes out left to right without overlapping', () => {
    const parsed = parseBpmnXml(imported(NO_DIAGRAM).xml);
    if (!parsed.ok) {
      throw new Error('generated xml did not parse');
    }
    const bounds = (id: string) =>
      parsed.model.diagrams[0].shapes.find((s) => s.elementId === id)?.bounds;
    const [start, task, end] = ['Start_1', 'Task_1', 'End_1'].map(bounds);

    expect(start && task && start.x + start.width).toBeLessThan(task?.x ?? 0);
    expect(task && end && task.x + task.width).toBeLessThan(end?.x ?? 0);
  });

  it('takes om fields and data assets out of the document', () => {
    const process = imported(NO_DIAGRAM);

    expect(process).toMatchObject({
      processId: 'Process_1',
      displayName: 'Pay invoice',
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
    expect(process.xml).not.toContain('om:domain');
    expect(process.xml).not.toContain('om:owner');
    expect(process.xml).not.toContain('om:category');
    expect(process.xml).not.toContain('dataAsset');
  });

  it('ignores a category the entity does not know', () => {
    const xml = NO_DIAGRAM.replace(
      'om:category="Core"',
      'om:category="Mystery"'
    );

    expect(imported(xml).category).toBeUndefined();
  });

  it('reads the process out of a business process JSON file', () => {
    const json = JSON.stringify({
      displayName: 'From json',
      domain: 'Sales',
      steps: [
        {
          id: 'Task_1',
          dataAssets: [{ type: 'table', fullyQualifiedName: 'a.b.c.d' }],
        },
      ],
      bpmnXml: NO_DIAGRAM,
    });
    const process = imported(json);

    expect(process.displayName).toBe('From json');
    expect(process.domain).toBe('Sales');
    expect(process.assets).toContainEqual({
      elementId: 'Task_1',
      type: 'table',
      fullyQualifiedName: 'a.b.c.d',
    });
  });

  it.each([
    ['empty input', '', 'empty'],
    ['malformed JSON', '{ not json', 'malformedJson'],
    ['JSON without bpmnXml', '{"name":"x"}', 'jsonWithoutXml'],
    ['XML that is not well-formed', '<a><b></a>', 'malformedXml'],
    [
      'XML that is not BPMN',
      '<html xmlns="urn:other"><body/></html>',
      'notBpmn',
    ],
    [
      'a document with a DTD',
      NO_DIAGRAM.replace(
        '<bpmn:definitions',
        '<!DOCTYPE d [<!ENTITY x "y">]><bpmn:definitions'
      ),
      'dtd',
    ],
  ])('refuses %s', (_label, text, code) => {
    expect(parseImport(text)).toEqual({
      ok: false,
      error: expect.objectContaining({ code }),
    });
  });
});

describe('import errors', () => {
  it('keeps the first line of the parser error, cut at 140 characters', () => {
    const result = parseImport('<a><b></a>');

    expect(result.ok).toBe(false);

    const detail = (result as { error: { detail: string } }).error.detail;

    expect(detail).not.toContain('\n');
    expect(detail.length).toBeLessThanOrEqual(140);
    expect(detail.length).toBeGreaterThan(0);
  });

  it('refuses a BPMN document that holds no process', () => {
    const result = parseImport(
      NO_DIAGRAM.replace(/<bpmn:process[\s\S]*<\/bpmn:process>/, '')
    );

    expect(result).toEqual({
      ok: false,
      error: expect.objectContaining({ code: 'notBpmn' }),
    });
  });
});

describe('reading a file', () => {
  it('decodes bytes by the declared encoding and saves UTF-8', async () => {
    const latin1 = Uint8Array.from(
      Buffer.from(
        NO_DIAGRAM.replace('encoding="UTF-8"', 'encoding="ISO-8859-1"').replace(
          'Pay invoice',
          'Pay café invoice'
        ),
        'latin1'
      )
    );
    const file = new File([latin1], 'cafe.bpmn');
    Object.defineProperty(file, 'arrayBuffer', {
      value: async () => latin1.buffer,
    });
    const result = resultOf(await readImportFile(file));

    expect(result.ok && result.process.displayName).toBe('Pay café invoice');
    expect(result.ok && result.process.xml).toContain('encoding="UTF-8"');
    expect(result.ok && result.process.xml).toContain('café');
  });

  it('refuses a file over 5 MB before reading it', async () => {
    const file = new File(['x'], 'big.bpmn');
    Object.defineProperty(file, 'size', { value: MAX_IMPORT_BYTES + 1 });

    expect(await readImportFile(file)).toEqual({ error: { code: 'tooLarge' } });
  });
});
