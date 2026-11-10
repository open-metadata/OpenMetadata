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

import {
  act,
  fireEvent,
  render,
  screen,
  waitFor,
} from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import {
  Code,
  PublicationStatus,
  Severity,
} from '../../../../generated/api/data/businessProcessDraft';
import { BusinessProcess } from '../../../../generated/entity/data/businessProcess';
import {
  getBusinessProcessDraft,
  publishBusinessProcess,
  putBusinessProcessDraft,
  putBusinessProcessDraftOnExit,
} from '../../../../rest/businessProcessAPI';
import { downloadFile } from '../../../../utils/Export/ExportUtils';
import {
  showErrorToast,
  showSuccessToast,
  showWarningToast,
} from '../../../../utils/ToastUtils';
import type { PropertyChange } from '../ProcessCanvas/bpmnProperties.utils';
import type { ProcessCanvasEdit } from '../ProcessCanvas/ProcessCanvas';
import ProcessDesigner from './ProcessDesigner';
import { DraftState } from './useDraftAutosave';

jest.mock('../../../../rest/businessProcessAPI', () => ({
  getBusinessProcessDraft: jest.fn(),
  publishBusinessProcess: jest.fn(),
  putBusinessProcessDraft: jest.fn(),
  putBusinessProcessDraftOnExit: jest.fn(),
}));
jest.mock('../../../../utils/Export/ExportUtils', () => ({
  downloadFile: jest.fn(),
}));
jest.mock('../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest.fn(),
  showWarningToast: jest.fn(),
}));

interface PanelProps {
  selected?: { id: string };
  onApplyXml: (xml: string) => void;
  onChangeLinks: (change: Record<string, never>) => Promise<void>;
  onEdit: (change: PropertyChange) => void;
  onUpdateMeta: (update: Record<string, string>) => Promise<void>;
}
let panel: PanelProps;
jest.mock('../ProcessPropertiesPanel/ProcessPropertiesPanel', () => ({
  __esModule: true,
  default: (props: PanelProps) => {
    panel = props;

    return <div data-testid="panel-selected">{props.selected?.id}</div>;
  },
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

const businessProcess = {
  id: 'pm-1',
  name: 'orders-flow',
  fullyQualifiedName: 'orders-flow',
  displayName: 'Orders flow',
  version: 0.2,
  document: { revision: 1, sha256: 'pub', sizeBytes: 1 },
} as unknown as BusinessProcess;

const saved = (sha256: string, issues: DraftState['issues'] = []) => ({
  draft: { sha256, savedAt: 1700000000000, savedBy: 'ann', sizeBytes: 1 },
  issues,
  publicationStatus: PublicationStatus.UnpublishedChanges,
});
const onChangeLinks = jest.fn().mockResolvedValue(undefined);
const onUpdateMeta = jest.fn().mockResolvedValue(undefined);
const onPublished = jest.fn();
const onReload = jest.fn();

const renderDesigner = (
  props: Partial<Parameters<typeof ProcessDesigner>[0]> = {}
) =>
  render(
    <MemoryRouter>
      <ProcessDesigner
        canEdit
        canPublish
        businessProcess={businessProcess}
        flags={{ canEditAll: true, canEditDomains: true, canEditOwners: true }}
        initialDraft={saved('abc')}
        xml={XML}
        onChangeLinks={onChangeLinks}
        onPublished={onPublished}
        onReload={onReload}
        onUpdateMeta={onUpdateMeta}
        {...props}
      />
    </MemoryRouter>
  );

const canvasXml = () => screen.getByTestId('canvas-xml').textContent ?? '';

describe('ProcessDesigner', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    (putBusinessProcessDraft as jest.Mock).mockResolvedValue(saved('next'));
  });

  it('shows the title, the status badge, the counts and when the draft was saved', async () => {
    renderDesigner();

    expect(
      await screen.findByTestId('process-designer-title')
    ).toHaveTextContent('Orders flow');
    expect(screen.getByTestId('process-status-badge')).toHaveTextContent(
      'label.unpublished-changes'
    );
    expect(screen.getByTestId('process-designer-status')).toHaveTextContent(
      'message.bpmn-elements-and-flows'
    );
    expect(screen.getByTestId('process-saved-at')).toHaveTextContent(
      'label.saved-at-time'
    );
  });

  it('offers a viewer neither Save draft, Publish nor edit callbacks, and saves nothing', async () => {
    renderDesigner({ canEdit: false, initialDraft: undefined });
    await screen.findByTestId('canvas-xml');

    expect(screen.queryByTestId('business-process-save')).toBeNull();
    expect(screen.queryByTestId('business-process-publish')).toBeNull();
    expect(canvasEdit).toBeUndefined();
  });

  it('autosaves one second after the edit with the hash it was opened with', async () => {
    renderDesigner();
    await screen.findByTestId('canvas-xml');

    act(() => canvasEdit?.onAdd('userTask', { x: 300, y: 100 }));

    expect(putBusinessProcessDraft).not.toHaveBeenCalled();

    await waitFor(() => expect(putBusinessProcessDraft).toHaveBeenCalled(), {
      timeout: 3000,
    });
    const [id, body, sha256] = (putBusinessProcessDraft as jest.Mock).mock
      .calls[0];

    expect([id, sha256]).toEqual(['pm-1', 'abc']);
    expect(body).toMatch(/^<\?xml version="1.0" encoding="UTF-8"\?>\n/);
    expect(body).toMatch(/<bpmn:userTask id="UserTask_[0-9a-z]{8}"/);
  });

  it('saves at once on Save draft', async () => {
    renderDesigner();
    await screen.findByTestId('canvas-xml');
    act(() => canvasEdit?.onAdd('task', { x: 300, y: 100 }));

    fireEvent.click(screen.getByTestId('business-process-save'));

    await waitFor(() =>
      expect(putBusinessProcessDraft).toHaveBeenCalledTimes(1)
    );
  });

  it('starts a draft without If-Match when none was saved before', async () => {
    renderDesigner({ initialDraft: undefined, xml: undefined });
    await screen.findByTestId('canvas-xml');

    fireEvent.click(screen.getByTestId('business-process-save'));

    await waitFor(() => expect(putBusinessProcessDraft).toHaveBeenCalled());

    expect(
      (putBusinessProcessDraft as jest.Mock).mock.calls[0][2]
    ).toBeUndefined();
  });

  it('on a 412 offers the user their own version or a reload and shows no error toast', async () => {
    (putBusinessProcessDraft as jest.Mock).mockRejectedValue({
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
    expect(showErrorToast).not.toHaveBeenCalled();

    fireEvent.click(screen.getByTestId('business-process-reload'));

    expect(onReload).toHaveBeenCalled();
  });

  it('shows other save errors as a toast and keeps editing', async () => {
    (putBusinessProcessDraft as jest.Mock).mockRejectedValue({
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
      expect(canvasXml()).toBe(XML);
    }
  );

  it('undoes and redoes an add', async () => {
    renderDesigner();
    await screen.findByTestId('canvas-xml');

    act(() => canvasEdit?.onAdd('task', { x: 300, y: 100 }));

    expect(canvasEdit?.canUndo).toBe(true);

    act(() => canvasEdit?.onUndo());

    expect(canvasXml()).toBe(XML);

    act(() => canvasEdit?.onRedo());

    expect(canvasXml()).toMatch(/<bpmn:task id="Task_[0-9a-z]{8}"/);
  });

  it('applies a property edit from the panel to the document and undoes it', async () => {
    renderDesigner();
    await screen.findByTestId('canvas-xml');

    act(() =>
      panel.onEdit({
        type: 'property',
        id: 'Task_1',
        name: 'performer',
        value: 'Sales',
      })
    );

    expect(canvasXml()).toContain(
      '<bpmn:task id="Task_1" name="Work"><bpmn:extensionElements><om:property name="performer" value="Sales"/></bpmn:extensionElements></bpmn:task>'
    );

    act(() => canvasEdit?.onUndo());

    expect(canvasXml()).toBe(XML);
  });

  it('folds the keystrokes of one field into one undo step', async () => {
    renderDesigner();
    await screen.findByTestId('canvas-xml');

    ['S', 'Sa', 'Sal'].forEach((value) =>
      act(() =>
        panel.onEdit({
          type: 'property',
          id: 'Task_1',
          name: 'performer',
          value,
        })
      )
    );
    act(() => canvasEdit?.onUndo());

    expect(canvasXml()).toBe(XML);
  });

  it('replaces the diagram with applied XML as one undoable step, declared as UTF-8', async () => {
    renderDesigner();
    await screen.findByTestId('canvas-xml');
    const edited = XML.replace(
      'encoding="UTF-8"',
      'encoding="ISO-8859-1"'
    ).replace('name="Work"', 'name="Caf\u00e9"');

    act(() => panel.onApplyXml(edited));

    expect(canvasXml()).toContain('encoding="UTF-8"');
    expect(canvasXml()).toContain('name="Caf\u00e9"');

    act(() => canvasEdit?.onUndo());

    expect(canvasXml()).toBe(XML);
  });

  describe('a document that declares another encoding', () => {
    const declared = (encoding: string) =>
      XML.replace('encoding="UTF-8"', `encoding="${encoding}"`).replace(
        'name="Work"',
        'name="kl\u00e4ren"'
      );
    const asSent = declared('UTF-8');
    const editSaveAndUndo = async () => {
      act(() => canvasEdit?.onRename('Task_1', 'Clarify'));
      fireEvent.click(screen.getByTestId('business-process-save'));
      await waitFor(() =>
        expect(putBusinessProcessDraft).toHaveBeenCalledTimes(1)
      );
      act(() => canvasEdit?.onUndo());
    };

    it.each(['ISO-8859-1', 'UTF-16'])(
      'saves the %s document it opened as UTF-8 when an undo brings it back',
      async (encoding) => {
        renderDesigner({ xml: declared(encoding) });
        await screen.findByTestId('canvas-xml');
        await editSaveAndUndo();

        fireEvent.click(screen.getByTestId('business-process-save'));
        await waitFor(() =>
          expect(putBusinessProcessDraft).toHaveBeenCalledTimes(2)
        );

        expect((putBusinessProcessDraft as jest.Mock).mock.calls[1][1]).toBe(
          asSent
        );
      }
    );

    it('sends the document it opened as UTF-8 when the tab closes after an undo', async () => {
      renderDesigner({ xml: declared('ISO-8859-1') });
      await screen.findByTestId('canvas-xml');
      await editSaveAndUndo();

      window.dispatchEvent(new Event('pagehide'));

      expect(
        (putBusinessProcessDraftOnExit as jest.Mock).mock.calls[0][1]
      ).toBe(asSent);
    });

    it('downloads the document it opened as UTF-8 from the conflict dialog', async () => {
      (putBusinessProcessDraft as jest.Mock).mockRejectedValue({
        response: { status: 412 },
      });
      renderDesigner({ xml: declared('ISO-8859-1') });
      await screen.findByTestId('canvas-xml');
      await editSaveAndUndo();

      fireEvent.click(
        await screen.findByTestId('business-process-download-mine')
      );

      expect(downloadFile).toHaveBeenCalledWith(
        asSent,
        'orders-flow.bpmn',
        'application/xml'
      );
    });

    it('holds and saves an imported document as UTF-8', async () => {
      let replace: (next: string) => Promise<boolean> = jest.fn();
      renderDesigner({
        renderActions: ({ replaceXml }) => {
          replace = replaceXml;

          return null;
        },
      });
      await screen.findByTestId('canvas-xml');

      await act(async () => {
        await replace(declared('ISO-8859-1'));
      });

      expect(canvasXml()).toBe(asSent);
      expect((putBusinessProcessDraft as jest.Mock).mock.calls[0][1]).toBe(
        asSent
      );
    });
  });

  it('mirrors the display name into the process and keeps the entity edit', async () => {
    renderDesigner();
    await screen.findByTestId('canvas-xml');

    await act(() => panel.onUpdateMeta({ displayName: 'Order to cash' }));

    expect(canvasXml()).toContain('<bpmn:process id="P" name="Order to cash">');
    expect(onUpdateMeta).toHaveBeenCalledWith({ displayName: 'Order to cash' });
  });

  it('saves the draft with the renamed process id before the entity is patched', async () => {
    renderDesigner();
    await screen.findByTestId('canvas-xml');

    await act(() => panel.onUpdateMeta({ name: 'orderToCash' }));

    expect((putBusinessProcessDraft as jest.Mock).mock.calls[0][1]).toContain(
      '<bpmn:process id="orderToCash">'
    );
    expect(
      (putBusinessProcessDraft as jest.Mock).mock.invocationCallOrder[0]
    ).toBeLessThan(onUpdateMeta.mock.invocationCallOrder[0]);
  });

  it('refuses a process id another element has', async () => {
    renderDesigner();
    await screen.findByTestId('canvas-xml');

    await act(() => panel.onUpdateMeta({ name: 'Task_1' }));

    expect(showErrorToast).toHaveBeenCalledWith(
      'message.bpmn-process-id-in-use'
    );
    expect(onUpdateMeta).not.toHaveBeenCalled();
    expect(canvasXml()).toBe(XML);
  });

  it('flushes the pending draft before a link change', async () => {
    renderDesigner();
    await screen.findByTestId('canvas-xml');
    act(() => canvasEdit?.onAdd('task', { x: 300, y: 100 }));

    await act(() => panel.onChangeLinks({}));

    expect(
      (putBusinessProcessDraft as jest.Mock).mock.invocationCallOrder[0]
    ).toBeLessThan(onChangeLinks.mock.invocationCallOrder[0]);
  });

  describe('issues and publishing', () => {
    const error = {
      code: Code.NoIncomingFlow,
      elementId: 'Task_1',
      message: 'unreachable',
      severity: Severity.Error,
    };
    const warning = {
      code: Code.NoEndEvent,
      message: 'no end',
      severity: Severity.Warning,
    };

    it('lists the issues of the last save and selects the element of the one clicked', async () => {
      renderDesigner({ initialDraft: saved('abc', [error, warning]) });
      await screen.findByTestId('canvas-xml');

      expect(screen.getByTestId('process-validation-toggle')).toHaveTextContent(
        'label.errors-count · label.warnings-count'
      );

      fireEvent.click(screen.getByTestId('process-validation-toggle'));
      fireEvent.click(screen.getByTestId('process-issue-0'));

      expect(screen.getByTestId('panel-selected')).toHaveTextContent('Task_1');
      expect(screen.queryByTestId('process-issue-list')).toBeNull();
    });

    it('says the diagram is valid when the last save found nothing', async () => {
      renderDesigner();
      await screen.findByTestId('canvas-xml');

      expect(screen.getByTestId('process-validation-toggle')).toHaveTextContent(
        'label.valid-bpmn'
      );
    });

    it('opens the issue list and says how many errors to fix instead of publishing', async () => {
      renderDesigner({ initialDraft: saved('abc', [error, warning]) });
      await screen.findByTestId('canvas-xml');

      fireEvent.click(screen.getByTestId('business-process-publish'));

      await screen.findByTestId('process-issue-list');

      expect(showWarningToast).toHaveBeenCalledWith(
        'message.bpmn-publish-blocked'
      );
      expect(publishBusinessProcess).not.toHaveBeenCalled();
    });

    it('publishes the saved draft by its hash and reports it', async () => {
      (publishBusinessProcess as jest.Mock).mockResolvedValue({
        ...businessProcess,
        document: { revision: 2 },
        publicationStatus: PublicationStatus.Published,
      });
      renderDesigner({ initialDraft: saved('abc', [warning]) });
      await screen.findByTestId('canvas-xml');

      fireEvent.click(screen.getByTestId('business-process-publish'));

      await waitFor(() => expect(onPublished).toHaveBeenCalled());

      expect(publishBusinessProcess).toHaveBeenCalledWith(
        'pm-1',
        'abc',
        undefined
      );
      expect(showSuccessToast).toHaveBeenCalledWith('message.bpmn-published');
      expect(screen.getByTestId('process-status-badge')).toHaveTextContent(
        'label.published-version'
      );
    });

    it('publishes with the links revision of the links it shows, the newest after a link change', async () => {
      (publishBusinessProcess as jest.Mock).mockResolvedValue(businessProcess);
      const linksAt = (linksRevision: number) => ({
        hiddenLinks: 0,
        linkTargets: [],
        links: [],
        linksRevision,
      });
      const { rerender } = renderDesigner({ links: linksAt(4) });
      await screen.findByTestId('canvas-xml');

      fireEvent.click(screen.getByTestId('business-process-publish'));
      await waitFor(() => expect(publishBusinessProcess).toHaveBeenCalled());

      expect(publishBusinessProcess).toHaveBeenLastCalledWith('pm-1', 'abc', 4);

      rerender(
        <MemoryRouter>
          <ProcessDesigner
            canEdit
            canPublish
            businessProcess={businessProcess}
            flags={{
              canEditAll: true,
              canEditDomains: true,
              canEditOwners: true,
            }}
            initialDraft={saved('abc')}
            links={linksAt(5)}
            xml={XML}
            onChangeLinks={onChangeLinks}
            onPublished={onPublished}
            onReload={onReload}
            onUpdateMeta={onUpdateMeta}
          />
        </MemoryRouter>
      );
      fireEvent.click(screen.getByTestId('business-process-publish'));
      await waitFor(() =>
        expect(publishBusinessProcess).toHaveBeenCalledTimes(2)
      );

      expect(publishBusinessProcess).toHaveBeenLastCalledWith('pm-1', 'abc', 5);
    });

    it('says the links changed and offers only a reload when a publish is refused for the links', async () => {
      (publishBusinessProcess as jest.Mock).mockRejectedValue({
        response: { status: 412 },
      });
      (getBusinessProcessDraft as jest.Mock).mockResolvedValue(saved('abc'));
      renderDesigner();
      await screen.findByTestId('canvas-xml');

      fireEvent.click(screen.getByTestId('business-process-publish'));

      expect(
        await screen.findByTestId('business-process-conflict-dialog')
      ).toHaveTextContent(
        'message.business-process-links-changed-by-someone-else'
      );
      expect(screen.queryByTestId('business-process-download-mine')).toBeNull();
      expect(showErrorToast).not.toHaveBeenCalled();

      fireEvent.click(screen.getByTestId('business-process-reload'));

      expect(onReload).toHaveBeenCalled();
    });

    it('offers the user their own version when a publish is refused because someone saved over the draft', async () => {
      (publishBusinessProcess as jest.Mock).mockRejectedValue({
        response: { status: 412 },
      });
      (getBusinessProcessDraft as jest.Mock).mockResolvedValue(saved('theirs'));
      renderDesigner();
      await screen.findByTestId('canvas-xml');

      fireEvent.click(screen.getByTestId('business-process-publish'));

      expect(
        await screen.findByTestId('business-process-conflict-dialog')
      ).toHaveTextContent('message.business-process-saved-by-someone-else');
      expect(
        screen.getByTestId('business-process-download-mine')
      ).toBeInTheDocument();
    });

    it('saves a pending edit before it publishes that draft', async () => {
      (publishBusinessProcess as jest.Mock).mockResolvedValue(businessProcess);
      renderDesigner();
      await screen.findByTestId('canvas-xml');
      act(() => canvasEdit?.onAdd('task', { x: 300, y: 100 }));

      fireEvent.click(screen.getByTestId('business-process-publish'));
      await waitFor(() => expect(publishBusinessProcess).toHaveBeenCalled());

      expect(publishBusinessProcess).toHaveBeenCalledWith(
        'pm-1',
        'next',
        undefined
      );
    });

    it('shows Publish as unavailable with the reason to someone who may not publish', async () => {
      renderDesigner({ canPublish: false });
      await screen.findByTestId('canvas-xml');

      expect(screen.getByTestId('business-process-publish')).toBeDisabled();
    });

    it('shows the server refusal when publishing is forbidden after all', async () => {
      const forbidden = {
        response: { status: 403, data: { message: 'owners only' } },
      };
      (publishBusinessProcess as jest.Mock).mockRejectedValue(forbidden);
      renderDesigner();
      await screen.findByTestId('canvas-xml');

      fireEvent.click(screen.getByTestId('business-process-publish'));

      await waitFor(() =>
        expect(showErrorToast).toHaveBeenCalledWith(forbidden)
      );
    });
  });
});
