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
import { patchBusinessProcessLinks } from '../../../../rest/businessProcessAPI';
import { getEntityByFqnUtil } from '../../../../utils/EntityByFqnUtils';
import { ImportedProcess } from './bpmnImport.utils';
import BusinessProcessImportAction from './BusinessProcessImportAction';

const mockImported = {
  xml: '<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"><process id="Process_x" name="x"/></definitions>',
  assets: [
    {
      elementId: 'Task_1',
      type: 'table',
      fullyQualifiedName: 'svc.db.schema.orders',
    },
  ],
  summary: {},
} as unknown as ImportedProcess;

jest.mock('../../../../rest/businessProcessAPI', () => ({
  patchBusinessProcessLinks: jest.fn(),
}));
jest.mock('../../../../utils/EntityByFqnUtils', () => ({
  getEntityByFqnUtil: jest.fn(),
}));
jest.mock('./BusinessProcessImportDialog', () => ({
  __esModule: true,
  default: ({
    onImport,
  }: {
    onImport: (imported: unknown) => Promise<unknown>;
  }) => (
    <button
      data-testid="confirm-import"
      onClick={() => void onImport(mockImported)}>
      import
    </button>
  ),
}));

describe('BusinessProcessImportAction', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    (getEntityByFqnUtil as jest.Mock).mockResolvedValue({ id: 'table-1' });
    (patchBusinessProcessLinks as jest.Mock).mockResolvedValue({
      links: [],
      linksRevision: 3,
    });
  });

  it('sends the link PATCH only after the draft holds the imported diagram', async () => {
    let finishSave: (saved: boolean) => void = jest.fn();
    const replaceXml = jest.fn<Promise<boolean>, [string]>(
      () => new Promise<boolean>((resolve) => (finishSave = resolve))
    );
    const onLinked = jest.fn();
    render(
      <BusinessProcessImportAction
        isOpen
        businessProcessId="bp-1"
        displayName="Orders"
        processId="Process_orders"
        replaceXml={replaceXml}
        onLinked={onLinked}
        onOpenChange={jest.fn()}
      />
    );

    fireEvent.click(screen.getByTestId('confirm-import'));

    await waitFor(() => expect(replaceXml).toHaveBeenCalledTimes(1));

    expect(replaceXml.mock.calls[0][0]).toContain('id="Process_orders"');
    expect(patchBusinessProcessLinks).not.toHaveBeenCalled();

    await act(async () => finishSave(true));

    await waitFor(() =>
      expect(patchBusinessProcessLinks).toHaveBeenCalledWith('bp-1', {
        add: [
          {
            elementId: 'Task_1',
            entity: { id: 'table-1', type: 'table' },
          },
        ],
      })
    );
    await waitFor(() =>
      expect(onLinked).toHaveBeenCalledWith({ links: [], linksRevision: 3 })
    );
  });

  it('adds no links when the save of the imported diagram failed', async () => {
    const replaceXml = jest.fn().mockResolvedValue(false);
    render(
      <BusinessProcessImportAction
        isOpen
        businessProcessId="bp-1"
        displayName="Orders"
        processId="Process_orders"
        replaceXml={replaceXml}
        onLinked={jest.fn()}
        onOpenChange={jest.fn()}
      />
    );

    fireEvent.click(screen.getByTestId('confirm-import'));

    await waitFor(() => expect(replaceXml).toHaveBeenCalled());

    expect(patchBusinessProcessLinks).not.toHaveBeenCalled();
  });
});
