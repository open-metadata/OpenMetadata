/*
 *  Copyright 2024 Collate.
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
import { EntityType } from '../../../../enums/entity.enum';
import { EntityName } from '../../../Modals/EntityNameModal/EntityNameModal.interface';
import { DeleteOption } from '../../DeleteWidget/DeleteWidget.interface';
import type { toManageMenuItems } from './ManageMenu';

export interface ManageButtonProps {
  allowSoftDelete?: boolean;
  afterDeleteAction?: (isSoftDelete?: boolean, version?: number) => void;
  /** Called when an async delete job reports failure, to undo optimistic UI. */
  onDeleteFailure?: () => void;
  buttonClassName?: string;
  entityName: string;
  entityId?: string;
  entityType: EntityType;
  displayName?: string;
  entityFQN?: string;
  isRecursiveDelete?: boolean;
  deleteMessage?: string;
  softDeleteMessagePostFix?: string;
  hardDeleteMessagePostFix?: string;
  canDelete?: boolean;
  canRestore?: boolean;
  isAsyncDelete?: boolean;
  /** antd-shaped `{ key, label, onClick, disabled }` entries; see `toManageMenuItems`. */
  extraDropdownContent?: Parameters<typeof toManageMenuItems>[0];
  onAnnouncementClick?: () => void;
  /** Return true once the restore has been accepted or has finished; the modal closes on true. */
  onRestoreEntity?: () => Promise<boolean>;
  /** A restore is already running, so the restore action is disabled. */
  isRestoring?: boolean;
  deleted?: boolean;
  editDisplayNamePermission?: boolean;
  onEditDisplayName?: (data: EntityName) => Promise<void>;
  allowRename?: boolean;
  prepareType?: boolean;
  successMessage?: string;
  deleteButtonDescription?: string;
  deleteOptions?: DeleteOption[];
  onProfilerSettingUpdate?: () => void;
}
