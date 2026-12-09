/*
 *  Copyright 2023 Collate.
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
import { AxiosError } from 'axios';
import { Operation } from 'fast-json-patch';
import { isEqual } from 'lodash';
import {
  createContext,
  lazy,
  ReactNode,
  useCallback,
  useContext,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { DEFAULT_DOMAIN_VALUE } from '../../../constants/constants';
import { POST_FEED_PAGE_COUNT } from '../../../constants/Feeds.constants';
import { ReactionOperation } from '../../../enums/reactions.enum';
import { ActivityEvent } from '../../../generated/entity/activity/activityEvent';
import {
  Conversation,
  ConversationReply,
} from '../../../generated/entity/feed/conversation';
import { ReactionType } from '../../../generated/type/reaction';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { useDomainStore } from '../../../hooks/useDomainStore';
import {
  addActivityReaction,
  createActivityReply,
  getEntityActivityByFqn,
  getUserActivity,
  removeActivityReaction,
} from '../../../rest/activityAPI';
import {
  addConversationReaction,
  addConversationReplyReaction,
  createConversationReply,
  deleteConversation,
  deleteConversationReply,
  getConversation,
  patchConversation,
  patchConversationReply,
  removeConversationReaction,
  removeConversationReplyReaction,
} from '../../../rest/conversationsAPI';
import { addTaskComment, getTaskById, Task } from '../../../rest/tasksAPI';
import { showErrorToast } from '../../../utils/ToastUtils';
import withSuspenseFallback from '../../AppRouter/withSuspenseFallback';
import { listAllThreadReplies } from '../../discovery/personal-space/InboxPage/useActivityReplies';
import { withReply } from './ActivityFeedProvider.utils';
import { ActivityFeedProviderContextType } from './ActivityFeedProviderContext.interface';
import { updateCachedConversations, updateCachedTasks } from './useFeedLists';
const ActivityFeedDrawer = withSuspenseFallback(
  lazy(() => import('../ActivityFeedDrawer/ActivityFeedDrawer'))
);

interface Props {
  children: ReactNode;
  // To override current userId in case of User profile page
  // Will update logic to ser userID from props later
  user?: string;
}

export const ActivityFeedContext = createContext(
  {} as ActivityFeedProviderContextType
);

/** Swaps a refreshed task into a list by id. */
const replaceTaskById = (tasks: Task[], fresh: Task) =>
  tasks.map((task) => (task.id === fresh.id ? fresh : task));

const ActivityFeedProvider = ({ children, user }: Props) => {
  const { t } = useTranslation();
  // For activity events (entity changes)
  const [activityEvents, setActivityEvents] = useState<ActivityEvent[]>([]);
  const [selectedActivity, setSelectedActivity] = useState<ActivityEvent>();
  const [activityReplies, setActivityReplies] = useState<ConversationReply[]>(
    []
  );
  const activityReplyRequest = useRef(0);
  const [isActivityLoading, setIsActivityLoading] = useState(false);
  const [selectedThread, setSelectedThread] = useState<Conversation>();
  const [selectedTask, setSelectedTask] = useState<Task>();
  // The task and conversation lists live in React Query (useFeedLists); a change
  // made here is written into every cached list.
  const queryClient = useQueryClient();
  const setTasks = useCallback(
    (update: (tasks: Task[]) => Task[]) =>
      updateCachedTasks(queryClient, update),
    [queryClient]
  );
  const setEntityThread = useCallback(
    (update: (conversations: Conversation[]) => Conversation[]) =>
      updateCachedConversations(queryClient, update),
    [queryClient]
  );
  const [isPostsLoading, setIsPostsLoading] = useState(false);
  const [isDrawerOpen, setIsDrawerOpen] = useState(false);

  const { currentUser } = useApplicationStore();
  const activeDomain = useDomainStore((state) => state.activeDomain);

  const fetchPostsFeed = useCallback(async (active: Conversation) => {
    if (
      active.replyCount > POST_FEED_PAGE_COUNT &&
      active.replies?.length !== active.replyCount
    ) {
      setIsPostsLoading(true);
      try {
        const replies = await listAllThreadReplies({
          conversationId: active.id,
        });
        setSelectedThread((pre) =>
          pre?.id === active.id ? { ...active, replies } : pre
        );
      } finally {
        setIsPostsLoading(false);
      }
    }
  }, []);

  const setActiveThread = useCallback(
    (active?: Conversation) => {
      setSelectedThread(active);
      active && fetchPostsFeed(active);
    },
    [fetchPostsFeed]
  );

  const setActiveTask = useCallback((active?: Task) => {
    setSelectedTask(active);
  }, []);

  const updateTask = useCallback(
    (task: Task) => {
      setTasks((prev) => replaceTaskById(prev, task));
      // The open drawer renders selectedTask, not the list row.
      setSelectedTask((current) => (current?.id === task.id ? task : current));
    },
    [setTasks]
  );

  const fetchUpdatedThread = useCallback(
    async (id: string, isTask?: boolean) => {
      try {
        if (isTask) {
          const res = await getTaskById(id, {
            fields: 'assignees,createdBy,about,comments,payload',
          });
          updateTask(res.data);
        } else {
          const conversation = await getConversation(id);
          setSelectedThread(conversation);
          setEntityThread((prev) =>
            prev.map((item) => (item.id === id ? conversation : item))
          );
        }
      } catch {
        // no need to show error toast
      }
    },
    [setEntityThread, updateTask]
  );

  // Here value is the post message and id can be thread id or post id.
  const postFeed = useCallback(
    async (value: string, id: string, isTask?: boolean) => {
      if (!currentUser) {
        return;
      }

      try {
        if (isTask) {
          const updatedTask = await addTaskComment(id, value);
          setActiveTask(updatedTask);
          setTasks((prev) =>
            prev.map((task) => (task.id === id ? updatedTask : task))
          );
        } else {
          const reply = await createConversationReply(id, { message: value });
          setSelectedThread((current) =>
            current?.id === id ? withReply(current, reply) : current
          );
          setEntityThread((current) =>
            current.map((conversation) =>
              conversation.id === id
                ? withReply(conversation, reply, POST_FEED_PAGE_COUNT)
                : conversation
            )
          );
        }
      } catch (error) {
        showErrorToast(
          error as AxiosError,
          t('server.add-entity-error', {
            entity: t('label.conversation'),
          })
        );
      }
    },
    [currentUser, setActiveTask, setEntityThread, setTasks, t]
  );

  const deleteFeed = useCallback(
    async (threadId: string, postId: string, isThread: boolean) => {
      if (isThread) {
        const data = await deleteConversation(threadId);
        setEntityThread((prev) =>
          prev.filter((thread) => thread.id !== data.id)
        );
        setSelectedThread((current) =>
          current?.id === data.id ? undefined : current
        );
      } else {
        await deleteConversationReply(threadId, postId);
        const withoutReply = (conversation: Conversation) => ({
          ...conversation,
          replies: (conversation.replies ?? []).filter(
            (reply) => reply.id !== postId
          ),
          replyCount: Math.max(0, conversation.replyCount - 1),
        });
        setEntityThread((current) =>
          current.map((conversation) =>
            conversation.id === threadId
              ? withoutReply(conversation)
              : conversation
          )
        );
        setSelectedThread((current) =>
          current?.id === threadId ? withoutReply(current) : current
        );
        setActivityReplies((current) =>
          current.filter((reply) => reply.id !== postId)
        );
      }
    },
    [setEntityThread]
  );

  const updateThreadHandler = useCallback(
    async (threadId: string, data: Operation[]) => {
      try {
        const res = await patchConversation(threadId, data);
        setEntityThread((prevData) =>
          prevData.map((thread) => {
            if (isEqual(threadId, thread.id)) {
              return res;
            } else {
              return thread;
            }
          })
        );
        setSelectedThread((current) =>
          current?.id === threadId ? res : current
        );
      } catch (err) {
        showErrorToast(err as AxiosError);
      }
    },
    [setEntityThread]
  );

  const updatePostHandler = useCallback(
    async (threadId: string, postId: string, data: Operation[]) => {
      try {
        const res = await patchConversationReply(threadId, postId, data);
        const updateReplies = (replies?: ConversationReply[]) =>
          (replies ?? []).map((reply) => (reply.id === postId ? res : reply));
        setEntityThread((prevData) =>
          prevData.map((thread) => {
            if (isEqual(threadId, thread.id)) {
              return { ...thread, replies: updateReplies(thread.replies) };
            } else {
              return thread;
            }
          })
        );
        setSelectedThread((current) =>
          current?.id === threadId
            ? { ...current, replies: updateReplies(current.replies) }
            : current
        );
        setActivityReplies(updateReplies);
      } catch (err) {
        showErrorToast(err as AxiosError);
      }
    },
    [setEntityThread]
  );

  const updateFeed = useCallback(
    async (
      threadId: string,
      postId: string,
      isThread: boolean,
      data: Operation[]
    ) => {
      if (isThread) {
        await updateThreadHandler(threadId, data).catch(() => {
          // ignore since error is displayed in toast in the parent promise.
        });
      } else {
        await updatePostHandler(threadId, postId, data).catch(() => {
          // ignore since error is displayed in toast in the parent promise.
        });
      }
    },
    [updatePostHandler, updateThreadHandler]
  );

  const updateReactions = useCallback(
    async (
      post: Conversation | ConversationReply,
      feedId: string,
      isThread: boolean,
      reactionType: ReactionType,
      reactionOperation: ReactionOperation
    ) => {
      try {
        if (isThread) {
          const conversation =
            reactionOperation === ReactionOperation.ADD
              ? await addConversationReaction(feedId, reactionType)
              : await removeConversationReaction(feedId, reactionType);
          setEntityThread((current) =>
            current.map((item) => (item.id === feedId ? conversation : item))
          );
          setSelectedThread((current) =>
            current?.id === feedId ? conversation : current
          );

          return;
        }

        const reply =
          reactionOperation === ReactionOperation.ADD
            ? await addConversationReplyReaction(feedId, post.id, reactionType)
            : await removeConversationReplyReaction(
                feedId,
                post.id,
                reactionType
              );
        const updateReplies = (replies?: ConversationReply[]) =>
          (replies ?? []).map((item) => (item.id === reply.id ? reply : item));
        setEntityThread((current) =>
          current.map((conversation) =>
            conversation.id === feedId
              ? {
                  ...conversation,
                  replies: updateReplies(conversation.replies),
                }
              : conversation
          )
        );
        setSelectedThread((current) =>
          current?.id === feedId
            ? { ...current, replies: updateReplies(current.replies) }
            : current
        );
        setActivityReplies(updateReplies);
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    },
    [setEntityThread]
  );

  const updateActivityReaction = useCallback(
    async (
      activityId: string,
      reactionType: ReactionType,
      reactionOperation: ReactionOperation
    ) => {
      try {
        let updatedActivity: ActivityEvent;
        if (reactionOperation === ReactionOperation.ADD) {
          updatedActivity = await addActivityReaction(activityId, reactionType);
        } else {
          await removeActivityReaction(activityId, reactionType);
          const currentActivity = activityEvents.find(
            (a) => a.id === activityId
          );
          updatedActivity = {
            ...currentActivity,
            reactions: (currentActivity?.reactions ?? []).filter(
              (r) =>
                !(
                  r.reactionType === reactionType &&
                  r.user?.id === currentUser?.id
                )
            ),
          } as ActivityEvent;
        }

        setActivityEvents((prev) =>
          prev.map((a) => (a.id === activityId ? updatedActivity : a))
        );
        // Keep the right-panel copy in sync, else its reactions go stale when
        // toggled from either the list card or the panel itself.
        setSelectedActivity((prev) =>
          prev?.id === activityId ? updatedActivity : prev
        );
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    },
    [activityEvents, currentUser?.id]
  );

  const showTaskDrawer = useCallback(
    (task: Task) => {
      setIsDrawerOpen(true);
      setActiveTask(task);
      setSelectedThread(undefined);
      setSelectedActivity(undefined);
    },
    [setActiveTask]
  );

  const setActiveActivity = useCallback(async (activity?: ActivityEvent) => {
    const requestId = activityReplyRequest.current + 1;
    activityReplyRequest.current = requestId;
    setSelectedActivity(activity);
    setActivityReplies([]);

    if (!activity) {
      setIsPostsLoading(false);

      return;
    }

    setIsPostsLoading(true);
    try {
      const replies = await listAllThreadReplies({ activityId: activity.id });
      if (activityReplyRequest.current === requestId) {
        setActivityReplies((current) => {
          const currentIds = new Set(current.map((reply) => reply.id));

          return [
            ...replies.filter((reply) => !currentIds.has(reply.id)),
            ...current,
          ];
        });
      }
    } catch {
      // The request starts from an empty list; retain replies posted while it was pending.
    } finally {
      if (activityReplyRequest.current === requestId) {
        setIsPostsLoading(false);
      }
    }
  }, []);

  // The drawer shows an activity ahead of a thread, and closing it keeps the
  // activity selected, so opening a conversation drops it here. Dropped first:
  // clearing an activity turns the replies loading state off, which would
  // otherwise hide the thread's own fetch.
  const showDrawer = useCallback(
    (thread: Conversation) => {
      setIsDrawerOpen(true);
      void setActiveActivity();
      setActiveThread(thread);
      setSelectedTask(undefined);
    },
    [setActiveThread, setActiveActivity]
  );

  const showActivityDrawer = useCallback(
    (activity: ActivityEvent) => {
      setIsDrawerOpen(true);
      setSelectedThread(undefined);
      setSelectedTask(undefined);
      setActiveActivity(activity);
    },
    [setActiveActivity]
  );

  const postActivityComment = useCallback(
    async (message: string, activity: ActivityEvent) => {
      try {
        const reply = await createActivityReply(activity.id, { message });
        setActivityReplies((current) => [
          ...current.filter((item) => item.id !== reply.id),
          reply,
        ]);
      } catch (err) {
        showErrorToast(err as AxiosError);
      }
    },
    []
  );
  // Leaves the selection alone: the entity Activity tab's side panel shows the
  // same thread or activity the drawer opened on.
  const hideDrawer = useCallback(() => {
    setIsDrawerOpen(false);
  }, []);

  const fetchEntityActivityHandler = useCallback(
    async (
      entityType: string,
      fqn: string,
      params?: { days?: number; limit?: number }
    ) => {
      setIsActivityLoading(true);
      try {
        // An asset's own activity is not narrowed by the pick, like its tasks.
        const { data } = await getEntityActivityByFqn(entityType, fqn, params);
        setActivityEvents(data);
      } catch (err) {
        showErrorToast(err as AxiosError);
      } finally {
        setIsActivityLoading(false);
      }
    },
    []
  );

  const fetchUserActivityHandler = useCallback(
    async (userId: string, params?: { days?: number; limit?: number }) => {
      setIsActivityLoading(true);
      try {
        const domain =
          activeDomain !== DEFAULT_DOMAIN_VALUE ? activeDomain : undefined;
        const { data } = await getUserActivity(userId, { ...params, domain });
        setActivityEvents(data);
      } catch (err) {
        showErrorToast(err as AxiosError);
      } finally {
        setIsActivityLoading(false);
      }
    },
    [activeDomain]
  );

  const activityFeedContextValues = useMemo(() => {
    return {
      selectedThread,
      selectedTask,
      isDrawerOpen,
      isActivityLoading,
      isPostsLoading,
      deleteFeed,
      postFeed,
      postActivityComment,
      updateFeed,
      updateReactions,
      showDrawer,
      showTaskDrawer,
      showActivityDrawer,
      hideDrawer,
      setActiveThread,
      setActiveTask,
      setActiveActivity,
      updateTask,
      userId: user ?? currentUser?.id ?? '',
      fetchUpdatedThread,
      activityEvents,
      selectedActivity,
      activityReplies,
      fetchEntityActivity: fetchEntityActivityHandler,
      fetchUserActivity: fetchUserActivityHandler,
      updateActivityReaction,
    };
  }, [
    selectedThread,
    selectedTask,
    isDrawerOpen,
    isActivityLoading,
    isPostsLoading,
    deleteFeed,
    postFeed,
    postActivityComment,
    updateFeed,
    updateReactions,
    showDrawer,
    showTaskDrawer,
    showActivityDrawer,
    hideDrawer,
    setActiveThread,
    setActiveTask,
    setActiveActivity,
    updateTask,
    user,
    currentUser,
    fetchUpdatedThread,
    activityEvents,
    selectedActivity,
    activityReplies,
    fetchEntityActivityHandler,
    fetchUserActivityHandler,
    updateActivityReaction,
  ]);

  return (
    <ActivityFeedContext.Provider value={activityFeedContextValues}>
      {children}
      {isDrawerOpen && <ActivityFeedDrawer open={isDrawerOpen} />}
    </ActivityFeedContext.Provider>
  );
};

export const useActivityFeedProvider = () => useContext(ActivityFeedContext);

export default ActivityFeedProvider;
