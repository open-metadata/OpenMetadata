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
import {
  mockCatalogTranslation,
  restoreKeyTranslation,
} from '../../../../test/unit/catalogTranslation';
import ProcessXmlPanel, { xmlProblem } from './ProcessXmlPanel';

const XML =
  '<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" id="D" targetNamespace="urn:t"><bpmn:process id="P"><bpmn:startEvent id="S"/></bpmn:process></bpmn:definitions>';

const type = (value: string) =>
  fireEvent.change(screen.getByRole('textbox', { name: 'label.bpmn-xml' }), {
    target: { value },
  });

const mockShowError = jest.fn();
const mockShowSuccess = jest.fn();

jest.mock('../../../../utils/ToastUtils', () => ({
  showErrorToast: (...args: unknown[]) => mockShowError(...args),
  showSuccessToast: (...args: unknown[]) => mockShowSuccess(...args),
}));

const t = ((key: string) => key) as unknown as TFunction;

describe('ProcessXmlPanel', () => {
  describe('live status', () => {
    afterEach(restoreKeyTranslation);

    it.each([
      ['en-US', 'Live · 3 lines'],
      ['ru-RU', 'В реальном времени · Строк: 3'],
    ] as const)('reads %s as the live line count', async (language, text) => {
      await mockCatalogTranslation(language);
      render(<ProcessXmlPanel canEdit xml={'a\nb\nc'} onApply={jest.fn()} />);

      expect(screen.getByTestId('process-xml-status')).toHaveTextContent(text);
    });
  });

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
    render(<ProcessXmlPanel canEdit xml={XML} onApply={jest.fn()} />);
    type('<edited/>');

    fireEvent.click(screen.getByTestId('process-xml-copy'));
    await waitFor(() => expect(mockShowSuccess).toHaveBeenCalled());

    expect(writeText).toHaveBeenCalledWith('<edited/>');
  });

  it('copies the shown XML by selection on an http origin and gives focus back to Copy', async () => {
    onOrigin(false);
    Object.assign(navigator, { clipboard: undefined });
    const copied = selectionCopy(true);
    render(<ProcessXmlPanel canEdit xml={XML} onApply={jest.fn()} />);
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
    render(<ProcessXmlPanel canEdit xml={XML} onApply={jest.fn()} />);

    fireEvent.click(screen.getByTestId('process-xml-copy'));
    await waitFor(() => expect(mockShowError).toHaveBeenCalled());

    expect(mockShowError).toHaveBeenCalledWith(
      'message.business-process-clipboard-unavailable'
    );
    expect(mockShowSuccess).not.toHaveBeenCalled();
  });
});
