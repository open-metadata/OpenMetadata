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
import { MemoryRouter } from 'react-router-dom';
import {
  getBusinessProcessDocument,
  getBusinessProcessLinks,
  putBusinessProcessDocument,
} from '../../../../rest/businessProcessAPI';
import { renderWithQueryClient } from '../../../../test/unit/test-utils';
import { COLLABORATION_XML } from '../ProcessCanvas/ProcessCanvas.mock';
import BusinessProcessDiagram from './BusinessProcessDiagram';

jest.mock('../../../../rest/businessProcessAPI', () => ({
  getBusinessProcessDocument: jest.fn(),
  getBusinessProcessLinks: jest.fn(),
  patchBusinessProcessLinks: jest.fn(),
  putBusinessProcessDocument: jest.fn(),
}));
jest.mock('../ProcessCanvas/ProcessCanvas', () => ({
  __esModule: true,
  default: ({ linkedElementIds }: { linkedElementIds: string[] }) => (
    <div data-testid="canvas">{linkedElementIds.join(',')}</div>
  ),
}));

jest.mock('../ProcessDiagramEditor/ProcessDiagramEditor', () => ({
  __esModule: true,
  default: ({
    xml,
    sha256,
    onClose,
  }: {
    xml?: string;
    sha256?: string;
    onClose: (refresh: boolean) => void;
  }) => (
    <button data-testid="editor" onClick={() => onClose(false)}>
      {sha256 ?? 'blank'}:{xml ?? 'blank'}
    </button>
  ),
}));

const businessProcess = {
  id: 'pm-1',
  name: 'orders-flow',
  fullyQualifiedName: 'orders-flow',
};

const renderDiagram = (props: { canEdit: boolean; withDocument: boolean }) =>
  renderWithQueryClient(
    <MemoryRouter>
      <BusinessProcessDiagram
        businessProcess={
          {
            ...businessProcess,
            ...(props.withDocument && { document: { sha256: 'abc' } }),
          } as never
        }
        canEdit={props.canEdit}
      />
    </MemoryRouter>
  );

describe('BusinessProcessDiagram', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    (getBusinessProcessLinks as jest.Mock).mockResolvedValue({
      hiddenLinks: 0,
      linkTargets: [],
      links: [
        { elementId: 'taskA', entity: { id: 't-1', type: 'table' } },
        { elementId: 'taskA', entity: { id: 't-2', type: 'table' } },
        {
          dangling: true,
          elementId: 'gone',
          entity: { id: 't-3', type: 'table' },
        },
      ],
    });
  });

  it('offers the upload drop zone when there is no document and the user can edit', () => {
    renderDiagram({ canEdit: true, withDocument: false });

    expect(screen.getByTestId('business-process-empty')).toBeInTheDocument();
    expect(screen.getByTestId('business-process-dropzone')).toBeInTheDocument();
    expect(getBusinessProcessDocument).not.toHaveBeenCalled();
  });

  it('shows no upload to a viewer when there is no document', () => {
    renderDiagram({ canEdit: false, withDocument: false });

    expect(screen.getByTestId('business-process-empty')).toBeInTheDocument();
    expect(
      screen.queryByTestId('business-process-dropzone')
    ).not.toBeInTheDocument();
  });

  it('draws the document and badges each linked element once, skipping removed ones', async () => {
    (getBusinessProcessDocument as jest.Mock).mockResolvedValue(
      COLLABORATION_XML
    );

    renderDiagram({ canEdit: true, withDocument: true });

    expect(await screen.findByTestId('canvas')).toHaveTextContent(/^taskA$/);
    expect(getBusinessProcessDocument).toHaveBeenCalledWith('pm-1');
    expect(screen.getByTestId('business-process-upload')).toBeInTheDocument();
    expect(screen.getByTestId('business-process-download')).toBeInTheDocument();
  });

  it('opens the editor on a blank diagram from Draw and returns to the empty state on close', () => {
    renderDiagram({ canEdit: true, withDocument: false });

    fireEvent.click(screen.getByRole('button', { name: 'label.draw' }));

    expect(screen.getByTestId('editor')).toHaveTextContent('blank:blank');

    fireEvent.click(screen.getByTestId('editor'));

    expect(screen.getByTestId('business-process-empty')).toBeInTheDocument();
  });

  it('opens the editor on the current document and hash from Edit', async () => {
    (getBusinessProcessDocument as jest.Mock).mockResolvedValue('<doc/>');
    renderDiagram({ canEdit: true, withDocument: true });

    fireEvent.click(await screen.findByTestId('business-process-edit'));

    expect(screen.getByTestId('editor')).toHaveTextContent('abc:<doc/>');
  });

  it('offers a viewer neither Edit nor Draw', async () => {
    (getBusinessProcessDocument as jest.Mock).mockResolvedValue('<doc/>');
    renderDiagram({ canEdit: false, withDocument: true });

    await screen.findByTestId('canvas');

    expect(screen.queryByTestId('business-process-edit')).toBeNull();
  });

  it('uploads the chosen file itself, not its text, so the stored bytes are the file bytes', async () => {
    (putBusinessProcessDocument as jest.Mock).mockResolvedValue({});
    renderDiagram({ canEdit: true, withDocument: false });
    const file = new File(['<definitions/>'], 'orders.bpmn', {
      type: 'application/xml',
    });
    const input = screen
      .getByTestId('business-process-dropzone')
      .querySelector('input[type="file"]') as HTMLInputElement;

    fireEvent.change(input, { target: { files: [file] } });

    await waitFor(() => expect(putBusinessProcessDocument).toHaveBeenCalled());

    const [id, body, sha256] = (putBusinessProcessDocument as jest.Mock).mock
      .calls[0];

    expect(id).toBe('pm-1');
    expect(body).toBe(file);
    expect(sha256).toBeUndefined();
  });
});
