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

import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { getEntityByFqnUtil } from '../../../../utils/EntityByFqnUtils';
import { ImportedProcess } from './bpmnImport.utils';
import BusinessProcessImportAction from './BusinessProcessImportAction';
import { NOT_IMPORTED } from './BusinessProcessImportDialog';

const ORDERS = {
  elementId: 'Task_1',
  type: 'table',
  fullyQualifiedName: 'svc.db.schema.orders',
};
const GONE = {
  elementId: 'Task_2',
  type: 'table',
  fullyQualifiedName: 'svc.db.schema.gone',
};
const ORDERS_LINK = {
  elementId: 'Task_1',
  entity: { id: 'table-1', type: 'table' },
};
const mockImported = {
  xml: '<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"><process id="Process_x" name="x"/></definitions>',
  assets: [ORDERS, GONE],
  summary: {},
} as unknown as ImportedProcess;
const mockReports: unknown[] = [];

jest.mock('../../../../utils/EntityByFqnUtils', () => ({
  getEntityByFqnUtil: jest.fn(),
}));
jest.mock('./BusinessProcessImportDialog', () => ({
  ...jest.requireActual('./BusinessProcessImportDialog'),
  __esModule: true,
  default: ({
    onImport,
  }: {
    onImport: (imported: unknown) => Promise<unknown>;
  }) => (
    <button
      data-testid="confirm-import"
      onClick={() =>
        void onImport(mockImported).then((report) => mockReports.push(report))
      }>
      import
    </button>
  ),
}));

const importWith = async (replaceXml: jest.Mock): Promise<unknown> => {
  render(
    <BusinessProcessImportAction
      isOpen
      displayName="Orders"
      processId="Process_orders"
      replaceXml={replaceXml}
      onOpenChange={jest.fn()}
    />
  );
  fireEvent.click(screen.getByTestId('confirm-import'));
  await waitFor(() => expect(mockReports).toHaveLength(1));

  return mockReports[0];
};

describe('BusinessProcessImportAction', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockReports.length = 0;
    (getEntityByFqnUtil as jest.Mock).mockImplementation(
      async (_type, fqn: string) =>
        fqn === ORDERS.fullyQualifiedName ? { id: 'table-1' } : undefined
    );
  });

  it('hands the designer the diagram under this process and the links of the assets it found', async () => {
    const replaceXml = jest
      .fn()
      .mockResolvedValue({ isSaved: true, refused: [] });

    const report = await importWith(replaceXml);

    expect(replaceXml).toHaveBeenCalledTimes(1);
    expect(replaceXml.mock.calls[0][0]).toContain('id="Process_orders"');
    expect(replaceXml.mock.calls[0][1]).toEqual([ORDERS_LINK]);
    expect(report).toEqual({ unresolved: [GONE], refused: [] });
  });

  it('reports the assets whose links the server refused', async () => {
    const replaceXml = jest
      .fn()
      .mockResolvedValue({ isSaved: true, refused: [ORDERS_LINK] });

    expect(await importWith(replaceXml)).toEqual({
      unresolved: [GONE],
      refused: [ORDERS],
    });
  });

  it('tells the dialog the import did not happen when the draft did not take the imported diagram', async () => {
    const replaceXml = jest
      .fn()
      .mockResolvedValue({ isSaved: false, refused: [] });

    expect(await importWith(replaceXml)).toBe(NOT_IMPORTED);
  });
});
