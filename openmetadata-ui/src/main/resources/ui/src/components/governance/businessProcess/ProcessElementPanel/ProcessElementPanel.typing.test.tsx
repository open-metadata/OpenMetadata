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

import { fireEvent, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { useState } from 'react';
import { MemoryRouter } from 'react-router-dom';
import { editXml } from '../ProcessCanvas/bpmnEdit.utils';
import { parseBpmnXml } from '../ProcessCanvas/bpmnParse.utils';
import {
  applyChange,
  PropertyChange,
} from '../ProcessCanvas/bpmnProperties.utils';
import ProcessElementPanel from './ProcessElementPanel';

jest.mock(
  '../../../DataAssets/DataAssetSelectList/DataAssetSelectList',
  () => ({
    __esModule: true,
    default: () => null,
  })
);

const XML = `<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" id="D" targetNamespace="urn:t">
<bpmn:process id="P">
<bpmn:exclusiveGateway id="G"/>
<bpmn:userTask id="U" name="Review"/>
<bpmn:scriptTask id="SC"/>
<bpmn:intermediateCatchEvent id="T"><bpmn:timerEventDefinition/></bpmn:intermediateCatchEvent>
<bpmn:intermediateCatchEvent id="M"><bpmn:messageEventDefinition/></bpmn:intermediateCatchEvent>
<bpmn:textAnnotation id="A"><bpmn:text>note</bpmn:text></bpmn:textAnnotation>
<bpmn:sequenceFlow id="F" sourceRef="G" targetRef="U"/>
</bpmn:process>
</bpmn:definitions>`;

// The designer re-parses the XML after every edit, so the panel is driven the same way here.
const Harness = ({
  id,
  onXml,
}: {
  id: string;
  onXml: (xml: string) => void;
}) => {
  const [xml, setXml] = useState(XML);
  const parsed = parseBpmnXml(xml);
  if (!parsed.ok) {
    throw new Error(parsed.error);
  }
  const element = parsed.model.shapes.get(id) ?? parsed.model.edges.get(id);
  if (!element) {
    throw new Error(`no element ${id}`);
  }
  const onEdit = (change: PropertyChange) => {
    const { xml: next } = editXml(xml, (doc) => applyChange(doc, change));
    onXml(next);
    setXml(next);
  };

  return (
    <MemoryRouter>
      <ProcessElementPanel
        canEdit
        canEditLinks
        businessProcessFqn="p"
        doc={parsed.doc}
        element={element}
        model={parsed.model}
        onChangeLinks={jest.fn()}
        onEdit={onEdit}
      />
    </MemoryRouter>
  );
};

const fieldOf = (testId: string) => {
  const host = screen.getByTestId(testId);

  return (
    host.matches('input, textarea')
      ? host
      : host.querySelector('input, textarea')
  ) as HTMLInputElement | HTMLTextAreaElement;
};

const typeInto = async (id: string, testId: string, text: string) => {
  let xml = XML;
  const user = userEvent.setup({ delay: null });
  render(<Harness id={id} onXml={(next) => (xml = next)} />);
  const field = fieldOf(testId);
  await user.clear(field);
  await user.type(
    field,
    text.replace(/[{[]/g, (c) => c + c)
  );

  return { field, xml: () => xml };
};

describe('ProcessElementPanel typing', () => {
  it.each([
    ['U', 'process-element-documentation-input', 'Check the order\nthen pay'],
    ['U', 'process-element-name-input', 'Check the order'],
    ['A', 'process-element-name-input', 'two  spaces and a trailing '],
    ['U', 'process-element-performer', 'Finance team'],
    ['U', 'process-element-target-time', 'PT 4H '],
    ['SC', 'process-element-script', 'if (a) {\n  b();\n}'],
    ['SC', 'process-element-script-format', 'java script'],
    ['T', 'process-element-timer', 'PT 1H '],
    ['M', 'process-element-message', 'order placed '],
    ['F', 'process-flow-label', 'Yes please'],
    ['F', 'process-flow-condition', '${a > 1 }\n'],
  ])('keeps every keystroke typed into %s %s', async (id, testId, text) => {
    const { field } = await typeInto(id, testId, text);

    expect(field.value).toBe(text);
  });

  it('stores the whole documentation, with spaces and past 8,000 characters', async () => {
    const long = 'x'.repeat(8100);
    const user = userEvent.setup({ delay: null });
    let xml = XML;
    render(<Harness id="U" onXml={(next) => (xml = next)} />);
    const field = fieldOf('process-element-documentation-input');

    await user.click(field);
    fireEvent.change(field, { target: { value: long } });
    await user.type(field, ' tail');

    expect(xml).toContain(
      `<bpmn:documentation>${long} tail</bpmn:documentation>`
    );
  });
});
