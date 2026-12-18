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
import { act, renderHook, waitFor } from '@testing-library/react';
import { ReactNode } from 'react';
import { ResourceEntity } from '../../enums/permissions.enum';
import { Access } from '../../generated/entity/policies/accessControl/resourcePermission';
import { Operation } from '../../generated/entity/policies/policy';
import {
  getEntityPermissionByFqn,
  getEntityPermissionsByFqns,
} from '../../rest/permissionAPI';
import { getOperationPermissions } from '../../utils/PermissionsUtils';
import {
  permissionQueryKeys,
  PERMISSION_STALE_TIME,
} from './permissionQueryKeys';
import {
  PERMISSIONS_BY_NAME_BATCH_SIZE,
  useBulkEntityPermissions,
} from './useBulkEntityPermissions';

jest.mock('../../rest/permissionAPI', () => ({
  getEntityPermissionByFqn: jest.fn(),
  getEntityPermissionsByFqns: jest.fn(),
}));

const mockBatch = getEntityPermissionsByFqns as jest.Mock;
const mockSingle = getEntityPermissionByFqn as jest.Mock;

const EDIT_ALL = {
  resource: 'testCase',
  permissions: [{ operation: Operation.EditAll, access: Access.Allow }],
};

const createClient = () =>
  new QueryClient({ defaultOptions: { queries: { retry: false } } });

const wrapperFor =
  (queryClient: QueryClient) =>
  ({ children }: { children: ReactNode }) =>
    <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>;

const renderBulk = (fqns: string[], queryClient = createClient()) =>
  renderHook(
    ({ names }) => useBulkEntityPermissions(ResourceEntity.TEST_CASE, names),
    { initialProps: { names: fqns }, wrapper: wrapperFor(queryClient) }
  );

const requestedNames = () =>
  mockBatch.mock.calls.flatMap(([, names]: [string, string[]]) => names);

describe('useBulkEntityPermissions', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockBatch.mockImplementation(async (_resource, names: string[]) => ({
      data: names.map((name) =>
        name === 'bad'
          ? { name, error: 'testCase instance for bad not found' }
          : { name, permission: EDIT_ALL }
      ),
    }));
  });

  it('asks for every row in one request and keys the flags by fqn', async () => {
    const { result } = renderBulk(['a', 'bad', 'c']);
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(mockBatch).toHaveBeenCalledTimes(1);
    expect(mockBatch).toHaveBeenCalledWith(
      ResourceEntity.TEST_CASE,
      ['a', 'bad', 'c'],
      expect.any(AbortSignal)
    );
    expect(mockSingle).not.toHaveBeenCalled();
    expect(result.current.flagsByFqn['a'].canEditAll).toBe(true);
    expect(result.current.flagsByFqn['c'].canEditAll).toBe(true);
    expect(result.current.flagsByFqn['bad'].canEditAll).toBe(false);
  });

  it('degrades every row to no-permission when the request fails', async () => {
    mockBatch.mockRejectedValue(new Error('500'));
    const { result } = renderBulk(['a', 'c']);
    await waitFor(() => expect(mockBatch).toHaveBeenCalled());
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(result.current.flagsByFqn['a'].canEditAll).toBe(false);
    expect(result.current.flagsByFqn['c'].canEditAll).toBe(false);
  });

  it('asks again on the next mount after a failed request', async () => {
    const queryClient = createClient();
    mockBatch.mockRejectedValueOnce(new Error('502'));
    const first = renderBulk(['a'], queryClient);
    await waitFor(() => expect(mockBatch).toHaveBeenCalledTimes(1));
    await waitFor(() => expect(first.result.current.isLoading).toBe(false));

    expect(first.result.current.flagsByFqn['a'].canEditAll).toBe(false);

    first.unmount();
    const again = renderBulk(['a'], queryClient);
    await waitFor(() =>
      expect(again.result.current.flagsByFqn['a'].canEditAll).toBe(true)
    );

    expect(mockBatch).toHaveBeenCalledTimes(2);
  });

  it('keeps the answers of the batches that succeeded when another fails', async () => {
    const fqns = Array.from(
      { length: PERMISSIONS_BY_NAME_BATCH_SIZE + 1 },
      (_, index) => `case_${index}`
    );
    mockBatch.mockImplementation(async (_resource, names: string[]) => {
      if (names.length === 1) {
        throw new Error('502');
      }

      return {
        data: names.map((name) => ({ name, permission: EDIT_ALL })),
      };
    });
    const { result } = renderBulk(fqns);
    await waitFor(() => expect(mockBatch).toHaveBeenCalledTimes(2));
    await waitFor(() =>
      expect(result.current.flagsByFqn['case_0'].canEditAll).toBe(true)
    );

    expect(result.current.isLoading).toBe(false);
  });

  it('asks again on the next mount for a row whose answer went stale', async () => {
    const queryClient = createClient();
    const first = renderBulk(['a'], queryClient);
    await waitFor(() => expect(first.result.current.isLoading).toBe(false));
    first.unmount();
    queryClient.setQueryData(
      permissionQueryKeys.entity(ResourceEntity.TEST_CASE, 'a'),
      getOperationPermissions(EDIT_ALL),
      { updatedAt: Date.now() - PERMISSION_STALE_TIME - 1 }
    );

    renderBulk(['a'], queryClient);

    await waitFor(() => expect(mockBatch).toHaveBeenCalledTimes(2));
  });

  it('writes nothing when the permission cache is removed while the request is in flight', async () => {
    const queryClient = createClient();
    let answer: () => void = () => undefined;
    mockBatch.mockImplementationOnce(
      (_resource, names: string[]) =>
        new Promise((resolve) => {
          answer = () =>
            resolve({
              data: names.map((name) => ({ name, permission: EDIT_ALL })),
            });
        })
    );
    const { unmount } = renderBulk(['a'], queryClient);
    await waitFor(() => expect(mockBatch).toHaveBeenCalledTimes(1));

    // Logout: the list goes away and the permission cache is removed.
    unmount();
    queryClient.removeQueries({ queryKey: permissionQueryKeys.all });
    answer();
    await act(async () => undefined);

    expect((mockBatch.mock.calls[0][2] as AbortSignal).aborted).toBe(true);

    expect(
      queryClient.getQueryData(
        permissionQueryKeys.entity(ResourceEntity.TEST_CASE, 'a')
      )
    ).toBeUndefined();
  });

  it('does not refetch when the fqns array identity changes but content is equal', async () => {
    const { result, rerender } = renderBulk(['a', 'c']);
    await waitFor(() => expect(result.current.isLoading).toBe(false));
    rerender({ names: ['c', 'a'] });
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(mockBatch).toHaveBeenCalledTimes(1);
  });

  it('empty fqns → empty maps, no fetch, not loading', () => {
    const { result } = renderBulk([]);

    expect(result.current.isLoading).toBe(false);
    expect(result.current.flagsByFqn).toEqual({});
    expect(mockBatch).not.toHaveBeenCalled();
  });

  it('asks only for the rows the cache holds no fresh answer for', async () => {
    const queryClient = createClient();
    queryClient.setQueryData(
      permissionQueryKeys.entity(ResourceEntity.TEST_CASE, 'a'),
      getOperationPermissions(EDIT_ALL)
    );
    const { result } = renderBulk(['a', 'c'], queryClient);
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(requestedNames()).toEqual(['c']);
    expect(result.current.flagsByFqn['a'].canEditAll).toBe(true);
  });

  it('makes no request when every row is already cached', async () => {
    const queryClient = createClient();
    ['a', 'c'].forEach((fqn) =>
      queryClient.setQueryData(
        permissionQueryKeys.entity(ResourceEntity.TEST_CASE, fqn),
        getOperationPermissions(EDIT_ALL)
      )
    );
    const { result } = renderBulk(['a', 'c'], queryClient);

    expect(result.current.isLoading).toBe(false);
    expect(result.current.flagsByFqn['c'].canEditAll).toBe(true);

    await waitFor(() =>
      expect(
        queryClient.getQueryState(
          permissionQueryKeys.bulk(ResourceEntity.TEST_CASE, ['a', 'c'])
        )?.status
      ).toBe('success')
    );

    expect(mockBatch).not.toHaveBeenCalled();
  });

  it('seeds the single-entity cache useEntityPermissions reads', async () => {
    const queryClient = createClient();
    const { result } = renderBulk(['a'], queryClient);
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(
      queryClient.getQueryData(
        permissionQueryKeys.entity(ResourceEntity.TEST_CASE, 'a')
      )
    ).toEqual(getOperationPermissions(EDIT_ALL));

    const again = renderBulk(['a'], queryClient);
    await waitFor(() => expect(again.result.current.isLoading).toBe(false));

    expect(mockBatch).toHaveBeenCalledTimes(1);
  });

  it('splits more rows than the server takes at once into several requests', async () => {
    const fqns = Array.from(
      { length: PERMISSIONS_BY_NAME_BATCH_SIZE + 1 },
      (_, index) => `case_${index}`
    );
    const { result } = renderBulk(fqns);
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(mockBatch).toHaveBeenCalledTimes(2);
    expect(requestedNames()).toHaveLength(fqns.length);
    expect(result.current.flagsByFqn['case_100'].canEditAll).toBe(true);
  });

  it('asks once for a row listed twice and skips empty fqns', async () => {
    const { result } = renderBulk(['a', '', 'a']);
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(requestedNames()).toEqual(['a']);
    expect(Object.keys(result.current.flagsByFqn)).toEqual(['a']);
  });
});
