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
import { act } from 'react';
import { ResourceEntity } from '../../../enums/permissions.enum';
import {
  Access,
  ResourcePermission,
} from '../../../generated/entity/policies/accessControl/resourcePermission';
import { Operation } from '../../../generated/entity/policies/policy';
import { TestDefinition } from '../../../generated/tests/testDefinition';
import { permissionQueryKeys } from '../../../hooks/useEntityPermissions/permissionQueryKeys';
import { queryClient } from '../../../queryClient';
import { DEFAULT_ENTITY_PERMISSION } from '../../../utils/PermissionsUtils';
import { useTestDefinitionRowPermissions } from './useTestDefinitionRowPermissions';

const DEF_A = {
  id: 'id-a',
  name: 'defA',
  fullyQualifiedName: 'fqn.defA',
} as TestDefinition;
const DEF_B = {
  id: 'id-b',
  name: 'defB',
  fullyQualifiedName: 'fqn.defB',
} as TestDefinition;

// What the listing returns in `entityPermissions` with includePermissions=true.
const LISTED_PERMISSIONS: Record<string, ResourcePermission> = {
  'id-a': {
    resource: 'testDefinition',
    permissions: [
      { operation: Operation.EditAll, access: Access.Allow },
      { operation: Operation.Delete, access: Access.Deny },
    ],
  },
};

// The provider mock reads `mockPermissions` at call time so a test can supply a
// grant/deny permission set before rendering and assert how the resource-level
// create/view flags are derived.
let mockPermissions: Record<string, Record<string, boolean>> = {
  testDefinition: { Create: true, ViewBasic: true, ViewAll: true },
};

jest.mock('../../../context/PermissionProvider/PermissionProvider', () => ({
  usePermissionProvider: jest.fn().mockImplementation(() => ({
    permissions: mockPermissions,
  })),
}));

const renderPermissions = () =>
  renderHook(() => useTestDefinitionRowPermissions());

describe('useTestDefinitionRowPermissions', () => {
  beforeEach(() => {
    mockPermissions = {
      testDefinition: { Create: true, ViewBasic: true, ViewAll: true },
    };
    queryClient.clear();
  });

  it('should start with an empty permission map and loading until rows are handed over', () => {
    const { result } = renderPermissions();

    expect(result.current.testDefinitionPermissions).toEqual({});
    expect(result.current.permissionLoading).toBe(true);
  });

  describe('resource level permissions', () => {
    it('should derive create and view permissions as true from a granting permission set', () => {
      const { result } = renderPermissions();

      expect(result.current.createPermission).toBe(true);
      expect(result.current.viewPermission).toBe(true);
    });

    it('should derive create false and view false from a denying permission set', () => {
      mockPermissions = {
        testDefinition: { Create: false, ViewBasic: false, ViewAll: false },
      };

      const { result } = renderPermissions();

      expect(result.current.createPermission).toBe(false);
      expect(result.current.viewPermission).toBe(false);
    });

    it('should derive view permission true when only ViewAll is granted', () => {
      mockPermissions = {
        testDefinition: { Create: false, ViewBasic: false, ViewAll: true },
      };

      const { result } = renderPermissions();

      expect(result.current.viewPermission).toBe(true);
    });
  });

  describe('fetchTestDefinitionPermissions', () => {
    it("should key each row's listed permissions by definition name", () => {
      const { result } = renderPermissions();

      act(() =>
        result.current.fetchTestDefinitionPermissions(
          [DEF_A, DEF_B],
          LISTED_PERMISSIONS
        )
      );

      expect(result.current.permissionLoading).toBe(false);
      expect(result.current.testDefinitionPermissions).toEqual({
        defA: { EditAll: true, Delete: false },
        defB: DEFAULT_ENTITY_PERMISSION,
      });
    });

    it('should publish each listed permission under the per-entity cache key', () => {
      const { result } = renderPermissions();

      act(() =>
        result.current.fetchTestDefinitionPermissions(
          [DEF_A],
          LISTED_PERMISSIONS
        )
      );

      expect(
        queryClient.getQueryData(
          permissionQueryKeys.entity(ResourceEntity.TEST_DEFINITION, 'fqn.defA')
        )
      ).toEqual({ EditAll: true, Delete: false });
    });

    it('should give every row the default permission when the listing returned none', () => {
      const { result } = renderPermissions();

      act(() => result.current.fetchTestDefinitionPermissions([DEF_A]));

      expect(result.current.testDefinitionPermissions).toEqual({
        defA: DEFAULT_ENTITY_PERMISSION,
      });
    });

    it('should stop loading for an empty page', () => {
      const { result } = renderPermissions();

      act(() => result.current.fetchTestDefinitionPermissions([]));

      expect(result.current.permissionLoading).toBe(false);
      expect(result.current.testDefinitionPermissions).toEqual({});
    });
  });
});
