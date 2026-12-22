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
import { renderHook } from '@testing-library/react';
import { OperationPermission } from '../../context/PermissionProvider/PermissionProvider.interface';
import { TestCaseResolutionStatus } from '../../generated/tests/testCaseResolutionStatus';
import { TestCaseIncidentStatusData } from '../../pages/IncidentManager/IncidentManager.interface';
import { DEFAULT_ENTITY_PERMISSION } from '../../utils/PermissionsUtils';
import { useIncidentRowPermissions } from './useIncidentRowPermissions';

const editable = { EditStatus: true } as unknown as OperationPermission;

const listWithFqns = (
  permissionsByFqn: Record<string, OperationPermission>,
  ...fqns: string[]
): TestCaseIncidentStatusData => ({
  data: fqns.map((fullyQualifiedName) => ({
    testCaseReference: fullyQualifiedName ? { fullyQualifiedName } : undefined,
  })) as unknown as TestCaseResolutionStatus[],
  isLoading: false,
  permissionsByFqn,
});

describe('useIncidentRowPermissions', () => {
  it('should tag each row with the permissions its test case was listed with', () => {
    const { result } = renderHook(() =>
      useIncidentRowPermissions({
        testCaseListData: listWithFqns({ fqn1: editable }, 'fqn1'),
      })
    );

    expect(result.current.testCasePermissions).toEqual([
      { ...editable, fullyQualifiedName: 'fqn1' },
    ]);
  });

  it('should give no edit rights to a row the listing returned no permission for', () => {
    const { result } = renderHook(() =>
      useIncidentRowPermissions({
        testCaseListData: listWithFqns({ fqn1: editable }, 'fqn1', 'gone', ''),
      })
    );

    expect(result.current.testCasePermissions.slice(1)).toEqual([
      { ...DEFAULT_ENTITY_PERMISSION, fullyQualifiedName: 'gone' },
      { ...DEFAULT_ENTITY_PERMISSION, fullyQualifiedName: '' },
    ]);
  });

  it('should load exactly as long as the rows do, since permissions come with them', () => {
    const { result, rerender } = renderHook(
      ({ data }) => useIncidentRowPermissions({ testCaseListData: data }),
      {
        initialProps: {
          data: { ...listWithFqns({}, 'fqn1'), isLoading: true },
        },
      }
    );

    expect(result.current.isPermissionLoading).toBe(true);

    rerender({ data: listWithFqns({ fqn1: editable }, 'fqn1') });

    expect(result.current.isPermissionLoading).toBe(false);
    expect(result.current.testCasePermissions[0].EditStatus).toBe(true);
  });
});
