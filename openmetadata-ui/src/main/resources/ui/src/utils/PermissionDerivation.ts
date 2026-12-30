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

import { OperationPermission } from '../context/PermissionProvider/PermissionProvider.interface';
import { Operation } from '../generated/entity/policies/policy';
import {
  DEFAULT_ENTITY_PERMISSION,
  getPrioritizedEditPermission,
  getPrioritizedViewPermission,
} from './PermissionsUtils';

export interface DerivedPermissionFlags {
  /** ViewBasic || ViewAll */
  hasViewAccess: boolean;
  canEditAll: boolean;
  canEditTags: boolean;
  canEditGlossaryTerms: boolean;
  canEditDescription: boolean;
  canEditDisplayName: boolean;
  canEditCustomFields: boolean;
  /** Declare a property definition on the glossary or term being viewed. */
  canCreateProperty: boolean;
  canEditProperty: boolean;
  canDeleteProperty: boolean;
  /** Set the values of the properties the viewed term has. */
  canEditPropertyValues: boolean;
  canEditOwners: boolean;
  canEditDomains: boolean;
  canEditTier: boolean;
  canEditLineage: boolean;
  canEditStatus: boolean;
  canEditSampleData: boolean;
  canCreate: boolean;
  canDelete: boolean;
  /** Comment on the text and reply to comments. */
  canComment: boolean;
  /** Suggest changes to the text, for others to accept. */
  canSuggest: boolean;
  canViewAll: boolean;
  canViewBasic: boolean;
  canViewSampleData: boolean;
  canViewQueries: boolean;
  canViewDataProfile: boolean;
  canViewTests: boolean;
  canViewUsage: boolean;
  canViewCustomFields: boolean;
  /**
   * Escape hatch for operations without a named flag. Applies the same
   * prioritization (field → EditAll / ViewAll) and deleted gating as the
   * named flags, so call sites never reimplement policy.
   */
  can: (operation: Operation) => boolean;
}

// EditAll implies the four property operations, though two of them do not start with "Edit".
const PROPERTY_OPERATIONS = new Set<Operation>([
  Operation.CreateProperty,
  Operation.DeleteProperty,
]);

const COLLABORATE_OPERATIONS = new Set<Operation>([
  Operation.CollaborateAll,
  Operation.Comment,
  Operation.Suggest,
]);

const isEditOperation = (operation: Operation): boolean =>
  operation.startsWith('Edit') || PROPERTY_OPERATIONS.has(operation);

const isViewOperation = (operation: Operation): boolean =>
  operation.startsWith('View');

/**
 * Single derivation point turning raw OperationPermission into named intent
 * flags. Edit flags are gated by `deleted` (a soft-deleted entity is
 * read-only); view and delete flags are not (delete surfaces restore/purge).
 */
export const getDerivedPermissionFlags = (
  permissions: OperationPermission = DEFAULT_ENTITY_PERMISSION,
  deleted = false
): DerivedPermissionFlags => {
  // Boolean() is load-bearing: getPrioritizedEditPermission returns
  // permissions[EditAll], which is `undefined` at runtime when neither key
  // exists — the flag type promises boolean, so coerce here, once.
  const edit = (operation: Operation) =>
    Boolean(getPrioritizedEditPermission(permissions, operation)) && !deleted;
  const view = (operation: Operation) =>
    Boolean(getPrioritizedViewPermission(permissions, operation));
  // As for the others: what is said about the operation itself wins over its group.
  const collaborate = (operation: Operation) =>
    Boolean(permissions[operation] ?? permissions[Operation.CollaborateAll]) &&
    !deleted;

  return {
    hasViewAccess: Boolean(
      permissions[Operation.ViewBasic] || permissions[Operation.ViewAll]
    ),
    canEditAll: Boolean(permissions[Operation.EditAll]) && !deleted,
    canEditTags: edit(Operation.EditTags),
    canEditGlossaryTerms: edit(Operation.EditGlossaryTerms),
    canEditDescription: edit(Operation.EditDescription),
    canEditDisplayName: edit(Operation.EditDisplayName),
    canEditCustomFields: edit(Operation.EditCustomFields),
    canCreateProperty: edit(Operation.CreateProperty),
    canEditProperty: edit(Operation.EditProperty),
    canDeleteProperty: edit(Operation.DeleteProperty),
    canEditPropertyValues: edit(Operation.EditPropertyValues),
    canEditOwners: edit(Operation.EditOwners),
    canEditDomains: edit(Operation.EditDomains),
    canEditTier: edit(Operation.EditTier),
    canEditLineage: edit(Operation.EditLineage),
    canEditStatus: edit(Operation.EditStatus),
    canEditSampleData: edit(Operation.EditSampleData),
    canCreate: Boolean(permissions[Operation.Create]),
    canDelete: Boolean(permissions[Operation.Delete]),
    canComment: collaborate(Operation.Comment),
    canSuggest: collaborate(Operation.Suggest),
    canViewAll: Boolean(permissions[Operation.ViewAll]),
    // Prioritized (not raw): falls back to ViewAll when the ViewBasic key is
    // absent from the permissions payload (see getPrioritizedViewPermission).
    // The page-access gate this flag drives previously ran on
    // getPrioritizedViewPermission(perms, Operation.ViewBasic) — a raw read
    // here would regress a real case (ViewBasic key absent, ViewAll true)
    // from "page renders" to "permission ErrorPlaceHolder".
    canViewBasic: view(Operation.ViewBasic),
    canViewSampleData: view(Operation.ViewSampleData),
    canViewQueries: view(Operation.ViewQueries),
    canViewDataProfile: view(Operation.ViewDataProfile),
    canViewTests: view(Operation.ViewTests),
    canViewUsage: view(Operation.ViewUsage),
    canViewCustomFields: view(Operation.ViewCustomFields),
    can: (operation: Operation) => {
      if (isEditOperation(operation)) {
        return edit(operation);
      }
      if (isViewOperation(operation)) {
        return view(operation);
      }
      if (COLLABORATE_OPERATIONS.has(operation)) {
        return collaborate(operation);
      }

      return Boolean(permissions[operation]);
    },
  };
};
