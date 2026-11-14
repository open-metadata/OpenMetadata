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
import { readFileSync } from 'fs';
import { join } from 'path';
import { MemoryRouter } from 'react-router-dom';
import {
  Code,
  PublicationStatus,
  Severity,
} from '../../../../generated/api/data/businessProcessDraft';
import { BusinessProcessLinkChange } from '../../../../generated/api/data/businessProcessLinkChange';
import {
  BusinessProcessLinks,
  ElementLink,
} from '../../../../generated/api/data/businessProcessLinks';
import { BusinessProcess } from '../../../../generated/entity/data/businessProcess';
import {
  getBusinessProcessDraft,
  patchBusinessProcessLinks,
  publishBusinessProcess,
  putBusinessProcessDraft,
  putBusinessProcessDraftOnExit,
} from '../../../../rest/businessProcessAPI';
import {
  mockCatalogTranslation,
  restoreKeyTranslation,
} from '../../../../test/unit/catalogTranslation';
import { downloadFile } from '../../../../utils/Export/ExportUtils';
import {
  showErrorToast,
  showSuccessToast,
  showWarningToast,
} from '../../../../utils/ToastUtils';
import { parseImport } from '../BusinessProcessExchange/bpmnImport.utils';
import type { PropertyChange } from '../ProcessCanvas/bpmnProperties.utils';
import type { ProcessCanvasEdit } from '../ProcessCanvas/ProcessCanvas';
import ProcessDesigner, { ReplaceOutcome } from './ProcessDesigner';
import { DraftState } from './useDraftAutosave';

jest.mock('../../../../rest/businessProcessAPI', () => ({
  getBusinessProcessDraft: jest.fn(),
  patchBusinessProcessLinks: jest.fn(),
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
  tab: string;
  xml: string;
  xmlEdit?: { text: string; base: string; problem?: string };
  onXmlEditChange: (edit?: { text: string; base: string }) => void;
  onApplyXml: () => void;
  onChangeLinks: (change: BusinessProcessLinkChange) => Promise<void>;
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
const onLinksStored = jest.fn();
const onReloadLinks = jest.fn();
const onUpdateMeta = jest.fn();
const onPublished = jest.fn();
const ORDERS = {
  elementId: 'Task_1',
  entity: { id: 't-orders', type: 'table', fullyQualifiedName: 'db.orders' },
};
const CUSTOMERS = {
  elementId: 'Task_9',
  entity: {
    id: 't-customers',
    type: 'table',
    fullyQualifiedName: 'db.customers',
  },
};
const IMPORTED_XML = `<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" id="D"><bpmn:process id="P"><bpmn:task id="Task_9" name="Imported"/></bpmn:process></bpmn:definitions>`;
const sent = ({ elementId, entity }: ElementLink) => ({
  elementId,
  entity: { id: entity.id, type: entity.type },
});
const linksAt = (
  linksRevision: number,
  links: ElementLink[] = []
): BusinessProcessLinks => ({
  hiddenLinks: 0,
  linkTargets: [],
  links,
  linksRevision,
});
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
        onLinksStored={onLinksStored}
        onPublished={onPublished}
        onReload={onReload}
        onReloadLinks={onReloadLinks}
        onUpdateMeta={onUpdateMeta}
        {...props}
      />
    </MemoryRouter>
  );

const canvasXml = () => screen.getByTestId('canvas-xml').textContent ?? '';
const ADDED_TASK = /<bpmn:task id="Task_[0-9a-z]{8}"/;

describe('ProcessDesigner', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    (patchBusinessProcessLinks as jest.Mock).mockReset();
    onReloadLinks.mockReset();
    onUpdateMeta.mockReset().mockResolvedValue(true);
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

  it('keeps showing when the draft was last saved while there are unsaved edits', async () => {
    renderDesigner();
    await screen.findByTestId('canvas-xml');

    act(() => canvasEdit?.onAdd('task', { x: 300, y: 100 }));

    expect(screen.getByTestId('process-saved-at')).toHaveTextContent(
      'label.saved-at-time'
    );
    expect(putBusinessProcessDraft).not.toHaveBeenCalled();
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

  describe('element and flow counts', () => {
    afterEach(restoreKeyTranslation);

    it('counts the Order to Cash template as its import preview does', async () => {
      const orderToCash = readFileSync(
        join(
          __dirname,
          '../BusinessProcessExchange/templates/order-to-cash.bpmn'
        ),
        'utf8'
      );
      const preview = parseImport(orderToCash);
      await mockCatalogTranslation('en-US');
      renderDesigner({ xml: orderToCash });
      await screen.findByTestId('canvas-xml');

      expect(preview.ok && preview.process.summary).toMatchObject({
        elements: 17,
        flows: 13,
      });
      expect(screen.getByTestId('process-designer-status')).toHaveTextContent(
        '17 elements · 13 flows'
      );
    });
  });

  describe('Save draft feedback', () => {
    afterEach(restoreKeyTranslation);

    it.each([['en-US', 'Draft saved']] as const)(
      'confirms in %s after saving an edit',
      async (language, message) => {
        await mockCatalogTranslation(language);
        renderDesigner();
        await screen.findByTestId('canvas-xml');
        act(() => canvasEdit?.onAdd('task', { x: 300, y: 100 }));

        fireEvent.click(screen.getByTestId('business-process-save'));

        await waitFor(() =>
          expect(showSuccessToast).toHaveBeenCalledWith(message)
        );

        expect(putBusinessProcessDraft).toHaveBeenCalledTimes(1);
      }
    );

    it('confirms an unchanged draft without a request', async () => {
      await mockCatalogTranslation('en-US');
      renderDesigner();
      await screen.findByTestId('canvas-xml');

      fireEvent.click(screen.getByTestId('business-process-save'));

      await waitFor(() =>
        expect(showSuccessToast).toHaveBeenCalledWith('Draft saved')
      );

      expect(putBusinessProcessDraft).not.toHaveBeenCalled();
    });

    it('reports a failed save and does not confirm it', async () => {
      (putBusinessProcessDraft as jest.Mock).mockRejectedValue({
        response: { status: 400 },
      });
      renderDesigner();
      await screen.findByTestId('canvas-xml');
      act(() => canvasEdit?.onAdd('task', { x: 300, y: 100 }));

      fireEvent.click(screen.getByTestId('business-process-save'));

      await waitFor(() => expect(showErrorToast).toHaveBeenCalled());

      expect(showSuccessToast).not.toHaveBeenCalled();
    });

    it('keeps the autosave silent', async () => {
      renderDesigner();
      await screen.findByTestId('canvas-xml');
      act(() => canvasEdit?.onAdd('task', { x: 300, y: 100 }));

      await act(async () => jest.advanceTimersByTime(1500));

      expect(putBusinessProcessDraft).toHaveBeenCalledTimes(1);
      expect(showSuccessToast).not.toHaveBeenCalled();
    });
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

  it('saves nothing on its own while autosave is held, not even when it closes', async () => {
    const { unmount } = renderDesigner({
      initialDraft: undefined,
      xml: undefined,
      isAutosaveHeld: true,
    });
    await screen.findByTestId('canvas-xml');

    await act(async () => jest.advanceTimersByTime(1500));
    unmount();
    await act(async () => undefined);

    expect(putBusinessProcessDraft).not.toHaveBeenCalled();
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

  it('opens the server version on Reload after a 412 without another save or a toast', async () => {
    (putBusinessProcessDraft as jest.Mock).mockRejectedValue({
      response: { status: 412 },
    });
    const { unmount } = renderDesigner();
    await screen.findByTestId('canvas-xml');
    act(() => canvasEdit?.onAdd('task', { x: 300, y: 100 }));
    fireEvent.click(screen.getByTestId('business-process-save'));
    await screen.findByTestId('business-process-conflict-dialog');

    fireEvent.click(screen.getByTestId('business-process-reload'));
    unmount();
    await act(async () => jest.advanceTimersByTime(3000));

    expect(onReload).toHaveBeenCalled();
    expect(putBusinessProcessDraft).toHaveBeenCalledTimes(1);
    expect(showErrorToast).not.toHaveBeenCalled();
  });

  describe('after the dialog of a conflict was closed', () => {
    const LEFT = 'message.business-process-not-saved-on-leave';

    const closedConflict = async (props = {}) => {
      (putBusinessProcessDraft as jest.Mock).mockRejectedValue({
        response: { status: 412 },
      });
      const view = renderDesigner(props);
      await screen.findByTestId('canvas-xml');
      act(() => canvasEdit?.onAdd('task', { x: 300, y: 100 }));
      fireEvent.click(screen.getByTestId('business-process-save'));
      await screen.findByTestId('business-process-conflict-dialog');
      fireEvent.keyDown(
        screen.getByTestId('business-process-conflict-dialog'),
        {
          key: 'Escape',
        }
      );
      await waitFor(() =>
        expect(
          screen.queryByTestId('business-process-conflict-dialog')
        ).toBeNull()
      );
      act(() => canvasEdit?.onAdd('task', { x: 400, y: 100 }));

      return view;
    };

    it('opens the dialog again on Save draft, without a request or a success toast', async () => {
      await closedConflict();

      fireEvent.click(screen.getByTestId('business-process-save'));

      expect(
        await screen.findByTestId('business-process-conflict-dialog')
      ).toBeInTheDocument();
      expect(putBusinessProcessDraft).toHaveBeenCalledTimes(1);
      expect(showSuccessToast).not.toHaveBeenCalled();
    });

    it('opens the dialog again on Publish, which publishes nothing', async () => {
      await closedConflict();

      fireEvent.click(screen.getByTestId('business-process-publish'));

      expect(
        await screen.findByTestId('business-process-conflict-dialog')
      ).toBeInTheDocument();
      expect(publishBusinessProcess).not.toHaveBeenCalled();
      expect(putBusinessProcessDraft).toHaveBeenCalledTimes(1);
    });

    it('opens the dialog again on a link change and a metadata change, which send nothing', async () => {
      await closedConflict({ links: linksAt(1) });

      await act(() => panel.onChangeLinks({ add: [sent(ORDERS)] }));

      expect(
        await screen.findByTestId('business-process-conflict-dialog')
      ).toBeInTheDocument();
      expect(patchBusinessProcessLinks).not.toHaveBeenCalled();

      fireEvent.keyDown(
        screen.getByTestId('business-process-conflict-dialog'),
        {
          key: 'Escape',
        }
      );
      await waitFor(() =>
        expect(
          screen.queryByTestId('business-process-conflict-dialog')
        ).toBeNull()
      );
      await act(() => panel.onUpdateMeta({ name: 'orderToCash' }));

      expect(
        await screen.findByTestId('business-process-conflict-dialog')
      ).toBeInTheDocument();
      expect(putBusinessProcessDraft).toHaveBeenCalledTimes(1);
      expect(onUpdateMeta).not.toHaveBeenCalled();
    });

    it('opens the dialog again on a display name change, which neither the entity nor the draft takes', async () => {
      await closedConflict();

      await act(() => panel.onUpdateMeta({ displayName: 'Renamed' }));

      expect(
        await screen.findByTestId('business-process-conflict-dialog')
      ).toBeInTheDocument();
      expect(onUpdateMeta).not.toHaveBeenCalled();
      expect(putBusinessProcessDraft).toHaveBeenCalledTimes(1);
    });

    it('saves nothing on its own, and says on leaving that the edits were not saved', async () => {
      const { unmount } = await closedConflict();

      await act(async () => jest.advanceTimersByTime(5000));

      expect(putBusinessProcessDraft).toHaveBeenCalledTimes(1);
      expect(showErrorToast).not.toHaveBeenCalled();

      unmount();
      await act(async () => undefined);

      expect(putBusinessProcessDraft).toHaveBeenCalledTimes(1);
      expect(showErrorToast).toHaveBeenCalledWith(LEFT);
    });

    it('shows nothing and sends nothing on leaving after Reload, and still downloads mine', async () => {
      (putBusinessProcessDraft as jest.Mock).mockRejectedValue({
        response: { status: 412 },
      });
      const { unmount } = renderDesigner();
      await screen.findByTestId('canvas-xml');
      act(() => canvasEdit?.onAdd('task', { x: 300, y: 100 }));
      fireEvent.click(screen.getByTestId('business-process-save'));
      await screen.findByTestId('business-process-conflict-dialog');
      fireEvent.click(screen.getByTestId('business-process-download-mine'));
      fireEvent.click(screen.getByTestId('business-process-reload'));
      unmount();
      await act(async () => undefined);

      expect(downloadFile).toHaveBeenCalledTimes(1);
      expect(putBusinessProcessDraft).toHaveBeenCalledTimes(1);
      expect(showErrorToast).not.toHaveBeenCalled();
    });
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

    act(() => panel.onXmlEditChange({ text: edited, base: panel.xml }));
    act(() => panel.onApplyXml());

    expect(canvasXml()).toContain('encoding="UTF-8"');
    expect(canvasXml()).toContain('name="Caf\u00e9"');

    act(() => canvasEdit?.onUndo());

    expect(canvasXml()).toBe(XML);
  });

  it('says the diagram was updated when XML is applied', async () => {
    await mockCatalogTranslation('en-US');
    renderDesigner();
    await screen.findByTestId('canvas-xml');

    act(() =>
      panel.onXmlEditChange({
        text: XML.replace('name="Work"', 'name="Edited"'),
        base: panel.xml,
      })
    );
    act(() => panel.onApplyXml());

    expect(showSuccessToast).toHaveBeenCalledWith('Diagram updated from XML');

    restoreKeyTranslation();
  });

  describe('an edit in the XML tab not applied yet', () => {
    const EDITED = XML.replace('name="Work"', 'name="Edited"');
    // as the XML tab does: the edit keeps the document it started from
    const typeXml = (text: string) =>
      act(() =>
        panel.onXmlEditChange({ text, base: panel.xmlEdit?.base ?? panel.xml })
      );
    const bodies = () =>
      (putBusinessProcessDraft as jest.Mock).mock.calls.map(([, body]) => body);

    it('refuses malformed XML on Apply, says why and leaves the diagram alone', async () => {
      renderDesigner();
      await screen.findByTestId('canvas-xml');
      typeXml('<bpmn:definitions><oops></bpmn:definitions>');

      act(() => panel.onApplyXml());

      expect(panel.xmlEdit?.problem).toEqual(expect.any(String));
      expect(canvasXml()).toBe(XML);
      expect(canvasEdit?.canUndo).toBe(false);
    });

    it('is applied as one undo step and saved by Save draft, which then confirms', async () => {
      renderDesigner();
      await screen.findByTestId('canvas-xml');
      typeXml(EDITED);

      fireEvent.click(screen.getByTestId('business-process-save'));
      await waitFor(() => expect(showSuccessToast).toHaveBeenCalled());

      expect(bodies()).toEqual([EDITED]);
      expect(canvasXml()).toBe(EDITED);
      expect(panel.xmlEdit).toBeUndefined();

      act(() => canvasEdit?.onUndo());

      expect(canvasXml()).toBe(XML);
    });

    it('stops Save draft and Publish when it is malformed, showing the XML tab with what is wrong', async () => {
      renderDesigner();
      await screen.findByTestId('canvas-xml');
      typeXml('<bpmn:definitions><oops></bpmn:definitions>');

      fireEvent.click(screen.getByTestId('business-process-save'));
      fireEvent.click(screen.getByTestId('business-process-publish'));
      await act(async () => jest.advanceTimersByTime(3000));

      expect(panel.tab).toBe('xml');
      expect(panel.xmlEdit?.problem).toEqual(expect.any(String));
      expect(putBusinessProcessDraft).not.toHaveBeenCalled();
      expect(publishBusinessProcess).not.toHaveBeenCalled();
      expect(showSuccessToast).not.toHaveBeenCalled();
    });

    it('is applied and saved before Publish publishes', async () => {
      (publishBusinessProcess as jest.Mock).mockResolvedValue(businessProcess);
      renderDesigner();
      await screen.findByTestId('canvas-xml');
      typeXml(EDITED);

      fireEvent.click(screen.getByTestId('business-process-publish'));
      await waitFor(() => expect(publishBusinessProcess).toHaveBeenCalled());

      expect(bodies()).toEqual([EDITED]);
      expect((publishBusinessProcess as jest.Mock).mock.calls[0][1]).toBe(
        'next'
      );
    });

    it('is stored by the closing save when the designer is left', async () => {
      const { unmount } = renderDesigner();
      await screen.findByTestId('canvas-xml');
      typeXml(EDITED);

      unmount();
      await act(async () => undefined);

      expect(bodies()).toEqual([EDITED]);
    });

    it('asks before the tab closes, even when it is malformed', async () => {
      renderDesigner();
      await screen.findByTestId('canvas-xml');
      typeXml('<oops>');
      const event = new Event('beforeunload', { cancelable: true });

      window.dispatchEvent(event);

      expect(event.defaultPrevented).toBe(true);
    });

    it('says in a toast, when the designer is left, that a malformed edit was not saved', async () => {
      const { unmount } = renderDesigner();
      await screen.findByTestId('canvas-xml');
      typeXml('<oops>');

      unmount();
      await act(async () => undefined);

      expect(showErrorToast).toHaveBeenCalledWith(
        'message.business-process-xml-edit-not-saved'
      );
      expect(bodies()).toEqual([]);
    });

    it('says nothing on leaving when the edit is well-formed, which the closing save stores', async () => {
      const { unmount } = renderDesigner();
      await screen.findByTestId('canvas-xml');
      typeXml(EDITED);

      unmount();
      await act(async () => undefined);

      expect(showErrorToast).not.toHaveBeenCalled();
    });

    describe('once the diagram changed after it', () => {
      const STALE = 'message.business-process-xml-edit-stale-not-saved';
      const ROUTES = {
        'a canvas edit': () => {
          typeXml(EDITED);
          act(() => canvasEdit?.onAdd('task', { x: 300, y: 100 }));
        },
        'an undo': () => {
          act(() => canvasEdit?.onAdd('task', { x: 300, y: 100 }));
          typeXml(EDITED.replace('name="Work"', 'name="Edited after add"'));
          act(() => canvasEdit?.onUndo());
        },
      };
      const moveOn = async (route: keyof typeof ROUTES) => {
        const view = renderDesigner();
        await screen.findByTestId('canvas-xml');
        ROUTES[route]();
        await act(async () => jest.advanceTimersByTime(3000));

        return { ...view, shown: canvasXml() };
      };

      it.each(Object.keys(ROUTES) as (keyof typeof ROUTES)[])(
        'after %s, is not stored by leaving, which stores the diagram and says the edit was not saved',
        async (route) => {
          const { shown, unmount } = await moveOn(route);
          const stored = bodies();

          unmount();
          await act(async () => undefined);

          expect(bodies()).toEqual(stored);
          expect(stored.at(-1) ?? XML).toBe(shown);
          expect(showErrorToast).toHaveBeenCalledWith(STALE);
        }
      );

      it('stops Save draft and Publish, showing it in the XML tab, and Apply then replaces the diagram as one undo step', async () => {
        const { shown } = await moveOn('a canvas edit');

        fireEvent.click(screen.getByTestId('business-process-save'));
        fireEvent.click(screen.getByTestId('business-process-publish'));
        await act(async () => jest.advanceTimersByTime(3000));

        expect(panel.tab).toBe('xml');
        expect(panel.xmlEdit?.text).toBe(EDITED);
        expect(bodies()).toEqual([shown]);
        expect(publishBusinessProcess).not.toHaveBeenCalled();
        expect(showSuccessToast).not.toHaveBeenCalled();
        expect(canvasXml()).toBe(shown);

        act(() => panel.onApplyXml());

        expect(canvasXml()).toBe(EDITED);
        expect(panel.xmlEdit).toBeUndefined();

        act(() => canvasEdit?.onUndo());

        expect(canvasXml()).toBe(shown);
      });
    });

    it('follows a process rename, so Save draft stores it with the new name', async () => {
      renderDesigner();
      await screen.findByTestId('canvas-xml');
      typeXml(EDITED);

      await act(() => panel.onUpdateMeta({ displayName: 'Renamed' }));
      fireEvent.click(screen.getByTestId('business-process-save'));
      await waitFor(() => expect(showSuccessToast).toHaveBeenCalled());

      expect(bodies().at(-1)).toContain(
        '<bpmn:process id="P" name="Renamed"><bpmn:startEvent id="Start_1"/><bpmn:task id="Task_1" name="Edited"/>'
      );
      expect(panel.xmlEdit).toBeUndefined();
      expect(canvasXml()).toBe(bodies().at(-1));
    });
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
      let replace: (
        next: string,
        links: ElementLink[]
      ) => Promise<ReplaceOutcome> = jest.fn();
      renderDesigner({
        renderActions: ({ replaceXml }) => {
          replace = replaceXml;

          return null;
        },
      });
      await screen.findByTestId('canvas-xml');

      await act(async () => {
        await replace(declared('ISO-8859-1'), []);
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

  it('saves the renamed process id into the draft before the entity takes the new name', async () => {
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

  it('sends a rename that meets a newer draft to neither the draft nor the entity', async () => {
    (putBusinessProcessDraft as jest.Mock).mockRejectedValue({
      response: { status: 412 },
    });
    renderDesigner();
    await screen.findByTestId('canvas-xml');

    await act(() => panel.onUpdateMeta({ displayName: 'Order to cash' }));

    expect(
      await screen.findByTestId('business-process-conflict-dialog')
    ).toHaveTextContent('message.business-process-saved-by-someone-else');
    expect(onUpdateMeta).not.toHaveBeenCalled();
    expect(canvasXml()).toBe(XML);
  });

  it('keeps the process id, name and documentation of the entity through undo and redo', async () => {
    renderDesigner();
    await screen.findByTestId('canvas-xml');
    act(() => canvasEdit?.onAdd('task', { x: 300, y: 100 }));
    await act(() =>
      panel.onUpdateMeta({ name: 'orderToCash', displayName: 'Order to cash' })
    );
    const renamed = '<bpmn:process id="orderToCash" name="Order to cash">';

    act(() => canvasEdit?.onUndo());

    expect(canvasXml()).toContain(renamed);
    expect(canvasXml()).not.toMatch(ADDED_TASK);
    expect(canvasEdit?.canUndo).toBe(false);

    await act(async () => jest.advanceTimersByTime(3000));

    expect((putBusinessProcessDraft as jest.Mock).mock.calls.at(-1)[1]).toBe(
      canvasXml()
    );

    act(() => canvasEdit?.onRedo());

    expect(canvasXml()).toContain(renamed);
    expect(canvasXml()).toMatch(ADDED_TASK);
  });

  it('puts the process id back into the draft when the entity refuses the rename', async () => {
    onUpdateMeta.mockResolvedValue(false);
    renderDesigner();
    await screen.findByTestId('canvas-xml');

    await act(() => panel.onUpdateMeta({ name: 'orderToCash' }));
    await waitFor(() =>
      expect(putBusinessProcessDraft).toHaveBeenCalledTimes(2)
    );

    expect(onUpdateMeta).toHaveBeenCalledWith({ name: 'orderToCash' });
    expect(
      (putBusinessProcessDraft as jest.Mock).mock.calls.map(([, body]) =>
        body.includes('<bpmn:process id="orderToCash">')
      )
    ).toEqual([true, false]);
    expect((putBusinessProcessDraft as jest.Mock).mock.calls[1][1]).toBe(XML);
    expect(canvasXml()).toBe(XML);
    expect(canvasEdit?.canUndo).toBe(false);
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
    (patchBusinessProcessLinks as jest.Mock).mockResolvedValue(
      linksAt(2, [ORDERS])
    );
    renderDesigner({ links: linksAt(1) });
    await screen.findByTestId('canvas-xml');
    act(() => canvasEdit?.onAdd('task', { x: 300, y: 100 }));

    await act(() => panel.onChangeLinks({ add: [sent(ORDERS)] }));

    expect(
      (putBusinessProcessDraft as jest.Mock).mock.invocationCallOrder[0]
    ).toBeLessThan(
      (patchBusinessProcessLinks as jest.Mock).mock.invocationCallOrder[0]
    );
    expect(onLinksStored).toHaveBeenCalledWith(linksAt(2, [ORDERS]));
  });

  it('sends no link change when the save before it failed', async () => {
    const failure = { response: { status: 500 } };
    (putBusinessProcessDraft as jest.Mock).mockRejectedValue(failure);
    renderDesigner({ links: linksAt(1) });
    await screen.findByTestId('canvas-xml');
    act(() => canvasEdit?.onAdd('task', { x: 300, y: 100 }));

    await act(() => panel.onChangeLinks({ add: [sent(ORDERS)] }));

    expect(putBusinessProcessDraft).toHaveBeenCalledTimes(1);
    expect(showErrorToast).toHaveBeenCalledWith(failure);
    expect(patchBusinessProcessLinks).not.toHaveBeenCalled();
    expect(canvasEdit?.canUndo).toBe(true);
  });

  describe('links in the undo history', () => {
    const patches = () =>
      (patchBusinessProcessLinks as jest.Mock).mock.calls.map(
        ([, change]) => change
      );
    const renderWithReplace = (links: BusinessProcessLinks) => {
      const actions: {
        replace?: (
          next: string,
          links: ElementLink[]
        ) => Promise<ReplaceOutcome>;
      } = {};
      renderDesigner({
        links,
        renderActions: ({ replaceXml }) => {
          actions.replace = replaceXml;

          return null;
        },
      });

      return actions;
    };

    describe('a link another editor added', () => {
      const THEIRS = {
        elementId: 'Task_1',
        entity: { id: 't-theirs', type: 'table', fullyQualifiedName: 'db.t' },
      };
      const designerWith = (links: BusinessProcessLinks) => (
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
            links={links}
            xml={XML}
            onLinksStored={onLinksStored}
            onPublished={onPublished}
            onReload={onReload}
            onReloadLinks={onReloadLinks}
            onUpdateMeta={onUpdateMeta}
          />
        </MemoryRouter>
      );
      const undoTwice = async () => {
        act(() => canvasEdit?.onUndo());
        await waitFor(() => expect(canvasXml()).toBe(XML));
        act(() => canvasEdit?.onUndo());
        await act(async () => undefined);
      };

      it('stays when the designer opened on cached links and an undo reverts a diagram edit', async () => {
        const { rerender } = render(designerWith(linksAt(1)));
        await screen.findByTestId('canvas-xml');
        rerender(designerWith(linksAt(2, [THEIRS])));

        act(() => canvasEdit?.onAdd('task', { x: 300, y: 100 }));
        act(() => canvasEdit?.onUndo());
        await waitFor(() => expect(canvasXml()).toBe(XML));

        expect(patchBusinessProcessLinks).not.toHaveBeenCalled();
      });

      it('stays when it came back in the answer to a link edit that an undo reverts', async () => {
        (patchBusinessProcessLinks as jest.Mock)
          .mockResolvedValueOnce(linksAt(2, [ORDERS, THEIRS]))
          .mockResolvedValueOnce(linksAt(3, [THEIRS]));
        renderDesigner({ links: linksAt(1) });
        await screen.findByTestId('canvas-xml');
        await act(() => panel.onChangeLinks({ add: [sent(ORDERS)] }));
        act(() => canvasEdit?.onAdd('task', { x: 300, y: 100 }));

        await undoTwice();
        await waitFor(() =>
          expect(patchBusinessProcessLinks).toHaveBeenCalledTimes(2)
        );

        expect(patches()[1]).toEqual({ remove: [sent(ORDERS)] });
      });

      it('stays when a reload after a failed link edit shows it', async () => {
        (patchBusinessProcessLinks as jest.Mock).mockRejectedValueOnce({
          response: { status: 500 },
        });
        onReloadLinks.mockResolvedValue(linksAt(2, [THEIRS]));
        renderDesigner({ links: linksAt(1) });
        await screen.findByTestId('canvas-xml');
        await act(() => panel.onChangeLinks({ add: [sent(ORDERS)] }));
        act(() => canvasEdit?.onAdd('task', { x: 300, y: 100 }));

        act(() => canvasEdit?.onUndo());
        await waitFor(() => expect(canvasXml()).toBe(XML));

        expect(patches()).toEqual([{ add: [sent(ORDERS)] }]);
        expect(canvasEdit?.canUndo).toBe(false);
      });
    });

    it('undoes a link added in the panel by removing it on the server, and redoes it', async () => {
      (patchBusinessProcessLinks as jest.Mock)
        .mockResolvedValueOnce(linksAt(2, [ORDERS]))
        .mockResolvedValueOnce(linksAt(3))
        .mockResolvedValueOnce(linksAt(4, [ORDERS]));
      renderDesigner({ links: linksAt(1) });
      await screen.findByTestId('canvas-xml');

      await act(() => panel.onChangeLinks({ add: [sent(ORDERS)] }));

      expect(canvasEdit?.canUndo).toBe(true);

      act(() => canvasEdit?.onUndo());
      await waitFor(() => expect(canvasEdit?.canRedo).toBe(true));

      expect(patches()[1]).toEqual({ remove: [sent(ORDERS)] });

      act(() => canvasEdit?.onRedo());
      await waitFor(() => expect(canvasEdit?.canRedo).toBe(false));

      expect(patches()).toHaveLength(3);
      expect(patches()[2]).toEqual({ add: [sent(ORDERS)] });
      expect(onLinksStored).toHaveBeenLastCalledWith(linksAt(4, [ORDERS]));
    });

    it('swaps the old links for the imported ones and puts them back on undo', async () => {
      (patchBusinessProcessLinks as jest.Mock)
        .mockResolvedValueOnce(linksAt(2, [CUSTOMERS]))
        .mockResolvedValueOnce(linksAt(3, [ORDERS]));
      const actions = renderWithReplace(linksAt(1, [ORDERS]));
      await screen.findByTestId('canvas-xml');
      let outcome: ReplaceOutcome | undefined;

      await act(async () => {
        outcome = await actions.replace?.(IMPORTED_XML, [sent(CUSTOMERS)]);
      });

      expect(outcome).toEqual({
        isSaved: true,
        isConflicted: false,
        refused: [],
      });
      expect(
        (putBusinessProcessDraft as jest.Mock).mock.invocationCallOrder[0]
      ).toBeLessThan(
        (patchBusinessProcessLinks as jest.Mock).mock.invocationCallOrder[0]
      );
      expect(patches()).toEqual([
        { remove: [sent(ORDERS)], add: [sent(CUSTOMERS)] },
      ]);

      act(() => canvasEdit?.onUndo());
      await waitFor(() => expect(canvasXml()).toBe(XML));

      expect(patches()[1]).toEqual({
        remove: [sent(CUSTOMERS)],
        add: [sent(ORDERS)],
      });
      expect((putBusinessProcessDraft as jest.Mock).mock.calls.at(-1)[1]).toBe(
        XML
      );
    });

    it('stays on the step when the undo of its links fails, reloads the links and says why', async () => {
      const failure = { response: { status: 403 } };
      (patchBusinessProcessLinks as jest.Mock)
        .mockResolvedValueOnce(linksAt(2, [ORDERS]))
        .mockRejectedValueOnce(failure);
      onReloadLinks.mockResolvedValue(linksAt(2, [ORDERS]));
      renderDesigner({ links: linksAt(1) });
      await screen.findByTestId('canvas-xml');
      await act(() => panel.onChangeLinks({ add: [sent(ORDERS)] }));

      act(() => canvasEdit?.onUndo());
      await waitFor(() => expect(onReloadLinks).toHaveBeenCalledTimes(1));

      expect(showErrorToast).toHaveBeenCalledWith(failure);
      expect(canvasEdit?.canUndo).toBe(true);
      expect(canvasEdit?.canRedo).toBe(false);
    });

    it('saves the imported diagram again when the undo of the import cannot change its links', async () => {
      const failure = { response: { status: 403 } };
      (patchBusinessProcessLinks as jest.Mock)
        .mockResolvedValueOnce(linksAt(2, [CUSTOMERS]))
        .mockRejectedValueOnce(failure);
      onReloadLinks.mockResolvedValue(linksAt(2, [CUSTOMERS]));
      const actions = renderWithReplace(linksAt(1, [ORDERS]));
      await screen.findByTestId('canvas-xml');
      await act(async () => {
        await actions.replace?.(IMPORTED_XML, [sent(CUSTOMERS)]);
      });

      act(() => canvasEdit?.onUndo());
      await waitFor(() => expect(onReloadLinks).toHaveBeenCalledTimes(1));
      await act(async () => jest.advanceTimersByTime(3000));

      expect(canvasXml()).toBe(IMPORTED_XML);
      expect(canvasEdit?.canRedo).toBe(false);
      expect(
        (putBusinessProcessDraft as jest.Mock).mock.calls.map(([, body]) =>
          body === IMPORTED_XML ? 'imported' : 'original'
        )
      ).toEqual(['imported', 'original', 'imported']);
      expect(onLinksStored).toHaveBeenLastCalledWith(linksAt(2, [CUSTOMERS]));
    });

    it('sends an import of more than 1000 links in parts and reloads the links when a later part fails as a whole', async () => {
      const many = Array.from({ length: 1500 }, (_, i) => ({
        elementId: 'Task_9',
        entity: { id: `t-${i}`, type: 'table' },
      }));
      (patchBusinessProcessLinks as jest.Mock)
        .mockResolvedValueOnce(linksAt(2, many.slice(0, 1000)))
        .mockRejectedValueOnce({ response: { status: 409 } });
      onReloadLinks.mockResolvedValue(linksAt(2, many.slice(0, 1000)));
      const actions = renderWithReplace(linksAt(1));
      await screen.findByTestId('canvas-xml');
      let outcome: ReplaceOutcome | undefined;

      await act(async () => {
        outcome = await actions.replace?.(IMPORTED_XML, many);
      });

      expect(patches().map(({ add }) => add.length)).toEqual([1000, 500]);
      expect(outcome?.refused).toEqual(many.slice(1000));
      expect(onReloadLinks).toHaveBeenCalledTimes(1);
      expect(onLinksStored).toHaveBeenLastCalledWith(
        linksAt(2, many.slice(0, 1000))
      );
    });

    describe('Publish right after a link change', () => {
      const deferredPatch = () => {
        let answer: ((links: BusinessProcessLinks) => void) | undefined;
        (patchBusinessProcessLinks as jest.Mock).mockReturnValueOnce(
          new Promise((resolve) => (answer = resolve))
        );

        return (links: BusinessProcessLinks) => answer?.(links);
      };
      /** Publish while the link change is on the wire; resolves to the links revision it names. */
      const publishBeforeTheAnswer = async (
        change: () => Promise<unknown>,
        answer: (links: BusinessProcessLinks) => void,
        stored: BusinessProcessLinks
      ) => {
        let changed: Promise<unknown> = Promise.resolve();
        act(() => {
          changed = change();
        });
        await waitFor(() =>
          expect(patchBusinessProcessLinks).toHaveBeenCalled()
        );
        fireEvent.click(screen.getByTestId('business-process-publish'));
        await act(async () => undefined);
        const isEarly = (publishBusinessProcess as jest.Mock).mock.calls.length;

        await act(async () => {
          answer(stored);
          await changed;
        });
        await waitFor(() => expect(publishBusinessProcess).toHaveBeenCalled());

        return {
          isEarly: isEarly > 0,
          revision: (publishBusinessProcess as jest.Mock).mock.calls[0][2],
        };
      };

      beforeEach(() =>
        (publishBusinessProcess as jest.Mock).mockResolvedValue(businessProcess)
      );

      it('waits for a link edit and names the links revision it produced', async () => {
        const answer = deferredPatch();
        renderDesigner({ links: linksAt(5) });
        await screen.findByTestId('canvas-xml');

        expect(
          await publishBeforeTheAnswer(
            () => panel.onChangeLinks({ add: [sent(ORDERS)] }),
            answer,
            linksAt(6, [ORDERS])
          )
        ).toEqual({ isEarly: false, revision: 6 });
      });

      it('waits for an import and names the links revision it produced', async () => {
        const answer = deferredPatch();
        const actions = renderWithReplace(linksAt(5, [ORDERS]));
        await screen.findByTestId('canvas-xml');

        expect(
          await publishBeforeTheAnswer(
            async () => actions.replace?.(IMPORTED_XML, [sent(CUSTOMERS)]),
            answer,
            linksAt(6, [CUSTOMERS])
          )
        ).toEqual({ isEarly: false, revision: 6 });
      });
    });

    it('leaves the diagram, the history and the links as they were when the import cannot be saved', async () => {
      (putBusinessProcessDraft as jest.Mock).mockRejectedValue({
        response: { status: 500 },
      });
      const actions = renderWithReplace(linksAt(1, [ORDERS]));
      await screen.findByTestId('canvas-xml');
      let outcome: ReplaceOutcome | undefined;

      await act(async () => {
        outcome = await actions.replace?.(IMPORTED_XML, [sent(CUSTOMERS)]);
      });
      await act(async () => jest.advanceTimersByTime(3000));

      expect(outcome).toEqual({
        isSaved: false,
        isConflicted: false,
        refused: [],
      });
      expect(canvasXml()).toBe(XML);
      expect(canvasEdit?.canUndo).toBe(false);
      expect(
        (putBusinessProcessDraft as jest.Mock).mock.calls.map(([, body]) =>
          body.includes('Imported')
        )
      ).toEqual([true]);
      expect(patchBusinessProcessLinks).not.toHaveBeenCalled();
    });

    describe('an undo whose link change is still on the wire', () => {
      const NAMES = new Map([
        [IMPORTED_XML, 'imported'],
        [XML, 'original'],
      ]);
      const stored = () =>
        (putBusinessProcessDraft as jest.Mock).mock.calls.map(
          ([, body]) => NAMES.get(body) ?? body
        );
      const undoImportInFlight = async () => {
        let land: ((links: BusinessProcessLinks) => void) | undefined;
        (patchBusinessProcessLinks as jest.Mock)
          .mockResolvedValueOnce(linksAt(2, [CUSTOMERS]))
          .mockReturnValueOnce(new Promise((resolve) => (land = resolve)));
        const actions: {
          replace?: (
            next: string,
            links: ElementLink[]
          ) => Promise<ReplaceOutcome>;
        } = {};
        const { unmount } = renderDesigner({
          links: linksAt(1, [ORDERS]),
          renderActions: ({ replaceXml }) => {
            actions.replace = replaceXml;

            return null;
          },
        });
        await screen.findByTestId('canvas-xml');
        await act(async () => {
          await actions.replace?.(IMPORTED_XML, [sent(CUSTOMERS)]);
        });
        act(() => canvasEdit?.onUndo());
        await waitFor(() =>
          expect(patchBusinessProcessLinks).toHaveBeenCalledTimes(2)
        );

        return {
          land: () => act(async () => land?.(linksAt(3, [ORDERS]))),
          unmount,
        };
      };

      it('publishes the document the undo moved to', async () => {
        (publishBusinessProcess as jest.Mock).mockResolvedValue(
          businessProcess
        );
        const { land } = await undoImportInFlight();

        fireEvent.click(screen.getByTestId('business-process-publish'));
        await land();
        await waitFor(() => expect(publishBusinessProcess).toHaveBeenCalled());

        expect(stored()).toEqual(['imported', 'original']);
        expect(canvasXml()).toBe(XML);
      });

      it('shows Publish busy from the press while the undo stores its links, and publishes once however often it is pressed', async () => {
        (publishBusinessProcess as jest.Mock).mockResolvedValue(
          businessProcess
        );
        const { land } = await undoImportInFlight();
        const publish = screen.getByTestId('business-process-publish');

        fireEvent.click(publish);

        expect(publish).toHaveAttribute('data-loading', 'true');

        fireEvent.click(publish);
        await land();
        await waitFor(() =>
          expect(publish).not.toHaveAttribute('data-loading')
        );

        expect(publishBusinessProcess).toHaveBeenCalledTimes(1);
      });

      it('stores the document the undo moved to on Save draft', async () => {
        const { land } = await undoImportInFlight();

        fireEvent.click(screen.getByTestId('business-process-save'));
        await land();
        await waitFor(() => expect(showSuccessToast).toHaveBeenCalled());

        expect(stored()).toEqual(['imported', 'original']);
      });

      it('stores the document the undo moved to when the designer is left meanwhile', async () => {
        const { land, unmount } = await undoImportInFlight();

        unmount();
        await land();
        await act(async () => jest.advanceTimersByTime(3000));

        expect(stored()).toEqual(['imported', 'original']);
      });

      it('applies an edit made meanwhile to the document the undo moved to', async () => {
        const { land } = await undoImportInFlight();

        act(() => canvasEdit?.onAdd('task', { x: 300, y: 100 }));
        await land();
        await waitFor(() => expect(canvasXml()).toMatch(ADDED_TASK));

        expect(canvasXml()).toContain('<bpmn:task id="Task_1" name="Work"/>');
        expect(canvasXml()).not.toContain('Imported');
        expect(canvasEdit?.canRedo).toBe(false);

        await act(async () => jest.advanceTimersByTime(3000));

        expect(stored().at(-1)).toBe(canvasXml());
        expect(patches()).toHaveLength(2);

        act(() => canvasEdit?.onUndo());

        expect(canvasXml()).toBe(XML);
      });

      it('edits the document the undo moved to, though the edit comes from a callback rendered before it moved', async () => {
        const { land } = await undoImportInFlight();
        const rendered = canvasEdit;

        await land();
        await waitFor(() => expect(canvasEdit?.canRedo).toBe(true));
        act(() => rendered?.onRename('Task_9', 'Renamed'));

        expect(canvasXml()).toBe(XML);
        expect(canvasEdit?.canRedo).toBe(true);
      });
    });

    it('moves back once the link change of an undo lands, though the process was renamed meanwhile', async () => {
      let land: ((links: BusinessProcessLinks) => void) | undefined;
      (patchBusinessProcessLinks as jest.Mock)
        .mockResolvedValueOnce(linksAt(2))
        .mockReturnValueOnce(new Promise((resolve) => (land = resolve)));
      renderDesigner({ links: linksAt(1, [ORDERS]) });
      await screen.findByTestId('canvas-xml');
      await act(() => panel.onChangeLinks({ remove: [sent(ORDERS)] }));
      act(() => canvasEdit?.onUndo());
      await waitFor(() =>
        expect(patchBusinessProcessLinks).toHaveBeenCalledTimes(2)
      );

      await act(async () => {
        const renamed = panel.onUpdateMeta({ displayName: 'Order to cash' });
        land?.(linksAt(3, [ORDERS]));
        await renamed;
      });
      await waitFor(() => expect(canvasEdit?.canRedo).toBe(true));

      expect(patches()).toEqual([
        { remove: [sent(ORDERS)] },
        { add: [sent(ORDERS)] },
      ]);
      expect(canvasXml()).toContain(
        '<bpmn:process id="P" name="Order to cash">'
      );
    });

    it('drops an undo still waiting for a link change when the designer closes, so nothing is sent after the closing save', async () => {
      let land: ((links: BusinessProcessLinks) => void) | undefined;
      (patchBusinessProcessLinks as jest.Mock).mockReturnValueOnce(
        new Promise((resolve) => (land = resolve))
      );
      const { unmount } = renderDesigner({ links: linksAt(1, [ORDERS]) });
      await screen.findByTestId('canvas-xml');
      act(() => canvasEdit?.onAdd('task', { x: 300, y: 100 }));
      const added = canvasXml();
      act(() => {
        void panel.onChangeLinks({ remove: [sent(ORDERS)] });
      });
      await waitFor(() =>
        expect(patchBusinessProcessLinks).toHaveBeenCalledTimes(1)
      );
      act(() => canvasEdit?.onUndo());
      act(() => canvasEdit?.onUndo());

      unmount();
      await act(async () => land?.(linksAt(2)));
      await act(async () => jest.advanceTimersByTime(3000));

      expect(patches()).toEqual([{ remove: [sent(ORDERS)] }]);
      expect(
        (putBusinessProcessDraft as jest.Mock).mock.calls.map(
          ([, body]) => body
        )
      ).toEqual([added]);
    });

    it('undoes an unlink still on the wire when Ctrl+Z is pressed, not the step before it, and keeps every step for redo', async () => {
      let land: ((links: BusinessProcessLinks) => void) | undefined;
      (patchBusinessProcessLinks as jest.Mock)
        .mockReturnValueOnce(new Promise((resolve) => (land = resolve)))
        .mockResolvedValueOnce(linksAt(3, [ORDERS]))
        .mockResolvedValueOnce(linksAt(4));
      renderDesigner({ links: linksAt(1, [ORDERS]) });
      await screen.findByTestId('canvas-xml');
      act(() => canvasEdit?.onAdd('task', { x: 300, y: 100 }));
      const added = canvasXml();
      let unlinked: Promise<void> | undefined;
      act(() => {
        unlinked = panel.onChangeLinks({ remove: [sent(ORDERS)] });
      });

      act(() => canvasEdit?.onUndo());
      await act(async () => {
        land?.(linksAt(2));
        await unlinked;
      });
      await waitFor(() => expect(canvasEdit?.canRedo).toBe(true));

      expect(patches()).toEqual([
        { remove: [sent(ORDERS)] },
        { add: [sent(ORDERS)] },
      ]);
      expect(canvasXml()).toBe(added);

      act(() => canvasEdit?.onUndo());

      expect(canvasXml()).toBe(XML);

      act(() => canvasEdit?.onRedo());

      expect(canvasXml()).toBe(added);

      act(() => canvasEdit?.onRedo());
      await waitFor(() => expect(canvasEdit?.canRedo).toBe(false));

      expect(patches()[2]).toEqual({ remove: [sent(ORDERS)] });
    });

    it('puts an edit made while an import meets a newer draft on top of the import', async () => {
      let refuse: (reason: unknown) => void = jest.fn();
      (putBusinessProcessDraft as jest.Mock).mockReturnValueOnce(
        new Promise((_, reject) => (refuse = reject))
      );
      const actions: {
        replace?: (
          next: string,
          links: ElementLink[]
        ) => Promise<ReplaceOutcome>;
      } = {};
      renderDesigner({
        links: linksAt(0),
        renderActions: ({ replaceXml }) => {
          actions.replace = replaceXml;

          return null;
        },
      });
      await screen.findByTestId('canvas-xml');
      let importing: Promise<ReplaceOutcome> | undefined;

      act(() => {
        importing = actions.replace?.(IMPORTED_XML, []);
      });
      act(() => canvasEdit?.onAdd('task', { x: 300, y: 100 }));
      await act(async () => {
        refuse({ response: { status: 412 } });
        await importing;
      });

      expect(canvasXml()).toContain('<bpmn:task id="Task_9" name="Imported"');
      expect(canvasXml()).toMatch(ADDED_TASK);
    });

    it('shows an import someone else saved over first, unsaved, with the conflict dialog, and sends no links', async () => {
      (putBusinessProcessDraft as jest.Mock).mockRejectedValue({
        response: { status: 428 },
      });
      const actions: {
        replace?: (
          next: string,
          links: ElementLink[]
        ) => Promise<ReplaceOutcome>;
      } = {};
      const { unmount } = renderDesigner({
        initialDraft: undefined,
        isAutosaveHeld: true,
        links: linksAt(0),
        renderActions: ({ replaceXml }) => {
          actions.replace = replaceXml;

          return null;
        },
      });
      await screen.findByTestId('canvas-xml');
      let outcome: ReplaceOutcome | undefined;

      await act(async () => {
        outcome = await actions.replace?.(IMPORTED_XML, [sent(CUSTOMERS)]);
      });

      expect(outcome).toEqual({
        isSaved: false,
        isConflicted: true,
        refused: [],
      });
      expect(
        await screen.findByTestId('business-process-conflict-dialog')
      ).toHaveTextContent('message.business-process-saved-by-someone-else');
      expect(canvasXml()).toBe(IMPORTED_XML);

      fireEvent.click(screen.getByTestId('business-process-download-mine'));
      unmount();
      await act(async () => jest.advanceTimersByTime(3000));

      expect(downloadFile).toHaveBeenCalledWith(
        IMPORTED_XML,
        'orders-flow.bpmn',
        expect.any(String)
      );
      expect(putBusinessProcessDraft).toHaveBeenCalledTimes(1);
      expect(patchBusinessProcessLinks).not.toHaveBeenCalled();
    });

    it('publishes with the revision of the last link change before the owner re-renders', async () => {
      (patchBusinessProcessLinks as jest.Mock).mockResolvedValue(
        linksAt(6, [ORDERS])
      );
      (publishBusinessProcess as jest.Mock).mockResolvedValue(businessProcess);
      renderDesigner({ links: linksAt(5) });
      await screen.findByTestId('canvas-xml');
      await act(() => panel.onChangeLinks({ add: [sent(ORDERS)] }));

      fireEvent.click(screen.getByTestId('business-process-publish'));
      await waitFor(() => expect(publishBusinessProcess).toHaveBeenCalled());

      expect((publishBusinessProcess as jest.Mock).mock.calls[0][2]).toBe(6);
    });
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
        'label.bpmn-error-count · label.bpmn-warning-count'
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

    it.each([
      ['en-US', 1, 'Fix 1 error before publishing'],
      ['en-US', 2, 'Fix 2 errors before publishing'],
      ['ru-RU', 1, 'Исправьте 1 ошибку перед публикацией.'],
      ['ru-RU', 2, 'Исправьте 2 ошибки перед публикацией.'],
      ['ru-RU', 5, 'Исправьте 5 ошибок перед публикацией.'],
    ] as const)(
      'opens the issue list and says in %s how many of %i errors to fix instead of publishing',
      async (language, errorCount, message) => {
        await mockCatalogTranslation(language);
        renderDesigner({
          initialDraft: saved('abc', [
            ...Array.from({ length: errorCount }, () => error),
            warning,
          ]),
        });
        await screen.findByTestId('canvas-xml');

        fireEvent.click(screen.getByTestId('business-process-publish'));

        await screen.findByTestId('process-issue-list');

        expect(showWarningToast).toHaveBeenCalledWith(message);
        expect(publishBusinessProcess).not.toHaveBeenCalled();

        restoreKeyTranslation();
      }
    );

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

    it('names the process and its version when it reports the publish', async () => {
      await mockCatalogTranslation('en-US');
      (publishBusinessProcess as jest.Mock).mockResolvedValue({
        ...businessProcess,
        document: { revision: 2 },
        publicationStatus: PublicationStatus.Published,
      });
      renderDesigner({ initialDraft: saved('abc', [warning]) });
      await screen.findByTestId('canvas-xml');

      fireEvent.click(screen.getByTestId('business-process-publish'));

      await waitFor(() =>
        expect(showSuccessToast).toHaveBeenCalledWith(
          'Published “Orders flow” as v2'
        )
      );
      restoreKeyTranslation();
    });

    it('publishes with the links revision of the links it shows, the newest after a link change', async () => {
      (publishBusinessProcess as jest.Mock).mockResolvedValue(businessProcess);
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
            onLinksStored={onLinksStored}
            onPublished={onPublished}
            onReload={onReload}
            onReloadLinks={onReloadLinks}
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

    it('saves an edit made while a publish is in flight once the publish answered, naming the draft it returned', async () => {
      let finishPublish: (published: unknown) => void = jest.fn();
      (publishBusinessProcess as jest.Mock).mockReturnValue(
        new Promise((resolve) => (finishPublish = resolve))
      );
      renderDesigner();
      await screen.findByTestId('canvas-xml');

      fireEvent.click(screen.getByTestId('business-process-publish'));
      await waitFor(() => expect(publishBusinessProcess).toHaveBeenCalled());
      act(() => canvasEdit?.onAdd('task', { x: 300, y: 100 }));
      await act(async () => jest.advanceTimersByTime(3000));

      expect(putBusinessProcessDraft).not.toHaveBeenCalled();

      await act(async () =>
        finishPublish({
          ...businessProcess,
          draft: saved('published').draft,
          publicationStatus: PublicationStatus.Published,
        })
      );
      await waitFor(() =>
        expect(putBusinessProcessDraft).toHaveBeenCalledTimes(1)
      );

      expect((putBusinessProcessDraft as jest.Mock).mock.calls[0][2]).toBe(
        'published'
      );
    });

    it('saves nothing more once a publish was refused for a newer draft, not even a rename the entity would take', async () => {
      (publishBusinessProcess as jest.Mock).mockRejectedValue({
        response: { status: 412 },
      });
      (getBusinessProcessDraft as jest.Mock).mockResolvedValue(saved('theirs'));
      renderDesigner();
      await screen.findByTestId('canvas-xml');
      fireEvent.click(screen.getByTestId('business-process-publish'));
      await screen.findByTestId('business-process-conflict-dialog');
      fireEvent.keyDown(
        screen.getByTestId('business-process-conflict-dialog'),
        { key: 'Escape' }
      );
      await waitFor(() =>
        expect(
          screen.queryByTestId('business-process-conflict-dialog')
        ).toBeNull()
      );

      act(() => canvasEdit?.onAdd('task', { x: 300, y: 100 }));
      await act(async () => jest.advanceTimersByTime(3000));
      await act(() => panel.onUpdateMeta({ displayName: 'Order to cash' }));

      expect(
        await screen.findByTestId('business-process-conflict-dialog')
      ).toHaveTextContent('message.business-process-saved-by-someone-else');
      expect(putBusinessProcessDraft).not.toHaveBeenCalled();
      expect(onUpdateMeta).not.toHaveBeenCalled();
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
