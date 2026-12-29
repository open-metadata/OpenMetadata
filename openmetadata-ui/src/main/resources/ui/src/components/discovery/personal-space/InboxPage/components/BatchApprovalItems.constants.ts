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

import { BadgeColors } from '@openmetadata/ui-core-components';
import { BatchApprovalItemStatus } from '../../../../../generated/entity/tasks/batchApprovalItem';

export const BATCH_APPROVAL_SUMMARY_QUERY_KEY = 'inbox-batch-approval-summary';
export const BATCH_APPROVAL_ITEMS_QUERY_KEY = 'inbox-batch-approval-items';

export const BATCH_APPROVAL_PAGE_SIZE = 25;

// While the run is still adding items, the counts and the list are re-read at
// this interval so the panel opens for decisions without a manual refresh.
export const BATCH_APPROVAL_COLLECTING_POLL_MS = 10_000;

export const BATCH_APPROVAL_ALL_STATUSES = 'all';

export type BatchApprovalStatusFilter =
  | BatchApprovalItemStatus
  | typeof BATCH_APPROVAL_ALL_STATUSES;

export const BATCH_APPROVAL_STATUS_FILTERS: {
  id: BatchApprovalStatusFilter;
  labelKey: string;
}[] = [
  { id: BatchApprovalItemStatus.Pending, labelKey: 'label.pending' },
  { id: BatchApprovalItemStatus.Approved, labelKey: 'label.approved' },
  { id: BatchApprovalItemStatus.Rejected, labelKey: 'label.rejected' },
  { id: BATCH_APPROVAL_ALL_STATUSES, labelKey: 'label.all' },
];

export const BATCH_APPROVAL_STATUS_BADGE: Record<
  BatchApprovalItemStatus,
  { labelKey: string; color: BadgeColors }
> = {
  [BatchApprovalItemStatus.Pending]: {
    labelKey: 'label.pending',
    color: 'warning',
  },
  [BatchApprovalItemStatus.Approved]: {
    labelKey: 'label.approved',
    color: 'success',
  },
  [BatchApprovalItemStatus.Rejected]: {
    labelKey: 'label.rejected',
    color: 'error',
  },
};

export const BATCH_APPROVAL_COLUMNS = [
  { id: 'entity', labelKey: 'label.asset' },
  { id: 'type', labelKey: 'label.type' },
  { id: 'status', labelKey: 'label.status' },
  { id: 'approvers', labelKey: 'label.approver-plural' },
  { id: 'approvals', labelKey: 'label.approval-plural' },
  { id: 'rejections', labelKey: 'label.rejection-plural' },
] as const;

export type BatchApprovalColumnId =
  (typeof BATCH_APPROVAL_COLUMNS)[number]['id'];

// Names shown inline in a compact name cell before the rest fold into "+N".
export const BATCH_APPROVAL_INLINE_NAMES = 2;
