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

import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { TFunction } from 'i18next';
import { useState } from 'react';
import {
  mockCatalogTranslation,
  restoreKeyTranslation,
} from '../../../../test/unit/catalogTranslation';
import ProcessXmlPanel, { XmlEdit, xmlProblem } from './ProcessXmlPanel';

const XML =
  '<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" id="D" targetNamespace="urn:t"><bpmn:process id="P"><bpmn:startEvent id="S"/></bpmn:process></bpmn:definitions>';

const type = (value: string) =>
  fireEvent.change(screen.getByRole('textbox', { name: 'label.bpmn-xml' }), {
    target: { value },
  });

const mockShowError = jest.fn();
const mockShowSuccess = jest.fn();
const mockShowWarning = jest.fn();

jest.mock('../../../../utils/ToastUtils', () => ({
  showErrorToast: (...args: unknown[]) => mockShowError(...args),
  showSuccessToast: (...args: unknown[]) => mockShowSuccess(...args),
  showWarningToast: (...args: unknown[]) => mockShowWarning(...args),
}));

const t = ((key: string) => key) as unknown as TFunction;

/** The panel as the designer holds it: the edit lives with the owner, which Apply hands the text. */
const Panel = ({
  xml,
  canEdit = true,
  initialEdit,
  onApply = jest.fn(),
}: {
  xml: string;
  canEdit?: boolean;
  initialEdit?: XmlEdit;
  onApply?: (text?: string) => void;
}) => {
  const [edit, setEdit] = useState(initialEdit);

  return (
    <ProcessXmlPanel
      canEdit={canEdit}
      edit={edit}
      xml={xml}
      onApply={() => onApply(edit?.text)}
      onEditChange={setEdit}
    />
  );
};

describe('ProcessXmlPanel', () => {
  describe('live status', () => {
    afterEach(restoreKeyTranslation);

    it.each([
      ['en-US', 'a', 'Live · 1 line'],
      ['en-US', 'a\nb\nc', 'Live · 3 lines'],
      ['ru-RU', 'a', 'В реальном времени · 1 строка'],
      ['ru-RU', 'a\nb\nc', 'В реальном времени · 3 строки'],
      ['ru-RU', 'a\nb\nc\nd\ne', 'В реальном времени · 5 строк'],
    ] as const)(
      'reads %s with %j as the live line count',
      async (language, xml, text) => {
        await mockCatalogTranslation(language);
        render(<Panel xml={xml} />);

        expect(screen.getByTestId('process-xml-status')).toHaveTextContent(
          text
        );
      }
    );
  });

  it('shows the live XML with its line count', () => {
    render(<Panel xml={'a\nb\nc'} />);

    expect(screen.getByRole('textbox', { name: 'label.bpmn-xml' })).toHaveValue(
      'a\nb\nc'
    );
    expect(screen.getByTestId('process-xml-status')).toHaveTextContent(
      'message.bpmn-xml-live-status'
    );
    expect(screen.queryByTestId('process-xml-apply')).not.toBeInTheDocument();
  });

  it('marks an edit as edited and discards it back to the live XML', () => {
    render(<Panel xml={XML} />);

    type('<changed/>');

    expect(screen.getByTestId('process-xml-status')).toHaveTextContent(
      'message.bpmn-xml-edited-status'
    );

    fireEvent.click(screen.getByTestId('process-xml-discard'));

    expect(screen.getByRole('textbox', { name: 'label.bpmn-xml' })).toHaveValue(
      XML
    );
    expect(screen.queryByTestId('process-xml-apply')).not.toBeInTheDocument();
  });

  it('says once the diagram changed after an edit, keeping Discard and Apply, until it is back', () => {
    const MOVED = XML.replace('id="S"', 'id="S2"');
    const { rerender } = render(<Panel xml={XML} />);
    type('<changed/>');

    expect(screen.queryByTestId('process-xml-stale')).not.toBeInTheDocument();

    rerender(<Panel xml={MOVED} />);

    expect(screen.getByTestId('process-xml-stale')).toHaveTextContent(
      'message.bpmn-xml-edit-stale'
    );
    expect(screen.getByRole('textbox', { name: 'label.bpmn-xml' })).toHaveValue(
      '<changed/>'
    );
    expect(screen.getByTestId('process-xml-discard')).toBeInTheDocument();
    expect(screen.getByTestId('process-xml-apply')).toBeInTheDocument();

    type('<changed again/>');

    expect(screen.getByTestId('process-xml-stale')).toBeInTheDocument();

    rerender(<Panel xml={XML} />);

    expect(screen.queryByTestId('process-xml-stale')).not.toBeInTheDocument();
  });

  it('shows what is wrong with an edit its owner checked', () => {
    render(
      <Panel
        initialEdit={{ text: '<oops>', base: XML, problem: 'unclosed tag' }}
        xml={XML}
      />
    );

    expect(screen.getByTestId('process-xml-error')).toHaveTextContent(
      'message.bpmn-xml-invalid'
    );
    expect(screen.getByTestId('process-xml-status')).toHaveTextContent(
      'message.bpmn-xml-edited-status'
    );
  });

  it('hands its owner the edited text on Apply and drops the problem once typing resumes', () => {
    const onApply = jest.fn();
    render(
      <Panel
        initialEdit={{ text: '<oops>', base: XML, problem: 'unclosed tag' }}
        xml={XML}
        onApply={onApply}
      />
    );

    type('<fixed/>');
    fireEvent.click(screen.getByTestId('process-xml-apply'));

    expect(screen.queryByTestId('process-xml-error')).not.toBeInTheDocument();
    expect(onApply).toHaveBeenCalledWith('<fixed/>');
  });

  it('is read-only without edit permission', () => {
    render(<Panel canEdit={false} xml={XML} />);

    expect(
      screen.getByRole('textbox', { name: 'label.bpmn-xml' })
    ).toHaveAttribute('readonly');
  });
});

describe('xmlProblem', () => {
  it('accepts a BPMN document and names the problem otherwise', () => {
    expect(xmlProblem(XML, t)).toBeUndefined();
    expect(xmlProblem('<a>', t)).toEqual(expect.any(String));
  });

  it('words a document that is not BPMN through the translations', () => {
    expect(xmlProblem('<definitions xmlns="urn:other"/>', t)).toBe(
      'message.bpmn-root-not-definitions'
    );
  });
});

describe('ProcessXmlPanel copy', () => {
  const onOrigin = (isSecureContext: boolean) =>
    Object.defineProperty(window, 'isSecureContext', {
      value: isSecureContext,
      configurable: true,
    });
  /** `execCommand('copy')` copies the selection; this records the text that was selected. */
  const selectionCopy = (copies: boolean) => {
    const copied: string[] = [];
    Object.defineProperty(document, 'execCommand', {
      configurable: true,
      value: (command: string) => {
        const field = document.activeElement as HTMLTextAreaElement;
        copied.push(
          `${command}:${field.value.slice(
            field.selectionStart,
            field.selectionEnd
          )}`
        );

        return copies;
      },
    });

    return copied;
  };

  afterEach(() => onOrigin(false));

  it('copies the shown XML through the Clipboard API on an https origin', async () => {
    onOrigin(true);
    const writeText = jest.fn().mockResolvedValue(undefined);
    Object.assign(navigator, { clipboard: { writeText } });
    render(<Panel xml={XML} />);
    type('<edited/>');

    fireEvent.click(screen.getByTestId('process-xml-copy'));
    await waitFor(() => expect(mockShowSuccess).toHaveBeenCalled());

    expect(writeText).toHaveBeenCalledWith('<edited/>');
  });

  it('copies the shown XML by selection on an http origin and gives focus back to Copy', async () => {
    onOrigin(false);
    Object.assign(navigator, { clipboard: undefined });
    const copied = selectionCopy(true);
    render(<Panel xml={XML} />);
    type('<edited/>');
    const copy = screen.getByTestId('process-xml-copy');
    copy.focus();

    fireEvent.click(copy);
    await waitFor(() =>
      expect(mockShowSuccess).toHaveBeenCalledWith(
        'message.business-process-xml-copied'
      )
    );

    expect(copied).toEqual(['copy:<edited/>']);
    expect(document.activeElement).toBe(copy);
    expect(mockShowError).not.toHaveBeenCalled();
  });

  it('tells the user when the browser refuses the copy', async () => {
    onOrigin(false);
    selectionCopy(false);
    render(<Panel xml={XML} />);

    fireEvent.click(screen.getByTestId('process-xml-copy'));
    await waitFor(() => expect(mockShowWarning).toHaveBeenCalled());

    expect(mockShowWarning).toHaveBeenCalledWith(
      'message.business-process-clipboard-unavailable'
    );
    expect(mockShowError).not.toHaveBeenCalled();
    expect(mockShowSuccess).not.toHaveBeenCalled();
  });
});
