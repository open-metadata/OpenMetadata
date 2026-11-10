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
import BusinessProcessDiagram from './BusinessProcessDiagram';

jest.mock('../../../../rest/businessProcessAPI', () => ({
  getBusinessProcessDocument: jest.fn(),
  getBusinessProcessLinks: jest.fn(),
  patchBusinessProcessLinks: jest.fn(),
  putBusinessProcessDocument: jest.fn(),
}));
jest.mock('../ProcessDesigner/ProcessDesigner', () => ({
  __esModule: true,
  default: ({
    canEdit,
    sha256,
    xml,
    links,
    renderActions,
  }: {
    canEdit: boolean;
    sha256?: string;
    xml?: string;
    links?: { links: Array<{ elementId: string; dangling?: boolean }> };
    renderActions: (state: {
      isDirty: boolean;
      xml: string;
      replaceXml: (xml: string) => void;
    }) => React.ReactNode;
  }) => (
    <div data-testid="designer">
      {String(canEdit)}|{sha256 ?? 'blank'}|{xml ?? 'blank'}|
      {links?.links.length ?? 0}
      {renderActions({ isDirty: false, xml: xml ?? '', replaceXml: jest.fn() })}
    </div>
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

  it('opens the document and its links in the designer with import and export for an editor', async () => {
    (getBusinessProcessDocument as jest.Mock).mockResolvedValue('<doc/>');

    renderDiagram({ canEdit: true, withDocument: true });

    expect(await screen.findByTestId('designer')).toHaveTextContent(
      'true|abc|<doc/>|3'
    );
    expect(getBusinessProcessDocument).toHaveBeenCalledWith('pm-1');
    expect(screen.getByTestId('business-process-import')).toBeInTheDocument();
    expect(screen.getByTestId('business-process-export')).toBeInTheDocument();
  });

  it('opens the designer on a blank diagram from Draw', () => {
    renderDiagram({ canEdit: true, withDocument: false });

    fireEvent.click(screen.getByRole('button', { name: 'label.draw' }));

    expect(screen.getByTestId('designer')).toHaveTextContent(
      'true|blank|blank'
    );
    expect(screen.queryByTestId('business-process-empty')).toBeNull();
  });

  it('gives a viewer the designer read-only without upload or Draw', async () => {
    (getBusinessProcessDocument as jest.Mock).mockResolvedValue('<doc/>');
    renderDiagram({ canEdit: false, withDocument: true });

    expect(await screen.findByTestId('designer')).toHaveTextContent('false|');
    expect(screen.queryByTestId('business-process-import')).toBeNull();
    expect(screen.getByTestId('business-process-export')).toBeInTheDocument();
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
