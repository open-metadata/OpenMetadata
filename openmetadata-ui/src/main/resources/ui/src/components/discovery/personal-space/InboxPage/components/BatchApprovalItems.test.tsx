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

import { act, fireEvent, screen, within } from '@testing-library/react';
import { ReactNode } from 'react';
import { MemoryRouter } from 'react-router-dom';
import { BatchApprovalSummary } from '../../../../../generated/api/tasks/batchApprovalSummary';
import {
  BatchApprovalItem,
  BatchApprovalItemStatus,
} from '../../../../../generated/entity/tasks/batchApprovalItem';
import { Task, TaskType } from '../../../../../generated/entity/tasks/task';
import {
  renderWithQueryClient,
  runQueryNotificationsSynchronously,
} from '../../../../../test/unit/test-utils';
import { showErrorToast } from '../../../../../utils/ToastUtils';
import BatchApprovalItems from './BatchApprovalItems';

runQueryNotificationsSynchronously();

const mockGetItems = jest.fn();
const mockGetSummary = jest.fn();
const mockDecide = jest.fn();
let mockIsAdmin = false;
let mockComment = '';

// Only the HTTP calls are replaced; the module's enums stay real because the
// task-type constants are built from them at import time.
jest.mock('../../../../../rest/tasksAPI', () => ({
  ...jest.requireActual('../../../../../rest/tasksAPI'),
  getBatchApprovalItems: (...args: unknown[]) => mockGetItems(...args),
  getBatchApprovalSummary: (...args: unknown[]) => mockGetSummary(...args),
  decideBatchApprovalItems: (...args: unknown[]) => mockDecide(...args),
}));

jest.mock('../../../../../hooks/authHooks', () => ({
  useAuth: () => ({ isAdminUser: mockIsAdmin }),
}));

const mockCurrentUser = { id: 'bob-id', name: 'bob', teams: [] };

jest.mock('../../../../../hooks/useApplicationStore', () => ({
  useApplicationStore: () => ({ currentUser: mockCurrentUser }),
}));

// The comment modal's rich-text editor is out of scope here; the stub keeps the
// contract the panel relies on: a title, the scope line and a confirm.
jest.mock('./TaskActionCommentModal', () => ({
  __esModule: true,
  default: ({
    open,
    title,
    subtitle,
    onConfirm,
  }: {
    open: boolean;
    title: string;
    subtitle?: ReactNode;
    onConfirm: (values: { comment: string }) => void;
  }) =>
    open ? (
      <div data-testid="decide-modal">
        <span>{title}</span>
        {subtitle}
        <button
          data-testid="decide-confirm"
          onClick={() => onConfirm({ comment: mockComment })}>
          confirm
        </button>
      </div>
    ) : null,
}));

const TASK = {
  id: 'task-1',
  type: TaskType.BatchApproval,
  assignees: [{ id: 'bob-id', type: 'user', name: 'bob' }],
} as Task;

// Not assigned the task: decides only items naming them as an approver.
const UNASSIGNED_TASK = { ...TASK, assignees: [] } as Task;

const SUMMARY: BatchApprovalSummary = {
  pending: 2,
  approved: 1,
  rejected: 0,
  collecting: false,
};

const ITEMS: BatchApprovalItem[] = [
  {
    id: 'open-item',
    taskId: 'task-1',
    entity: {
      id: 'e1',
      type: 'table',
      name: 'orders',
      fullyQualifiedName: 'svc.db.sch.orders',
    },
    status: BatchApprovalItemStatus.Pending,
    approvers: [],
  },
  {
    id: 'alice-item',
    taskId: 'task-1',
    entity: {
      id: 'e2',
      type: 'table',
      name: 'customers',
      fullyQualifiedName: 'svc.db.sch.customers',
    },
    status: BatchApprovalItemStatus.Pending,
    approvers: ['alice', 'carol', 'dave'],
  },
  {
    id: 'done-item',
    taskId: 'task-1',
    entity: {
      id: 'e3',
      type: 'table',
      name: 'payments',
      fullyQualifiedName: 'svc.db.sch.payments',
    },
    status: BatchApprovalItemStatus.Approved,
    approvals: ['bob'],
  },
];

const renderPanel = async (
  props: Partial<{
    canDecide: boolean;
    onAllDecided: () => void;
    task: Task;
  }> = {}
) =>
  act(async () => {
    renderWithQueryClient(
      <MemoryRouter>
        <BatchApprovalItems canDecide task={TASK} {...props} />
      </MemoryRouter>
    );
  });

const rowCheckbox = (id: string) =>
  within(screen.getByTestId(`batch-item-${id}`)).getByRole('checkbox');

const clickAndSettle = async (element: Element) =>
  act(async () => {
    fireEvent.click(element);
  });

describe('BatchApprovalItems', () => {
  beforeEach(() => {
    mockIsAdmin = false;
    mockComment = '';
    mockGetSummary.mockResolvedValue(SUMMARY);
    mockGetItems.mockResolvedValue({
      data: ITEMS,
      paging: { total: ITEMS.length },
    });
    mockDecide.mockResolvedValue({ ...SUMMARY, pending: 1, approved: 2 });
  });

  afterEach(() => {
    jest.clearAllMocks();
  });

  it('shows the counts and the pending items of the first page', async () => {
    await renderPanel();

    expect(
      await screen.findByTestId('batch-approval-stat-pending')
    ).toHaveTextContent('2');
    expect(
      screen.getByTestId('batch-approval-stat-approved')
    ).toHaveTextContent('1');
    expect(mockGetItems).toHaveBeenCalledWith(
      'task-1',
      { status: 'Pending', q: undefined, limit: 25, offset: 0 },
      expect.anything()
    );
    expect(screen.getByTestId('batch-item-link-open-item')).toHaveTextContent(
      'orders'
    );

    // Approvers fold past the first two into "+N".
    const aliceRow = screen.getByTestId('batch-item-alice-item');

    expect(aliceRow).toHaveTextContent('alice, carol');
    expect(aliceRow).toHaveTextContent('label.plus-count');
  });

  it('decides the selected items in one call with their ids and the comment', async () => {
    mockComment = 'Looks good';
    await renderPanel();
    await screen.findByTestId('batch-item-open-item');

    await clickAndSettle(rowCheckbox('open-item'));
    await clickAndSettle(screen.getByTestId('batch-approval-approve-selected'));

    expect(screen.getByTestId('decide-modal')).toHaveTextContent(
      'message.batch-approval-confirm-selected'
    );

    await clickAndSettle(screen.getByTestId('decide-confirm'));

    expect(mockDecide).toHaveBeenCalledTimes(1);
    expect(mockDecide).toHaveBeenCalledWith('task-1', {
      decision: 'Approve',
      itemIds: ['open-item'],
      comment: 'Looks good',
    });
    expect(
      await screen.findByTestId('batch-approval-stat-pending')
    ).toHaveTextContent('1');
    expect(screen.queryByTestId('decide-modal')).not.toBeInTheDocument();
  });

  it('keeps items whose approvers exclude the viewer unselectable', async () => {
    await renderPanel();
    await screen.findByTestId('batch-item-alice-item');

    expect(rowCheckbox('alice-item')).toBeDisabled();
    expect(rowCheckbox('done-item')).toBeDisabled();
    expect(rowCheckbox('open-item')).not.toBeDisabled();
  });

  it('lets an admin select an item limited to other approvers', async () => {
    mockIsAdmin = true;
    await renderPanel();
    await screen.findByTestId('batch-item-alice-item');

    expect(rowCheckbox('alice-item')).not.toBeDisabled();
  });

  it('keeps a viewer not assigned the task off open items and the remaining actions', async () => {
    await renderPanel({ task: UNASSIGNED_TASK });
    await screen.findByTestId('batch-item-open-item');

    expect(rowCheckbox('open-item')).toBeDisabled();
    expect(rowCheckbox('alice-item')).toBeDisabled();
    expect(
      screen.getByTestId('batch-approval-approve-remaining')
    ).toBeDisabled();
    expect(
      screen.getByTestId('batch-approval-reject-remaining')
    ).toBeDisabled();
  });

  it('lets a listed approver not assigned the task decide their items', async () => {
    mockGetItems.mockResolvedValue({
      data: [{ ...ITEMS[1], id: 'bob-item', approvers: ['bob'] }],
      paging: { total: 1 },
    });
    await renderPanel({ task: UNASSIGNED_TASK });
    await screen.findByTestId('batch-item-bob-item');

    expect(rowCheckbox('bob-item')).not.toBeDisabled();
    expect(
      screen.getByTestId('batch-approval-approve-remaining')
    ).not.toBeDisabled();
  });

  it('reads select-all as only the rows the viewer may decide', async () => {
    await renderPanel();
    await screen.findByTestId('batch-item-open-item');

    const [selectAll] = screen.getAllByRole('checkbox');
    await clickAndSettle(selectAll);
    await clickAndSettle(screen.getByTestId('batch-approval-reject-selected'));
    await clickAndSettle(screen.getByTestId('decide-confirm'));

    expect(mockDecide).toHaveBeenCalledWith('task-1', {
      decision: 'Reject',
      itemIds: ['open-item'],
    });
  });

  it('decides every pending item with one remaining call, never per item', async () => {
    await renderPanel();
    await screen.findByTestId('batch-item-open-item');

    await clickAndSettle(
      screen.getByTestId('batch-approval-approve-remaining')
    );

    expect(screen.getByTestId('decide-modal')).toHaveTextContent(
      'message.batch-approval-confirm-remaining'
    );

    await clickAndSettle(screen.getByTestId('decide-confirm'));

    expect(mockDecide).toHaveBeenCalledTimes(1);
    expect(mockDecide).toHaveBeenCalledWith('task-1', {
      decision: 'Approve',
      remaining: true,
    });
  });

  it('reports the task decided once nothing is left pending', async () => {
    const onAllDecided = jest.fn();
    mockDecide.mockResolvedValue({ ...SUMMARY, pending: 0, approved: 3 });
    await renderPanel({ onAllDecided });
    await screen.findByTestId('batch-item-open-item');

    await clickAndSettle(
      screen.getByTestId('batch-approval-approve-remaining')
    );
    await clickAndSettle(screen.getByTestId('decide-confirm'));

    expect(onAllDecided).toHaveBeenCalledTimes(1);
  });

  it('surfaces a refused decision and re-reads the counts', async () => {
    const conflict = { response: { status: 409 } };
    mockDecide.mockRejectedValue(conflict);
    await renderPanel();
    await screen.findByTestId('batch-item-open-item');
    const summaryReads = mockGetSummary.mock.calls.length;

    await clickAndSettle(screen.getByTestId('batch-approval-reject-remaining'));
    await clickAndSettle(screen.getByTestId('decide-confirm'));

    expect(showErrorToast).toHaveBeenCalledWith(conflict);
    expect(mockGetSummary.mock.calls.length).toBeGreaterThan(summaryReads);
  });

  it('reads only while the run is still collecting items', async () => {
    mockGetSummary.mockResolvedValue({ ...SUMMARY, collecting: true });
    await renderPanel();

    expect(
      await screen.findByTestId('batch-approval-collecting')
    ).toHaveTextContent('message.batch-approval-collecting');
    expect(screen.getByTestId('batch-item-open-item')).toBeInTheDocument();
    expect(
      screen.queryByTestId('batch-approval-toolbar')
    ).not.toBeInTheDocument();
    expect(screen.queryAllByRole('checkbox')).toHaveLength(0);
    expect(mockDecide).not.toHaveBeenCalled();
  });

  it('reads only for a viewer who may not resolve the task', async () => {
    await renderPanel({ canDecide: false });
    await screen.findByTestId('batch-item-open-item');

    expect(
      screen.queryByTestId('batch-approval-toolbar')
    ).not.toBeInTheDocument();
    expect(screen.queryAllByRole('checkbox')).toHaveLength(0);
    expect(
      screen.queryByTestId('batch-approval-collecting')
    ).not.toBeInTheDocument();
  });
});
