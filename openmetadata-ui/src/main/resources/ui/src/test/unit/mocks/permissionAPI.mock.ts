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

import { ResourceEntity } from '../../../enums/permissions.enum';
import { ResourcePermissionsByName } from '../../../generated/api/policies/resourcePermissionsByName';
import { ResourcePermission } from '../../../generated/entity/policies/accessControl/resourcePermission';

type PermissionByName = (
  resource: ResourceEntity,
  fqn: string
) => Promise<ResourcePermission> | ResourcePermission | undefined;

/**
 * A `getEntityPermissionsByFqns` mock that answers each name from a
 * per-name mock, so a test can keep describing permissions row by row. A
 * rejected row becomes an `error` entry, as the server reports it.
 */
export const mockPermissionsByFqnsFrom =
  (permissionByName: PermissionByName) =>
  async (
    resource: ResourceEntity,
    names: string[]
  ): Promise<ResourcePermissionsByName> => ({
    data: await Promise.all(
      names.map((name) =>
        Promise.resolve()
          .then(() => permissionByName(resource, name))
          .then(
            (permission) => ({ name, permission }),
            (error: unknown) => ({ name, error: String(error) })
          )
      )
    ),
  });
