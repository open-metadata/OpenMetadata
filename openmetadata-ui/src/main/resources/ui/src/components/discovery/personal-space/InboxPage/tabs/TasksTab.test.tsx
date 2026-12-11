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

import { act, fireEvent, render, screen, within } from '@testing-library/react';
import { ReactNode } from 'react';
import { MemoryRouter, useNavigate } from 'react-router-dom';
import {
  Task,
  TaskType as TaskEntityType,
} from '../../../../../generated/entity/tasks/task';
import type { User } from '../../../../../generated/entity/teams/user';
import { MY_TASKS_QUERY_KEY } from '../../../../../hooks/useMyTasks';
import { INBOX_OPEN_TASK_COUNT_QUERY_KEY } from '../../inbox.constants';

const mockListTasks = jest.fn();
const mockListVisibleTasks = jest.fn();
const mockSetItems = jest.fn();
const mockSetTotal = jest.fn();
const mockLoadMore = jest.fn();
const mockInvalidateQueries = jest.fn();
let capturedFetchPage: (after?: string) => unknown;
let capturedQueryKey: unknown[];
let capturedCanLoadMore: ((loaded: unknown[]) => boolean) | undefined;
let hookState: {
  items: Task[];
  isLoading: boolean;
  total: number;
  hasMore?: boolean;
  isLoadMoreError?: boolean;
  error?: unknown;
};
const mockRefetch = jest.fn();
let mockCountQueries: { data?: number; isError: boolean }[];
// Extra fields merged into the task the mock panel resolves with, so a test can
// simulate resolving into a specific status/type (e.g. an Approved DAR).
let resolvedPayload: Record<string, unknown> = {};

jest.mock('@tanstack/react-query', () => ({
  useQueryClient: () => ({ invalidateQueries: mockInvalidateQueries }),
  // The badge totals come from React Query; return static totals so tests stay
  // synchronous. The fetch/dedup itself is the library's concern — the component
  // contract we assert is that mutations invalidate the counts cache.
  useQueries: () => mockCountQueries,
}));

let mockCurrentUserIds: ReadonlySet<string> = new Set();
const mockCurrentUserIdsFor = jest.fn();

jest.mock('../useCurrentUserIds', () => ({
  useCurrentUserIds: (user?: unknown) => {
    mockCurrentUserIdsFor(user);

    return mockCurrentUserIds;
  },
}));

jest.mock('../useInboxInfiniteList', () => ({
  useInboxInfiniteList: (
    queryKey: unknown[],
    fetchPage: (after?: string) => unknown,
    canLoadMore?: (loaded: unknown[]) => boolean
  ) => {
    capturedQueryKey = queryKey;
    capturedFetchPage = fetchPage;
    capturedCanLoadMore = canLoadMore;

    return {
      items: hookState.items,
      isLoading: hookState.isLoading,
      isLoadingMore: false,
      hasMore: Boolean(hookState.hasMore),
      total: hookState.total,
      error: hookState.error ?? null,
      refetch: mockRefetch,
      scrollRef: { current: null },
      sentinelRef: { current: null },
      setItems: mockSetItems,
      setTotal: mockSetTotal,
      loadMore: mockLoadMore,
      isLoadMoreError: Boolean(hookState.isLoadMoreError),
    };
  },
}));

jest.mock('rest/tasksAPI', () => ({
  listTasks: (...a: unknown[]) => mockListTasks(...a),
  listMyVisibleTasks: (...a: unknown[]) => mockListVisibleTasks(...a),
  TaskStatusGroup: { Open: 'open', Closed: 'closed' },
  // The task-type titles are keyed by it (constants/Task.constant).
  TaskEntityType: jest.requireActual('generated/entity/tasks/task').TaskType,
}));

// The toolbar has its own suite; here it only has to report what the user
// chose, so the tab's own contract (a searched query reaching the server, a
// type narrowing the list) can be asserted.
jest.mock('../components/InboxTaskListToolbar', () => ({
  __esModule: true,
  default: ({
    statusTabs,
    statusOptions,
    statusFilter,
    onStatusFilterChange,
    onSearchChange,
    onGroupingChange,
    onTypeFilterChange,
    onSortOrderChange,
  }: {
    statusTabs: ReactNode;
    statusOptions: string[];
    statusFilter: string[];
    onStatusFilterChange: (value: string[]) => void;
    onSearchChange: (value: string) => void;
    onGroupingChange: (value: string) => void;
    onTypeFilterChange: (value: string[]) => void;
    onSortOrderChange: (value: string) => void;
  }) => (
    <div
      data-status={statusFilter.join(',')}
      data-status-options={statusOptions.join(',')}
      data-testid="toolbar">
      {statusTabs}
      <button
        data-testid="toolbar-status-pending"
        onClick={() => onStatusFilterChange(['pending-approval'])}>
        pending approval
      </button>
      <button
        data-testid="toolbar-search-title"
        onClick={() => onSearchChange('Request TestCase orders')}>
        search title
      </button>
      <button
        data-testid="toolbar-search"
        onClick={() => onSearchChange('customer')}>
        search
      </button>
      <button
        data-testid="toolbar-group-none"
        onClick={() => onGroupingChange('none')}>
        group none
      </button>
      <button
        data-testid="toolbar-filter-tag"
        onClick={() => onTypeFilterChange(['label.tag-request'])}>
        filter tag
      </button>
      <button
        data-testid="toolbar-sort-oldest"
        onClick={() => onSortOrderChange('asc')}>
        oldest first
      </button>
    </div>
  ),
}));

jest.mock('../components/InboxTaskListItem', () => ({
  __esModule: true,
  default: ({
    task,
    onClick,
  }: {
    task: Task;
    onClick: (task: Task) => void;
  }) => (
    <button data-testid={`task-${task.id}`} onClick={() => onClick(task)}>
      {task.id}
    </button>
  ),
}));

jest.mock('../components/TaskDetailPanel', () => ({
  __esModule: true,
  default: ({
    taskId,
    onResolved,
    onTaskUpdated,
    onLoaded,
  }: {
    taskId?: string;
    onResolved: (...args: unknown[]) => void;
    onTaskUpdated: (...args: unknown[]) => void;
    onLoaded: (...args: unknown[]) => void;
  }) => (
    <div data-testid="detail">
      <span>{taskId}</span>
      <button
        data-testid="loaded"
        onClick={() => onLoaded({ id: taskId, ...resolvedPayload })}>
        loaded
      </button>
      <button
        data-testid="resolve"
        onClick={() => onResolved({ id: taskId, ...resolvedPayload })}>
        resolve
      </button>
      <button
        data-testid="update"
        onClick={() =>
          onTaskUpdated({
            id: taskId,
            assignees: [{ id: 'u2', type: 'user', name: 'bob' }],
          })
        }>
        update
      </button>
    </div>
  ),
}));

jest.mock('components/common/Loader/Loader', () => ({
  __esModule: true,
  default: () => <div data-testid="loader" />,
}));

let tabsOnChange: ((key: string) => void) | undefined;
let tabsSelectedKey: string | undefined;

jest.mock('@openmetadata/ui-core-components', () => {
  const TabsRoot = ({
    onSelectionChange,
    selectedKey,
    children,
  }: {
    onSelectionChange?: (...args: unknown[]) => void;
    selectedKey?: string;
    children?: ReactNode;
  }) => {
    tabsOnChange = onSelectionChange;
    tabsSelectedKey = selectedKey;

    return <div>{children}</div>;
  };
  const TabsList = ({ children }: { children?: ReactNode }) => (
    <div>{children}</div>
  );
  const TabsItem = ({
    id,
    label,
    badge,
    children,
  }: {
    id: string;
    label?: ReactNode;
    badge?: number;
    children?: ReactNode | ((state: { isSelected: boolean }) => ReactNode);
  }) => (
    <button
      data-badge={badge}
      data-selected={id === tabsSelectedKey}
      data-testid={`task-status-${id}`}
      type="button"
      onClick={() => tabsOnChange?.(id)}>
      {typeof children === 'function'
        ? children({ isSelected: false })
        : children ?? label}
    </button>
  );

  const Tabs = Object.assign(TabsRoot, { List: TabsList, Item: TabsItem });

  return {
    Box: ({
      children,
      className,
      ...props
    }: {
      children?: ReactNode;
      className?: string;
      'data-testid'?: string;
    }) => (
      <div className={className} data-testid={props['data-testid']}>
        {children}
      </div>
    ),
    Badge: ({ children }: { children?: ReactNode }) => (
      <span data-testid="count-badge">{children}</span>
    ),
    Divider: () => <hr />,
    Skeleton: () => <div data-testid="skeleton" />,
    Typography: ({ children }: { children?: ReactNode }) => (
      <span>{children}</span>
    ),
    EmptyPlaceholder: ({
      title,
      description,
      actions,
      ...props
    }: {
      title?: ReactNode;
      description?: ReactNode;
      actions?: { key: string; label: ReactNode; onPress?: () => void }[];
      'data-testid'?: string;
    }) => (
      <div data-testid={props['data-testid']}>
        <span>{title}</span>
        <span>{description}</span>
        {actions?.map(({ key, label, onPress }) => (
          <button key={key} onClick={onPress}>
            {label}
          </button>
        ))}
      </div>
    ),
    Button: ({
      children,
      onClick,
    }: {
      children?: ReactNode;
      onClick?: () => void;
    }) => <button onClick={onClick}>{children}</button>,
    Tabs,
  };
});

// One task type's title prefix is translated, so a title search can name it.
jest.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (key: string) =>
      key === 'message.request-test-case-failure-resolution-message'
        ? 'Request TestCase Failure Resolution for'
        : key,
  }),
}));

import TasksTab, { TasksTabProps } from './TasksTab';

const renderTab = (
  props: Partial<TasksTabProps> = {},
  initialEntry = '/inbox/tasks'
) =>
  render(
    <MemoryRouter initialEntries={[initialEntry]}>
      <TasksTab {...props} />
    </MemoryRouter>
  );

describe('TasksTab', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    resolvedPayload = {};
    hookState = { items: [], isLoading: false, total: 0 };
    mockCountQueries = [
      { data: 0, isError: false },
      { data: 0, isError: false },
      { data: 0, isError: false },
    ];
    // The list fetchers resolve with a paging total (used when a test invokes the
    // captured fetchPage). Status-count totals come from the mocked useQueries.
    mockListTasks.mockResolvedValue({ paging: { total: 0 } });
    mockListVisibleTasks.mockResolvedValue({ paging: { total: 0 } });
  });

  it('shows the empty state', () => {
    renderTab();

    // Defaults to the Open filter, so the Open empty state renders.
    expect(screen.getByText('label.no-open-tasks-yet')).toBeInTheDocument();
  });

  // A failed load must not read as an empty queue.
  describe('when the task list fails to load', () => {
    it('shows a permission placeholder for a 403, with no retry', () => {
      hookState = {
        items: [],
        isLoading: false,
        total: 0,
        error: { response: { status: 403 } },
      };
      renderTab();

      expect(screen.getByText('label.access-denied')).toBeInTheDocument();
      expect(
        screen.queryByText('label.no-open-tasks-yet')
      ).not.toBeInTheDocument();
      expect(
        screen.queryByRole('button', { name: 'label.reload' })
      ).not.toBeInTheDocument();
      // Nothing can be listed or filtered, so the list column is not shown.
      expect(screen.queryByTestId('toolbar')).not.toBeInTheDocument();
      expect(
        screen.queryByTestId('inbox-tasks-scroll')
      ).not.toBeInTheDocument();
    });

    it('shows an error with a retry that reloads the list and its counts', () => {
      hookState = {
        items: [],
        isLoading: false,
        total: 0,
        error: { response: { status: 500 } },
      };
      renderTab();

      // Nothing loaded, so the error takes the whole tab like a 403 does.
      expect(screen.queryByTestId('toolbar')).not.toBeInTheDocument();

      expect(
        screen.getByText('message.something-went-wrong')
      ).toBeInTheDocument();
      expect(
        screen.queryByText('label.no-open-tasks-yet')
      ).not.toBeInTheDocument();

      fireEvent.click(screen.getByRole('button', { name: 'label.reload' }));

      expect(mockRefetch).toHaveBeenCalled();
      expect(mockInvalidateQueries).toHaveBeenCalledWith({
        queryKey: [expect.any(String)],
      });
    });

    it('keeps the toolbar when a filter hides the loaded rows and a later page fails', () => {
      hookState = {
        items: [{ id: 't2', type: 'TestCaseResolution' } as unknown as Task],
        isLoading: false,
        total: 2,
        error: { response: { status: 500 } },
      };
      renderTab();

      fireEvent.click(screen.getByTestId('toolbar-filter-tag'));

      // The user can still clear the filter that hides the loaded rows.
      expect(screen.getByTestId('toolbar')).toBeInTheDocument();
    });

    it('drops a status badge whose count failed instead of showing 0', () => {
      mockCountQueries = [
        { data: 4, isError: false },
        { isError: true },
        { data: 0, isError: false },
      ];
      renderTab();

      expect(screen.getByTestId('task-status-all')).toHaveAttribute(
        'data-badge',
        '4'
      );
      expect(screen.getByTestId('task-status-open')).not.toHaveAttribute(
        'data-badge'
      );
      expect(screen.getByTestId('task-status-closed')).toHaveAttribute(
        'data-badge',
        '0'
      );
    });
  });

  // A filter that matches nothing must not claim the queue is empty.
  it('says nothing matches a filter, and clears it on request', () => {
    hookState = {
      items: [{ id: 't2', type: 'TestCaseResolution' } as unknown as Task],
      isLoading: false,
      total: 1,
    };
    renderTab();

    fireEvent.click(screen.getByTestId('toolbar-filter-tag'));

    // Under the filters it answers, not across the empty detail pane.
    expect(
      within(screen.getByTestId('inbox-tasks-scroll')).getByTestId(
        'inbox-tasks-no-match'
      )
    ).toHaveTextContent('message.no-match-found');
    expect(
      screen.queryByText('label.no-open-tasks-yet')
    ).not.toBeInTheDocument();

    fireEvent.click(screen.getByText('label.clear-all'));

    expect(screen.getByTestId('task-t2')).toBeInTheDocument();
  });

  // Type and Status narrow loaded pages, so later pages may still match.
  it('waits for the pages still to come before saying nothing matches', () => {
    hookState = {
      items: [{ id: 't2', type: 'TestCaseResolution' } as unknown as Task],
      isLoading: false,
      total: 30,
      hasMore: true,
    };
    renderTab();

    fireEvent.click(screen.getByTestId('toolbar-filter-tag'));

    expect(
      screen.queryByTestId('inbox-tasks-no-match')
    ).not.toBeInTheDocument();
  });

  // A short narrowed list keeps the sentinel in view; the scan must end.
  it('stops paging a narrowed list after a bounded scan', () => {
    renderTab();
    const longScan = new Array(200);

    expect(capturedCanLoadMore?.(longScan)).toBe(true);

    fireEvent.click(screen.getByTestId('toolbar-filter-tag'));

    expect(capturedCanLoadMore?.(longScan)).toBe(false);
    expect(capturedCanLoadMore?.([])).toBe(true);
  });

  // The scan stopped at its cap with pages unread: matches may still exist.
  it('says only the scanned tasks lack a match, and scans further on request', () => {
    const scanned = Array.from(
      { length: 200 },
      (_, index) =>
        ({ id: `t${index}`, type: 'TestCaseResolution' } as unknown as Task)
    );
    hookState = { items: scanned, isLoading: false, total: 500, hasMore: true };
    renderTab();

    fireEvent.click(screen.getByTestId('toolbar-filter-tag'));

    expect(
      screen.getByTestId('inbox-tasks-no-match-scanned')
    ).toHaveTextContent('message.no-match-in-first-tasks');
    expect(
      screen.queryByTestId('inbox-tasks-no-match')
    ).not.toBeInTheDocument();

    fireEvent.click(screen.getByText('label.load-more'));

    expect(capturedCanLoadMore?.(scanned)).toBe(true);
  });

  // The raised cap belongs to the narrowing it was raised for.
  it('drops a raised scan cap once the filters change', () => {
    const scanned = Array.from(
      { length: 200 },
      (_, index) =>
        ({ id: `t${index}`, type: 'TestCaseResolution' } as unknown as Task)
    );
    hookState = { items: scanned, isLoading: false, total: 500, hasMore: true };
    renderTab();

    fireEvent.click(screen.getByTestId('toolbar-filter-tag'));
    fireEvent.click(screen.getByText('label.load-more'));

    expect(capturedCanLoadMore?.(scanned)).toBe(true);

    fireEvent.click(screen.getByTestId('toolbar-status-pending'));

    expect(capturedCanLoadMore?.(scanned)).toBe(false);
  });

  it('shows a task that landed on two loaded pages once', () => {
    const task = { id: 't1', type: 'TestCaseResolution' } as unknown as Task;
    hookState = { items: [task, task], isLoading: false, total: 1 };
    renderTab();

    expect(screen.getAllByTestId('task-t1')).toHaveLength(1);
  });

  it('shows the skeleton while loading', () => {
    hookState = { items: [], isLoading: true, total: 0 };
    renderTab();

    expect(screen.getAllByTestId('skeleton').length).toBeGreaterThan(0);
  });

  it('reports the in-range visible task count via onCountChange', () => {
    hookState = {
      items: [
        { id: 't1' },
        { id: 't2' },
        { id: 't3' },
        { id: 't4' },
      ] as unknown as Task[],
      isLoading: false,
      total: 4,
    };
    const onCountChange = jest.fn();

    renderTab({ onCountChange });

    expect(onCountChange).toHaveBeenCalledWith(4);
  });

  it('lists the current user’s visible Open tasks by default (no aboutEntity)', () => {
    renderTab();

    capturedFetchPage('cur');

    expect(mockListVisibleTasks).toHaveBeenCalledWith({
      statusGroup: 'open',
      fields: 'assignees,createdBy,about,comments,payload,resolution',
      limit: 25,
      after: 'cur',
      sortOrder: 'desc',
    });
    // Never the unscoped /tasks endpoint for the personal inbox.
    expect(mockListTasks).not.toHaveBeenCalled();
  });

  it('refetches visible tasks with no statusGroup when All is selected', () => {
    renderTab();

    fireEvent.click(screen.getByTestId('task-status-all'));
    capturedFetchPage('cur');

    expect(mockListVisibleTasks).toHaveBeenLastCalledWith({
      statusGroup: undefined,
      fields: 'assignees,createdBy,about,comments,payload,resolution',
      limit: 25,
      after: 'cur',
      sortOrder: 'desc',
    });
  });

  // A work queue: an open task must never age out of it.
  it('sends no date window', () => {
    renderTab();

    capturedFetchPage(undefined);

    expect(mockListVisibleTasks.mock.calls[0][0]).not.toHaveProperty('startTs');
    expect(mockListVisibleTasks.mock.calls[0][0]).not.toHaveProperty('endTs');
  });

  it('merges a custom className with the base card classes on the root', () => {
    renderTab({ className: 'tw:-mx-4' });

    const root = screen.getByTestId('inbox-tasks-tab');

    expect(root).toHaveClass('tw:-mx-4');
    expect(root).toHaveClass('tw:flex');
  });

  it('auto-selects the first task and renders its detail', () => {
    hookState = {
      items: [{ id: 't1' }, { id: 't2' }] as unknown as Task[],
      isLoading: false,
      total: 2,
    };

    renderTab();

    expect(screen.getByTestId('detail')).toHaveTextContent('t1');
  });

  // The landing page's My Tasks card links here; its task may sit past the
  // loaded page, so the selection must not fall back to the top row.
  it('opens on the task a link names, even past the loaded page', () => {
    hookState = {
      items: [{ id: 't1' }, { id: 't2' }] as unknown as Task[],
      isLoading: false,
      total: 30,
    };

    renderTab({}, '/inbox/tasks?taskId=t-elsewhere');

    expect(screen.getByTestId('detail')).toHaveTextContent('t-elsewhere');

    fireEvent.click(screen.getByTestId('task-t2'));

    expect(screen.getByTestId('detail')).toHaveTextContent('t2');
  });

  // The My Tasks card on the home page links to a task that may have been
  // resolved since the card last cached it, so the default Open tab can be
  // empty and settled when the deep link lands. The linked task's detail
  // must render; the per-status empty state moves to the list column.
  it('opens on the linked task even when the visible list is empty and settled', () => {
    hookState = { items: [] as unknown as Task[], isLoading: false, total: 0 };

    renderTab({}, '/inbox/tasks?taskId=t9');

    expect(screen.getByTestId('detail')).toHaveTextContent('t9');
    expect(
      within(screen.getByTestId('inbox-tasks-scroll')).getByTestId(
        'inbox-tasks-open-empty'
      )
    ).toBeInTheDocument();
  });

  // A narrowing that empties the list must neither drop the linked task's
  // detail nor hide why the list is empty: "no match" and its "Clear all"
  // show in the list column.
  it('keeps the linked task detail and says nothing matches when a narrowing empties the list', () => {
    hookState = {
      items: [{ id: 't1', type: 'TestCaseResolution' } as unknown as Task],
      isLoading: false,
      total: 1,
    };

    renderTab({}, '/inbox/tasks?taskId=t9');

    expect(screen.getByTestId('detail')).toHaveTextContent('t9');

    fireEvent.click(screen.getByTestId('toolbar-filter-tag'));

    const list = within(screen.getByTestId('inbox-tasks-scroll'));

    expect(screen.getByTestId('detail')).toHaveTextContent('t9');
    expect(list.getByTestId('inbox-tasks-no-match')).toBeInTheDocument();

    fireEvent.click(list.getByText('label.clear-all'));

    expect(list.queryByTestId('inbox-tasks-no-match')).not.toBeInTheDocument();
    expect(screen.getByTestId('detail')).toHaveTextContent('t9');
  });

  it('opens a linked closed task on the Closed tab, once', () => {
    resolvedPayload = { status: 'Cancelled' };
    renderTab({}, '/inbox/tasks?taskId=t9');

    fireEvent.click(screen.getByTestId('loaded'));

    expect(screen.getByTestId('task-status-closed')).toHaveAttribute(
      'data-selected',
      'true'
    );
    expect(capturedQueryKey[2]).toBe('closed');
    expect(screen.getByTestId('detail')).toHaveTextContent('t9');

    fireEvent.click(screen.getByTestId('task-status-open'));
    fireEvent.click(screen.getByTestId('loaded'));

    expect(screen.getByTestId('task-status-open')).toHaveAttribute(
      'data-selected',
      'true'
    );
    expect(screen.getByTestId('detail')).toHaveTextContent('t9');
  });

  // The notification bell can link to another task while the tab stays open.
  it('opens a second linked closed task on the Closed tab while mounted', () => {
    const FollowLink = () => {
      const navigate = useNavigate();

      return (
        <button
          data-testid="follow-link"
          onClick={() => navigate('/inbox/tasks?taskId=t8')}>
          follow
        </button>
      );
    };
    resolvedPayload = { status: 'Cancelled' };
    render(
      <MemoryRouter initialEntries={['/inbox/tasks?taskId=t9']}>
        <TasksTab />
        <FollowLink />
      </MemoryRouter>
    );

    fireEvent.click(screen.getByTestId('loaded'));
    fireEvent.click(screen.getByTestId('task-status-open'));
    fireEvent.click(screen.getByTestId('follow-link'));

    expect(screen.getByTestId('detail')).toHaveTextContent('t8');

    fireEvent.click(screen.getByTestId('loaded'));

    expect(screen.getByTestId('task-status-closed')).toHaveAttribute(
      'data-selected',
      'true'
    );
    expect(screen.getByTestId('detail')).toHaveTextContent('t8');
  });

  it('keeps the Open tab for a linked open task', () => {
    resolvedPayload = { status: 'Open' };
    renderTab({}, '/inbox/tasks?taskId=t9');

    fireEvent.click(screen.getByTestId('loaded'));

    expect(screen.getByTestId('task-status-open')).toHaveAttribute(
      'data-selected',
      'true'
    );
    expect(screen.getByTestId('detail')).toHaveTextContent('t9');
  });

  // A capped scan is the only way to reach matches on later pages, so its
  // "Load more" must stay reachable while the linked task holds the detail.
  it('keeps "Load more" reachable on a capped scan while a linked task is open', () => {
    const scanned = Array.from(
      { length: 200 },
      (_, index) =>
        ({ id: `t${index}`, type: 'TestCaseResolution' } as unknown as Task)
    );
    hookState = { items: scanned, isLoading: false, total: 500, hasMore: true };

    renderTab({}, '/inbox/tasks?taskId=linked');

    fireEvent.click(screen.getByTestId('toolbar-filter-tag'));

    const list = within(screen.getByTestId('inbox-tasks-scroll'));

    expect(screen.getByTestId('detail')).toHaveTextContent('linked');
    expect(
      list.getByTestId('inbox-tasks-no-match-scanned')
    ).toBeInTheDocument();

    fireEvent.click(list.getByText('label.load-more'));

    expect(capturedCanLoadMore?.(scanned)).toBe(true);
  });

  it('removes a resolved task and decrements the total when it leaves the filter', () => {
    hookState = {
      items: [{ id: 't1' }] as unknown as Task[],
      isLoading: false,
      total: 1,
    };

    renderTab();
    fireEvent.click(screen.getByTestId('resolve'));

    expect(mockSetItems).toHaveBeenCalled();
    expect(mockSetTotal).toHaveBeenCalled();
  });

  it('keeps an approved DAR in the Open list without decrementing the total', () => {
    hookState = {
      items: [{ id: 't1' }] as unknown as Task[],
      isLoading: false,
      total: 1,
    };
    // An approved Data Access Request stays Open (awaiting grant), so it must
    // remain in the default Open list rather than vanish then reappear.
    resolvedPayload = { status: 'Approved', type: 'DataAccessRequest' };

    renderTab();
    fireEvent.click(screen.getByTestId('resolve'));

    expect(mockSetItems).toHaveBeenCalled();
    expect(mockSetTotal).not.toHaveBeenCalled();
  });

  it('refetches the lists and invalidates the count caches after an assignee change', () => {
    hookState = {
      items: [{ id: 't1' }] as unknown as Task[],
      isLoading: false,
      total: 1,
    };

    renderTab();

    fireEvent.click(screen.getByTestId('update'));

    // A reassigned task can leave the current user's visible set, so the list
    // must re-sync with the server rather than being patched client-side.
    expect(mockInvalidateQueries).toHaveBeenCalledWith({
      queryKey: ['inbox-task-list'],
      refetchType: 'active',
    });
    expect(mockSetTotal).not.toHaveBeenCalled();
    // Both the open-task badge and the All/Open/Closed status-count caches
    // are invalidated so their React Query fetches re-run.
    expect(mockInvalidateQueries).toHaveBeenCalledWith({
      queryKey: INBOX_OPEN_TASK_COUNT_QUERY_KEY,
    });
    expect(mockInvalidateQueries).toHaveBeenCalledWith({
      queryKey: ['inbox-task-status-counts'],
    });
  });

  it('invalidates the status-count cache after a task is resolved', () => {
    hookState = {
      items: [{ id: 't1' }] as unknown as Task[],
      isLoading: false,
      total: 1,
    };

    renderTab();

    fireEvent.click(screen.getByTestId('resolve'));

    // handleResolved invalidates the status-count cache so the badges re-sync
    // instead of showing pre-resolution totals...
    expect(mockInvalidateQueries).toHaveBeenCalledWith({
      queryKey: ['inbox-task-status-counts'],
    });
    // ...and the open-task badge the Triage tab and sidebar share.
    expect(mockInvalidateQueries).toHaveBeenCalledWith({
      queryKey: INBOX_OPEN_TASK_COUNT_QUERY_KEY,
    });
    // The other status lists may now hold or miss this task; they re-read on
    // their next visit while the showing list keeps its in-place edit.
    expect(mockInvalidateQueries).toHaveBeenCalledWith({
      queryKey: ['inbox-task-list'],
      refetchType: 'none',
    });
  });

  // Each status and search is its own cached list, so switching back to one
  // reads the cache instead of refetching it.
  it('keys the list on scope, status and search', () => {
    hookState = { items: [], isLoading: false, total: 0 };

    renderTab();

    expect(capturedQueryKey).toEqual([
      'inbox-task-list',
      'me',
      'open',
      '',
      'desc',
    ]);
  });

  it('invalidates the sidebar open-task count after a task is resolved', () => {
    // The sidebar badge fetches under its own key and never unmounts, so without
    // this invalidation it keeps the pre-approval count until a navigation.
    hookState = {
      items: [{ id: 't1' }] as unknown as Task[],
      isLoading: false,
      total: 1,
    };

    renderTab();

    fireEvent.click(screen.getByTestId('resolve'));

    expect(mockInvalidateQueries).toHaveBeenCalledWith({
      queryKey: ['inbox-open-task-count'],
    });
  });

  it.each(['resolve', 'update'])(
    'marks the home page My Tasks card stale after a task %s',
    (action) => {
      // The card caches the same open tasks for its TTL, so without this a
      // return home would still offer actions on the task just handled here.
      hookState = {
        items: [{ id: 't1' }] as unknown as Task[],
        isLoading: false,
        total: 1,
      };

      renderTab();

      fireEvent.click(screen.getByTestId(action));

      expect(mockInvalidateQueries).toHaveBeenCalledWith({
        queryKey: MY_TASKS_QUERY_KEY,
      });
    }
  );

  describe('shaping the queue', () => {
    const TAG_TASK = {
      id: 't1',
      type: 'TagUpdate',
    } as unknown as Task;
    const INCIDENT_TASK = {
      id: 't2',
      type: 'TestCaseResolution',
    } as unknown as Task;

    beforeEach(() => {
      hookState = {
        items: [TAG_TASK, INCIDENT_TASK],
        isLoading: false,
        total: 2,
      };
    });

    it('groups the loaded tasks by type, most urgent type first', () => {
      renderTab();

      const headers = screen.getAllByTestId('inbox-task-group');

      expect(headers).toHaveLength(2);
      expect(headers[0]).toHaveTextContent('label.incident');
      expect(headers[1]).toHaveTextContent('label.tag');
    });

    // The server lists the tag task first, but grouping puts the incident on
    // top; opening the server's first task selected a row mid-list on reload.
    it('opens the top row of the grouped list, not the server’s first task', () => {
      renderTab();

      expect(screen.getByTestId('detail')).toHaveTextContent('t2');
    });

    // Groups sort by urgency, so one built from the newest page alone would
    // hide an older incident until the list was scrolled to its end.
    it('reads on past the screen while grouped, up to the scan cap', () => {
      hookState = { ...hookState, hasMore: true };
      renderTab();

      expect(mockLoadMore).toHaveBeenCalled();

      mockLoadMore.mockClear();
      fireEvent.click(screen.getByTestId('toolbar-group-none'));

      expect(mockLoadMore).not.toHaveBeenCalled();
    });

    // A failed page would otherwise be requested again on every settle.
    it('stops reading on after a page fails', () => {
      hookState = { ...hookState, hasMore: true, isLoadMoreError: true };
      renderTab();

      expect(mockLoadMore).not.toHaveBeenCalled();
    });

    // A filter that hides every loaded row leaves nothing to scroll, so the
    // sentinel can't retry the failed page; the list must offer it.
    it('offers a retry for a failed page under a filter that empties the list', () => {
      hookState = { ...hookState, hasMore: true, isLoadMoreError: true };
      renderTab();
      fireEvent.click(screen.getByTestId('toolbar-filter-tag'));
      fireEvent.click(screen.getByTestId('toolbar-status-pending'));

      const retry = screen.getByTestId('inbox-tasks-load-more-error');

      expect(retry).toHaveTextContent('server.entity-fetch-error');

      fireEvent.click(within(retry).getByText('label.retry'));

      expect(mockLoadMore).toHaveBeenCalledTimes(1);
    });

    it('stops reading on at the scan cap', () => {
      hookState = {
        items: Array.from(
          { length: 200 },
          (_, index) => ({ ...TAG_TASK, id: `t${index}` } as Task)
        ),
        isLoading: false,
        total: 500,
        hasMore: true,
      };
      renderTab();

      expect(mockLoadMore).not.toHaveBeenCalled();
    });

    it('marks group counts as floors while pages are still unread', () => {
      hookState = { ...hookState, hasMore: true };
      renderTab();

      expect(screen.getAllByTestId('inbox-task-group')[0]).toHaveTextContent(
        '1+'
      );
    });

    it('drops the group headers when grouping is turned off', () => {
      renderTab();

      fireEvent.click(screen.getByTestId('toolbar-group-none'));

      expect(screen.queryByTestId('inbox-task-group')).not.toBeInTheDocument();
      expect(screen.getByTestId('task-t1')).toBeInTheDocument();
      expect(screen.getByTestId('task-t2')).toBeInTheDocument();
    });

    // The scoped list endpoints have no `type` param, so the chosen types
    // narrow the pages already loaded.
    it('narrows the list to the chosen type without refetching', () => {
      renderTab();

      fireEvent.click(screen.getByTestId('toolbar-filter-tag'));

      expect(screen.getByTestId('task-t1')).toBeInTheDocument();
      expect(screen.queryByTestId('task-t2')).not.toBeInTheDocument();
      expect(capturedQueryKey).toEqual([
        'inbox-task-list',
        'me',
        'open',
        '',
        'desc',
      ]);
    });

    it('lists oldest first, under its own cache key, once asked to', () => {
      renderTab();

      fireEvent.click(screen.getByTestId('toolbar-sort-oldest'));
      capturedFetchPage();

      expect(capturedQueryKey).toEqual([
        'inbox-task-list',
        'me',
        'open',
        '',
        'asc',
      ]);
      expect(mockListVisibleTasks).toHaveBeenCalledWith(
        expect.objectContaining({ sortOrder: 'asc' })
      );
    });

    it('sends the search text to the server once typing settles', () => {
      jest.useFakeTimers();
      try {
        renderTab();

        act(() => {
          fireEvent.click(screen.getByTestId('toolbar-search'));
        });
        act(() => {
          jest.advanceTimersByTime(300);
        });
        capturedFetchPage();

        expect(mockListVisibleTasks).toHaveBeenCalledWith(
          expect.objectContaining({ q: 'customer' })
        );
      } finally {
        jest.useRealTimers();
      }
    });

    // The composed title's type words are matched against the shown title;
    // the server only gets the rest, since it never stores the title.
    it('matches a search that opens with a type title against the shown title', () => {
      jest.useFakeTimers();
      try {
        hookState = {
          items: [
            {
              id: 'inc',
              type: 'TestCaseResolution',
              about: { id: 'tc', type: 'testCase', name: 'orders_rows' },
            },
            { id: 'tag', type: 'TagUpdate', displayName: 'Tag the table' },
            // An authored title sharing the words matches whatever its type.
            {
              id: 'doc',
              type: 'DescriptionUpdate',
              displayName: 'Request TestCase docs',
            },
          ] as unknown as Task[],
          isLoading: false,
          total: 2,
        };
        renderTab();

        act(() => {
          fireEvent.click(screen.getByTestId('toolbar-search-title'));
        });
        act(() => {
          jest.advanceTimersByTime(300);
        });
        capturedFetchPage();

        expect(mockListVisibleTasks).toHaveBeenCalledWith(
          expect.objectContaining({ q: 'orders' })
        );
        expect(screen.getByTestId('task-inc')).toBeInTheDocument();
        expect(screen.getByTestId('task-doc')).toBeInTheDocument();
        expect(screen.queryByTestId('task-tag')).not.toBeInTheDocument();
      } finally {
        jest.useRealTimers();
      }
    });

    it('asks for everything again when the search is cleared', () => {
      renderTab();
      capturedFetchPage();

      expect(mockListVisibleTasks).toHaveBeenCalledWith(
        expect.objectContaining({ q: undefined })
      );
    });
  });

  describe('the Status filter', () => {
    const MINE = {
      id: 't1',
      status: 'Open',
      assignees: [{ id: 'u1' }],
    } as unknown as Task;
    const THEIRS = {
      id: 't2',
      status: 'InProgress',
      assignees: [{ id: 'u9' }],
    } as unknown as Task;

    beforeEach(() => {
      mockCurrentUserIds = new Set(['u1']);
      hookState = { items: [MINE, THEIRS], isLoading: false, total: 2 };
    });

    it('shows the whole tab until a status is chosen', () => {
      renderTab();

      expect(screen.getByTestId('task-t1')).toBeInTheDocument();
      expect(screen.getByTestId('task-t2')).toBeInTheDocument();
    });

    it('offers the Open tab only whose move it is', () => {
      renderTab();

      expect(screen.getByTestId('toolbar')).toHaveAttribute(
        'data-status-options',
        'pending-approval,in-review'
      );
    });

    it('narrows the tab to tasks waiting on the viewer', () => {
      renderTab();

      fireEvent.click(screen.getByTestId('toolbar-status-pending'));

      expect(screen.getByTestId('task-t1')).toBeInTheDocument();
      expect(screen.queryByTestId('task-t2')).not.toBeInTheDocument();
    });

    it('offers outcomes on Closed and clears the choice on a tab switch', () => {
      renderTab();

      fireEvent.click(screen.getByTestId('toolbar-status-pending'));
      fireEvent.click(screen.getByTestId('task-status-closed'));

      expect(screen.getByTestId('toolbar')).toHaveAttribute(
        'data-status-options',
        'approved,rejected'
      );
      expect(screen.getByTestId('toolbar')).toHaveAttribute('data-status', '');
    });
  });

  // The glossary Review tab: an entity's tasks, never the viewer's own Inbox.
  describe('scoped to an entity', () => {
    const ABOUT = 'svc.db.schema.table.tc';

    it('lists every task about the entity, keyed on it', async () => {
      renderTab({ aboutEntity: ABOUT });

      await capturedFetchPage(undefined);

      expect(capturedQueryKey[1]).toBe(`entity:${ABOUT}`);
      expect(mockListTasks).toHaveBeenCalledWith(
        expect.objectContaining({ aboutEntity: ABOUT, statusGroup: 'open' })
      );
      expect(mockListVisibleTasks).not.toHaveBeenCalled();
    });

    it('keeps the entity scope when a user is also given', async () => {
      renderTab({
        aboutEntity: ABOUT,
        user: { id: 'u1', name: 'alice' } as unknown as User,
      });

      await capturedFetchPage(undefined);

      expect(capturedQueryKey[1]).toBe(`entity:${ABOUT}`);
      expect(mockListTasks).toHaveBeenCalledTimes(1);
      expect(mockListTasks).toHaveBeenCalledWith(
        expect.objectContaining({ aboutEntity: ABOUT })
      );
      expect(mockListTasks).not.toHaveBeenCalledWith(
        expect.objectContaining({ createdById: 'u1' })
      );
      expect(mockListVisibleTasks).not.toHaveBeenCalled();
    });
  });

  // A feature's own queue, e.g. Collate's Context Health tasks.
  it('lists every task of one type, keyed on it', async () => {
    renderTab({ taskType: TaskEntityType.ContextHealthFix });

    await capturedFetchPage(undefined);

    expect(capturedQueryKey[1]).toBe('taskType:ContextHealthFix');
    expect(mockListTasks).toHaveBeenCalledWith(
      expect.objectContaining({
        type: TaskEntityType.ContextHealthFix,
        statusGroup: 'open',
      })
    );
    expect(mockListVisibleTasks).not.toHaveBeenCalled();
  });

  describe('scoped to a user', () => {
    const user = {
      id: 'u1',
      name: 'alice',
      teams: [{ id: 'team1', type: 'team', name: 'Finance' }],
    } as unknown as User;

    it('fetches the tasks assigned to them or their teams, or created by them', async () => {
      renderTab({ user });

      await capturedFetchPage(undefined);

      expect(capturedQueryKey[1]).toBe('user:u1');
      expect(mockListTasks).toHaveBeenCalledWith(
        expect.objectContaining({
          assignee: 'alice,Finance',
          statusGroup: 'open',
        })
      );
      expect(mockListTasks).toHaveBeenCalledWith(
        expect.objectContaining({ createdById: 'u1', statusGroup: 'open' })
      );
      expect(mockListVisibleTasks).not.toHaveBeenCalled();
    });

    it('reads "pending approval" from their side, not the viewer\'s', () => {
      renderTab({ user });

      expect(mockCurrentUserIdsFor).toHaveBeenCalledWith(user);
    });
  });

  describe('list-only layout', () => {
    beforeEach(() => {
      hookState = {
        items: [{ id: 't1' } as Task, { id: 't2' } as Task],
        isLoading: false,
        total: 2,
      };
    });

    it('opens a clicked task through onOpenTask, with no detail pane', () => {
      const onOpenTask = jest.fn();
      renderTab({ onOpenTask });

      fireEvent.click(screen.getByTestId('task-t2'));

      expect(onOpenTask).toHaveBeenCalledWith('t2');
      expect(screen.queryByTestId('detail')).not.toBeInTheDocument();
    });

    it('shows the empty state in the list', () => {
      hookState = { items: [], isLoading: false, total: 0 };
      renderTab({ onOpenTask: jest.fn() });

      expect(
        within(screen.getByTestId('inbox-tasks-scroll')).getByText(
          'label.no-open-tasks-yet'
        )
      ).toBeInTheDocument();
    });

    it("names another user in their empty state instead of 'you', keeping the status", () => {
      hookState = { items: [], isLoading: false, total: 0 };
      renderTab({
        onOpenTask: jest.fn(),
        user: { id: 'u1', name: 'alice', displayName: 'Alice Doe' } as User,
      });

      // The tab opens on Open: an empty Open list says no open tasks, not none.
      expect(
        screen.getByTestId('inbox-tasks-user-open-empty')
      ).toBeInTheDocument();
      expect(screen.getByText('label.no-open-tasks-yet')).toBeInTheDocument();
      expect(
        screen.getByText('message.user-open-tasks-empty-description')
      ).toBeInTheDocument();
      expect(
        screen.queryByText('message.tasks-open-empty-description')
      ).not.toBeInTheDocument();
    });

    // Alice may have only open tasks: her empty Closed list must not say she
    // has no tasks at all.
    it('says another user has no closed tasks on their Closed tab', () => {
      hookState = { items: [], isLoading: false, total: 0 };
      renderTab({
        onOpenTask: jest.fn(),
        user: { id: 'u1', name: 'alice', displayName: 'Alice Doe' } as User,
      });

      fireEvent.click(screen.getByTestId('task-status-closed'));

      expect(
        screen.getByTestId('inbox-tasks-user-closed-empty')
      ).toBeInTheDocument();
      expect(screen.getByText('label.no-closed-tasks-yet')).toBeInTheDocument();
      expect(screen.queryByText('label.no-tasks-yet')).not.toBeInTheDocument();
    });
  });
});
