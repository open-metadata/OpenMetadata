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
import { useCallback, useMemo, useState } from 'react';
import { usePermissionProvider } from '../../../context/PermissionProvider/PermissionProvider';
import { OperationPermission } from '../../../context/PermissionProvider/PermissionProvider.interface';
import { ResourceEntity } from '../../../enums/permissions.enum';
import { ResourcePermission } from '../../../generated/entity/policies/accessControl/resourcePermission';
import { Operation } from '../../../generated/entity/policies/policy';
import { TestDefinition } from '../../../generated/tests/testDefinition';
import { cacheInlinePermissions } from '../../../hooks/useEntityPermissions/cacheInlinePermissions.utils';
import {
  checkPermission,
  DEFAULT_ENTITY_PERMISSION,
} from '../../../utils/PermissionsUtils';

/**
 * Owns the PERMISSION concern: the resource-level create/view permissions
 * (a direct {@link checkPermission} read off the provider's cached
 * `permissions` object) and the per-row permission map keyed by definition
 * name. The row permissions come back with the rows (`includePermissions=true`
 * on the listing) and are handed over through
 * {@link fetchTestDefinitionPermissions}, so a page costs no permission
 * request. A row with no entry gets {@link DEFAULT_ENTITY_PERMISSION}.
 */
export const useTestDefinitionRowPermissions = () => {
  const { permissions } = usePermissionProvider();

  const [testDefinitionPermissions, setTestDefinitionPermissions] = useState<
    Record<string, OperationPermission>
  >({});
  const [hasFetched, setHasFetched] = useState(false);

  const createPermission = useMemo(
    () =>
      checkPermission(
        Operation.Create,
        ResourceEntity.TEST_DEFINITION,
        permissions
      ),
    [permissions]
  );

  const viewPermission = useMemo(
    () =>
      checkPermission(
        Operation.ViewBasic,
        ResourceEntity.TEST_DEFINITION,
        permissions
      ) ||
      checkPermission(
        Operation.ViewAll,
        ResourceEntity.TEST_DEFINITION,
        permissions
      ),
    [permissions]
  );

  const fetchTestDefinitionPermissions = useCallback(
    (
      definitions: TestDefinition[],
      entityPermissions?: Record<string, ResourcePermission>
    ) => {
      const permissionsByFqn = cacheInlinePermissions(
        ResourceEntity.TEST_DEFINITION,
        definitions,
        entityPermissions
      );
      setTestDefinitionPermissions(
        Object.fromEntries(
          definitions.map((definition) => [
            definition.name,
            permissionsByFqn[definition.fullyQualifiedName ?? ''] ??
              DEFAULT_ENTITY_PERMISSION,
          ])
        )
      );
      setHasFetched(true);
    },
    []
  );

  return {
    createPermission,
    viewPermission,
    testDefinitionPermissions,
    permissionLoading: !hasFetched,
    fetchTestDefinitionPermissions,
  };
};
