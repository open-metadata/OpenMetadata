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
import { act, fireEvent, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { putBusinessProcessDocument } from '../../../../rest/businessProcessAPI';
import { renderWithQueryClient } from '../../../../test/unit/test-utils';
import { downloadFile } from '../../../../utils/Export/ExportUtils';
import { showErrorToast } from '../../../../utils/ToastUtils';
import type { ProcessCanvasEdit } from '../ProcessCanvas/ProcessCanvas';
import ProcessDiagramEditor from './ProcessDiagramEditor';

jest.mock('../../../../rest/businessProcessAPI', () => ({
  putBusinessProcessDocument: jest.fn(),
}));
jest.mock('../../../../utils/Export/ExportUtils', () => ({
  downloadFile: jest.fn(),
}));
jest.mock('../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

let canvasEdit: ProcessCanvasEdit;
jest.mock('../ProcessCanvas/ProcessCanvas', () => ({
  __esModule: true,
  default: ({
    edit,
    xml,
    onSelectElement,
  }: {
    edit: ProcessCanvasEdit;
    xml: string;
    onSelectElement: (id: string) => void;
  }) => {
    canvasEdit = edit;

    return (
      <div>
        <pre data-testid="canvas-xml">{xml}</pre>
        <button
          data-testid="select-task"
          onClick={() => onSelectElement('Task_1')}>
          select
        </button>
      </div>
    );
  },
}));

const XML = `<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" id="D"><bpmn:process id="P"><bpmn:task id="Task_1" name="Work"/></bpmn:process></bpmn:definitions>`;

const renderEditor = (props: { xml?: string; sha256?: string } = {}) => {
  const onClose = jest.fn();
  renderWithQueryClient(
    <MemoryRouter>
      <ProcessDiagramEditor
        id="pm-1"
        name="orders-flow"
        sha256="abc"
        xml={XML}
        onClose={onClose}
        {...props}
      />
    </MemoryRouter>
  );

  return onClose;
};

const addTask = async () => {
  await screen.findByTestId('canvas-xml');
  act(() => canvasEdit.onAdd('task', { x: 300, y: 100 }));
};

describe('ProcessDiagramEditor', () => {
  beforeEach(() => jest.clearAllMocks());

  it('saves the edited document with the hash it was loaded with and closes for a refresh', async () => {
    (putBusinessProcessDocument as jest.Mock).mockResolvedValue({});
    const onClose = renderEditor();

    expect(await screen.findByTestId('business-process-save')).toBeDisabled();

    await addTask();
    fireEvent.click(screen.getByTestId('business-process-save'));

    await waitFor(() => expect(onClose).toHaveBeenCalledWith(true));
    const [id, body, sha256] = (putBusinessProcessDocument as jest.Mock).mock
      .calls[0];

    expect([id, sha256]).toEqual(['pm-1', 'abc']);
    expect(body).toMatch(
      /^<\?xml version="1.0" encoding="UTF-8"\?>\n<bpmn:definitions/
    );
    expect(body).toMatch(/<bpmn:task id="Task_[0-9a-z]{8}"\/>/);
  });

  it('starts from a blank diagram and sends no If-Match on the first save', async () => {
    (putBusinessProcessDocument as jest.Mock).mockResolvedValue({});
    renderEditor({ xml: undefined, sha256: undefined });

    await addTask();
    fireEvent.click(screen.getByTestId('business-process-save'));

    await waitFor(() => expect(putBusinessProcessDocument).toHaveBeenCalled());

    expect(
      (putBusinessProcessDocument as jest.Mock).mock.calls[0][2]
    ).toBeUndefined();
    expect(
      (putBusinessProcessDocument as jest.Mock).mock.calls[0][1]
    ).toContain('<bpmn:process');
  });

  it('on a 412 offers the user reload or their own version and never closes by itself', async () => {
    (putBusinessProcessDocument as jest.Mock).mockRejectedValue({
      response: { status: 412 },
    });
    const onClose = renderEditor();

    await addTask();
    fireEvent.click(screen.getByTestId('business-process-save'));
    const dialog = await screen.findByTestId(
      'business-process-conflict-dialog'
    );

    expect(dialog).toBeInTheDocument();
    expect(onClose).not.toHaveBeenCalled();

    fireEvent.click(screen.getByTestId('business-process-download-mine'));

    expect(downloadFile).toHaveBeenCalledWith(
      expect.stringContaining('<bpmn:task id="Task_'),
      'orders-flow.bpmn',
      'application/xml'
    );
    expect(onClose).not.toHaveBeenCalled();

    fireEvent.click(screen.getByTestId('business-process-reload'));

    expect(onClose).toHaveBeenCalledWith(true);
  });

  it('shows other save errors as a toast and keeps editing', async () => {
    (putBusinessProcessDocument as jest.Mock).mockRejectedValue({
      response: { status: 400 },
    });
    const onClose = renderEditor();

    await addTask();
    fireEvent.click(screen.getByTestId('business-process-save'));

    await waitFor(() => expect(showErrorToast).toHaveBeenCalled());

    expect(onClose).not.toHaveBeenCalled();
    expect(screen.queryByTestId('business-process-conflict-dialog')).toBeNull();
  });

  it('deletes the selected element on Delete and undoes it with Ctrl+Z', async () => {
    renderEditor();
    fireEvent.click(await screen.findByTestId('select-task'));

    fireEvent.keyDown(document.body, { key: 'Delete' });

    expect(screen.getByTestId('canvas-xml')).not.toHaveTextContent('Task_1');

    fireEvent.keyDown(document.body, { key: 'z', ctrlKey: true });

    expect(screen.getByTestId('canvas-xml')).toHaveTextContent('Task_1');

    fireEvent.keyDown(document.body, {
      key: 'z',
      ctrlKey: true,
      shiftKey: true,
    });

    expect(screen.getByTestId('canvas-xml')).not.toHaveTextContent('Task_1');
  });

  it('warns when a connection or placement is not possible and keeps the document', async () => {
    renderEditor();
    await screen.findByTestId('canvas-xml');

    act(() => canvasEdit.onConnect('Task_1', 'nope'));

    expect(showErrorToast).toHaveBeenCalledWith(
      'message.business-process-edit-not-possible'
    );
    expect(screen.getByTestId('business-process-save')).toBeDisabled();
  });

  it('closes at once when cancelled without changes and asks first when there are some', async () => {
    const onClose = renderEditor();
    await screen.findByTestId('canvas-xml');

    fireEvent.click(screen.getByTestId('business-process-cancel-edit'));

    expect(onClose).toHaveBeenCalledWith(false);

    onClose.mockClear();
    await addTask();
    fireEvent.click(screen.getByTestId('business-process-cancel-edit'));

    expect(onClose).not.toHaveBeenCalled();

    fireEvent.click(await screen.findByTestId('unsaved-changes-modal-discard'));

    expect(onClose).toHaveBeenCalledWith(false);
  });
});
