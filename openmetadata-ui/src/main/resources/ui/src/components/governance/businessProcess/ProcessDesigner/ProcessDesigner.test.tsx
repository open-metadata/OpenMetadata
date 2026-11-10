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
import { showErrorToast, showWarningToast } from '../../../../utils/ToastUtils';
import type { ProcessCanvasEdit } from '../ProcessCanvas/ProcessCanvas';
import ProcessDesigner from './ProcessDesigner';

jest.mock('../../../../rest/businessProcessAPI', () => ({
  putBusinessProcessDocument: jest.fn(),
}));
jest.mock('../../../../utils/Export/ExportUtils', () => ({
  downloadFile: jest.fn(),
}));
jest.mock('../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showWarningToast: jest.fn(),
}));
jest.mock('../ProcessElementPanel/ProcessElementPanel', () => ({
  __esModule: true,
  default: ({ canEdit }: { canEdit: boolean }) => (
    <div data-testid="element-panel">{String(canEdit)}</div>
  ),
}));

let canvasEdit: ProcessCanvasEdit | undefined;
jest.mock('../ProcessCanvas/ProcessCanvas', () => ({
  __esModule: true,
  default: ({ edit, xml }: { edit?: ProcessCanvasEdit; xml: string }) => {
    canvasEdit = edit;

    return <pre data-testid="canvas-xml">{xml}</pre>;
  },
}));

const XML = `<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" id="D"><bpmn:process id="P"><bpmn:startEvent id="Start_1"/><bpmn:task id="Task_1" name="Work"/><bpmn:endEvent id="End_1"/><bpmn:sequenceFlow id="F1" sourceRef="Start_1" targetRef="Task_1"/></bpmn:process></bpmn:definitions>`;

const onSaved = jest.fn();

const renderDesigner = (
  props: Partial<Parameters<typeof ProcessDesigner>[0]> = {}
) =>
  renderWithQueryClient(
    <MemoryRouter>
      <ProcessDesigner
        canEdit
        fullyQualifiedName="orders-flow"
        id="pm-1"
        name="orders-flow"
        sha256="abc"
        title="Orders flow"
        xml={XML}
        onChangeLinks={jest.fn()}
        onSaved={onSaved}
        {...props}
      />
    </MemoryRouter>
  );

describe('ProcessDesigner', () => {
  beforeEach(() => jest.clearAllMocks());

  it('shows the title, the element and flow counts and the BPMN version', async () => {
    renderDesigner();

    expect(
      await screen.findByTestId('process-designer-title')
    ).toHaveTextContent('Orders flow');
    expect(screen.getByTestId('process-designer-status')).toHaveTextContent(
      'message.bpmn-elements-and-flows'
    );
    expect(screen.getByTestId('process-designer-status')).toHaveTextContent(
      'label.bpmn-version'
    );
  });

  it('offers a viewer neither Save nor edit callbacks', async () => {
    renderDesigner({ canEdit: false });
    await screen.findByTestId('canvas-xml');

    expect(screen.queryByTestId('business-process-save')).toBeNull();
    expect(canvasEdit).toBeUndefined();
    expect(screen.getByTestId('element-panel')).toHaveTextContent('false');
  });

  it('saves the edited document with the hash it was opened with and tells the owner', async () => {
    (putBusinessProcessDocument as jest.Mock).mockResolvedValue({});
    renderDesigner();
    await screen.findByTestId('canvas-xml');

    expect(screen.getByTestId('business-process-save')).toBeDisabled();

    act(() => canvasEdit?.onAdd('userTask', { x: 300, y: 100 }));
    fireEvent.click(screen.getByTestId('business-process-save'));

    await waitFor(() => expect(onSaved).toHaveBeenCalled());
    const [id, body, sha256] = (putBusinessProcessDocument as jest.Mock).mock
      .calls[0];

    expect([id, sha256]).toEqual(['pm-1', 'abc']);
    expect(body).toMatch(/^<\?xml version="1.0" encoding="UTF-8"\?>\n/);
    expect(body).toMatch(/<bpmn:userTask id="UserTask_[0-9a-z]{8}"/);
  });

  it('starts from a blank diagram and sends no If-Match on the first save', async () => {
    (putBusinessProcessDocument as jest.Mock).mockResolvedValue({});
    renderDesigner({ sha256: undefined, xml: undefined });
    await screen.findByTestId('canvas-xml');

    act(() => canvasEdit?.onAdd('task', { x: 300, y: 100 }));
    fireEvent.click(screen.getByTestId('business-process-save'));

    await waitFor(() => expect(putBusinessProcessDocument).toHaveBeenCalled());

    expect(
      (putBusinessProcessDocument as jest.Mock).mock.calls[0][2]
    ).toBeUndefined();
  });

  it('on a 412 offers the user their own version or a reload and does not report a save', async () => {
    (putBusinessProcessDocument as jest.Mock).mockRejectedValue({
      response: { status: 412 },
    });
    renderDesigner();
    await screen.findByTestId('canvas-xml');

    act(() => canvasEdit?.onAdd('task', { x: 300, y: 100 }));
    fireEvent.click(screen.getByTestId('business-process-save'));
    await screen.findByTestId('business-process-conflict-dialog');
    fireEvent.click(screen.getByTestId('business-process-download-mine'));

    expect(downloadFile).toHaveBeenCalledWith(
      expect.stringContaining('<bpmn:task id="Task_'),
      'orders-flow.bpmn',
      'application/xml'
    );
    expect(onSaved).not.toHaveBeenCalled();

    fireEvent.click(screen.getByTestId('business-process-reload'));

    expect(onSaved).toHaveBeenCalled();
  });

  it('shows other save errors as a toast and keeps editing', async () => {
    (putBusinessProcessDocument as jest.Mock).mockRejectedValue({
      response: { status: 400 },
    });
    renderDesigner();
    await screen.findByTestId('canvas-xml');

    act(() => canvasEdit?.onAdd('task', { x: 300, y: 100 }));
    fireEvent.click(screen.getByTestId('business-process-save'));

    await waitFor(() => expect(showErrorToast).toHaveBeenCalled());

    expect(screen.queryByTestId('business-process-conflict-dialog')).toBeNull();
  });

  it.each([
    ['Task_1', 'Task_1', 'message.bpmn-connect-self'],
    ['End_1', 'Task_1', 'message.bpmn-connect-out-of-end'],
    ['Task_1', 'Start_1', 'message.bpmn-connect-into-start'],
    ['Start_1', 'Task_1', 'message.bpmn-connect-duplicate'],
  ])(
    'refuses %s to %s with its message and keeps the document',
    async (source, target, message) => {
      renderDesigner();
      await screen.findByTestId('canvas-xml');

      act(() => canvasEdit?.onConnect(source, target));

      expect(showWarningToast).toHaveBeenCalledWith(message);
      expect(screen.getByTestId('business-process-save')).toBeDisabled();
    }
  );

  it('connects two elements the rules allow', async () => {
    renderDesigner();
    await screen.findByTestId('canvas-xml');

    act(() => canvasEdit?.onConnect('Task_1', 'End_1'));

    expect(showWarningToast).not.toHaveBeenCalled();
    expect(screen.getByTestId('canvas-xml')).toHaveTextContent(
      /sourceRef="Task_1" targetRef="End_1"/
    );
  });

  it('undoes and redoes an add', async () => {
    renderDesigner();
    await screen.findByTestId('canvas-xml');

    act(() => canvasEdit?.onAdd('task', { x: 300, y: 100 }));

    expect(canvasEdit?.canUndo).toBe(true);

    act(() => canvasEdit?.onUndo());

    expect(screen.getByTestId('business-process-save')).toBeDisabled();

    act(() => canvasEdit?.onRedo());

    expect(screen.getByTestId('business-process-save')).toBeEnabled();
  });

  it('turns consecutive nudges of one element into one undo step', async () => {
    renderDesigner({ xml: undefined, sha256: undefined });
    await screen.findByTestId('canvas-xml');
    act(() => canvasEdit?.onAdd('task', { x: 300, y: 100 }));
    const id = screen
      .getByTestId('canvas-xml')
      .textContent?.match(/<bpmn:task id="(Task_[0-9a-z]+)"/)?.[1] as string;

    const added = screen.getByTestId('canvas-xml').textContent;

    act(() => canvasEdit?.onNudge(id, 10, 0));
    act(() => canvasEdit?.onNudge(id, 10, 0));

    expect(screen.getByTestId('canvas-xml').textContent).not.toBe(added);

    act(() => canvasEdit?.onUndo());

    expect(screen.getByTestId('canvas-xml').textContent).toBe(added);
  });
});
