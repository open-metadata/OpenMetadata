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
import { QueryClient } from '@tanstack/react-query';
import { OperationPermission } from '../../context/PermissionProvider/PermissionProvider.interface';
import { ResourceEntity } from '../../enums/permissions.enum';
import { ResourcePermission } from '../../generated/entity/policies/accessControl/resourcePermission';
import { queryClient } from '../../queryClient';
import { getOperationPermissions } from '../../utils/PermissionsUtils';
import { permissionQueryKeys } from './permissionQueryKeys';

type ListedEntity = { id?: string; fullyQualifiedName?: string };

/**
 * Reads a list response's `entityPermissions` (keyed by entity id, sent when
 * the request asks for `includePermissions=true`) as each listed entity's
 * permissions keyed by FQN. Each one is also published under the key the
 * per-entity fetch writes, so a drawer or detail page opened from the list
 * reads it instead of asking again. `client` is the app's query client unless
 * the caller reads through another one (`useQueryClient()`).
 */
export const cacheInlinePermissions = (
  resource: ResourceEntity,
  entities: Array<ListedEntity | undefined>,
  entityPermissions?: Record<string, ResourcePermission>,
  client: QueryClient = queryClient
): Record<string, OperationPermission> =>
  entities.reduce<Record<string, OperationPermission>>((byFqn, entity) => {
    const permission = entity?.id ? entityPermissions?.[entity.id] : undefined;
    if (permission && entity?.fullyQualifiedName) {
      const operations = getOperationPermissions(permission);
      client.setQueryData(
        permissionQueryKeys.entity(resource, entity.fullyQualifiedName),
        operations
      );
      byFqn[entity.fullyQualifiedName] = operations;
    }

    return byFqn;
  }, {});
