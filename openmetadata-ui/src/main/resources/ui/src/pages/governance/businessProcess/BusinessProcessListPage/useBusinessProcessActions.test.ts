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
import { act, renderHook } from '@testing-library/react';
import { ImportedProcess } from '../../../../components/governance/businessProcess/BusinessProcessExchange/bpmnImport.utils';
import { importAsNewDraft } from '../../../../components/governance/businessProcess/BusinessProcessExchange/businessProcessCreate.utils';
import { useBusinessProcessActions } from './useBusinessProcessActions';

const mockNavigate = jest.fn();

jest.mock('react-router-dom', () => ({
  useNavigate: () => mockNavigate,
}));

jest.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}));

jest.mock('../../../../hooks/useApplicationStore', () => ({
  useApplicationStore: () => ({ currentUser: { id: 'user-1' } }),
}));

jest.mock(
  '../../../../components/governance/businessProcess/BusinessProcessExchange/businessProcessCreate.utils',
  () => ({
    createBusinessProcessDraft: jest.fn(),
    duplicateBusinessProcess: jest.fn(),
    hasImportIssues: jest.requireActual(
      '../../../../components/governance/businessProcess/BusinessProcessExchange/businessProcessCreate.utils'
    ).hasImportIssues,
    importAsNewDraft: jest.fn(),
    newBusinessProcessXml: jest.fn(),
  })
);

describe('useBusinessProcessActions', () => {
  it('opens the imported process when the dialog finishes in the same turn the import resolves', async () => {
    (importAsNewDraft as jest.Mock).mockResolvedValue({
      businessProcess: { name: 'order_flow', fullyQualifiedName: 'order_flow' },
      unresolved: [],
      refused: [],
    });
    const { result } = renderHook(() =>
      useBusinessProcessActions(() => Promise.resolve())
    );
    const { importFile, finishImport } = result.current;

    await act(async () => {
      await importFile({} as ImportedProcess);
      finishImport();
    });

    expect(mockNavigate).toHaveBeenCalledWith(
      '/businessProcess/order_flow/edit'
    );
  });

  it('hands the dialog an owner the imported draft could not get', async () => {
    (importAsNewDraft as jest.Mock).mockResolvedValue({
      businessProcess: { name: 'order_flow', fullyQualifiedName: 'order_flow' },
      unresolved: [],
      refused: [],
      unresolvedOwner: 'sales',
    });
    const { result } = renderHook(() =>
      useBusinessProcessActions(() => Promise.resolve())
    );

    await expect(
      result.current.importFile({} as ImportedProcess)
    ).resolves.toEqual({
      unresolved: [],
      refused: [],
      unresolvedOwner: 'sales',
    });
  });
});
