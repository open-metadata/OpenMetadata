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

import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import {
  act,
  fireEvent,
  render,
  screen,
  waitFor,
} from '@testing-library/react';
import { Profiler } from 'react';
import { ActivityEvent } from '../../../generated/entity/activity/activityEvent';
import { Conversation } from '../../../generated/entity/feed/conversation';
import { Task } from '../../../generated/entity/tasks/task';
import { ReactionType } from '../../../generated/type/reaction';
import {
  DummyActivityCommentComponent,
  DummyActivityDrawerComponent,
  DummyActivityReactionComponent,
  DummyActivityReactionSyncComponent,
  DummyActivityReplyEditComponent,
  DummyChildrenComponent,
  DummyChildrenDeletePostComponent,
  DummyConversationReactionComponent,
  DummyEntityActivityFeedComponent,
  DummySetActiveActivityComponent,
} from '../../../mocks/ActivityFeedProvider.mock';
import { mockUserData } from '../../../mocks/MyDataPage.mock';
import {
  addActivityReaction,
  createActivityReply,
  getEntityActivityByFqn,
  listActivityReplies,
  removeActivityReaction,
} from '../../../rest/activityAPI';
import {
  addConversationReaction,
  addConversationReplyReaction,
  createConversationReply,
  deleteConversation,
  deleteConversationReply,
  listConversationReplies,
  listConversations,
  patchConversationReply,
} from '../../../rest/conversationsAPI';
import { addTaskComment, listMyVisibleTasks } from '../../../rest/tasksAPI';
import { renderWithQueryClient } from '../../../test/unit/test-utils';
import { showErrorToast } from '../../../utils/ToastUtils';
import ActivityFeedProvider, {
  useActivityFeedActions,
  useActivityFeedProvider,
} from './ActivityFeedProvider';
import { useFeedActions } from './useFeedActions';
import { useFeedTasks } from './useFeedLists';

const mockUseApplicationStore = jest.fn(() => ({
  currentUser: mockUserData,
}));
const mockUseDomainStore = jest.fn((selector) =>
  selector({ activeDomain: 'All Domains' })
);

jest.mock('../../../hooks/useApplicationStore', () => ({
  useApplicationStore: () => mockUseApplicationStore(),
}));

jest.mock('../../../hooks/useDomainStore', () => ({
  useDomainStore: (selector: (state: { activeDomain: string }) => unknown) =>
    mockUseDomainStore(selector),
}));

let mockIsAiMode = false;

jest.mock('../../../hooks/useAppMode', () => ({
  useIsAiMode: () => mockIsAiMode,
}));

jest.mock('../ActivityFeedDrawer/ActivityFeedDrawer', () =>
  jest.fn().mockImplementation(() => <p>ActivityFeedDrawer</p>)
);

jest.mock('../../activity-feed/ConversationDrawer/ConversationDrawer', () =>
  jest
    .fn()
    .mockImplementation(({ activity, conversation }) => (
      <p data-testid="conversation-drawer">
        {activity?.id ?? conversation?.id}
      </p>
    ))
);

jest.mock('../../../rest/activityAPI', () => ({
  addActivityReaction: jest.fn().mockResolvedValue({
    id: 'activity-123',
    reactions: [{ reactionType: 'thumbsUp', user: { id: 'user-1' } }],
  }),
  createActivityReply: jest.fn(),
  getEntityActivityByFqn: jest.fn().mockResolvedValue({ data: [], paging: {} }),
  getUserActivity: jest.fn().mockResolvedValue({ data: [], paging: {} }),
  listActivityReplies: jest
    .fn()
    .mockResolvedValue({ data: [], paging: { total: 0 } }),
  removeActivityReaction: jest.fn().mockResolvedValue(undefined),
}));

jest.mock('../../../rest/conversationsAPI', () => ({
  addConversationReaction: jest.fn(),
  addConversationReplyReaction: jest.fn(),
  createConversationReply: jest.fn(),
  deleteConversation: jest.fn(),
  deleteConversationReply: jest.fn(),
  getConversation: jest.fn(),
  listConversationReplies: jest.fn(),
  listConversations: jest.fn().mockResolvedValue({ data: [], paging: {} }),
  patchConversation: jest.fn(),
  patchConversationReply: jest.fn(),
  removeConversationReaction: jest.fn(),
  removeConversationReplyReaction: jest.fn(),
}));

jest.mock('../../../rest/tasksAPI', () => ({
  addTaskComment: jest.fn(),
  getTaskById: jest.fn(),
  listMyAssignedTasks: jest.fn().mockResolvedValue({ data: [], paging: {} }),
  listMyCreatedTasks: jest.fn().mockResolvedValue({ data: [], paging: {} }),
  listMyVisibleTasks: jest.fn().mockResolvedValue({ data: [], paging: {} }),
  listTasks: jest.fn().mockResolvedValue({ data: [], paging: {} }),
  TaskEntityType: {
    TestCaseResolution: 'TestCaseResolution',
  },
  TaskStatusGroup: {
    Closed: 'closed',
    Open: 'open',
  },
}));

jest.mock('../../../utils/EntityPureUtils', () => ({
  getEntityFeedLink: jest.fn().mockReturnValue('<#E::table::admin>'),
}));

jest.mock('../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

const activity: ActivityEvent = {
  id: 'activity-123',
  timestamp: 1234567890,
  eventType: 'entityUpdated' as ActivityEvent['eventType'],
  actor: { id: 'user-1', type: 'user', name: 'testuser' },
  entity: { id: 'entity-1', type: 'table', name: 'testTable' },
  about: '<#E::table::test>',
  summary: 'Updated tags',
  reactions: [],
};

const activityReply = {
  id: 'reply-1',
  conversationId: activity.id,
  author: { id: 'user-1', type: 'user', name: 'admin' },
  message: 'Test comment',
  createdAt: 123,
  updatedAt: 123,
};

describe('ActivityFeedProvider', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockIsAiMode = false;
    mockUseDomainStore.mockImplementation((selector) =>
      selector({ activeDomain: 'All Domains' })
    );
    mockUseApplicationStore.mockReturnValue({
      currentUser: {
        ...mockUserData,
        name: 'admin',
        fullyQualifiedName: 'admin',
      },
    });
    (listActivityReplies as jest.Mock).mockResolvedValue({
      data: [],
      paging: { total: 0 },
    });
    (listConversations as jest.Mock).mockResolvedValue({
      data: [],
      paging: {},
    });
  });

  it('posts a conversation reply and shows it in the cached conversation list', async () => {
    (listConversations as jest.Mock).mockResolvedValue({
      data: [{ id: '123', replyCount: 0, replies: [] }],
      paging: {},
    });
    (createConversationReply as jest.Mock).mockResolvedValue(activityReply);

    renderWithQueryClient(
      <ActivityFeedProvider>
        <DummyChildrenComponent />
      </ActivityFeedProvider>
    );

    await waitFor(() =>
      expect(screen.getByTestId('conversation-rows')).toHaveTextContent('123:0')
    );

    fireEvent.click(screen.getByTestId('post-feed'));

    await waitFor(() =>
      expect(screen.getByTestId('conversation-rows')).toHaveTextContent('123:1')
    );

    expect(createConversationReply).toHaveBeenCalledWith('123', {
      message: 'New Post Feed added',
    });
  });

  it('deletes roots and replies through conversation routes', async () => {
    (listConversations as jest.Mock).mockResolvedValue({
      data: [
        { id: '123', replyCount: 0, replies: [] },
        { id: '789', replyCount: 0, replies: [] },
      ],
      paging: {},
    });
    (deleteConversation as jest.Mock).mockResolvedValue({ id: '123' });
    const { rerender } = renderWithQueryClient(
      <ActivityFeedProvider>
        <DummyChildrenComponent />
      </ActivityFeedProvider>
    );

    await waitFor(() =>
      expect(screen.getByTestId('conversation-rows')).toHaveTextContent(
        '123:0,789:0'
      )
    );

    fireEvent.click(screen.getByTestId('delete-feed'));

    await waitFor(() =>
      expect(screen.getByTestId('conversation-rows')).toHaveTextContent(
        /^789:0$/
      )
    );

    expect(deleteConversation).toHaveBeenCalledWith('123');

    rerender(
      <ActivityFeedProvider>
        <DummyChildrenDeletePostComponent />
      </ActivityFeedProvider>
    );
    fireEvent.click(screen.getByTestId('delete-feed'));

    await waitFor(() =>
      expect(deleteConversationReply).toHaveBeenCalledWith('123', '456')
    );
  });

  it('uses dedicated activity reaction routes', async () => {
    (addActivityReaction as jest.Mock).mockResolvedValue(activity);
    (removeActivityReaction as jest.Mock).mockResolvedValue(activity);

    renderWithQueryClient(
      <ActivityFeedProvider>
        <DummyActivityReactionComponent />
      </ActivityFeedProvider>
    );
    fireEvent.click(screen.getByTestId('add-reaction'));
    fireEvent.click(screen.getByTestId('remove-reaction'));

    await waitFor(() => {
      expect(addActivityReaction).toHaveBeenCalledWith(
        'activity-123',
        ReactionType.ThumbsUp
      );
      expect(removeActivityReaction).toHaveBeenCalledWith(
        'activity-123',
        ReactionType.ThumbsUp
      );
    });
  });

  it('loads replies by ActivityEvent ID when an activity opens', async () => {
    (listActivityReplies as jest.Mock).mockResolvedValue({
      data: [activityReply],
      paging: { total: 1 },
    });

    renderWithQueryClient(
      <ActivityFeedProvider>
        <DummySetActiveActivityComponent activity={activity} />
      </ActivityFeedProvider>
    );
    fireEvent.click(screen.getByTestId('set-active'));

    await waitFor(() => {
      expect(listActivityReplies).toHaveBeenCalledWith(activity.id, {
        limit: 100,
      });
      expect(screen.getByTestId('activity-reply-count')).toHaveTextContent('1');
    });
  });

  it("loads every page of an activity's replies, past the first 100", async () => {
    (listActivityReplies as jest.Mock)
      .mockResolvedValueOnce({
        data: [{ ...activityReply, id: 'reply-page-1' }],
        paging: { after: 'cursor-2' },
      })
      .mockResolvedValueOnce({
        data: [{ ...activityReply, id: 'reply-page-2' }],
        paging: {},
      });

    renderWithQueryClient(
      <ActivityFeedProvider>
        <DummySetActiveActivityComponent activity={activity} />
      </ActivityFeedProvider>
    );
    fireEvent.click(screen.getByTestId('set-active'));

    await waitFor(() =>
      expect(screen.getByTestId('activity-reply-count')).toHaveTextContent('2')
    );

    expect(listActivityReplies).toHaveBeenLastCalledWith(activity.id, {
      limit: 100,
      after: 'cursor-2',
    });
  });

  it('posts the first activity reply exactly once and renders it once', async () => {
    (createActivityReply as jest.Mock).mockResolvedValue(activityReply);

    renderWithQueryClient(
      <ActivityFeedProvider>
        <DummySetActiveActivityComponent activity={activity} />
        <DummyActivityCommentComponent activity={activity} />
      </ActivityFeedProvider>
    );
    fireEvent.click(screen.getByTestId('set-active'));
    await waitFor(() => expect(listActivityReplies).toHaveBeenCalledTimes(1));
    fireEvent.click(screen.getByTestId('post-comment'));

    await waitFor(() =>
      expect(screen.getByTestId('activity-reply-count')).toHaveTextContent('1')
    );

    expect(createActivityReply).toHaveBeenCalledTimes(1);
    expect(createActivityReply).toHaveBeenCalledWith(activity.id, {
      message: 'Test comment',
    });
    expect(listConversations).not.toHaveBeenCalled();
  });

  it('keeps a posted reply when the initial activity reply request resolves later', async () => {
    let resolveReplies!: (value: unknown) => void;
    (listActivityReplies as jest.Mock).mockReturnValueOnce(
      new Promise((resolve) => {
        resolveReplies = resolve;
      })
    );
    (createActivityReply as jest.Mock).mockResolvedValue(activityReply);

    renderWithQueryClient(
      <ActivityFeedProvider>
        <DummySetActiveActivityComponent activity={activity} />
        <DummyActivityCommentComponent activity={activity} />
      </ActivityFeedProvider>
    );
    fireEvent.click(screen.getByTestId('set-active'));
    await waitFor(() => expect(listActivityReplies).toHaveBeenCalledTimes(1));
    fireEvent.click(screen.getByTestId('post-comment'));

    await waitFor(() =>
      expect(screen.getByTestId('activity-reply-count')).toHaveTextContent('1')
    );

    await act(async () => {
      resolveReplies({ data: [], paging: { total: 0 } });
    });

    expect(screen.getByTestId('activity-reply-count')).toHaveTextContent('1');
  });

  it('uses the same single POST for subsequent activity replies', async () => {
    (listActivityReplies as jest.Mock).mockResolvedValue({
      data: [activityReply],
      paging: { total: 1 },
    });
    (createActivityReply as jest.Mock).mockResolvedValue({
      ...activityReply,
      id: 'reply-2',
    });

    renderWithQueryClient(
      <ActivityFeedProvider>
        <DummySetActiveActivityComponent activity={activity} />
        <DummyActivityCommentComponent activity={activity} />
      </ActivityFeedProvider>
    );
    fireEvent.click(screen.getByTestId('set-active'));
    await waitFor(() =>
      expect(screen.getByTestId('activity-reply-count')).toHaveTextContent('1')
    );
    fireEvent.click(screen.getByTestId('post-comment'));

    await waitFor(() =>
      expect(screen.getByTestId('activity-reply-count')).toHaveTextContent('2')
    );

    expect(createActivityReply).toHaveBeenCalledTimes(1);
    expect(createActivityReply).toHaveBeenCalledWith(activity.id, {
      message: 'Test comment',
    });
  });

  it('updates an activity reply in place after the drawer becomes active', async () => {
    (listActivityReplies as jest.Mock).mockResolvedValue({
      data: [activityReply],
      paging: { total: 1 },
    });
    (patchConversationReply as jest.Mock).mockResolvedValue({
      ...activityReply,
      message: 'Edited comment',
    });

    renderWithQueryClient(
      <ActivityFeedProvider>
        <DummySetActiveActivityComponent activity={activity} />
        <DummyActivityReplyEditComponent activity={activity} />
      </ActivityFeedProvider>
    );
    fireEvent.click(screen.getByTestId('set-active'));
    await waitFor(() =>
      expect(screen.getByTestId('activity-reply-messages')).toHaveTextContent(
        'Test comment'
      )
    );
    fireEvent.click(screen.getByTestId('edit-activity-reply'));

    await waitFor(() =>
      expect(screen.getByTestId('activity-reply-messages')).toHaveTextContent(
        /^Edited comment$/
      )
    );

    expect(patchConversationReply).toHaveBeenCalledWith(
      activity.id,
      activityReply.id,
      [{ op: 'replace', path: '/message', value: 'Edited comment' }]
    );
    expect(listActivityReplies).toHaveBeenCalledTimes(1);
  });

  it('removes a deleted activity reply in place', async () => {
    (listActivityReplies as jest.Mock).mockResolvedValue({
      data: [activityReply],
      paging: { total: 1 },
    });
    (deleteConversationReply as jest.Mock).mockResolvedValue(undefined);

    renderWithQueryClient(
      <ActivityFeedProvider>
        <DummySetActiveActivityComponent activity={activity} />
        <DummyActivityReplyEditComponent activity={activity} />
      </ActivityFeedProvider>
    );
    fireEvent.click(screen.getByTestId('set-active'));
    await waitFor(() =>
      expect(screen.getByTestId('activity-reply-count')).toHaveTextContent('1')
    );
    fireEvent.click(screen.getByTestId('delete-activity-reply'));

    await waitFor(() =>
      expect(screen.getByTestId('activity-reply-count')).toHaveTextContent('0')
    );

    expect(deleteConversationReply).toHaveBeenCalledWith(
      activity.id,
      activityReply.id
    );
  });

  it('writes a reaction into the cached activity list', async () => {
    (getEntityActivityByFqn as jest.Mock).mockResolvedValueOnce({
      data: [activity],
      paging: {},
    });
    (addActivityReaction as jest.Mock).mockResolvedValueOnce({
      ...activity,
      reactions: [
        {
          reactionType: ReactionType.ThumbsUp,
          user: { id: 'user-1', type: 'user' },
        },
      ],
    });

    renderWithQueryClient(
      <ActivityFeedProvider>
        <DummyEntityActivityFeedComponent />
        <DummyActivityReactionComponent />
      </ActivityFeedProvider>
    );

    expect(
      await screen.findByTestId('entity-activity-reactions')
    ).toHaveTextContent('0');

    fireEvent.click(screen.getByTestId('add-reaction'));

    await waitFor(() =>
      expect(screen.getByTestId('entity-activity-reactions')).toHaveTextContent(
        '1'
      )
    );
  });

  it('syncs the selected activity when its reaction changes', async () => {
    (getEntityActivityByFqn as jest.Mock).mockResolvedValueOnce({
      data: [activity],
      paging: {},
    });
    (addActivityReaction as jest.Mock).mockResolvedValueOnce({
      ...activity,
      reactions: [
        {
          reactionType: ReactionType.ThumbsUp,
          user: { id: 'user-1', type: 'user' },
        },
      ],
    });

    renderWithQueryClient(
      <ActivityFeedProvider>
        <DummyActivityReactionSyncComponent />
      </ActivityFeedProvider>
    );

    await waitFor(() =>
      expect(screen.getByTestId('select-activity')).toBeEnabled()
    );
    fireEvent.click(screen.getByTestId('select-activity'));

    await waitFor(() =>
      expect(
        screen.getByTestId('selected-activity-reactions')
      ).toHaveTextContent('0')
    );

    fireEvent.click(screen.getByTestId('react'));

    await waitFor(() =>
      expect(
        screen.getByTestId('selected-activity-reactions')
      ).toHaveTextContent('1')
    );
  });

  it('clears the selected activity and replies when set to undefined', async () => {
    (listActivityReplies as jest.Mock).mockResolvedValueOnce({
      data: [activityReply],
      paging: { total: 1 },
    });

    const { rerender } = renderWithQueryClient(
      <ActivityFeedProvider>
        <DummySetActiveActivityComponent activity={activity} />
      </ActivityFeedProvider>
    );
    fireEvent.click(screen.getByTestId('set-active'));

    await waitFor(() =>
      expect(screen.getByTestId('activity-reply-count')).toHaveTextContent('1')
    );

    rerender(
      <ActivityFeedProvider>
        <DummySetActiveActivityComponent activity={undefined} />
      </ActivityFeedProvider>
    );
    fireEvent.click(screen.getByTestId('set-active'));

    await waitFor(() => {
      expect(screen.getByTestId('selected-activity-id')).toHaveTextContent(
        'none'
      );
      expect(screen.getByTestId('activity-reply-count')).toHaveTextContent('0');
    });
  });

  // The entity Activity tab's side panel reads the same selection the drawer
  // opens on, so closing the drawer must not empty the panel.
  it('keeps the activity and its replies selected when its drawer closes', async () => {
    mockIsAiMode = true;
    (listActivityReplies as jest.Mock).mockResolvedValue({
      data: [activityReply],
      paging: { total: 1 },
    });

    renderWithQueryClient(
      <ActivityFeedProvider>
        <DummyActivityDrawerComponent
          activity={activity}
          thread={{ id: 'thread-1' } as Conversation}
        />
      </ActivityFeedProvider>
    );
    fireEvent.click(screen.getByTestId('open-activity-drawer'));

    await waitFor(() =>
      expect(screen.getByTestId('activity-reply-count')).toHaveTextContent('1')
    );

    expect(await screen.findByTestId('conversation-drawer')).toHaveTextContent(
      activity.id
    );

    fireEvent.click(screen.getByTestId('hide-drawer'));

    expect(screen.getByTestId('drawer-open')).toHaveTextContent('false');
    expect(screen.queryByTestId('conversation-drawer')).not.toBeInTheDocument();
    expect(screen.getByTestId('selected-activity-id')).toHaveTextContent(
      activity.id
    );
    expect(screen.getByTestId('activity-reply-count')).toHaveTextContent('1');
  });

  // Closing keeps the activity selected, so reopening must still fetch: a
  // failed first fetch, or replies posted meanwhile, would otherwise stay hidden.
  it('refetches the replies when the selected activity drawer reopens', async () => {
    (listActivityReplies as jest.Mock)
      .mockRejectedValueOnce(new Error('network'))
      .mockResolvedValueOnce({ data: [activityReply], paging: { total: 1 } });

    renderWithQueryClient(
      <ActivityFeedProvider>
        <DummyActivityDrawerComponent
          activity={activity}
          thread={{ id: 'thread-1' } as Conversation}
        />
      </ActivityFeedProvider>
    );
    fireEvent.click(screen.getByTestId('open-activity-drawer'));
    await waitFor(() => expect(listActivityReplies).toHaveBeenCalledTimes(1));

    expect(screen.getByTestId('activity-reply-count')).toHaveTextContent('0');

    fireEvent.click(screen.getByTestId('hide-drawer'));
    fireEvent.click(screen.getByTestId('open-activity-drawer'));

    await waitFor(() =>
      expect(screen.getByTestId('activity-reply-count')).toHaveTextContent('1')
    );

    expect(listActivityReplies).toHaveBeenCalledTimes(2);
  });

  // Each list-mode ConversationDrawer mounts its own provider; a later one
  // must not reuse the replies an earlier one cached.
  it('reads the replies again when a newly mounted provider opens the same activity', async () => {
    const queryClient = new QueryClient({
      defaultOptions: { queries: { retry: false, gcTime: Infinity } },
    });
    const renderProvider = (key: string) => (
      <QueryClientProvider client={queryClient}>
        <ActivityFeedProvider key={key}>
          <DummyActivityDrawerComponent
            activity={activity}
            thread={{ id: 'thread-1' } as Conversation}
          />
        </ActivityFeedProvider>
      </QueryClientProvider>
    );
    const { rerender } = render(renderProvider('first'));
    fireEvent.click(screen.getByTestId('open-activity-drawer'));
    await waitFor(() => expect(listActivityReplies).toHaveBeenCalledTimes(1));

    rerender(renderProvider('second'));
    fireEvent.click(screen.getByTestId('open-activity-drawer'));

    await waitFor(() => expect(listActivityReplies).toHaveBeenCalledTimes(2));
  });

  it.each([
    [true, 'a task', 'task'],
    [false, 'a task', 'task'],
    [false, 'an activity', 'activity'],
  ])(
    'opens the feed drawer, not the conversation drawer, for %s (AI mode: %s)',
    async (isAiMode, _label, kind) => {
      mockIsAiMode = isAiMode;
      const Opener = () => {
        const { showTaskDrawer, showActivityDrawer } = useActivityFeedActions();

        return (
          <button
            data-testid="open"
            onClick={() =>
              kind === 'task'
                ? showTaskDrawer({ id: 'task-1' } as Task)
                : showActivityDrawer(activity)
            }>
            open
          </button>
        );
      };

      renderWithQueryClient(
        <ActivityFeedProvider>
          <Opener />
        </ActivityFeedProvider>
      );
      fireEvent.click(screen.getByTestId('open'));

      expect(await screen.findByText('ActivityFeedDrawer')).toBeInTheDocument();
      expect(
        screen.queryByTestId('conversation-drawer')
      ).not.toBeInTheDocument();
    }
  );

  it('opens the classic feed drawer for a conversation outside AI mode', async () => {
    renderWithQueryClient(
      <ActivityFeedProvider>
        <DummyActivityDrawerComponent
          activity={activity}
          thread={{ id: 'thread-1' } as Conversation}
        />
      </ActivityFeedProvider>
    );
    fireEvent.click(screen.getByTestId('open-thread-drawer'));

    expect(await screen.findByText('ActivityFeedDrawer')).toBeInTheDocument();
    expect(screen.queryByTestId('conversation-drawer')).not.toBeInTheDocument();
  });

  // The drawer shows an activity ahead of a thread.
  it('drops the selected activity when a conversation drawer opens', async () => {
    mockIsAiMode = true;
    renderWithQueryClient(
      <ActivityFeedProvider>
        <DummyActivityDrawerComponent
          activity={activity}
          thread={{ id: 'thread-1' } as Conversation}
        />
      </ActivityFeedProvider>
    );
    fireEvent.click(screen.getByTestId('open-activity-drawer'));
    fireEvent.click(screen.getByTestId('hide-drawer'));
    fireEvent.click(screen.getByTestId('open-thread-drawer'));

    await waitFor(() =>
      expect(screen.getByTestId('selected-activity-id')).toHaveTextContent(
        'none'
      )
    );

    expect(screen.getByTestId('drawer-open')).toHaveTextContent('true');
    expect(await screen.findByTestId('conversation-drawer')).toHaveTextContent(
      'thread-1'
    );
  });

  it("reads a conversation thread's replies page by page", async () => {
    (listConversationReplies as jest.Mock)
      .mockResolvedValueOnce({ data: [], paging: { after: 'cursor-2' } })
      .mockResolvedValueOnce({ data: [], paging: {} });

    renderWithQueryClient(
      <ActivityFeedProvider>
        <DummyActivityDrawerComponent
          activity={activity}
          thread={
            {
              id: 'thread-1',
              replyCount: 150,
              replies: [],
            } as unknown as Conversation
          }
        />
      </ActivityFeedProvider>
    );
    fireEvent.click(screen.getByTestId('open-thread-drawer'));

    await waitFor(() =>
      expect(listConversationReplies).toHaveBeenLastCalledWith('thread-1', {
        limit: 100,
        after: 'cursor-2',
      })
    );
    await waitFor(() =>
      expect(screen.getByTestId('replies-complete')).toHaveTextContent('true')
    );
  });

  it('keeps the replies loading while a conversation drawer fetches them', async () => {
    (listConversationReplies as jest.Mock).mockReturnValue(
      new Promise(() => undefined)
    );

    renderWithQueryClient(
      <ActivityFeedProvider>
        <DummyActivityDrawerComponent
          activity={activity}
          thread={
            {
              id: 'thread-1',
              replyCount: 10,
              replies: [],
            } as unknown as Conversation
          }
        />
      </ActivityFeedProvider>
    );
    fireEvent.click(screen.getByTestId('open-thread-drawer'));

    await waitFor(() =>
      expect(listConversationReplies).toHaveBeenCalledWith('thread-1', {
        limit: 100,
      })
    );

    expect(screen.getByTestId('posts-loading')).toHaveTextContent('true');
    expect(screen.getByTestId('replies-complete')).toHaveTextContent('false');
  });

  it("does not count a conversation's replies as read when reading them fails", async () => {
    (listConversationReplies as jest.Mock).mockRejectedValueOnce(
      new Error('boom')
    );

    renderWithQueryClient(
      <ActivityFeedProvider>
        <DummyActivityDrawerComponent
          activity={activity}
          thread={
            {
              id: 'thread-1',
              replyCount: 12,
              replies: [activityReply],
            } as unknown as Conversation
          }
        />
      </ActivityFeedProvider>
    );
    fireEvent.click(screen.getByTestId('open-thread-drawer'));

    await waitFor(() =>
      expect(screen.getByTestId('posts-loading')).toHaveTextContent('false')
    );

    expect(listConversationReplies).toHaveBeenCalledTimes(1);
    expect(screen.getByTestId('replies-complete')).toHaveTextContent('false');
    expect(screen.getByTestId('activity-reply-count')).toHaveTextContent('1');
  });

  it('reads no replies for a conversation whose row already holds them all', async () => {
    const replies = [1, 2, 3, 4].map((index) => ({
      ...activityReply,
      id: `reply-${index}`,
    }));

    renderWithQueryClient(
      <ActivityFeedProvider>
        <DummyActivityDrawerComponent
          activity={activity}
          thread={
            {
              id: 'thread-1',
              replyCount: 4,
              replies,
            } as unknown as Conversation
          }
        />
      </ActivityFeedProvider>
    );
    fireEvent.click(screen.getByTestId('open-thread-drawer'));

    expect(screen.getByTestId('activity-reply-count')).toHaveTextContent('4');
    expect(screen.getByTestId('posts-loading')).toHaveTextContent('false');
    expect(screen.getByTestId('replies-complete')).toHaveTextContent('true');
    expect(listConversationReplies).not.toHaveBeenCalled();
  });

  describe('updateReactions rejection handling', () => {
    const conversationReaction = {
      id: 'feed-thread',
      reactions: [
        { reactionType: ReactionType.ThumbsUp, user: { id: 'user-1' } },
      ],
    };

    it('shows an error toast when addConversationReaction rejects (thread)', async () => {
      const error = new Error('boom');
      (addConversationReaction as jest.Mock).mockRejectedValueOnce(error);

      renderWithQueryClient(
        <ActivityFeedProvider>
          <DummyConversationReactionComponent />
        </ActivityFeedProvider>
      );
      fireEvent.click(screen.getByTestId('add-conversation-reaction'));

      await waitFor(() => expect(showErrorToast).toHaveBeenCalledWith(error));
    });

    it('shows an error toast when addConversationReplyReaction rejects (reply)', async () => {
      const error = new Error('boom');
      (addConversationReplyReaction as jest.Mock).mockRejectedValueOnce(error);

      renderWithQueryClient(
        <ActivityFeedProvider>
          <DummyConversationReactionComponent />
        </ActivityFeedProvider>
      );
      fireEvent.click(screen.getByTestId('add-reply-reaction'));

      await waitFor(() => expect(showErrorToast).toHaveBeenCalledWith(error));
    });

    it('does not toast when a conversation reaction succeeds (no double-toast)', async () => {
      (addConversationReaction as jest.Mock).mockResolvedValueOnce(
        conversationReaction
      );

      renderWithQueryClient(
        <ActivityFeedProvider>
          <DummyConversationReactionComponent />
        </ActivityFeedProvider>
      );
      fireEvent.click(screen.getByTestId('add-conversation-reaction'));

      await waitFor(() =>
        expect(screen.getByTestId('reaction-call-status')).toHaveTextContent(
          'done'
        )
      );

      expect(showErrorToast).not.toHaveBeenCalled();
    });

    it('swallows the rejection so the awaiting caller observes a resolved promise', async () => {
      const error = new Error('boom');
      (addConversationReaction as jest.Mock).mockRejectedValueOnce(error);

      renderWithQueryClient(
        <ActivityFeedProvider>
          <DummyConversationReactionComponent />
        </ActivityFeedProvider>
      );
      fireEvent.click(screen.getByTestId('add-conversation-reaction'));

      await waitFor(() => expect(showErrorToast).toHaveBeenCalledWith(error));

      expect(screen.getByTestId('reaction-call-status')).toHaveTextContent(
        'done'
      );
    });
  });
});

const USER_A = { id: 'user-a', name: 'userA', type: 'user' };

const TASK_ASSIGNED_TO_USER_AND_TEAM = {
  id: 'task-reassign',
  createdAt: 1,
  assignees: [USER_A, { id: 'team-b', name: 'teamB', type: 'team' }],
} as Task;

const getAssigneeNames = (task?: Task) =>
  (task?.assignees ?? []).map((assignee) => assignee.name).join(',');

const TaskReassignConsumer = () => {
  const { selectedTask, setActiveTask } = useActivityFeedProvider();
  const { updateTask, postFeed } = useFeedActions();
  const { items: tasks } = useFeedTasks({});

  return (
    <>
      <button onClick={() => setActiveTask(tasks[0])}>open</button>
      <button
        onClick={() =>
          updateTask({
            ...TASK_ASSIGNED_TO_USER_AND_TEAM,
            assignees: [USER_A],
          })
        }>
        reassign
      </button>
      <button
        onClick={() =>
          updateTask({ id: 'other-task', assignees: [] } as unknown as Task)
        }>
        update other
      </button>
      <button onClick={() => postFeed('A comment', 'other-task', true)}>
        comment other
      </button>
      <output data-testid="list-assignees">{getAssigneeNames(tasks[0])}</output>
      <output data-testid="selected-assignees">
        {getAssigneeNames(selectedTask)}
      </output>
    </>
  );
};

describe('updateTask keeps the open task drawer in sync', () => {
  const renderAndOpenTask = async () => {
    (listMyVisibleTasks as jest.Mock).mockResolvedValue({
      data: [TASK_ASSIGNED_TO_USER_AND_TEAM],
      paging: {},
    });

    renderWithQueryClient(
      <ActivityFeedProvider>
        <TaskReassignConsumer />
      </ActivityFeedProvider>
    );

    await waitFor(() =>
      expect(screen.getByTestId('list-assignees')).toHaveTextContent(
        'userA,teamB'
      )
    );
    fireEvent.click(screen.getByText('open'));

    expect(screen.getByTestId('selected-assignees')).toHaveTextContent(
      'userA,teamB'
    );
  };

  it('shows the saved assignees in both the list and the open drawer', async () => {
    await renderAndOpenTask();

    fireEvent.click(screen.getByText('reassign'));

    expect(screen.getByTestId('list-assignees')).toHaveTextContent(/^userA$/);
    expect(screen.getByTestId('selected-assignees')).toHaveTextContent(
      /^userA$/
    );
  });

  it('leaves the open drawer alone when a different task is updated', async () => {
    await renderAndOpenTask();

    fireEvent.click(screen.getByText('update other'));

    expect(screen.getByTestId('selected-assignees')).toHaveTextContent(
      'userA,teamB'
    );
  });

  it('leaves the open drawer alone when a different task is commented on', async () => {
    (addTaskComment as jest.Mock).mockResolvedValueOnce({
      id: 'other-task',
      assignees: [],
    });
    await renderAndOpenTask();

    await act(async () => {
      fireEvent.click(screen.getByText('comment other'));
    });

    expect(addTaskComment).toHaveBeenCalledWith('other-task', 'A comment');
    expect(screen.getByTestId('selected-assignees')).toHaveTextContent(
      'userA,teamB'
    );
  });
});

const SelectionReader = () => {
  const { selectedActivity, isDrawerOpen } = useActivityFeedProvider();

  return (
    <output data-testid="selection">
      {`${selectedActivity?.id ?? 'none'}:${isDrawerOpen}`}
    </output>
  );
};

describe('a selection-only consumer', () => {
  it('does not re-render when the replies load or a reply is posted', async () => {
    let resolveReplies!: (value: unknown) => void;
    (listActivityReplies as jest.Mock).mockReturnValueOnce(
      new Promise((resolve) => {
        resolveReplies = resolve;
      })
    );
    (createActivityReply as jest.Mock).mockResolvedValue({
      ...activityReply,
      id: 'reply-2',
    });
    const onRender = jest.fn();

    renderWithQueryClient(
      <ActivityFeedProvider>
        <Profiler id="selection" onRender={onRender}>
          <SelectionReader />
        </Profiler>
        <DummySetActiveActivityComponent activity={activity} />
        <DummyActivityCommentComponent activity={activity} />
      </ActivityFeedProvider>
    );
    fireEvent.click(screen.getByTestId('set-active'));
    await waitFor(() => expect(listActivityReplies).toHaveBeenCalledTimes(1));

    expect(screen.getByTestId('selection')).toHaveTextContent(
      `${activity.id}:false`
    );

    const rendersOnSelect = onRender.mock.calls.length;

    await act(async () => {
      resolveReplies({ data: [activityReply], paging: { total: 1 } });
    });
    await waitFor(() =>
      expect(screen.getByTestId('activity-reply-count')).toHaveTextContent('1')
    );
    fireEvent.click(screen.getByTestId('post-comment'));
    await waitFor(() =>
      expect(screen.getByTestId('activity-reply-count')).toHaveTextContent('2')
    );

    expect(onRender).toHaveBeenCalledTimes(rendersOnSelect);
  });
});

const CardActionsReader = () => {
  useActivityFeedActions();
  useFeedActions();

  return <span />;
};

describe('a card that reads only the drawer actions', () => {
  it('does not re-render when the selection changes', async () => {
    (listActivityReplies as jest.Mock).mockResolvedValue({
      data: [activityReply],
      paging: { total: 1 },
    });
    const onRender = jest.fn();

    renderWithQueryClient(
      <ActivityFeedProvider>
        <Profiler id="card" onRender={onRender}>
          <CardActionsReader />
        </Profiler>
        <DummySetActiveActivityComponent activity={activity} />
      </ActivityFeedProvider>
    );
    fireEvent.click(screen.getByTestId('set-active'));
    await waitFor(() =>
      expect(screen.getByTestId('activity-reply-count')).toHaveTextContent('1')
    );

    expect(screen.getByTestId('selected-activity-id')).toHaveTextContent(
      activity.id
    );
    expect(onRender).toHaveBeenCalledTimes(1);
  });
});
