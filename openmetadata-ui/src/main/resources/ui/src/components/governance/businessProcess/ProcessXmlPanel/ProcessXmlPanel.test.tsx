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
import ProcessXmlPanel, { xmlProblem } from './ProcessXmlPanel';

const XML =
  '<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" id="D" targetNamespace="urn:t"><bpmn:process id="P"><bpmn:startEvent id="S"/></bpmn:process></bpmn:definitions>';

const type = (value: string) =>
  fireEvent.change(screen.getByRole('textbox', { name: 'label.bpmn-xml' }), {
    target: { value },
  });

describe('ProcessXmlPanel', () => {
  it('shows the live XML with its line count', () => {
    render(<ProcessXmlPanel canEdit xml={'a\nb\nc'} onApply={jest.fn()} />);

    expect(screen.getByRole('textbox', { name: 'label.bpmn-xml' })).toHaveValue(
      'a\nb\nc'
    );
    expect(screen.getByTestId('process-xml-status')).toHaveTextContent(
      'label.line-count'
    );
    expect(screen.queryByTestId('process-xml-apply')).not.toBeInTheDocument();
  });

  it('marks an edit as edited and discards it back to the live XML', () => {
    render(<ProcessXmlPanel canEdit xml={XML} onApply={jest.fn()} />);

    type('<changed/>');

    expect(screen.getByTestId('process-xml-status')).toHaveTextContent(
      'label.edited'
    );

    fireEvent.click(screen.getByTestId('process-xml-discard'));

    expect(screen.getByRole('textbox', { name: 'label.bpmn-xml' })).toHaveValue(
      XML
    );
    expect(screen.queryByTestId('process-xml-apply')).not.toBeInTheDocument();
  });

  it('refuses malformed XML with an error and leaves the diagram alone', () => {
    const onApply = jest.fn();
    render(<ProcessXmlPanel canEdit xml={XML} onApply={onApply} />);

    type('<bpmn:definitions><oops></bpmn:definitions>');
    fireEvent.click(screen.getByTestId('process-xml-apply'));

    expect(screen.getByTestId('process-xml-error')).toHaveTextContent(
      'message.bpmn-xml-invalid'
    );
    expect(onApply).not.toHaveBeenCalled();
    expect(screen.getByTestId('process-xml-status')).toHaveTextContent(
      'label.edited'
    );
  });

  it('refuses well-formed XML that is not a BPMN document', () => {
    const onApply = jest.fn();
    render(<ProcessXmlPanel canEdit xml={XML} onApply={onApply} />);

    type('<html/>');
    fireEvent.click(screen.getByTestId('process-xml-apply'));

    expect(onApply).not.toHaveBeenCalled();
    expect(screen.getByTestId('process-xml-error')).toBeInTheDocument();
  });

  it('applies valid XML once and returns to the live view', () => {
    const onApply = jest.fn();
    const next = XML.replace('id="S"', 'id="S2"');
    render(<ProcessXmlPanel canEdit xml={XML} onApply={onApply} />);

    type(next);
    fireEvent.click(screen.getByTestId('process-xml-apply'));

    expect(onApply).toHaveBeenCalledTimes(1);
    expect(onApply).toHaveBeenCalledWith(next);
    expect(screen.queryByTestId('process-xml-apply')).not.toBeInTheDocument();
  });

  it('is read-only without edit permission', () => {
    render(<ProcessXmlPanel canEdit={false} xml={XML} onApply={jest.fn()} />);

    expect(
      screen.getByRole('textbox', { name: 'label.bpmn-xml' })
    ).toHaveAttribute('readonly');
  });
});

describe('xmlProblem', () => {
  it('accepts a BPMN document and names the problem otherwise', () => {
    expect(xmlProblem(XML)).toBeUndefined();
    expect(xmlProblem('<a>')).toEqual(expect.any(String));
  });
});
