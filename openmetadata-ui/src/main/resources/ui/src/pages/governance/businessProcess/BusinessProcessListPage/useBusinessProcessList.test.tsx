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
import { act, renderHook } from '@testing-library/react';
import { ReactNode } from 'react';
import { useDraftAutosave } from '../../../../components/governance/businessProcess/ProcessDesigner/useDraftAutosave';
import { PublicationStatus } from '../../../../generated/api/data/businessProcessDraft';
import { putBusinessProcessDraft } from '../../../../rest/businessProcessAPI';
import { searchQuery } from '../../../../rest/searchAPI';
import { runQueryNotificationsSynchronously } from '../../../../test/unit/test-utils';
import { BusinessProcessTab } from './BusinessProcessListPage.utils';
import { useBusinessProcessList } from './useBusinessProcessList';

jest.mock('../../../../rest/searchAPI', () => ({ searchQuery: jest.fn() }));
jest.mock('../../../../rest/businessProcessAPI', () => ({
  putBusinessProcessDraft: jest.fn(),
  putBusinessProcessDraftOnExit: jest.fn(),
}));
jest.mock('../../../../utils/SwTokenStorageUtils', () => ({
  getOidcToken: jest.fn().mockResolvedValue('tok'),
}));

runQueryNotificationsSynchronously();

const savedDraft = {
  draft: { sha256: 'sha-1', savedAt: 1, savedBy: 'ann', sizeBytes: 1 },
  issues: [],
  publicationStatus: PublicationStatus.Draft,
};

describe('useBusinessProcessList', () => {
  it('reads the rows after the save made on leaving the designer, so the edited process is listed first', async () => {
    let index = ['orders', 'invoices'];
    let finishSave = () => undefined;
    (putBusinessProcessDraft as jest.Mock).mockImplementation(
      () =>
        new Promise((resolve) => {
          finishSave = () => {
            index = ['invoices', 'orders'];
            resolve(savedDraft);
          };
        })
    );
    (searchQuery as jest.Mock).mockImplementation(async () => ({
      hits: {
        total: { value: index.length },
        hits: index.map((name) => ({ _source: { name } })),
      },
    }));
    const designer = renderHook(
      ({ xml }: { xml: string }) =>
        useDraftAutosave({
          id: 'invoices',
          xml,
          initialXml: '<a/>',
          enabled: true,
          onConflict: jest.fn(),
        }),
      { initialProps: { xml: '<a/>' } }
    );
    designer.rerender({ xml: '<a>1</a>' });
    designer.unmount();

    const client = new QueryClient({
      defaultOptions: { queries: { retry: false } },
    });
    const { result } = renderHook(
      () =>
        useBusinessProcessList({
          tab: BusinessProcessTab.ALL,
          text: '',
          page: 1,
          pageSize: 15,
        }),
      {
        wrapper: ({ children }: { children: ReactNode }) => (
          <QueryClientProvider client={client}>{children}</QueryClientProvider>
        ),
      }
    );
    await act(async () => undefined);
    await act(async () => finishSave());

    expect(result.current.rows.map(({ name }) => name)).toEqual([
      'invoices',
      'orders',
    ]);
  });
});
