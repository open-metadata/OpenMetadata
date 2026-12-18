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
import { useQueryClient } from '@tanstack/react-query';
import {
  act,
  fireEvent,
  renderHook,
  screen,
  waitFor,
} from '@testing-library/react';
import { AxiosError } from 'axios';
import { EntityType } from '../../../enums/entity.enum';
import { FeedFilter } from '../../../enums/mydata.enum';
import { Conversation } from '../../../generated/entity/feed/conversation';
import {
  getEntityActivityByFqn,
  getUserActivity,
} from '../../../rest/activityAPI';
import { listConversations } from '../../../rest/conversationsAPI';
import {
  listMyVisibleTasks,
  listTasks,
  TaskStatusGroup,
} from '../../../rest/tasksAPI';
import { renderWithQueryClient } from '../../../test/unit/test-utils';
import { showErrorToast } from '../../../utils/ToastUtils';
import {
  ACTIVITY_PAGE_SIZE,
  FeedActivityScope,
  FeedList,
  FeedTaskListScope,
  getFeedConversationParams,
  MAX_EMPTY_PAGES_READ_ON,
  updateCachedConversations,
  updateCachedTasks,
  useFeedActivity,
  useFeedConversations,
  useFeedTasks,
  useLoadMoreWhenInView,
} from './useFeedLists';

const mockUseApplicationStore = jest.fn();
const mockUseDomainStore = jest.fn();

jest.mock('../../../hooks/useApplicationStore', () => ({
  useApplicationStore: () => mockUseApplicationStore(),
}));

jest.mock('../../../hooks/useDomainStore', () => ({
  useDomainStore: (selector: (state: { activeDomain: string }) => unknown) =>
    mockUseDomainStore(selector),
}));

jest.mock('../../../rest/tasksAPI', () => ({
  ...jest.requireActual('../../../rest/tasksAPI'),
  listTasks: jest.fn(),
  listMyVisibleTasks: jest.fn(),
  listMyAssignedTasks: jest.fn(),
  listMyCreatedTasks: jest.fn(),
}));

jest.mock('../../../rest/activityAPI', () => ({
  getEntityActivityByFqn: jest.fn(),
  getUserActivity: jest.fn(),
}));

jest.mock('../../../rest/conversationsAPI', () => ({
  listConversations: jest.fn(),
}));

jest.mock('../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

const ENTITY_FQN = 'db.schema.tbl';

const ListState = <T extends { id: string }>({
  list,
}: {
  list: FeedList<T>;
}) => (
  <>
    <button onClick={list.loadMore}>more</button>
    <output data-testid="rows">
      {list.items.map((item) => item.id).join(',')}
    </output>
    <output data-testid="loading">{String(list.isLoading)}</output>
    <output data-testid="has-more">{String(list.hasMore)}</output>
    <output data-testid="fetching-more">{String(list.isFetchingMore)}</output>
    <output data-testid="error">
      {list.error?.response?.status ?? 'none'}
    </output>
  </>
);

const TaskList = (scope: FeedTaskListScope) => (
  <ListState list={useFeedTasks(scope)} />
);

const ConversationList = ({ entityLink }: { entityLink: string }) => {
  const queryClient = useQueryClient();
  const list = useFeedConversations(
    { entityLink },
    { entityLabel: 'conversations' }
  );

  return (
    <>
      <ListState list={list} />
      <button
        onClick={() =>
          list.prepend({ id: 'new', replyCount: 0 } as Conversation)
        }>
        prepend
      </button>
      <button
        onClick={() =>
          updateCachedConversations(queryClient, (items) =>
            items.filter((item) => item.id !== 'c1')
          )
        }>
        drop c1
      </button>
    </>
  );
};

const ActivityList = (scope: FeedActivityScope) => (
  <ListState list={useFeedActivity(scope)} />
);

const TasksAndUpdater = () => {
  const queryClient = useQueryClient();

  return (
    <>
      <TaskList
        entityType={EntityType.TABLE}
        fqn={ENTITY_FQN}
        taskStatusGroup={TaskStatusGroup.Open}
      />
      <button
        onClick={() =>
          updateCachedTasks(queryClient, (tasks) =>
            tasks.map((task) => ({ ...task, id: `${task.id}-updated` }))
          )
        }>
        update tasks
      </button>
    </>
  );
};

const page = (ids: string[], after?: string) => ({
  data: ids.map((id, index) => ({ id, createdAt: index })),
  paging: { after },
});

describe('useFeedTasks', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockUseApplicationStore.mockReturnValue({
      currentUser: {
        id: 'admin-id',
        name: 'admin',
        fullyQualifiedName: 'admin',
      },
    });
    mockUseDomainStore.mockImplementation((selector) =>
      selector({ activeDomain: 'All Domains' })
    );
  });

  it('shows the first page as loading while it is pending', () => {
    (listTasks as jest.Mock).mockReturnValueOnce(new Promise(() => undefined));
    renderWithQueryClient(
      <TaskList entityType={EntityType.TABLE} fqn={ENTITY_FQN} />
    );

    expect(screen.getByTestId('loading')).toHaveTextContent('true');
  });

  it("lists the user's own tasks through the my-tasks route, status-filtered and paged", async () => {
    (listMyVisibleTasks as jest.Mock)
      .mockResolvedValueOnce(page(['t1'], 'after-234'))
      .mockResolvedValueOnce(page(['t2']));
    renderWithQueryClient(
      <TaskList
        entityType={EntityType.USER}
        filterType={FeedFilter.OWNER_OR_FOLLOWS}
        fqn="admin"
        taskStatusGroup={TaskStatusGroup.Closed}
      />
    );
    await waitFor(() =>
      expect(screen.getByTestId('rows')).toHaveTextContent('t1')
    );
    fireEvent.click(screen.getByText('more'));
    await waitFor(() =>
      expect(screen.getByTestId('rows')).toHaveTextContent('t1,t2')
    );

    expect(listMyVisibleTasks).toHaveBeenLastCalledWith(
      expect.objectContaining({ after: 'after-234', statusGroup: 'closed' })
    );
    expect(screen.getByTestId('has-more')).toHaveTextContent('false');
  });

  it('status-filters mentioned tasks like every other task branch', async () => {
    (listTasks as jest.Mock).mockResolvedValue(page([]));
    renderWithQueryClient(
      <TaskList
        filterType={FeedFilter.MENTIONS}
        taskStatusGroup={TaskStatusGroup.Open}
      />
    );

    await waitFor(() =>
      expect(listTasks).toHaveBeenCalledWith(
        expect.objectContaining({ mentionedUser: 'admin', statusGroup: 'open' })
      )
    );
  });

  it('lists the tasks about an entity, newest first', async () => {
    (listTasks as jest.Mock).mockResolvedValue({
      data: [
        { id: 'older', createdAt: 1 },
        { id: 'newer', createdAt: 2 },
      ],
      paging: {},
    });
    renderWithQueryClient(
      <TaskList entityType={EntityType.TABLE} fqn={ENTITY_FQN} />
    );

    await waitFor(() =>
      expect(screen.getByTestId('rows')).toHaveTextContent('newer,older')
    );

    expect(listTasks).toHaveBeenCalledWith(
      expect.objectContaining({ aboutEntity: ENTITY_FQN })
    );
  });

  it('does not hand-roll the domain on the request, but reloads when it changes', async () => {
    (listTasks as jest.Mock).mockResolvedValue(page(['t1']));
    const { rerender } = renderWithQueryClient(
      <TaskList entityType={EntityType.TABLE} fqn={ENTITY_FQN} />
    );
    await waitFor(() => expect(listTasks).toHaveBeenCalledTimes(1));

    expect(listTasks).not.toHaveBeenCalledWith(
      expect.objectContaining({ domain: expect.anything() })
    );

    mockUseDomainStore.mockImplementation((selector) =>
      selector({ activeDomain: 'Engineering' })
    );
    rerender(<TaskList entityType={EntityType.TABLE} fqn={ENTITY_FQN} />);

    await waitFor(() => expect(listTasks).toHaveBeenCalledTimes(2));
  });

  it('waits for the fqn of an entity-scoped list', () => {
    renderWithQueryClient(<TaskList entityType={EntityType.TABLE} />);

    expect(listTasks).not.toHaveBeenCalled();
    expect(listMyVisibleTasks).not.toHaveBeenCalled();
  });

  it('shows only the new status group after a switch, even when the old one answers late', async () => {
    let resolveOpen!: (value: unknown) => void;
    let resolveClosed!: (value: unknown) => void;
    (listTasks as jest.Mock)
      .mockReturnValueOnce(new Promise((resolve) => (resolveOpen = resolve)))
      .mockReturnValueOnce(new Promise((resolve) => (resolveClosed = resolve)));
    const { rerender } = renderWithQueryClient(
      <TaskList
        entityType={EntityType.TABLE}
        fqn={ENTITY_FQN}
        taskStatusGroup={TaskStatusGroup.Open}
      />
    );
    rerender(
      <TaskList
        entityType={EntityType.TABLE}
        fqn={ENTITY_FQN}
        taskStatusGroup={TaskStatusGroup.Closed}
      />
    );

    await act(async () => resolveClosed(page(['task-closed'], 'cursor-2')));
    await act(async () => resolveOpen(page(['task-open'], 'cursor-1')));

    await waitFor(() =>
      expect(screen.getByTestId('rows')).toHaveTextContent(/^task-closed$/)
    );

    expect(screen.getByTestId('has-more')).toHaveTextContent('true');
  });

  it('exposes a failed read as the list error, with one toast, until a read succeeds', async () => {
    (listTasks as jest.Mock)
      .mockRejectedValueOnce({ response: { status: 500 } })
      .mockResolvedValueOnce(page([]));
    const { rerender } = renderWithQueryClient(
      <TaskList
        entityType={EntityType.TABLE}
        fqn={ENTITY_FQN}
        taskStatusGroup={TaskStatusGroup.Open}
      />
    );

    await waitFor(() =>
      expect(screen.getByTestId('error')).toHaveTextContent('500')
    );

    expect(showErrorToast).toHaveBeenCalledTimes(1);

    rerender(
      <TaskList
        entityType={EntityType.TABLE}
        fqn={ENTITY_FQN}
        taskStatusGroup={TaskStatusGroup.Closed}
      />
    );

    await waitFor(() =>
      expect(screen.getByTestId('error')).toHaveTextContent('none')
    );
  });

  it('applies a cache update to the listed tasks', async () => {
    (listTasks as jest.Mock).mockResolvedValue(page(['t1']));
    renderWithQueryClient(<TasksAndUpdater />);
    await waitFor(() =>
      expect(screen.getByTestId('rows')).toHaveTextContent('t1')
    );

    fireEvent.click(screen.getByText('update tasks'));

    await waitFor(() =>
      expect(screen.getByTestId('rows')).toHaveTextContent('t1-updated')
    );
  });
});

describe('useFeedConversations', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockUseDomainStore.mockImplementation((selector) =>
      selector({ activeDomain: 'All Domains' })
    );
  });

  it('puts a new conversation first and applies cache updates', async () => {
    (listConversations as jest.Mock).mockResolvedValue({
      data: [
        { id: 'c1', replyCount: 0 },
        { id: 'c2', replyCount: 0 },
      ],
      paging: {},
    });
    renderWithQueryClient(<ConversationList entityLink="<#E::table::t>" />);
    await waitFor(() =>
      expect(screen.getByTestId('rows')).toHaveTextContent('c1,c2')
    );

    fireEvent.click(screen.getByText('prepend'));
    await waitFor(() =>
      expect(screen.getByTestId('rows')).toHaveTextContent('new,c1,c2')
    );

    fireEvent.click(screen.getByText('drop c1'));
    await waitFor(() =>
      expect(screen.getByTestId('rows')).toHaveTextContent(/^new,c2$/)
    );

    expect(listConversations).toHaveBeenCalledWith({
      entityLink: '<#E::table::t>',
      after: undefined,
    });
  });

  it('keeps a conversation posted before the first page arrives', async () => {
    const firstPage = { resolve: (_page: unknown) => undefined as void };
    (listConversations as jest.Mock)
      .mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            firstPage.resolve = resolve;
          })
      )
      .mockResolvedValueOnce({
        data: [
          { id: 'new', replyCount: 0 },
          { id: 'c1', replyCount: 0 },
        ],
        paging: {},
      });
    renderWithQueryClient(<ConversationList entityLink="<#E::table::t>" />);
    await waitFor(() => expect(listConversations).toHaveBeenCalledTimes(1));

    fireEvent.click(screen.getByText('prepend'));
    // The first read was sent before the post, so it does not have it.
    firstPage.resolve({ data: [{ id: 'c1', replyCount: 0 }], paging: {} });

    await waitFor(() =>
      expect(screen.getByTestId('rows')).toHaveTextContent(/^new,c1$/)
    );

    expect(listConversations).toHaveBeenCalledTimes(2);
    expect(showErrorToast).not.toHaveBeenCalled();
  });
});

describe('getFeedConversationParams', () => {
  it('lists the conversations about an entity, including those on its fields', () => {
    expect(
      getFeedConversationParams({ entityType: EntityType.TABLE, fqn: 'admin' })
    ).toEqual(
      expect.objectContaining({
        entityLink: '<#E::table::admin>',
        includeFields: true,
        userId: undefined,
      })
    );
  });

  it("lists a user's mentions for the profile being viewed", () => {
    expect(
      getFeedConversationParams({
        entityType: EntityType.USER,
        fqn: 'someone',
        filterType: FeedFilter.MENTIONS,
        profileUserId: 'profile-id',
        currentUserId: 'me',
      })
    ).toEqual(
      expect.objectContaining({
        entityLink: undefined,
        userId: 'profile-id',
        filterType: 'MENTIONS',
      })
    );
  });

  it('scopes a filtered entity feed to the signed-in user', () => {
    expect(
      getFeedConversationParams({
        entityType: EntityType.TABLE,
        fqn: 'admin',
        filterType: FeedFilter.OWNER_OR_FOLLOWS,
        currentUserId: 'me',
      })
    ).toEqual(expect.objectContaining({ userId: 'me' }));
  });
});

// Events newest first, one millisecond apart, ending at `oldest`.
const activityPage = (
  count: number,
  oldest: number,
  after?: string,
  prefix = 'e'
) => ({
  data: Array.from({ length: count }, (_, index) => ({
    id: `${prefix}${index}`,
    timestamp: oldest + count - 1 - index,
  })),
  paging: { after },
});

describe('useFeedActivity', () => {
  const startTs = Date.now() - 3 * 24 * 60 * 60 * 1000;

  beforeEach(() => {
    jest.clearAllMocks();
    mockUseDomainStore.mockImplementation((selector) =>
      selector({ activeDomain: 'Engineering' })
    );
  });

  it("reads an asset's activity in the window, not narrowed by the domain, and loads the page before its oldest event", async () => {
    const newest = Date.now();
    (getEntityActivityByFqn as jest.Mock)
      .mockResolvedValueOnce(
        activityPage(ACTIVITY_PAGE_SIZE, newest - 100, String(newest - 99))
      )
      .mockResolvedValueOnce({
        data: [
          { id: 'e49', timestamp: newest - 100 },
          { id: 'older', timestamp: newest - 200 },
        ],
        paging: {},
      });

    renderWithQueryClient(
      <ActivityList
        entityType={EntityType.TABLE}
        fqn={ENTITY_FQN}
        startTs={startTs}
      />
    );

    await waitFor(() =>
      expect(screen.getByTestId('has-more')).toHaveTextContent('true')
    );

    expect(getEntityActivityByFqn).toHaveBeenCalledWith(
      EntityType.TABLE,
      ENTITY_FQN,
      { startTs, limit: ACTIVITY_PAGE_SIZE, endTs: undefined }
    );

    fireEvent.click(screen.getByText('more'));

    await waitFor(() =>
      expect(screen.getByTestId('has-more')).toHaveTextContent('false')
    );

    expect(getEntityActivityByFqn).toHaveBeenLastCalledWith(
      EntityType.TABLE,
      ENTITY_FQN,
      expect.objectContaining({ endTs: newest - 99 })
    );

    const rows = screen.getByTestId('rows').textContent?.split(',') ?? [];

    expect(rows).toHaveLength(ACTIVITY_PAGE_SIZE + 1);
    expect(rows.filter((id) => id === 'e49')).toHaveLength(1);
    expect(rows.at(-1)).toBe('older');
  });

  it("reads a user's activity within the picked domain", async () => {
    (getUserActivity as jest.Mock).mockResolvedValueOnce({
      data: [],
      paging: {},
    });

    renderWithQueryClient(
      <ActivityList
        entityType={EntityType.USER}
        fqn="jane"
        startTs={startTs}
        userId="user-1"
      />
    );

    await waitFor(() =>
      expect(getUserActivity).toHaveBeenCalledWith(
        'user-1',
        expect.objectContaining({ domain: 'Engineering', startTs })
      )
    );

    expect(getEntityActivityByFqn).not.toHaveBeenCalled();
  });

  it("reads on past a user's page the server emptied, from the end time it names, without a click", async () => {
    const newest = Date.now();
    (getUserActivity as jest.Mock)
      .mockResolvedValueOnce({ data: [], paging: { after: String(newest) } })
      .mockResolvedValueOnce({
        data: [{ id: 'u1', timestamp: newest - 1 }],
        paging: {},
      });

    renderWithQueryClient(
      <ActivityList
        entityType={EntityType.USER}
        fqn="jane"
        startTs={startTs}
        userId="user-1"
      />
    );

    await waitFor(() =>
      expect(screen.getByTestId('rows')).toHaveTextContent('u1')
    );

    expect(getUserActivity).toHaveBeenCalledTimes(2);
    expect(getUserActivity).toHaveBeenLastCalledWith(
      'user-1',
      expect.objectContaining({ endTs: newest })
    );
    expect(screen.getByTestId('has-more')).toHaveTextContent('false');
  });

  it('reads past only a few empty pages by itself, then waits for Load more', async () => {
    (getUserActivity as jest.Mock).mockImplementation(
      async (_userId: string, { endTs = 1000 }: { endTs?: number }) => ({
        data: [],
        paging: { after: String(endTs - 1) },
      })
    );
    const readsWhenIdle: number[] = [];
    const IdleProbe = () => {
      const list = useFeedActivity({
        entityType: EntityType.USER,
        fqn: 'jane',
        startTs,
        userId: 'user-1',
      });
      if (!list.isBusy && list.hasMore) {
        readsWhenIdle.push((getUserActivity as jest.Mock).mock.calls.length);
      }

      return <ListState list={list} />;
    };

    renderWithQueryClient(<IdleProbe />);

    await waitFor(() => expect(readsWhenIdle.length).toBeGreaterThan(0));

    expect(readsWhenIdle[0]).toBe(MAX_EMPTY_PAGES_READ_ON + 1);

    fireEvent.click(screen.getByText('more'));

    await waitFor(() =>
      expect(readsWhenIdle.at(-1)).toBe(MAX_EMPTY_PAGES_READ_ON + 2)
    );

    expect(getUserActivity).toHaveBeenCalledTimes(MAX_EMPTY_PAGES_READ_ON + 2);
  });

  it('stops reading on past empty pages once the list is disabled', async () => {
    let resolveSecond!: (value: unknown) => void;
    (getUserActivity as jest.Mock)
      .mockResolvedValueOnce({ data: [], paging: { after: '200' } })
      .mockReturnValueOnce(
        new Promise((resolve) => {
          resolveSecond = resolve;
        })
      );
    const scope = {
      entityType: EntityType.USER,
      fqn: 'jane',
      startTs,
      userId: 'user-1',
    };

    const { rerender } = renderWithQueryClient(<ActivityList {...scope} />);

    await waitFor(() => expect(getUserActivity).toHaveBeenCalledTimes(2));

    rerender(<ActivityList {...scope} enabled={false} />);
    await act(async () => {
      resolveSecond({ data: [], paging: { after: '100' } });
    });

    await waitFor(() =>
      expect(screen.getByTestId('fetching-more')).toHaveTextContent('false')
    );

    expect(getUserActivity).toHaveBeenCalledTimes(2);
  });

  it('stops reading on past an emptied page once the next read fails', async () => {
    (getUserActivity as jest.Mock)
      .mockResolvedValueOnce({ data: [], paging: { after: '100' } })
      .mockRejectedValueOnce(new Error('failed'));

    renderWithQueryClient(
      <ActivityList
        entityType={EntityType.USER}
        fqn="jane"
        startTs={startTs}
        userId="user-1"
      />
    );

    await waitFor(() => expect(showErrorToast).toHaveBeenCalledTimes(1));

    expect(getUserActivity).toHaveBeenCalledTimes(2);
  });

  it('ends at a page that names no next end time', async () => {
    (getEntityActivityByFqn as jest.Mock).mockResolvedValueOnce(
      activityPage(ACTIVITY_PAGE_SIZE, Date.now() - 100)
    );

    renderWithQueryClient(
      <ActivityList
        entityType={EntityType.TABLE}
        fqn={ENTITY_FQN}
        startTs={startTs}
      />
    );

    await waitFor(() =>
      expect(screen.getByTestId('rows').textContent?.split(',')).toHaveLength(
        ACTIVITY_PAGE_SIZE
      )
    );

    expect(screen.getByTestId('has-more')).toHaveTextContent('false');
  });

  it('waits for the user a user page lists', () => {
    renderWithQueryClient(
      <ActivityList entityType={EntityType.USER} fqn="jane" startTs={startTs} />
    );

    expect(getUserActivity).not.toHaveBeenCalled();
  });

  it('shows one toast for a failed read', async () => {
    (getEntityActivityByFqn as jest.Mock).mockRejectedValueOnce(
      new Error('failed')
    );

    renderWithQueryClient(
      <ActivityList
        entityType={EntityType.TABLE}
        fqn={ENTITY_FQN}
        startTs={startTs}
      />
    );

    await waitFor(() => expect(showErrorToast).toHaveBeenCalledTimes(1));
  });
});

describe('getFeedConversationParams window', () => {
  it('lists the conversations updated since the window starts', () => {
    expect(
      getFeedConversationParams({
        entityType: EntityType.TABLE,
        fqn: ENTITY_FQN,
        startTs: 1000,
      })
    ).toEqual(expect.objectContaining({ startTs: 1000 }));
  });
});

describe('useLoadMoreWhenInView', () => {
  const loadMore = jest.fn();

  it('reads the next page once the list end is in view', () => {
    renderHook(() =>
      useLoadMoreWhenInView({ hasMore: true, isBusy: false, loadMore }, true)
    );

    expect(loadMore).toHaveBeenCalledTimes(1);
  });

  it('does not re-read a failed page on its own', () => {
    const { rerender } = renderHook(
      ({ isBusy }) =>
        useLoadMoreWhenInView(
          {
            error: new AxiosError('failed'),
            hasMore: true,
            isBusy,
            loadMore,
          },
          true
        ),
      { initialProps: { isBusy: true } }
    );
    rerender({ isBusy: false });

    expect(loadMore).not.toHaveBeenCalled();
  });
});
