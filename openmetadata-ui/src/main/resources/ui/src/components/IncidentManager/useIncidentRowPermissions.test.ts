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
import { createElement, ReactNode } from 'react';
import { ResourceEntity } from '../../enums/permissions.enum';
import { Access } from '../../generated/entity/policies/accessControl/resourcePermission';
import { Operation } from '../../generated/entity/policies/policy';
import { TestCaseResolutionStatus } from '../../generated/tests/testCaseResolutionStatus';
import { TestCaseIncidentStatusData } from '../../pages/IncidentManager/IncidentManager.interface';
import { getEntityPermissionsByFqns } from '../../rest/permissionAPI';
import { useIncidentRowPermissions } from './useIncidentRowPermissions';

jest.mock('../../rest/permissionAPI', () => ({
  getEntityPermissionByFqn: jest.fn(),
  getEntityPermissionsByFqns: jest.fn(),
}));

const mockBatch = getEntityPermissionsByFqns as jest.Mock;

const editStatus = (access: Access) => ({
  resource: 'testCase',
  permissions: [{ operation: Operation.EditStatus, access }],
});

const answerAll = (access: Access) => async (_r: string, names: string[]) => ({
  data: names.map((name) => ({ name, permission: editStatus(access) })),
});

const listWithFqns = (...fqns: string[]): TestCaseIncidentStatusData => ({
  data: fqns.map((fullyQualifiedName) => ({
    testCaseReference: fullyQualifiedName ? { fullyQualifiedName } : undefined,
  })) as unknown as TestCaseResolutionStatus[],
  isLoading: false,
});

const createQueryClientWrapper = () => {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });

  return ({ children }: { children: ReactNode }) =>
    createElement(QueryClientProvider, { client: queryClient }, children);
};

const renderRows = (testCaseListData: TestCaseIncidentStatusData) =>
  renderHook(
    ({ data }) => useIncidentRowPermissions({ testCaseListData: data }),
    {
      initialProps: { data: testCaseListData },
      wrapper: createQueryClientWrapper(),
    }
  );

describe('useIncidentRowPermissions', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockBatch.mockImplementation(answerAll(Access.Allow));
  });

  it('should not load or ask anything when there are no rows', () => {
    const { result } = renderRows(listWithFqns());

    expect(result.current.isPermissionLoading).toBe(false);
    expect(result.current.testCasePermissions).toEqual([]);
    expect(mockBatch).not.toHaveBeenCalled();
  });

  it('should ask for every row in one TEST_CASE request and tag each answer with its fqn', async () => {
    const { result } = renderRows(listWithFqns('fqn1', 'fqn2'));

    await waitFor(() => expect(result.current.isPermissionLoading).toBe(false));

    expect(mockBatch).toHaveBeenCalledTimes(1);
    expect(mockBatch).toHaveBeenCalledWith(
      ResourceEntity.TEST_CASE,
      ['fqn1', 'fqn2'],
      expect.any(AbortSignal)
    );
    expect(
      result.current.testCasePermissions.map(
        ({ fullyQualifiedName, EditStatus }) => ({
          fullyQualifiedName,
          EditStatus,
        })
      )
    ).toEqual([
      { fullyQualifiedName: 'fqn1', EditStatus: true },
      { fullyQualifiedName: 'fqn2', EditStatus: true },
    ]);
  });

  it('should leave a row whose permission could not be read without edit rights', async () => {
    mockBatch.mockImplementation(async (_r, names: string[]) => ({
      data: names.map((name) =>
        name === 'gone'
          ? { name, error: 'not found' }
          : { name, permission: editStatus(Access.Allow) }
      ),
    }));
    const { result } = renderRows(listWithFqns('fqn1', 'gone'));

    await waitFor(() => expect(result.current.isPermissionLoading).toBe(false));

    const byFqn = Object.fromEntries(
      result.current.testCasePermissions.map((permission) => [
        permission.fullyQualifiedName,
        Boolean(permission.EditStatus),
      ])
    );

    expect(byFqn).toEqual({ fqn1: true, gone: false });
  });

  it('should not ask for a row without a test-case reference', async () => {
    const { result } = renderRows(listWithFqns('fqn1', ''));

    await waitFor(() => expect(result.current.isPermissionLoading).toBe(false));

    expect(mockBatch).toHaveBeenCalledWith(
      ResourceEntity.TEST_CASE,
      ['fqn1'],
      expect.any(AbortSignal)
    );
  });

  it('should keep the latest rows permissions when an older batch resolves last', async () => {
    let resolveFirst: () => void = () => undefined;
    mockBatch
      .mockImplementationOnce(
        (_r, names: string[]) =>
          new Promise((resolve) => {
            resolveFirst = () =>
              resolve({
                data: names.map((name) => ({
                  name,
                  permission: editStatus(Access.Allow),
                })),
              });
          })
      )
      .mockImplementationOnce(answerAll(Access.Deny));
    const { result, rerender } = renderRows(listWithFqns('old'));

    expect(result.current.isPermissionLoading).toBe(true);

    rerender({ data: listWithFqns('new') });
    await waitFor(() => expect(result.current.isPermissionLoading).toBe(false));
    await act(async () => resolveFirst());

    expect(result.current.testCasePermissions).toHaveLength(1);
    expect(result.current.testCasePermissions[0]).toMatchObject({
      fullyQualifiedName: 'new',
    });
    expect(Boolean(result.current.testCasePermissions[0].EditStatus)).toBe(
      false
    );
  });
});
