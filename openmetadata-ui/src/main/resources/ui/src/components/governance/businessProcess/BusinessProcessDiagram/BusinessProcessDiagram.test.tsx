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

import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import {
  act,
  fireEvent,
  render,
  screen,
  waitFor,
} from '@testing-library/react';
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
import { getEntityByFqnUtil } from '../../../../utils/EntityByFqnUtils';
import { showErrorToast } from '../../../../utils/ToastUtils';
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
jest.mock('../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));
jest.mock('../../../../utils/EntityByFqnUtils', () => ({
  getEntityByFqnUtil: jest.fn(),
}));
jest.mock('../ProcessDesigner/useCanPublish', () => ({
  useCanPublish: () => true,
}));

interface DesignerProps {
  canEdit: boolean;
  isAutosaveHeld?: boolean;
  initialDraft?: { draft: { sha256: string } };
  xml?: string;
  links?: { links: unknown[]; linksRevision?: number };
  onLinksStored: (links: { links: unknown[]; linksRevision?: number }) => void;
  onReloadLinks: () => Promise<unknown>;
  onUpdateMeta: (update: Record<string, string>) => Promise<boolean>;
  onReload: () => void;
  renderActions: (state: {
    isDirty: boolean;
    xml: string;
    replaceXml: (
      xml: string,
      links: unknown[]
    ) => Promise<{
      isSaved: boolean;
      isConflicted: boolean;
      refused: unknown[];
    }>;
  }) => React.ReactNode;
}
let designer: DesignerProps;
const mockReplaceXml = jest.fn();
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
          replaceXml: mockReplaceXml,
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

const EXPORTED_ELSEWHERE = `<?xml version="1.0" encoding="ISO-8859-1"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:om="https://open-metadata.org/schema/bpmn" id="Defs_1" targetNamespace="urn:t">
  <bpmn:process id="Process_elsewhere" name="Elsewhere">
    <bpmn:startEvent id="Start_1"/>
    <bpmn:task id="Task_1" name="klären">
      <bpmn:extensionElements><om:dataAsset type="table" fullyQualifiedName="svc.db.schema.orders"/></bpmn:extensionElements>
    </bpmn:task>
    <bpmn:sequenceFlow id="Flow_1" sourceRef="Start_1" targetRef="Task_1"/>
  </bpmn:process>
</bpmn:definitions>`;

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
    mockReplaceXml.mockResolvedValue({
      isSaved: true,
      isConflicted: false,
      refused: [],
    });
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

  it('opens an editor again on the links the server holds now, not the ones read when it last opened', async () => {
    (getBusinessProcessDraft as jest.Mock).mockResolvedValue({
      draft: { sha256: 'drf' },
      issues: [],
      publicationStatus: 'Draft',
      xml: '<draft/>',
    });
    const queryClient = new QueryClient({
      defaultOptions: { queries: { gcTime: 30 * 60 * 1000, retry: false } },
    });
    const diagram = (
      <QueryClientProvider client={queryClient}>
        <MemoryRouter>
          <BusinessProcessDiagram
            businessProcess={businessProcess as never}
            flags={editor}
          />
        </MemoryRouter>
      </QueryClientProvider>
    );
    const first = render(diagram);

    expect(await screen.findByTestId('designer')).toHaveTextContent('|1');

    first.unmount();
    // the list page shows meanwhile
    act(() => jest.advanceTimersByTime(1000));
    let answer: ((links: unknown) => void) | undefined;
    (getBusinessProcessLinks as jest.Mock).mockReturnValue(
      new Promise((resolve) => (answer = resolve))
    );

    render(diagram);
    await waitFor(() =>
      expect(getBusinessProcessDraft).toHaveBeenCalledTimes(2)
    );
    for (const _ of [1, 2, 3]) {
      await act(async () => jest.advanceTimersByTime(50));
    }

    expect(screen.queryByTestId('designer')).toBeNull();

    await act(async () =>
      answer?.({ hiddenLinks: 0, linkTargets: [], links: [{}, {}] })
    );

    expect(await screen.findByTestId('designer')).toHaveTextContent('|2');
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

  it('sends a file picked on the empty state through the import, so it gets this identity, a layout, UTF-8 and its links as links', async () => {
    (getEntityByFqnUtil as jest.Mock).mockResolvedValue({ id: 't-9' });
    renderDiagram({ canEdit: true });
    const file = new File(
      [Uint8Array.from(Buffer.from(EXPORTED_ELSEWHERE, 'latin1'))],
      'orders.bpmn',
      { type: 'application/xml' }
    );
    const input = await screen.findByTestId('business-process-upload-input');

    fireEvent.change(input, { target: { files: [file] } });

    const submit = await screen.findByTestId('business-process-import-submit');
    await waitFor(() => expect(submit).toBeEnabled());
    fireEvent.click(submit);

    await waitFor(() => expect(mockReplaceXml).toHaveBeenCalledTimes(1));

    const [imported, links] = mockReplaceXml.mock.calls[0];

    expect(imported).toMatch(/^<\?xml version="1.0" encoding="UTF-8"\?>/);
    expect(imported).toContain('<bpmn:process id="orders-flow" name="Orders">');
    expect(imported).toContain('<bpmn:task id="Task_1" name="klären">');
    expect(imported).not.toContain('dataAsset');
    expect(imported).toContain(
      '<bpmndi:BPMNShape id="Task_1_di" bpmnElement="Task_1">'
    );
    expect(links).toEqual([
      { elementId: 'Task_1', entity: { id: 't-9', type: 'table' } },
    ]);
    expect(putBusinessProcessDraft).not.toHaveBeenCalled();
    expect(patchBusinessProcessLinks).not.toHaveBeenCalled();
  });

  describe('a file picked on the empty state', () => {
    const pick = async () => {
      const file = new File([EXPORTED_ELSEWHERE], 'orders.bpmn', {
        type: 'application/xml',
      });
      const input = await screen.findByTestId('business-process-upload-input');
      fireEvent.change(input, { target: { files: [file] } });

      return screen.findByTestId('business-process-import-submit');
    };

    it('holds the blank diagram unsaved, and Cancel goes back to the empty state', async () => {
      renderDiagram({ canEdit: true });
      await pick();

      expect(designer.isAutosaveHeld).toBe(true);

      fireEvent.click(screen.getByRole('button', { name: 'label.cancel' }));

      expect(
        await screen.findByTestId('business-process-dropzone')
      ).toBeInTheDocument();
      expect(screen.queryByTestId('designer')).toBeNull();
      expect(putBusinessProcessDraft).not.toHaveBeenCalled();
    });

    it('lets the designer save on its own once the draft holds the import', async () => {
      (getEntityByFqnUtil as jest.Mock).mockResolvedValue({ id: 't-9' });
      renderDiagram({ canEdit: true });
      const submit = await pick();
      await waitFor(() => expect(submit).toBeEnabled());

      fireEvent.click(submit);

      await waitFor(() => expect(designer.isAutosaveHeld).toBe(false));

      expect(screen.queryByTestId('business-process-dropzone')).toBeNull();
    });

    it('goes back to the empty state when the draft could not take the import', async () => {
      mockReplaceXml.mockResolvedValue({
        isSaved: false,
        isConflicted: false,
        refused: [],
      });
      renderDiagram({ canEdit: true });
      const submit = await pick();
      await waitFor(() => expect(submit).toBeEnabled());

      fireEvent.click(submit);

      expect(
        await screen.findByTestId('business-process-dropzone')
      ).toBeInTheDocument();
      expect(mockReplaceXml).toHaveBeenCalledTimes(1);
      expect(screen.queryByTestId('designer')).toBeNull();
    });
  });

  it('keeps an ordinary designer with the file unsaved when someone else saved a draft before the import, and reloads onto theirs', async () => {
    mockReplaceXml.mockResolvedValue({
      isSaved: false,
      isConflicted: true,
      refused: [],
    });
    renderDiagram({ canEdit: true });
    const input = await screen.findByTestId('business-process-upload-input');
    fireEvent.change(input, {
      target: {
        files: [
          new File([EXPORTED_ELSEWHERE], 'orders.bpmn', {
            type: 'application/xml',
          }),
        ],
      },
    });
    const submit = await screen.findByTestId('business-process-import-submit');
    await waitFor(() => expect(submit).toBeEnabled());

    fireEvent.click(submit);
    await waitFor(() =>
      expect(screen.queryByTestId('business-process-import-dialog')).toBeNull()
    );

    expect(screen.getByTestId('designer')).toBeInTheDocument();
    expect(screen.queryByTestId('business-process-dropzone')).toBeNull();
    expect(designer.isAutosaveHeld).toBe(false);

    fireEvent.click(screen.getByTestId('business-process-import'));
    fireEvent.click(
      await screen.findByRole('button', { name: 'label.cancel' })
    );
    await waitFor(() =>
      expect(screen.queryByTestId('business-process-import-dialog')).toBeNull()
    );

    expect(screen.getByTestId('designer')).toBeInTheDocument();
    expect(screen.queryByTestId('business-process-dropzone')).toBeNull();

    (getBusinessProcessDraft as jest.Mock).mockResolvedValue({
      draft: { sha256: 'theirs' },
      issues: [],
      publicationStatus: 'Draft',
      xml: '<theirs/>',
    });
    act(() => designer.onReload());

    await waitFor(() =>
      expect(screen.getByTestId('designer')).toHaveTextContent(
        'true|theirs|<theirs/>'
      )
    );

    expect(putBusinessProcessDraft).not.toHaveBeenCalled();
  });

  describe('a rename that lands after the user moved on', () => {
    let land: (saved: unknown) => void = jest.fn();
    const renameInFlight = async () => {
      (getBusinessProcessDraft as jest.Mock).mockResolvedValue({
        draft: { sha256: 'drf' },
        issues: [],
        publicationStatus: 'Draft',
        xml: '<draft/>',
      });
      (patchBusinessProcess as jest.Mock).mockReturnValue(
        new Promise((resolve) => (land = resolve))
      );
      const view = renderDiagram({ canEdit: true, published: true });
      await screen.findByTestId('designer');

      return { view, renaming: designer.onUpdateMeta({ name: 'orderToCash' }) };
    };
    const landRename = (renaming: Promise<boolean>) =>
      act(async () => {
        land({
          ...businessProcess,
          name: 'orderToCash',
          fullyQualifiedName: 'orderToCash',
        });
        await renaming;
      });

    it('leaves the user on the page they went to', async () => {
      const { view, renaming } = await renameInFlight();

      view.unmount();
      await landRename(renaming);

      expect(mockNavigate).not.toHaveBeenCalled();
    });

    it('leaves the user on the other process they opened', async () => {
      const { view, renaming } = await renameInFlight();

      view.rerender(
        <MemoryRouter>
          <BusinessProcessDiagram
            businessProcess={
              {
                id: 'pm-2',
                name: 'billing',
                fullyQualifiedName: 'billing',
              } as never
            }
            flags={editor}
          />
        </MemoryRouter>
      );
      await landRename(renaming);

      expect(mockNavigate).not.toHaveBeenCalled();
    });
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

      await expect(
        designer.onUpdateMeta({ displayName: 'Order to cash' })
      ).resolves.toBe(true);
      expect(patchBusinessProcess).toHaveBeenCalledWith('pm-1', [
        { op: 'replace', path: '/displayName', value: 'Order to cash' },
      ]);
      expect(mockNavigate).not.toHaveBeenCalled();
    });

    it('says the entity edit failed, so the designer leaves the draft as it was', async () => {
      const failure = { response: { status: 409 } };
      (patchBusinessProcess as jest.Mock).mockRejectedValue(failure);

      await expect(
        designer.onUpdateMeta({ name: 'orderToCash' })
      ).resolves.toBe(false);
      expect(showErrorToast).toHaveBeenCalledWith(failure);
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

    it('shows the links the designer stored', async () => {
      act(() => designer.onLinksStored({ links: [], linksRevision: 8 }));

      await waitFor(() =>
        expect(screen.getByTestId('designer')).toHaveTextContent('|0')
      );

      expect(designer.links).toEqual({ links: [], linksRevision: 8 });
    });

    it('reads the draft links again when the designer asks', async () => {
      const reread = {
        hiddenLinks: 0,
        linkTargets: [],
        links: [],
        linksRevision: 9,
      };
      (getBusinessProcessLinks as jest.Mock).mockResolvedValue(reread);

      await expect(designer.onReloadLinks()).resolves.toEqual(reread);
      expect(getBusinessProcessLinks).toHaveBeenLastCalledWith('pm-1', 'draft');
    });
  });
});
