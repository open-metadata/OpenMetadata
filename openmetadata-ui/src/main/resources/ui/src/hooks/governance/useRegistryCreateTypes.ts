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
import { REGISTRY_RESOURCES } from '../../constants/aiRegistryPermissions.constants';
import { usePermissionProvider } from '../../context/PermissionProvider/PermissionProvider';
import { Operation } from '../../generated/entity/policies/policy';
import { RegistryAssetType } from '../../rest/aiRegistryAPI';
import { checkPermission } from '../../utils/PermissionsUtils';

export const useRegistryCreateTypes = (): RegistryAssetType[] => {
  const { permissions } = usePermissionProvider();

  return (Object.keys(REGISTRY_RESOURCES) as RegistryAssetType[]).filter(
    (type) =>
      checkPermission(Operation.Create, REGISTRY_RESOURCES[type], permissions)
  );
};
