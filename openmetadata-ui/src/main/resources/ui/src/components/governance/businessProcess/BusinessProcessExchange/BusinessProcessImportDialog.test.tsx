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
import { fireEvent, screen, waitFor } from '@testing-library/react';
import {
  mockCatalogTranslation,
  restoreKeyTranslation,
} from '../../../../test/unit/catalogTranslation';
import { renderWithQueryClient } from '../../../../test/unit/test-utils';
import BusinessProcessImportDialog, {
  NOT_IMPORTED,
} from './BusinessProcessImportDialog';

jest.mock('./bpmnTemplates.constants', () => ({ BPMN_TEMPLATES: [] }));

const VALID = `<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" id="D" targetNamespace="urn:t">
  <bpmn:process id="Process_1"><bpmn:startEvent id="S"/><bpmn:endEvent id="E"/>
  <bpmn:sequenceFlow id="F" sourceRef="S" targetRef="E"/></bpmn:process>
</bpmn:definitions>`;

const renderDialog = (onImport = jest.fn().mockResolvedValue(undefined)) => {
  const props = { onImport, onDone: jest.fn(), onClose: jest.fn() };
  renderWithQueryClient(<BusinessProcessImportDialog mode="new" {...props} />);

  return props;
};

const paste = (text: string) =>
  fireEvent.change(
    screen
      .getByTestId('business-process-import-text')
      .querySelector('textarea') ??
      screen.getByTestId('business-process-import-text'),
    { target: { value: text } }
  );

describe('BusinessProcessImportDialog', () => {
  it('names a chosen file with its size as the app writes sizes elsewhere', async () => {
    renderWithQueryClient(
      <BusinessProcessImportDialog
        initialFile={new File([VALID.padEnd(1536)], 'orders.bpmn')}
        mode="new"
        onClose={jest.fn()}
        onDone={jest.fn()}
        onImport={jest.fn()}
      />
    );

    expect(
      await screen.findByText('orders.bpmn · 1.50 KB')
    ).toBeInTheDocument();
  });

  it('keeps Import disabled until the input parses', () => {
    renderDialog();

    expect(screen.getByTestId('business-process-import-submit')).toBeDisabled();

    paste('<not xml');

    expect(
      screen.getByTestId('business-process-import-error')
    ).toHaveTextContent('message.business-process-import-malformed-xml');
    expect(screen.getByTestId('business-process-import-submit')).toBeDisabled();
  });

  describe('error wording', () => {
    afterEach(restoreKeyTranslation);

    it('says a file is not well-formed with the parser line, and a file without a process has none', async () => {
      await mockCatalogTranslation('en-US');
      renderDialog();

      paste('<not xml');

      expect(
        screen.getByTestId('business-process-import-error').textContent
      ).toMatch(/^Not well-formed XML\. \S/);

      paste(VALID.replace(/<bpmn:process[\s\S]*<\/bpmn:process>/, ''));

      expect(
        screen.getByTestId('business-process-import-error')
      ).toHaveTextContent('No <bpmn:process> element found in this file.');
    });
  });

  it('previews a parsed document and imports it', async () => {
    const { onImport, onDone } = renderDialog();

    paste(VALID);

    expect(
      screen.getByTestId('business-process-import-preview')
    ).toBeInTheDocument();

    const submit = screen.getByTestId('business-process-import-submit');

    expect(submit).toBeEnabled();

    fireEvent.click(submit);

    await waitFor(() => expect(onDone).toHaveBeenCalled());

    expect(onImport).toHaveBeenCalledWith(
      expect.objectContaining({
        processId: 'Process_1',
        summary: expect.objectContaining({
          elements: 2,
          flows: 1,
          hasLayout: false,
        }),
      })
    );
  });

  it('cannot be cancelled or dismissed while the import is being applied', async () => {
    let finish: ((outcome: undefined) => void) | undefined;
    const { onDone, onClose } = renderDialog(
      jest.fn().mockReturnValue(new Promise((resolve) => (finish = resolve)))
    );
    paste(VALID);
    fireEvent.click(screen.getByTestId('business-process-import-submit'));

    fireEvent.click(screen.getByRole('button', { name: 'label.cancel' }));
    fireEvent.keyDown(screen.getByTestId('business-process-import-dialog'), {
      key: 'Escape',
    });
    screen
      .queryAllByRole('button', { name: /close/i })
      .forEach((button) => fireEvent.click(button));

    expect(onClose).not.toHaveBeenCalled();

    finish?.(undefined);
    await waitFor(() => expect(onDone).toHaveBeenCalled());

    expect(onClose).not.toHaveBeenCalled();
  });

  it('stays open with its input when the import did not reach the draft', async () => {
    const { onDone, onClose } = renderDialog(
      jest.fn().mockResolvedValue(NOT_IMPORTED)
    );
    paste(VALID);

    fireEvent.click(screen.getByTestId('business-process-import-submit'));
    await waitFor(() =>
      expect(screen.getByTestId('business-process-import-submit')).toBeEnabled()
    );

    expect(onDone).not.toHaveBeenCalled();
    expect(onClose).not.toHaveBeenCalled();
    expect(
      screen.getByTestId('business-process-import-preview')
    ).toBeInTheDocument();
  });

  it('shows an owner the draft could not get before continuing', async () => {
    const { onDone } = renderDialog(
      jest.fn().mockResolvedValue({
        unresolved: [],
        refused: [],
        unresolvedOwner: 'sales',
      })
    );

    paste(VALID);
    fireEvent.click(screen.getByTestId('business-process-import-submit'));

    const report = await screen.findByTestId('business-process-import-report');

    expect(report).toHaveTextContent(
      'message.business-process-import-owner-unresolved'
    );
    expect(report).not.toHaveTextContent(
      'message.business-process-import-links-not-applied'
    );
    expect(onDone).not.toHaveBeenCalled();
  });

  it('shows the links that did not apply before continuing', async () => {
    const outcome = {
      unresolved: [
        { elementId: 'T', type: 'table', fullyQualifiedName: 'a.b.c.d' },
      ],
      refused: [],
    };
    const { onDone } = renderDialog(jest.fn().mockResolvedValue(outcome));

    paste(VALID);
    fireEvent.click(screen.getByTestId('business-process-import-submit'));

    expect(
      await screen.findByTestId('business-process-import-report')
    ).toHaveTextContent('T · a.b.c.d');
    expect(onDone).not.toHaveBeenCalled();

    fireEvent.click(screen.getByTestId('business-process-import-continue'));

    expect(onDone).toHaveBeenCalled();
  });
});
