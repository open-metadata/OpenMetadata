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
import { TFunction } from 'i18next';
import { EntityType } from '../enums/entity.enum';
import { Task, TaskType } from '../generated/entity/tasks/task';
import { getEntityName } from './EntityNameUtils';
import { isPlainRecord } from './ProposedChangesUtils';
import { getEntityDetailsPath } from './RouterUtils';

export interface MembershipApprovalChange {
  isAddition: boolean;
  asset: string;
  product: string;
}

const getOnlyProductChange = (
  changes: unknown
): Pick<MembershipApprovalChange, 'isAddition' | 'product'> | undefined => {
  if (!isPlainRecord(changes) || Object.keys(changes).length !== 1) {
    return undefined;
  }

  const diff = changes.dataProducts;
  if (
    !isPlainRecord(diff) ||
    !Array.isArray(diff.added) ||
    !Array.isArray(diff.removed) ||
    diff.added.length + diff.removed.length !== 1
  ) {
    return undefined;
  }

  const isAddition = diff.added.length === 1;
  const value: unknown = isAddition ? diff.added[0] : diff.removed[0];
  const product = typeof value === 'string' ? value.trim() : '';

  return product ? { isAddition, product } : undefined;
};

/** Summarize only a change-request task for a single, unambiguous membership edit. */
export const getMembershipApprovalChange = (
  task: Task
): MembershipApprovalChange | undefined => {
  const { payload } = task;
  const asset = getEntityName(task.about).trim();
  if (
    task.type !== TaskType.RequestApproval ||
    !asset ||
    !isPlainRecord(payload)
  ) {
    return undefined;
  }
  if (
    typeof payload.changeRequestId !== 'string' ||
    !payload.changeRequestId.trim()
  ) {
    return undefined;
  }

  const change = getOnlyProductChange(payload.proposedChanges);

  return change ? { ...change, asset } : undefined;
};

export const getMembershipApprovalTitle = (
  task: Task,
  t: TFunction
): string | undefined => {
  const change = getMembershipApprovalChange(task);
  if (!change) {
    return undefined;
  }

  return t(
    change.isAddition
      ? 'message.membership-approval-add-title'
      : 'message.membership-approval-remove-title',
    { asset: change.asset, product: change.product }
  );
};

export const getMembershipApprovalQuestionKey = (
  change: MembershipApprovalChange
) =>
  change.isAddition
    ? 'message.membership-approval-add-question'
    : 'message.membership-approval-remove-question';

export const getMembershipApprovalAssetPath = (
  task: Task,
  canViewAsset: boolean
): string | undefined => {
  const about = task.about;
  if (!canViewAsset || !about?.fullyQualifiedName || about.deleted) {
    return undefined;
  }

  return getEntityDetailsPath(
    about.type as EntityType,
    about.fullyQualifiedName
  );
};
