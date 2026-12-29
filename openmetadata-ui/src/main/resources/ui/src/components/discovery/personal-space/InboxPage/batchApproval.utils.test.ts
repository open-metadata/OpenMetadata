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

import { BatchItemDecision } from '../../../../generated/api/tasks/decideBatchItems';
import {
  BatchApprovalItem,
  BatchApprovalItemStatus,
} from '../../../../generated/entity/tasks/batchApprovalItem';
import {
  buildDecideBatchItemsBody,
  canDecideBatchItem,
  canDecideRemaining,
  getBatchApprovalStatTiles,
  getBatchDecisionCopy,
  getCompactNames,
  getDecidableItemIds,
  getLastPage,
  getSelectedItemIds,
  isBatchOpenForDecisions,
  isTaskAssignee,
} from './batchApproval.utils';

const t = (key: string) => key;

const item = (overrides: Partial<BatchApprovalItem>): BatchApprovalItem => ({
  id: 'item-1',
  taskId: 'task-1',
  entity: { id: 'e1', type: 'table' },
  status: BatchApprovalItemStatus.Pending,
  ...overrides,
});

describe('getBatchApprovalStatTiles', () => {
  it('draws pending, approved and rejected, flagging outstanding items', () => {
    const tiles = getBatchApprovalStatTiles(
      { pending: 3, approved: 2, rejected: 1, collecting: false },
      t
    );

    expect(tiles.map(({ key, value }) => [key, value])).toEqual([
      ['pending', '3'],
      ['approved', '2'],
      ['rejected', '1'],
    ]);
    expect(tiles[0].tone).toBe('warning');
  });

  it('drops the warning once nothing is pending', () => {
    const [pending] = getBatchApprovalStatTiles(
      { pending: 0, approved: 2, rejected: 1, collecting: false },
      t
    );

    expect(pending.tone).toBeUndefined();
  });
});

describe('canDecideBatchItem', () => {
  const viewer = { name: 'bob', isAdmin: false, isAssignee: true };
  const outsider = { name: 'bob', isAdmin: false, isAssignee: false };

  it('lets any assignee decide an item with no approvers', () => {
    expect(canDecideBatchItem(item({}), viewer)).toBe(true);
    expect(canDecideBatchItem(item({ approvers: [] }), viewer)).toBe(true);
  });

  it('keeps an item with no approvers from a viewer not assigned the task', () => {
    expect(canDecideBatchItem(item({ approvers: [] }), outsider)).toBe(false);
  });

  it('limits an item with approvers to them, assigned the task or not', () => {
    expect(canDecideBatchItem(item({ approvers: ['bob'] }), viewer)).toBe(true);
    expect(canDecideBatchItem(item({ approvers: ['bob'] }), outsider)).toBe(
      true
    );
    expect(canDecideBatchItem(item({ approvers: ['alice'] }), viewer)).toBe(
      false
    );
  });

  it('lets an admin decide any pending item', () => {
    expect(
      canDecideBatchItem(item({ approvers: ['alice'] }), {
        isAdmin: true,
        isAssignee: false,
      })
    ).toBe(true);
  });

  it('never lets a decided item be decided again', () => {
    expect(
      canDecideBatchItem(
        item({ status: BatchApprovalItemStatus.Approved }),
        viewer
      )
    ).toBe(false);
    expect(
      canDecideBatchItem(item({ status: BatchApprovalItemStatus.Rejected }), {
        isAdmin: true,
        isAssignee: true,
      })
    ).toBe(false);
  });
});

describe('getSelectedItemIds', () => {
  it('reads the header checkbox as every decidable row of the page', () => {
    expect([...getSelectedItemIds('all', ['a', 'b'])]).toEqual(['a', 'b']);
  });

  it('keeps only rows the viewer may decide', () => {
    expect([...getSelectedItemIds(new Set(['a', 'x']), ['a', 'b'])]).toEqual([
      'a',
    ]);
  });
});

describe('buildDecideBatchItemsBody', () => {
  it('sends the selected ids', () => {
    expect(
      buildDecideBatchItemsBody(BatchItemDecision.Approve, 'selected', [
        'a',
        'b',
      ])
    ).toEqual({ decision: 'Approve', itemIds: ['a', 'b'] });
  });

  it('decides every pending item with remaining and no ids', () => {
    expect(
      buildDecideBatchItemsBody(BatchItemDecision.Reject, 'remaining', ['a'])
    ).toEqual({ decision: 'Reject', remaining: true });
  });

  it('records a comment only when it has text', () => {
    expect(
      buildDecideBatchItemsBody(
        BatchItemDecision.Approve,
        'selected',
        ['a'],
        'Looks good'
      )
    ).toEqual({ decision: 'Approve', itemIds: ['a'], comment: 'Looks good' });
    expect(
      buildDecideBatchItemsBody(
        BatchItemDecision.Approve,
        'selected',
        ['a'],
        ''
      )
    ).toEqual({ decision: 'Approve', itemIds: ['a'] });
  });
});

describe('getCompactNames', () => {
  it('shows the first names and counts the rest', () => {
    expect(getCompactNames(['a', 'b', 'c', 'd'], 2)).toEqual({
      shown: ['a', 'b'],
      extra: 2,
    });
  });

  it('has nothing to fold for a short or missing list', () => {
    expect(getCompactNames(['a'], 2)).toEqual({ shown: ['a'], extra: 0 });
    expect(getCompactNames(undefined, 2)).toEqual({ shown: [], extra: 0 });
  });
});

describe('getDecidableItemIds', () => {
  const items = [
    item({ id: 'open' }),
    item({ id: 'theirs', approvers: ['alice'] }),
    item({ id: 'done', status: BatchApprovalItemStatus.Rejected }),
  ];

  it('keeps the rows the viewer may decide', () => {
    expect(
      getDecidableItemIds(
        items,
        { name: 'bob', isAdmin: false, isAssignee: true },
        true
      )
    ).toEqual(['open']);
  });

  it('offers none while decisions are closed', () => {
    expect(
      getDecidableItemIds(
        items,
        { name: 'bob', isAdmin: true, isAssignee: true },
        false
      )
    ).toEqual([]);
  });
});

describe('isBatchOpenForDecisions', () => {
  const summary = { pending: 1, approved: 0, rejected: 0, collecting: false };

  it('opens once the run has added every item', () => {
    expect(isBatchOpenForDecisions(true, summary)).toBe(true);
  });

  it('stays closed while collecting, before the summary loads, or without permission', () => {
    expect(
      isBatchOpenForDecisions(true, { ...summary, collecting: true })
    ).toBe(false);
    expect(isBatchOpenForDecisions(true, undefined)).toBe(false);
    expect(isBatchOpenForDecisions(false, summary)).toBe(false);
  });
});

describe('getLastPage', () => {
  it('rounds up to whole pages and never drops below the first', () => {
    expect(getLastPage(51, 25)).toBe(3);
    expect(getLastPage(50, 25)).toBe(2);
    expect(getLastPage(0, 25)).toBe(1);
  });
});

describe('getBatchDecisionCopy', () => {
  const tWithCount = (key: string, options?: Record<string, unknown>) =>
    options?.count === undefined ? key : `${key}:${options.count}`;

  it('names the selected count for a selection', () => {
    expect(
      getBatchDecisionCopy(
        BatchItemDecision.Approve,
        'selected',
        { selected: 3 },
        tWithCount
      )
    ).toEqual({
      title: 'label.approve',
      actionLabel: 'label.approve',
      subtitle: 'message.batch-approval-confirm-selected:3',
    });
  });

  it('claims no count for the remaining items, which the server picks', () => {
    expect(
      getBatchDecisionCopy(
        BatchItemDecision.Reject,
        'remaining',
        { selected: 3 },
        tWithCount
      )
    ).toEqual({
      title: 'label.reject-remaining',
      actionLabel: 'label.reject',
      subtitle: 'message.batch-approval-confirm-remaining',
    });
  });
});

describe('canDecideRemaining', () => {
  const outsider = { isAdmin: false, isAssignee: false };

  it('offers it while the viewer can decide an item on the page', () => {
    expect(canDecideRemaining(5, 1, outsider)).toBe(true);
  });

  it('offers it to an admin or an assignee who may decide items elsewhere', () => {
    expect(canDecideRemaining(5, 0, { isAdmin: true, isAssignee: false })).toBe(
      true
    );
    expect(canDecideRemaining(5, 0, { isAdmin: false, isAssignee: true })).toBe(
      true
    );
  });

  it('withholds it from a viewer who can decide nothing, or once nothing is pending', () => {
    expect(canDecideRemaining(5, 0, outsider)).toBe(false);
    expect(canDecideRemaining(0, 3, { isAdmin: true, isAssignee: true })).toBe(
      false
    );
  });
});

describe('isTaskAssignee', () => {
  const task = {
    assignees: [
      { id: 'bob-id', type: 'user' },
      { id: 'stewards-id', type: 'team' },
    ],
  };

  it('counts a direct or a team assignment', () => {
    expect(isTaskAssignee(task, new Set(['bob-id']))).toBe(true);
    expect(isTaskAssignee(task, new Set(['carol-id', 'stewards-id']))).toBe(
      true
    );
  });

  it('is false for anyone else, or a task with no assignees', () => {
    expect(isTaskAssignee(task, new Set(['carol-id']))).toBe(false);
    expect(isTaskAssignee({}, new Set(['bob-id']))).toBe(false);
  });
});
