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

import {
  act,
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import { Settings } from 'luxon';
import { Link, MemoryRouter } from 'react-router-dom';
import { EntityType } from '../../../enums/entity.enum';
import { ConversationFilterType } from '../../../generated/type/conversationFilterType';
import { getEntityActivityByFqn } from '../../../rest/activityAPI';
import { showErrorToast } from '../../../utils/ToastUtils';
import {
  getInboxDateRange,
  INBOX_DATE_RANGE_OPTIONS,
} from '../../discovery/personal-space/InboxPage/inbox.utils';
import ActivityFeedListV1New from '../ActivityFeedList/ActivityFeedListV1New.component';
import TaskListV1 from '../ActivityFeedList/TaskListV1.component';
import { ACTIVITY_PAGE_SIZE } from '../ActivityFeedProvider/useFeedLists';
import { ActivityFeedTab } from './ActivityFeedTab.component';
import {
  ActivityFeedLayoutType,
  ActivityFeedTabs,
} from './ActivityFeedTab.interface';

const mockUseFeedTasks = jest.fn();
const mockUseFeedConversations = jest.fn();
const mockTaskLoadMore = jest.fn();
const mockTaskRefetch = jest.fn();
const mockGetTaskCounts = jest.fn();
const mockGetTaskById = jest.fn();
const mockListConversations = jest.fn();
const mockUseRequiredParams = jest.fn();
const mockUseFeedActivity = jest.fn();
const mockActivityLoadMore = jest.fn();
const mockConversationLoadMore = jest.fn();
const mockSetActiveThread = jest.fn();
const mockSetActiveTask = jest.fn();
const mockSetActiveActivity = jest.fn();
let mockActivityEvents: { id: string; timestamp: number }[] = [];
let mockConversationCount = 0;
let mockActivityCount = 0;
let mockTaskListState: {
  isLoading?: boolean;
  isFetchingMore?: boolean;
  error?: { response?: { status: number } };
  hasMore?: boolean;
} = {};
let mockConversationsLoading = false;
let mockTasks: { id: string }[] = [];
let mockActivityHasMore = false;
let mockConversations: { id: string; updatedAt: number }[] = [];
let mockConversationsHasMore = false;
let mockIsAiMode = false;
let mockFqn = 'test.db.table';
let mockLocation: { pathname: string; key: string; state: unknown } = {
  pathname: '/',
  key: 'initial',
  state: null,
};

// Only useLocation is overridden; MemoryRouter and useNavigate stay real so the
// component's own navigate('.', ...) call still works.
jest.mock('react-router-dom', () => ({
  ...jest.requireActual('react-router-dom'),
  useLocation: () => mockLocation,
}));

jest.mock('../../../hooks/useApplicationStore', () => ({
  useApplicationStore: () => ({
    currentUser: { id: 'u1', name: 'admin', fullyQualifiedName: 'admin' },
  }),
}));

jest.mock('../../../hooks/authHooks', () => ({
  useAuth: () => ({ isAdminUser: false }),
}));

jest.mock('../../../hooks/useDomainStore', () => ({
  useDomainStore: (selector: (s: { activeDomain: string }) => string) =>
    selector({ activeDomain: 'All Domains' }),
}));

jest.mock('../../../hooks/useAppMode', () => ({
  useIsAiMode: () => mockIsAiMode,
}));

jest.mock('../../activity-feed/ActivityFeed/ActivityFeedEntityTab', () => ({
  __esModule: true,
  default: ({ entityLink }: { entityLink: string }) => (
    <div data-link={entityLink} data-testid="entity-activity-feed" />
  ),
}));

jest.mock('../../../hooks/useFqn', () => ({
  useFqn: () => ({ fqn: mockFqn, entityFqn: mockFqn }),
}));

jest.mock('../../../utils/useRequiredParams', () => ({
  useRequiredParams: () => mockUseRequiredParams(),
}));

const mockSelection: Record<string, { id: string } | null> = {
  selectedThread: null,
  selectedTask: null,
  selectedActivity: null,
};

jest.mock('../ActivityFeedProvider/ActivityFeedProvider', () => ({
  useActivityFeedProvider: () => ({
    ...mockSelection,
    setActiveThread: mockSetActiveThread,
    setActiveTask: mockSetActiveTask,
    userId: '',
    setActiveActivity: mockSetActiveActivity,
  }),
}));

const buildFeedList = <T,>(
  items: T[],
  {
    isLoading = false,
    isFetchingMore = false,
    error,
    hasMore = false,
  }: typeof mockTaskListState,
  loadMore = jest.fn(),
  refetch = jest.fn()
) => ({
  items,
  isLoading,
  isFetchingMore,
  isBusy: isLoading || isFetchingMore,
  error,
  hasMore,
  loadMore,
  refetch,
  prepend: jest.fn(),
});

jest.mock('../ActivityFeedProvider/useFeedLists', () => ({
  ...jest.requireActual('../ActivityFeedProvider/useFeedLists'),
  useFeedTasks: (scope: { enabled?: boolean }) => {
    mockUseFeedTasks(scope);

    return scope.enabled
      ? buildFeedList(
          mockTasks,
          mockTaskListState,
          mockTaskLoadMore,
          mockTaskRefetch
        )
      : buildFeedList([], {});
  },
  useFeedActivity: (scope: { enabled?: boolean }) => {
    mockUseFeedActivity(scope);

    return scope.enabled
      ? buildFeedList(
          mockActivityEvents,
          { hasMore: mockActivityHasMore },
          mockActivityLoadMore
        )
      : buildFeedList([], {});
  },
  useFeedConversations: (params: unknown, options: { enabled?: boolean }) => {
    mockUseFeedConversations(params, options);

    return buildFeedList(
      options.enabled ? mockConversations : [],
      {
        isLoading: Boolean(options.enabled) && mockConversationsLoading,
        hasMore: Boolean(options.enabled) && mockConversationsHasMore,
      },
      mockConversationLoadMore
    );
  },
}));

const lastTaskScope = () =>
  mockUseFeedTasks.mock.calls[mockUseFeedTasks.mock.calls.length - 1][0];

jest.mock('../../../rest/tasksAPI', () => ({
  ...jest.requireActual('../../../rest/tasksAPI'),
  getTaskCounts: (...args: unknown[]) => mockGetTaskCounts(...args),
  getTaskById: (...args: unknown[]) => mockGetTaskById(...args),
  TaskStatusGroup: { Open: 'open', Closed: 'closed' },
}));

jest.mock('../../../rest/conversationsAPI', () => ({
  listConversations: (...args: unknown[]) => mockListConversations(...args),
}));

jest.mock('../../../rest/activityAPI', () => ({
  getEntityActivityByFqn: jest.fn(),
}));

jest.mock('../../../utils/EntityDisplayPureUtils', () => ({
  getCountBadge: (count: number) => (
    <span data-testid="filter-count">{count}</span>
  ),
  getEntityUserLink: jest.fn().mockReturnValue(''),
}));

jest.mock('../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

jest.mock('../../../utils/EntityUtilClassBase', () => ({
  __esModule: true,
  default: {
    getActivityFeedTabs: jest.fn().mockReturnValue([]),
    getEntityLink: jest.fn().mockReturnValue('/entity'),
  },
}));

jest.mock('../ActivityFeedList/ActivityFeedListV1New.component', () =>
  jest
    .fn()
    .mockImplementation(({ isLoading, activityList }) => (
      <div
        data-activity-count={activityList?.length ?? 0}
        data-loading={String(isLoading)}
        data-testid="feed-list"
      />
    ))
);

jest.mock('../ActivityFeedList/TaskListV1.component', () =>
  jest
    .fn()
    .mockImplementation(
      ({
        emptyPlaceholderText,
        isLoading,
        onAfterClose,
        onTaskClick,
        taskList,
      }) => (
        <div
          data-loading={String(isLoading)}
          data-task-ids={taskList.map(({ id }: { id: string }) => id).join(',')}
          data-testid="task-list">
          <button
            aria-label="close task"
            data-testid="task-after-close"
            onClick={onAfterClose}
          />
          <button
            aria-label="pick second task"
            data-testid="task-pick-second"
            onClick={() => onTaskClick(taskList[1])}
          />
          {emptyPlaceholderText}
        </div>
      )
    )
);

jest.mock('../ActivityFeedPanel/FeedPanelBodyV1New', () =>
  jest.fn().mockReturnValue(<div data-testid="feed-panel-body" />)
);

jest.mock('../../Entity/Task/TaskTab/TaskTabNew.component', () => ({
  TaskTabNew: jest.fn().mockReturnValue(<div data-testid="task-tab-new" />),
}));

jest.mock('../../common/Loader/Loader', () =>
  jest.fn().mockReturnValue(<div data-testid="loader" />)
);

jest.mock('./activity-feed-tab.less', () => ({}));

const defaultProps = {
  entityType: EntityType.TABLE as EntityType.TABLE,
  onFeedUpdate: jest.fn(),
  layoutType: ActivityFeedLayoutType.THREE_PANEL,
};

const renderComponent = (subTab = ActivityFeedTabs.TASKS) => {
  mockUseRequiredParams.mockReturnValue({ tab: 'activity_feed', subTab });

  return render(
    <MemoryRouter>
      <ActivityFeedTab {...defaultProps} />
    </MemoryRouter>
  );
};

const renderUserComponent = (subTab = ActivityFeedTabs.TASKS) => {
  mockUseRequiredParams.mockReturnValue({ tab: 'activity_feed', subTab });

  return render(
    <MemoryRouter>
      <ActivityFeedTab
        {...defaultProps}
        columns={undefined}
        entityType={EntityType.USER}
      />
    </MemoryRouter>
  );
};

describe('ActivityFeedTab', () => {
  const realNow = Settings.now;

  beforeAll(() => {
    Settings.now = () => new Date(2026, 5, 15, 12).getTime();
  });

  afterAll(() => {
    Settings.now = realNow;
  });

  beforeEach(() => {
    jest.clearAllMocks();
    mockActivityEvents = [];
    mockConversations = [];
    mockConversationsHasMore = false;
    mockConversationCount = 0;
    mockActivityCount = 0;
    mockTaskListState = {};
    mockConversationsLoading = false;
    mockTasks = [];
    mockActivityHasMore = false;
    mockIsAiMode = false;
    mockFqn = 'test.db.table';
    mockLocation = { pathname: '/', key: 'initial', state: null };
    mockGetTaskCounts.mockResolvedValue({
      open: 0,
      inProgress: 0,
      completed: 0,
      total: 0,
    });
    mockListConversations.mockImplementation(() =>
      Promise.resolve({
        data: [],
        paging: { total: mockConversationCount },
      })
    );
    (getEntityActivityByFqn as jest.Mock).mockImplementation(() =>
      Promise.resolve({
        data: [],
        paging: { total: mockActivityCount },
      })
    );
  });

  it('draws the outer border by default', () => {
    const { container } = renderComponent();

    expect(container.querySelector('.activity-feed-tab')).toHaveClass(
      'tw:border',
      'tw:rounded-xl'
    );
  });

  it('omits the outer border when bordered is false', () => {
    mockUseRequiredParams.mockReturnValue({
      tab: 'activity_feed',
      subTab: ActivityFeedTabs.TASKS,
    });

    const { container } = render(
      <MemoryRouter>
        <ActivityFeedTab {...defaultProps} bordered={false} />
      </MemoryRouter>
    );

    const tab = container.querySelector('.activity-feed-tab');

    expect(tab).toBeInTheDocument();
    expect(tab).not.toHaveClass('tw:border');
    expect(tab).not.toHaveClass('tw:rounded-xl');
  });

  describe('Left panel navigation', () => {
    it.each([
      [ActivityFeedTabs.ALL, 'All'],
      [ActivityFeedTabs.TASKS, 'Tasks'],
      // Mentions lives under the Tasks entry in the left panel.
      [ActivityFeedTabs.MENTIONS, 'Tasks'],
    ])('marks only the %s entry as current', async (subTab, current) => {
      renderComponent(subTab);

      const nav = await screen.findByRole('navigation', {
        name: 'label.activity-feed-plural',
      });
      const all = within(nav).getByTestId('activity-feed-left-panel-all');
      const tasks = within(nav).getByTestId('activity-feed-left-panel-tasks');

      expect(all.getAttribute('aria-current')).toBe(
        current === 'All' ? 'page' : null
      );
      expect(tasks.getAttribute('aria-current')).toBe(
        current === 'Tasks' ? 'page' : null
      );
    });
  });

  describe('Sub-tab change clears the previous selection', () => {
    it.each([
      [ActivityFeedTabs.ALL, ActivityFeedTabs.TASKS],
      [ActivityFeedTabs.TASKS, ActivityFeedTabs.MENTIONS],
      [ActivityFeedTabs.MENTIONS, ActivityFeedTabs.TASKS],
    ])('leaving %s for %s', async (subTab, nextTab) => {
      const { rerender } = renderComponent(subTab);

      await screen.findByTestId('global-setting-left-panel');

      expect(mockSetActiveThread).not.toHaveBeenCalled();

      // The router lands the new sub-tab in a later render than the click.
      mockUseRequiredParams.mockReturnValue({
        tab: 'activity_feed',
        subTab: nextTab,
      });
      rerender(
        <MemoryRouter>
          <ActivityFeedTab {...defaultProps} />
        </MemoryRouter>
      );

      expect(mockSetActiveThread).toHaveBeenCalledWith();
      expect(mockSetActiveTask).toHaveBeenCalledWith();
      expect(mockSetActiveActivity).toHaveBeenCalledWith(undefined);
    });

    it('keeps the selection until the clicked sub-tab has rendered', async () => {
      renderComponent(ActivityFeedTabs.ALL);

      fireEvent.click(
        await screen.findByTestId('activity-feed-left-panel-tasks')
      );

      expect(mockSetActiveThread).not.toHaveBeenCalled();
    });

    it('keeps the list when the current sub-tab is clicked again', async () => {
      renderComponent(ActivityFeedTabs.ALL);

      fireEvent.click(
        await screen.findByTestId('activity-feed-left-panel-all')
      );

      expect(mockSetActiveThread).not.toHaveBeenCalled();
      expect(mockSetActiveActivity).not.toHaveBeenCalled();
    });
  });

  describe('Activity fetch is gated by tab', () => {
    it('does NOT read entity activity on the Tasks tab', async () => {
      renderComponent(ActivityFeedTabs.TASKS);

      await waitFor(() =>
        expect(mockUseFeedTasks).toHaveBeenCalledWith(
          expect.objectContaining({ enabled: true })
        )
      );

      expect(mockUseFeedActivity).not.toHaveBeenCalledWith(
        expect.objectContaining({ enabled: true })
      );
    });

    it('reads the entity activity in the default 30-day window on the All tab', async () => {
      renderComponent(ActivityFeedTabs.ALL);

      await waitFor(() =>
        expect(mockUseFeedActivity).toHaveBeenCalledWith(
          expect.objectContaining({
            enabled: true,
            entityType: EntityType.TABLE,
            startTs: getInboxDateRange(INBOX_DATE_RANGE_OPTIONS.last30days.days)
              .startTs,
          })
        )
      );
    });
  });

  describe('All count = conversations + activity events', () => {
    it('sums the server conversationCount and activityCount (not client-loaded length)', async () => {
      mockConversationCount = 3;
      mockActivityCount = 2;
      // Client-loaded list has fewer items than the server activity total; the
      // badge must reflect the SERVER total, so it stays correct under pagination.
      mockActivityEvents = [{ id: 'a1', timestamp: 1 }];

      renderComponent(ActivityFeedTabs.ALL);

      await waitFor(() => {
        const counts = screen
          .getAllByTestId('filter-count')
          .map((el) => el.textContent);

        // All badge must be 3 (conversations) + 2 (activity server total) = 5,
        // NOT 3 + activityEvents.length (1).
        expect(counts).toContain('5');
      });
    });

    it('counts the conversations on the entity fields too', async () => {
      renderComponent(ActivityFeedTabs.ALL);

      await waitFor(() =>
        expect(mockListConversations).toHaveBeenCalledWith(
          expect.objectContaining({ includeFields: true, limit: 1 })
        )
      );
    });
  });

  describe('User entity feed counts tolerate an empty conversation response', () => {
    it('still renders the tab when no conversations exist', async () => {
      mockListConversations.mockResolvedValue({
        data: [],
        paging: { total: 0 },
      });

      renderUserComponent(ActivityFeedTabs.TASKS);

      await waitFor(() => expect(mockListConversations).toHaveBeenCalled());

      expect(showErrorToast).not.toHaveBeenCalled();
      expect(screen.getByTestId('task-list')).toBeInTheDocument();
    });
  });

  describe('Bug 1 — feedFilter uses ActivityFeedTabs.MENTIONS enum', () => {
    it('reads the entity conversations, including those on its fields, on the All tab', async () => {
      renderComponent(ActivityFeedTabs.ALL);

      await waitFor(() =>
        expect(mockUseFeedConversations).toHaveBeenCalledWith(
          {
            entityLink: '<#E::table::test.db.table>',
            includeFields: true,
            filterType: undefined,
            userId: undefined,
            startTs: expect.any(Number),
            limit: ACTIVITY_PAGE_SIZE,
          },
          expect.objectContaining({ enabled: true })
        )
      );

      expect(lastTaskScope()).toEqual(
        expect.objectContaining({ enabled: false })
      );
    });

    it('reads the mentions of the current user when the mentions tab is active', async () => {
      renderComponent(ActivityFeedTabs.MENTIONS);

      await waitFor(() =>
        expect(mockUseFeedConversations).toHaveBeenCalledWith(
          expect.objectContaining({
            filterType: ConversationFilterType.Mentions,
            userId: 'u1',
          }),
          expect.objectContaining({ enabled: true })
        )
      );
    });

    it('reads only the open tasks of the entity when the tasks tab is active', async () => {
      renderComponent(ActivityFeedTabs.TASKS);

      await waitFor(() =>
        expect(mockUseFeedTasks).toHaveBeenCalledWith({
          filterType: undefined,
          entityType: EntityType.TABLE,
          fqn: 'test.db.table',
          taskStatusGroup: 'open',
          enabled: true,
        })
      );

      expect(mockUseFeedConversations).not.toHaveBeenCalledWith(
        expect.anything(),
        expect.objectContaining({ enabled: true })
      );
    });
  });

  describe('Loaders: a first page replaces the list, a later page extends it', () => {
    it('shows the in-list loader while the first page loads', async () => {
      mockTaskListState = { isLoading: true };
      renderComponent(ActivityFeedTabs.TASKS);

      expect(await screen.findByTestId('task-list')).toHaveAttribute(
        'data-loading',
        'true'
      );
    });

    it('keeps the rows and loads the next page from Load more', async () => {
      mockTasks = [{ id: 'loaded-task' }];
      mockTaskListState = { hasMore: true };
      renderComponent(ActivityFeedTabs.TASKS);

      fireEvent.click(await screen.findByTestId('load-more'));

      expect(mockTaskLoadMore).toHaveBeenCalledTimes(1);
      expect(screen.getByTestId('task-list')).toHaveAttribute(
        'data-loading',
        'false'
      );
    });

    it('offers no Load more once the list is whole', async () => {
      mockTasks = [{ id: 'loaded-task' }];
      renderComponent(ActivityFeedTabs.TASKS);

      await screen.findByTestId('task-list');

      expect(screen.queryByTestId('load-more')).not.toBeInTheDocument();
    });

    it('shows the loader below the rows, not in the list, while the next page loads', async () => {
      mockTasks = [{ id: 'loaded-task' }];
      mockTaskListState = { isFetchingMore: true, hasMore: true };
      renderComponent(ActivityFeedTabs.TASKS);

      expect(await screen.findByTestId('task-list')).toHaveAttribute(
        'data-loading',
        'false'
      );
      expect(screen.getAllByTestId('loader').length).toBeGreaterThan(0);
      expect(screen.queryByTestId('load-more')).not.toBeInTheDocument();
    });

    it('loads in the list while a next page is read with no rows shown yet', async () => {
      mockTaskListState = { isFetchingMore: true, hasMore: true };
      renderComponent(ActivityFeedTabs.TASKS);

      expect(await screen.findByTestId('task-list')).toHaveAttribute(
        'data-loading',
        'true'
      );
    });

    it('rereads the tasks when a task closes', async () => {
      renderComponent(ActivityFeedTabs.TASKS);

      fireEvent.click(await screen.findByTestId('task-after-close'));

      expect(mockTaskRefetch).toHaveBeenCalledTimes(1);
    });

    it('rereads the tasks when a task notification arrives for the same entity', async () => {
      const { rerender } = renderComponent(ActivityFeedTabs.TASKS);
      await screen.findByTestId('task-list');

      expect(mockTaskRefetch).not.toHaveBeenCalled();

      // Clicking a task notification for the same entity keeps the component
      // mounted and only changes location.state.
      mockLocation = {
        pathname: '/',
        key: 'after-notification',
        state: { tasksRefreshKey: 1 },
      };
      rerender(
        <MemoryRouter>
          <ActivityFeedTab {...defaultProps} />
        </MemoryRouter>
      );

      await waitFor(() => expect(mockTaskRefetch).toHaveBeenCalledTimes(1));
    });

    it('shows the loader for the new list when the sub-tab changes via the URL', async () => {
      mockTasks = [{ id: 'my-task' }];
      mockConversationsLoading = true;
      const { rerender } = renderComponent(ActivityFeedTabs.TASKS);
      await screen.findByTestId('task-list');

      // Entity pages never pass the `subTab` prop: the switch arrives as a URL param.
      mockUseRequiredParams.mockReturnValue({
        tab: 'activity_feed',
        subTab: ActivityFeedTabs.MENTIONS,
      });
      rerender(
        <MemoryRouter>
          <ActivityFeedTab {...defaultProps} />
        </MemoryRouter>
      );

      expect(await screen.findByTestId('feed-list')).toHaveAttribute(
        'data-loading',
        'true'
      );
    });
  });

  // A failed list fetch leaves the list empty; it must not read as "no tasks".
  it('offers Load more with no rows once the list stops reading on by itself', async () => {
    mockActivityHasMore = true;
    renderComponent(ActivityFeedTabs.ALL);

    fireEvent.click(await screen.findByTestId('load-more'));

    expect(mockActivityLoadMore).toHaveBeenCalledTimes(1);
  });

  it('offers no Load more under a failed list with no rows', async () => {
    mockTaskListState = { error: { response: { status: 500 } }, hasMore: true };
    renderComponent(ActivityFeedTabs.TASKS);

    await screen.findByText('message.something-went-wrong');

    expect(screen.queryByTestId('load-more')).not.toBeInTheDocument();
  });

  describe('a failed list fetch is not an empty list', () => {
    it('shows an error with a retry instead of the no-open-tasks message', async () => {
      mockTaskListState = { error: { response: { status: 500 } } };
      renderComponent(ActivityFeedTabs.TASKS);

      await waitFor(() =>
        expect(
          screen.getByText('message.something-went-wrong')
        ).toBeInTheDocument()
      );

      expect(
        screen.queryByText('message.no-open-tasks-title')
      ).not.toBeInTheDocument();
      // The error takes the whole card: no list and no right-hand panel.
      expect(screen.queryByTestId('task-list')).not.toBeInTheDocument();
      expect(screen.queryByTestId('error-placeholder')).not.toBeInTheDocument();

      fireEvent.click(screen.getByRole('button', { name: 'label.reload' }));

      expect(mockTaskRefetch).toHaveBeenCalledTimes(1);
    });

    it('keeps the loaded rows when a later page fails', async () => {
      mockTasks = [{ id: 'loaded-task' }];
      mockTaskListState = { error: { response: { status: 500 } } };
      renderComponent(ActivityFeedTabs.TASKS);

      expect(await screen.findByTestId('task-list')).toBeInTheDocument();
      expect(
        screen.queryByText('message.something-went-wrong')
      ).not.toBeInTheDocument();
    });

    it('shows a permission message without a retry for a 403', async () => {
      mockTaskListState = { error: { response: { status: 403 } } };
      renderComponent(ActivityFeedTabs.TASKS);

      await waitFor(() =>
        expect(screen.getByText('label.access-denied')).toBeInTheDocument()
      );

      expect(
        screen.queryByText('message.no-open-tasks-title')
      ).not.toBeInTheDocument();
      expect(
        screen.queryByRole('button', { name: 'label.reload' })
      ).not.toBeInTheDocument();
    });
  });

  describe('Bug 3/4 — badge and placeholder reflect taskFilter state', () => {
    it('left-panel badge shows openTaskCount in Open filter', async () => {
      mockGetTaskCounts.mockResolvedValue({
        open: 3,
        inProgress: 0,
        completed: 5,
        total: 8,
      });

      renderComponent(ActivityFeedTabs.TASKS);

      await waitFor(() => {
        const badge = screen.getByTestId('left-panel-task-count');

        expect(badge).toHaveTextContent('3');
      });
    });

    it('left-panel badge switches to closedTaskCount when Closed filter is selected', async () => {
      mockGetTaskCounts.mockResolvedValue({
        open: 3,
        inProgress: 0,
        completed: 5,
        total: 8,
      });

      renderComponent(ActivityFeedTabs.TASKS);

      await waitFor(() =>
        expect(screen.getByTestId('left-panel-task-count')).toHaveTextContent(
          '3'
        )
      );

      fireEvent.click(screen.getByTestId('user-profile-page-task-filter-icon'));

      const closedItem = await screen.findByTestId('closed-tasks');

      fireEvent.click(closedItem);

      await waitFor(() =>
        expect(screen.getByTestId('left-panel-task-count')).toHaveTextContent(
          '5'
        )
      );
    });

    it('placeholder shows open tasks message when Open filter is active', async () => {
      renderComponent(ActivityFeedTabs.TASKS);

      await waitFor(() => {
        expect(
          screen.getByText('message.no-open-tasks-title')
        ).toBeInTheDocument();
      });
    });

    it('placeholder shows closed tasks message when Closed filter is selected', async () => {
      renderComponent(ActivityFeedTabs.TASKS);

      await waitFor(() =>
        expect(
          screen.getByTestId('user-profile-page-task-filter-icon')
        ).toBeInTheDocument()
      );

      fireEvent.click(screen.getByTestId('user-profile-page-task-filter-icon'));

      const closedItem = await screen.findByTestId('closed-tasks');

      fireEvent.click(closedItem);

      await waitFor(() => {
        expect(
          screen.getByText('message.no-closed-tasks-title')
        ).toBeInTheDocument();
      });
    });

    it('reads the closed tasks once the Closed filter is selected', async () => {
      renderComponent(ActivityFeedTabs.TASKS);

      fireEvent.click(
        await screen.findByTestId('user-profile-page-task-filter-icon')
      );
      fireEvent.click(await screen.findByTestId('closed-tasks'));

      await waitFor(() =>
        expect(lastTaskScope()).toEqual(
          expect.objectContaining({ taskStatusGroup: 'closed', enabled: true })
        )
      );
    });
  });

  // A registry review links to `…/activity_feed/tasks?taskId=<id>`.
  describe('linked task', () => {
    const ABOUT_THIS_TABLE = {
      type: 'table',
      fullyQualifiedName: 'test.db.table',
    };
    const renderLinked = () => {
      mockUseRequiredParams.mockReturnValue({
        tab: 'activity_feed',
        subTab: ActivityFeedTabs.TASKS,
      });
      const ui = () => (
        <MemoryRouter
          initialEntries={['/table/t/activity_feed/tasks?taskId=t2']}>
          <ActivityFeedTab {...defaultProps} />
        </MemoryRouter>
      );
      const result = render(ui());

      return { ...result, rerenderLinked: () => result.rerender(ui()) };
    };

    it('opens on the linked task once the list loads', async () => {
      mockTaskListState = { isLoading: true };
      const { rerenderLinked } = renderLinked();

      mockTaskListState = {};
      mockTasks = [{ id: 't1' }, { id: 't2' }];
      rerenderLinked();

      await waitFor(() =>
        expect(mockSetActiveTask).toHaveBeenCalledWith({ id: 't2' })
      );

      expect(mockGetTaskById).not.toHaveBeenCalled();

      mockSetActiveTask.mockClear();
      mockTasks = [{ id: 't1' }, { id: 't2' }];
      rerenderLinked();

      expect(mockSetActiveTask).not.toHaveBeenCalled();
    });

    it('selects the review on an already loaded Tasks tab when only the query changes', async () => {
      mockUseRequiredParams.mockReturnValue({
        tab: 'activity_feed',
        subTab: ActivityFeedTabs.TASKS,
      });
      const view = () => (
        <MemoryRouter initialEntries={['/table/t/activity_feed/tasks']}>
          <Link to="?taskId=t2">Review</Link>
          <ActivityFeedTab {...defaultProps} />
        </MemoryRouter>
      );

      mockTaskListState = { isLoading: true };
      const { rerender } = render(view());
      mockTaskListState = {};
      mockTasks = [{ id: 't1' }, { id: 't2' }];
      rerender(view());

      fireEvent.click(screen.getByRole('link', { name: 'Review' }));

      await waitFor(() =>
        expect(mockSetActiveTask).toHaveBeenCalledWith({ id: 't2' })
      );

      expect(mockGetTaskById).not.toHaveBeenCalled();
    });

    it('moves to Closed when the linked task is no longer open', async () => {
      mockGetTaskById.mockResolvedValue({
        data: { id: 't2', status: 'Completed', about: ABOUT_THIS_TABLE },
      });
      mockTaskListState = { isLoading: true };
      const { rerenderLinked } = renderLinked();

      mockTaskListState = {};
      mockTasks = [{ id: 't1' }];
      rerenderLinked();

      await waitFor(() =>
        expect(lastTaskScope()).toEqual(
          expect.objectContaining({ taskStatusGroup: 'closed' })
        )
      );

      expect(mockGetTaskById).toHaveBeenCalledWith('t2', {
        fields: 'assignees,createdBy,about,comments,payload',
      });
      expect(screen.getByTestId('task-list')).toHaveAttribute(
        'data-task-ids',
        't2,t1'
      );
    });

    it('pins and selects an open linked task beyond the first page', async () => {
      const linked = { id: 't2', status: 'Open', about: ABOUT_THIS_TABLE };
      mockGetTaskById.mockResolvedValue({ data: linked });
      mockTaskListState = { isLoading: true };
      const { rerenderLinked } = renderLinked();

      mockTaskListState = {};
      mockTasks = [{ id: 't1' }, { id: 't3' }];
      rerenderLinked();

      await waitFor(() =>
        expect(mockSetActiveTask).toHaveBeenCalledWith(linked)
      );

      expect(screen.getByTestId('task-list')).toHaveAttribute(
        'data-task-ids',
        't2,t1,t3'
      );
      expect(lastTaskScope()).toEqual(
        expect.objectContaining({ taskStatusGroup: 'open' })
      );

      // Resolving it refetches Open, which must not list it again.
      fireEvent.click(screen.getByTestId('task-after-close'));

      expect(screen.getByTestId('task-list')).toHaveAttribute(
        'data-task-ids',
        't1,t3'
      );
    });

    it("does not carry a pinned task onto another asset's page", async () => {
      const linked = { id: 't2', status: 'Open', about: ABOUT_THIS_TABLE };
      mockGetTaskById.mockResolvedValueOnce({ data: linked });
      mockGetTaskById.mockReturnValue(new Promise(() => undefined));
      mockTaskListState = { isLoading: true };
      const { rerenderLinked } = renderLinked();

      mockTaskListState = {};
      mockTasks = [{ id: 't1' }];
      rerenderLinked();
      await waitFor(() =>
        expect(screen.getByTestId('task-list')).toHaveAttribute(
          'data-task-ids',
          't2,t1'
        )
      );

      mockFqn = 'other.db.table';
      mockTasks = [{ id: 't9' }];
      rerenderLinked();

      expect(screen.getByTestId('task-list')).toHaveAttribute(
        'data-task-ids',
        't9'
      );
    });

    it("never opens another asset's task", async () => {
      mockGetTaskById.mockResolvedValue({
        data: {
          id: 't2',
          status: 'Open',
          about: { type: 'table', fullyQualifiedName: 'other.db.table' },
        },
      });
      mockTaskListState = { isLoading: true };
      const { rerenderLinked } = renderLinked();

      mockTaskListState = {};
      mockTasks = [{ id: 't1' }];
      rerenderLinked();

      await waitFor(() => expect(mockGetTaskById).toHaveBeenCalled());
      await act(async () => {
        await Promise.resolve();
      });

      expect(mockSetActiveTask).not.toHaveBeenCalled();
      expect(screen.getByTestId('task-list')).toHaveAttribute(
        'data-task-ids',
        't1'
      );
    });

    it('drops a linked-task response that lands after the filter changed', async () => {
      let resolveLinked: ((value: unknown) => void) | undefined;
      mockGetTaskById.mockReturnValue(
        new Promise((resolve) => {
          resolveLinked = resolve;
        })
      );
      mockTaskListState = { isLoading: true };
      const { rerenderLinked } = renderLinked();

      mockTaskListState = {};
      mockTasks = [{ id: 't1' }];
      rerenderLinked();
      await waitFor(() => expect(mockGetTaskById).toHaveBeenCalled());

      fireEvent.click(screen.getByTestId('user-profile-page-task-filter-icon'));
      fireEvent.click(await screen.findByTestId('closed-tasks'));
      resolveLinked?.({
        data: { id: 't2', status: 'Open', about: ABOUT_THIS_TABLE },
      });
      await act(async () => {
        await Promise.resolve();
      });

      expect(mockSetActiveTask).not.toHaveBeenCalledWith(
        expect.objectContaining({ id: 't2' })
      );
      expect(screen.getByTestId('task-list')).toHaveAttribute(
        'data-task-ids',
        't1'
      );
    });

    it('keeps the task the viewer picked while the link resolved', async () => {
      let resolveLinked: ((value: unknown) => void) | undefined;
      mockGetTaskById.mockReturnValue(
        new Promise((resolve) => {
          resolveLinked = resolve;
        })
      );
      mockTaskListState = { isLoading: true };
      const { rerenderLinked } = renderLinked();

      mockTaskListState = {};
      mockTasks = [{ id: 't1' }, { id: 't3' }];
      rerenderLinked();
      await waitFor(() => expect(mockGetTaskById).toHaveBeenCalled());

      fireEvent.click(screen.getByTestId('task-pick-second'));

      expect(mockSetActiveTask).toHaveBeenCalledWith({ id: 't3' });

      mockSetActiveTask.mockClear();

      resolveLinked?.({
        data: { id: 't2', status: 'Open', about: ABOUT_THIS_TABLE },
      });
      await act(async () => {
        await Promise.resolve();
      });

      expect(mockSetActiveTask).not.toHaveBeenCalled();
      expect(screen.getByTestId('task-list')).toHaveAttribute(
        'data-task-ids',
        't1,t3'
      );
    });

    it('does not look the task up while the task list loads', async () => {
      mockTaskListState = { isLoading: true };
      renderLinked();

      await waitFor(() =>
        expect(lastTaskScope()).toEqual(
          expect.objectContaining({ enabled: true })
        )
      );

      expect(mockGetTaskById).not.toHaveBeenCalled();
      expect(mockSetActiveTask).not.toHaveBeenCalled();
    });
  });

  // AI mode, where the new Inbox lives, shows the Inbox's feed for the entity.
  describe('AI mode', () => {
    beforeEach(() => {
      mockIsAiMode = true;
    });

    it("shows the Inbox's feed for the entity the route names", async () => {
      renderComponent();

      expect(await screen.findByTestId('entity-activity-feed')).toHaveAttribute(
        'data-link',
        '<#E::table::test.db.table>'
      );
      expect(mockGetTaskCounts).not.toHaveBeenCalled();
    });

    // A profile's tab is the user's own feed, not one about them.
    it("keeps the existing tab on a user's profile", async () => {
      renderUserComponent();

      await waitFor(() => expect(mockGetTaskCounts).toHaveBeenCalled());

      expect(
        screen.queryByTestId('entity-activity-feed')
      ).not.toBeInTheDocument();
    });
  });

  describe('Date window and Load more', () => {
    const renderAt = (url: string, subTab: ActivityFeedTabs) => {
      mockUseRequiredParams.mockReturnValue({ tab: 'activity_feed', subTab });

      return render(
        <MemoryRouter initialEntries={[url]}>
          <ActivityFeedTab {...defaultProps} />
        </MemoryRouter>
      );
    };

    it('offers the date window on All and Mentions, not on Tasks', async () => {
      const { unmount } = renderAt('/', ActivityFeedTabs.ALL);

      expect(
        await screen.findByTestId('activity-date-filter')
      ).toBeInTheDocument();

      unmount();
      renderAt('/', ActivityFeedTabs.TASKS);
      await screen.findByTestId('task-list');

      expect(
        screen.queryByTestId('activity-date-filter')
      ).not.toBeInTheDocument();
    });

    it('reads the activity and conversations in the window the URL names', async () => {
      const { startTs } = getInboxDateRange(
        INBOX_DATE_RANGE_OPTIONS.last7days.days
      );
      renderAt('/?activityDate=last7days', ActivityFeedTabs.ALL);

      await waitFor(() =>
        expect(mockUseFeedActivity).toHaveBeenCalledWith(
          expect.objectContaining({ enabled: true, startTs })
        )
      );

      expect(mockUseFeedConversations).toHaveBeenCalledWith(
        expect.objectContaining({ startTs }),
        expect.anything()
      );
    });

    it('extends the activity list from Load more on All', async () => {
      mockActivityEvents = [{ id: 'a1', timestamp: 5 }];
      mockActivityHasMore = true;
      renderAt('/', ActivityFeedTabs.ALL);

      fireEvent.click(await screen.findByTestId('load-more'));

      expect(mockActivityLoadMore).toHaveBeenCalledTimes(1);
      expect(screen.getByTestId('feed-list')).toHaveAttribute(
        'data-activity-count',
        '1'
      );
    });

    it('reads more of only the list that cuts the merged feed on All', async () => {
      mockActivityEvents = [{ id: 'a1', timestamp: 5 }];
      mockActivityHasMore = true;
      mockConversations = [{ id: 'c1', updatedAt: 50 }];
      mockConversationsHasMore = true;
      renderAt('/', ActivityFeedTabs.ALL);

      fireEvent.click(await screen.findByTestId('load-more'));

      expect(mockConversationLoadMore).toHaveBeenCalledTimes(1);
      expect(mockActivityLoadMore).not.toHaveBeenCalled();
    });
  });
});

describe('ActivityFeedTab list handlers', () => {
  afterEach(() => {
    mockSelection.selectedThread = null;
    mockSelection.selectedTask = null;
  });

  it.each([
    [
      ActivityFeedTabs.ALL,
      ActivityFeedListV1New,
      ['onFeedClick', 'onActivityClick'],
    ],
    [ActivityFeedTabs.TASKS, TaskListV1, ['onTaskClick', 'onAfterClose']],
  ])(
    'keeps the list click handlers when the selection changes on %s',
    (subTab, list, handlers) => {
      const { rerender } = renderComponent(subTab);
      const before = (list as jest.Mock).mock.lastCall[0];

      mockSelection.selectedThread = { id: 'thread-2' };
      mockSelection.selectedTask = { id: 'task-2' };
      rerender(
        <MemoryRouter>
          <ActivityFeedTab {...defaultProps} />
        </MemoryRouter>
      );
      const after = (list as jest.Mock).mock.lastCall[0];

      expect(after.activeFeedId).not.toBe(before.activeFeedId);

      handlers.forEach((handler) =>
        expect(after[handler]).toBe(before[handler])
      );
    }
  );
});
