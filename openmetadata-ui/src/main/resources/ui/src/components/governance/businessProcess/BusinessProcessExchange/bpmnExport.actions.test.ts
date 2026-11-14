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
import { downloadFile } from '../../../../utils/Export/ExportUtils';
import {
  showSuccessToast,
  showWarningToast,
} from '../../../../utils/ToastUtils';
import { mockCatalogTranslation } from '../../../../test/unit/catalogTranslation';
import { runExport } from './bpmnExport.actions';

jest.mock('../../../../utils/Export/ExportUtils', () => ({
  downloadFile: jest.fn(),
}));
jest.mock('../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest.fn(),
  showWarningToast: jest.fn(),
}));

const XML = `<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI" xmlns:dc="http://www.omg.org/spec/DD/20100524/DC" id="d">
  <bpmn:process id="P"><bpmn:startEvent id="S" name="Start"/></bpmn:process>
  <bpmndi:BPMNDiagram id="g"><bpmndi:BPMNPlane id="pl" bpmnElement="P">
    <bpmndi:BPMNShape id="S_di" bpmnElement="S"><dc:Bounds x="10" y="10" width="36" height="36"/></bpmndi:BPMNShape>
  </bpmndi:BPMNPlane></bpmndi:BPMNDiagram>
</bpmn:definitions>`;

const source = (xml: string) => ({
  xml,
  businessProcess: { name: 'p', displayName: 'Order to Cash' },
  links: [],
});

describe('runExport toasts', () => {
  beforeEach(async () => jest.clearAllMocks());

  it.each(['bpmn', 'json', 'svg'] as const)(
    'names the %s file it downloaded',
    async (kind) => {
      const t = await mockCatalogTranslation('en-US');
      await runExport(kind, source(XML) as never, t);

      expect(showSuccessToast).toHaveBeenCalledWith(
        `Exported order-to-cash.${kind}`
      );
    }
  );

  it('warns, and downloads nothing, when the diagram has nothing to draw', async () => {
    const t = await mockCatalogTranslation('en-US');
    await runExport('svg', source('<broken') as never, t);

    expect(showWarningToast).toHaveBeenCalledWith('Nothing to export');
    expect(downloadFile).not.toHaveBeenCalled();
  });
});
