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
import { DOCUMENT_LINKABLE_ASSET_TYPES } from '../../../constants/ContextCenter.constants';
import { OperationPermission } from '../../../context/PermissionProvider/PermissionProvider.interface';
import { EntityType } from '../../../enums/entity.enum';
import { getDerivedPermissionFlags } from '../../../utils/PermissionDerivation';
import { DEFAULT_ENTITY_PERMISSION } from '../../../utils/PermissionsUtils';

// Articles' usage endpoints drop domain and data-product references and documents' link endpoints
// refuse them, so linking there would silently no-op or fail.
const ENTITY_TYPES_WITHOUT_CONTEXT_LINKS = new Set<string>([
  EntityType.DOMAIN,
  EntityType.DATA_PRODUCT,
]);

/**
 * Linking edits the entity's list but writes to each linked article or document, which the server
 * authorizes as EditAll on that item — so both grants are required.
 */
export const canLinkContextToEntity = ({
  entityType,
  entityPermissions,
  contextPermissions = DEFAULT_ENTITY_PERMISSION,
  deleted,
}: {
  entityType: string;
  entityPermissions: OperationPermission;
  contextPermissions?: OperationPermission;
  deleted?: boolean;
}): boolean =>
  !ENTITY_TYPES_WITHOUT_CONTEXT_LINKS.has(entityType) &&
  getDerivedPermissionFlags(entityPermissions, deleted).canEditAll &&
  getDerivedPermissionFlags(contextPermissions).canEditAll;

/**
 * As {@link canLinkContextToEntity}, only on the data assets a document can be linked to (a glossary
 * page hosts this card too), and never over a document list that failed to load.
 */
export const canLinkDocumentsToEntity = ({
  hasLoadError,
  ...rest
}: Parameters<typeof canLinkContextToEntity>[0] & {
  hasLoadError: boolean;
}): boolean =>
  !hasLoadError &&
  DOCUMENT_LINKABLE_ASSET_TYPES.has(rest.entityType) &&
  canLinkContextToEntity(rest);

/** What to link and unlink to move from the listed items to the picked ones. */
export const getLinkChanges = (
  currentIds: string[],
  selectedIds: Set<string>
): { toLink: string[]; toUnlink: string[] } => {
  const current = new Set(currentIds);

  return {
    toLink: [...selectedIds].filter((id) => !current.has(id)),
    toUnlink: currentIds.filter((id) => !selectedIds.has(id)),
  };
};
