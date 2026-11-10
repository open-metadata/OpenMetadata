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
import {
  getBusinessProcessDocument,
  getBusinessProcessDraft,
  getBusinessProcessLinks,
  patchBusinessProcess,
  patchBusinessProcessLinks,
  putBusinessProcessDraft,
} from '../../../../rest/businessProcessAPI';
import { renderWithQueryClient } from '../../../../test/unit/test-utils';
import BusinessProcessDiagram from './BusinessProcessDiagram';

const mockNavigate = jest.fn();
jest.mock('react-router-dom', () => ({
  ...jest.requireActual('react-router-dom'),
  useNavigate: () => mockNavigate,
}));
jest.mock('../../../../rest/businessProcessAPI', () => ({
  getBusinessProcessDocument: jest.fn(),
  getBusinessProcessDraft: jest.fn(),
  getBusinessProcessLinks: jest.fn(),
  patchBusinessProcess: jest.fn(),
  patchBusinessProcessLinks: jest.fn(),
  putBusinessProcessDraft: jest.fn(),
}));
jest.mock('../ProcessDesigner/useCanPublish', () => ({
  useCanPublish: () => true,
}));

interface DesignerProps {
  canEdit: boolean;
  initialDraft?: { draft: { sha256: string } };
  xml?: string;
  links?: { links: unknown[] };
  onChangeLinks: (change: unknown) => Promise<void>;
  onUpdateMeta: (update: Record<string, string>) => Promise<void>;
  renderActions: (state: {
    isDirty: boolean;
    xml: string;
    replaceXml: (xml: string) => Promise<boolean>;
  }) => React.ReactNode;
}
let designer: DesignerProps;
jest.mock('../ProcessDesigner/ProcessDesigner', () => ({
  __esModule: true,
  default: (props: DesignerProps) => {
    designer = props;

    return (
      <div data-testid="designer">
        {String(props.canEdit)}|{props.initialDraft?.draft.sha256 ?? 'nodraft'}|
        {props.xml ?? 'blank'}|{props.links?.links.length ?? 0}
        {props.renderActions({
          isDirty: false,
          xml: props.xml ?? '',
          replaceXml: jest.fn().mockResolvedValue(true),
        })}
      </div>
    );
  },
}));

const businessProcess = {
  id: 'pm-1',
  name: 'orders-flow',
  fullyQualifiedName: 'orders-flow',
  displayName: 'Orders',
};
const editor = {
  canEditAll: true,
  canEditDomains: true,
  canEditOwners: true,
};

const renderDiagram = (props: { canEdit: boolean; published?: boolean }) =>
  renderWithQueryClient(
    <MemoryRouter>
      <BusinessProcessDiagram
        businessProcess={
          {
            ...businessProcess,
            ...(props.published && { document: { sha256: 'pub' } }),
          } as never
        }
        flags={{ ...editor, canEditAll: props.canEdit }}
      />
    </MemoryRouter>
  );

describe('BusinessProcessDiagram', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    (getBusinessProcessLinks as jest.Mock).mockResolvedValue({
      hiddenLinks: 0,
      linkTargets: [],
      links: [{ elementId: 'taskA', entity: { id: 't-1', type: 'table' } }],
    });
    (getBusinessProcessDraft as jest.Mock).mockRejectedValue({
      response: { status: 404 },
    });
  });

  it('offers the upload drop zone when an editor has neither draft nor document', async () => {
    renderDiagram({ canEdit: true });

    expect(
      await screen.findByTestId('business-process-dropzone')
    ).toBeInTheDocument();
    expect(getBusinessProcessDocument).not.toHaveBeenCalled();
  });

  it('tells a viewer nothing is published instead of offering upload or Draw', async () => {
    renderDiagram({ canEdit: false });

    expect(
      await screen.findByTestId('business-process-empty')
    ).toHaveTextContent('message.business-process-nothing-published');
    expect(screen.queryByTestId('business-process-dropzone')).toBeNull();
    expect(getBusinessProcessDraft).not.toHaveBeenCalled();
  });

  it('opens an editor on the draft and its draft links, with import and export in the header', async () => {
    (getBusinessProcessDraft as jest.Mock).mockResolvedValue({
      draft: { sha256: 'drf' },
      issues: [],
      publicationStatus: 'Draft',
      xml: '<draft/>',
    });

    renderDiagram({ canEdit: true, published: true });

    expect(await screen.findByTestId('designer')).toHaveTextContent(
      'true|drf|<draft/>|1'
    );
    expect(getBusinessProcessLinks).toHaveBeenCalledWith('pm-1', 'draft');
    expect(getBusinessProcessDocument).not.toHaveBeenCalled();
    expect(screen.getByTestId('business-process-import')).toBeInTheDocument();
    expect(screen.getByTestId('business-process-export')).toBeInTheDocument();
  });

  it('opens a process that was just created on the draft it saved, though nothing is published', async () => {
    (getBusinessProcessDraft as jest.Mock).mockResolvedValue({
      draft: { sha256: 'first' },
      issues: [],
      publicationStatus: 'Draft',
      xml: '<first-draft/>',
    });

    renderDiagram({ canEdit: true });

    expect(await screen.findByTestId('designer')).toHaveTextContent(
      'true|first|<first-draft/>'
    );
    expect(getBusinessProcessDocument).not.toHaveBeenCalled();
    expect(screen.queryByTestId('business-process-dropzone')).toBeNull();
  });

  it('opens a viewer on the published document and its published links, never the draft', async () => {
    (getBusinessProcessDocument as jest.Mock).mockResolvedValue('<published/>');

    renderDiagram({ canEdit: false, published: true });

    expect(await screen.findByTestId('designer')).toHaveTextContent(
      'false|nodraft|<published/>|1'
    );
    expect(getBusinessProcessLinks).toHaveBeenCalledWith('pm-1', 'published');
    expect(getBusinessProcessDraft).not.toHaveBeenCalled();
  });

  it('opens the designer on a blank diagram from Draw', async () => {
    renderDiagram({ canEdit: true });

    fireEvent.click(await screen.findByRole('button', { name: 'label.draw' }));

    expect(screen.getByTestId('designer')).toHaveTextContent(
      'true|nodraft|blank'
    );
    expect(screen.queryByTestId('business-process-empty')).toBeNull();
  });

  it('gives a viewer the designer read-only with export but without import', async () => {
    (getBusinessProcessDocument as jest.Mock).mockResolvedValue('<published/>');
    renderDiagram({ canEdit: false, published: true });

    expect(await screen.findByTestId('designer')).toHaveTextContent('false|');
    expect(screen.queryByTestId('business-process-import')).toBeNull();
    expect(screen.getByTestId('business-process-export')).toBeInTheDocument();
  });

  it('uploads the chosen file itself as the first draft, so the stored bytes are the file bytes', async () => {
    (putBusinessProcessDraft as jest.Mock).mockResolvedValue({});
    renderDiagram({ canEdit: true });
    const file = new File(['<definitions/>'], 'orders.bpmn', {
      type: 'application/xml',
    });
    const input = (
      await screen.findByTestId('business-process-dropzone')
    ).querySelector('input[type="file"]') as HTMLInputElement;

    fireEvent.change(input, { target: { files: [file] } });

    await waitFor(() => expect(putBusinessProcessDraft).toHaveBeenCalled());

    const [id, body, sha256] = (putBusinessProcessDraft as jest.Mock).mock
      .calls[0];

    expect(id).toBe('pm-1');
    expect(body).toBe(file);
    expect(sha256).toBeUndefined();
  });

  describe('with a draft open', () => {
    beforeEach(async () => {
      (getBusinessProcessDraft as jest.Mock).mockResolvedValue({
        draft: { sha256: 'drf' },
        issues: [],
        publicationStatus: 'Draft',
        xml: '<draft/>',
      });
      renderDiagram({ canEdit: true, published: true });
      await screen.findByTestId('designer');
    });

    it('patches an entity field with a JSON patch of just that field', async () => {
      (patchBusinessProcess as jest.Mock).mockResolvedValue({
        ...businessProcess,
        displayName: 'Order to cash',
      });

      await act(() => designer.onUpdateMeta({ displayName: 'Order to cash' }));

      expect(patchBusinessProcess).toHaveBeenCalledWith('pm-1', [
        { op: 'replace', path: '/displayName', value: 'Order to cash' },
      ]);
      expect(mockNavigate).not.toHaveBeenCalled();
    });

    it('follows the business process to its new address when the process id changes', async () => {
      (patchBusinessProcess as jest.Mock).mockResolvedValue({
        ...businessProcess,
        name: 'orderToCash',
        fullyQualifiedName: 'orderToCash',
      });

      await act(() => designer.onUpdateMeta({ name: 'orderToCash' }));

      expect(mockNavigate).toHaveBeenCalledWith(
        expect.stringContaining('orderToCash'),
        {
          replace: true,
        }
      );
    });

    it('patches link edits on the draft and shows the links the server returns', async () => {
      (patchBusinessProcessLinks as jest.Mock).mockResolvedValue({
        hiddenLinks: 0,
        linkTargets: [],
        links: [],
      });
      const change = {
        add: [{ elementId: 'taskA', entity: { id: 't-2', type: 'table' } }],
      };

      await act(() => designer.onChangeLinks(change));

      expect(patchBusinessProcessLinks).toHaveBeenCalledWith('pm-1', change);

      await waitFor(() =>
        expect(screen.getByTestId('designer')).toHaveTextContent('|0')
      );
    });
  });
});
