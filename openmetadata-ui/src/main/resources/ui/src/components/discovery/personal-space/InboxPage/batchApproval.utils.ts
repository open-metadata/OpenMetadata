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

import type { Selection } from 'react-aria-components';
import { BatchApprovalSummary } from '../../../../generated/api/tasks/batchApprovalSummary';
import {
  BatchItemDecision,
  DecideBatchItems,
} from '../../../../generated/api/tasks/decideBatchItems';
import {
  BatchApprovalItem,
  BatchApprovalItemStatus,
} from '../../../../generated/entity/tasks/batchApprovalItem';
import type { Task } from '../../../../generated/entity/tasks/task';
import { isDescriptionContentEmpty } from '../../../../utils/BlockEditorPureUtils';
import { StatTile } from './taskDetail.types';

type Translate = (key: string, options?: Record<string, unknown>) => string;

export interface BatchApprovalViewer {
  name?: string;
  isAdmin: boolean;
  /** Assigned the task directly or through one of their teams. */
  isAssignee: boolean;
}

/** The pending, approved and rejected counts, as the asset card draws tiles. */
export const getBatchApprovalStatTiles = (
  summary: BatchApprovalSummary,
  t: Translate
): StatTile[] => [
  {
    key: 'pending',
    label: t('label.pending'),
    value: String(summary.pending),
    layout: 'metric',
    tone: summary.pending > 0 ? 'warning' : undefined,
  },
  {
    key: 'approved',
    label: t('label.approved'),
    value: String(summary.approved),
    layout: 'metric',
  },
  {
    key: 'rejected',
    label: t('label.rejected'),
    value: String(summary.rejected),
    layout: 'metric',
  },
];

/**
 * Whether the viewer may decide the item: an admin decides any item, a listed
 * approver their items, and an item with no approvers is open to any assignee
 * of the task. The server applies the same rule (teams already expanded to
 * member names), so this only keeps a row the viewer cannot decide unselectable.
 */
export const canDecideBatchItem = (
  item: BatchApprovalItem,
  viewer: BatchApprovalViewer
): boolean => {
  const approvers = item.approvers ?? [];
  const isApprover =
    viewer.isAdmin ||
    (approvers.length === 0
      ? viewer.isAssignee
      : viewer.name !== undefined && approvers.includes(viewer.name));

  return item.status === BatchApprovalItemStatus.Pending && isApprover;
};

/**
 * The selected ids among those the viewer may decide. The header checkbox
 * reports `'all'`, which means every decidable row of the page shown.
 */
export const getSelectedItemIds = (
  selection: Selection,
  decidableIds: string[]
): Set<string> => {
  const decidable = new Set(decidableIds);
  const selected =
    selection === 'all'
      ? decidableIds
      : [...selection].map(String).filter((id) => decidable.has(id));

  return new Set(selected);
};

export type BatchDecisionScope = 'selected' | 'remaining';

/**
 * The decide request: the listed items, or every pending item in one call.
 * An empty comment is left out rather than recorded.
 */
export const buildDecideBatchItemsBody = (
  decision: BatchItemDecision,
  scope: BatchDecisionScope,
  itemIds: string[],
  comment?: string
): DecideBatchItems => ({
  decision,
  ...(scope === 'remaining' ? { remaining: true } : { itemIds }),
  ...(comment && !isDescriptionContentEmpty(comment) ? { comment } : {}),
});

/** The first names of a list, and how many more fold into "+N". */
export const getCompactNames = (
  names: string[] | undefined,
  inline: number
): { shown: string[]; extra: number } => {
  const all = names ?? [];

  return {
    shown: all.slice(0, inline),
    extra: Math.max(all.length - inline, 0),
  };
};

/** The ids on the page the viewer may decide; none while decisions are closed. */
export const getDecidableItemIds = (
  items: BatchApprovalItem[],
  viewer: BatchApprovalViewer,
  isOpen: boolean
): string[] =>
  isOpen
    ? items
        .filter((item) => canDecideBatchItem(item, viewer))
        .map((item) => item.id)
    : [];

/**
 * Whether the viewer may decide now: allowed to resolve the task, and the run
 * has added every item (the server refuses decisions while it is collecting).
 * Closed until the summary has loaded.
 */
export const isBatchOpenForDecisions = (
  canDecide: boolean,
  summary?: BatchApprovalSummary
): boolean => canDecide && summary !== undefined && !summary.collecting;

/** The last page of a list of `total` items; 1 for an empty list. */
export const getLastPage = (total: number, pageSize: number): number =>
  Math.max(1, Math.ceil(total / pageSize));

export interface BatchDecisionCopy {
  title: string;
  actionLabel: string;
  subtitle: string;
}

/**
 * The confirmation's wording. Deciding the remaining items covers every pending
 * item the viewer may decide, whatever the filter shows; the server picks them,
 * so no count is claimed.
 */
export const getBatchDecisionCopy = (
  decision: BatchItemDecision,
  scope: BatchDecisionScope,
  counts: { selected: number },
  t: Translate
): BatchDecisionCopy => {
  const isReject = decision === BatchItemDecision.Reject;
  const actionLabel = t(isReject ? 'label.reject' : 'label.approve');
  const remainingTitle = t(
    isReject ? 'label.reject-remaining' : 'label.approve-remaining'
  );

  return scope === 'remaining'
    ? {
        title: remainingTitle,
        actionLabel,
        subtitle: t('message.batch-approval-confirm-remaining'),
      }
    : {
        title: actionLabel,
        actionLabel,
        subtitle: t('message.batch-approval-confirm-selected', {
          count: counts.selected,
        }),
      };
};

/**
 * Whether "Approve / Reject remaining" may be offered. The server decides every
 * pending item the caller may decide, so it is worth offering while something
 * is pending and the viewer can decide an item on this page, or may decide
 * items elsewhere (an admin, or an assignee for items with no approvers). A
 * call that still finds nothing is refused by the server and toasted.
 */
export const canDecideRemaining = (
  pending: number,
  decidableOnPage: number,
  viewer: Pick<BatchApprovalViewer, 'isAdmin' | 'isAssignee'>
): boolean =>
  pending > 0 && (decidableOnPage > 0 || viewer.isAdmin || viewer.isAssignee);

/** Assigned the task directly or through one of the viewer's teams. */
export const isTaskAssignee = (
  task: Pick<Task, 'assignees'>,
  currentUserIds: ReadonlySet<string>
): boolean =>
  (task.assignees ?? []).some((assignee) => currentUserIds.has(assignee.id));
