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
import { QueryClient, useQueryClient } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { Operation } from 'fast-json-patch';
import { useCallback, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { POST_FEED_PAGE_COUNT } from '../../../constants/Feeds.constants';
import { ReactionOperation } from '../../../enums/reactions.enum';
import { ActivityEvent } from '../../../generated/entity/activity/activityEvent';
import {
  Conversation,
  ConversationReply,
} from '../../../generated/entity/feed/conversation';
import { ReactionType } from '../../../generated/type/reaction';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import {
  addActivityReaction,
  createActivityReply,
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
import { useActivityFeedProvider } from './ActivityFeedProvider';
import { withReply } from './ActivityFeedProvider.utils';
import { FeedActions } from './ActivityFeedProviderContext.interface';
import {
  TASK_LIST_FIELDS,
  updateCachedActivity,
  updateCachedConversations,
  updateCachedTasks,
} from './useFeedLists';
import { addCachedReply, updateCachedReplies } from './useFeedReplies';

const replaceById = <T extends { id: string }>(items: T[], fresh: T) =>
  items.map((item) => (item.id === fresh.id ? fresh : item));

/** Swaps in a fresh copy of the selected item; any other selection stays. */
const replaceSelected =
  <T extends { id: string }>(fresh: T) =>
  (current?: T) =>
    current?.id === fresh.id ? fresh : current;

const updateCachedConversation = (
  queryClient: QueryClient,
  id: string,
  update: (conversation: Conversation) => Conversation
) =>
  updateCachedConversations(queryClient, (conversations) =>
    conversations.map((conversation) =>
      conversation.id === id ? update(conversation) : conversation
    )
  );

const withoutReply = (
  conversation: Conversation,
  replyId: string
): Conversation => ({
  ...conversation,
  replies: (conversation.replies ?? []).filter((reply) => reply.id !== replyId),
  replyCount: Math.max(0, conversation.replyCount - 1),
});

const toggleConversationReaction = (
  feedId: string,
  reactionType: ReactionType,
  reactionOperation: ReactionOperation
) =>
  reactionOperation === ReactionOperation.ADD
    ? addConversationReaction(feedId, reactionType)
    : removeConversationReaction(feedId, reactionType);

const toggleReplyReaction = (
  feedId: string,
  replyId: string,
  reactionType: ReactionType,
  reactionOperation: ReactionOperation
) =>
  reactionOperation === ReactionOperation.ADD
    ? addConversationReplyReaction(feedId, replyId, reactionType)
    : removeConversationReplyReaction(feedId, replyId, reactionType);

const withoutViewerReaction =
  (reactionType: ReactionType, userId?: string) =>
  (event: ActivityEvent): ActivityEvent => ({
    ...event,
    reactions: (event.reactions ?? []).filter(
      (reaction) =>
        !(
          reaction.reactionType === reactionType && reaction.user?.id === userId
        )
    ),
  });

/** The change to an activity once the viewer's reaction is added or removed. */
const toggleActivityReaction = (
  activityId: string,
  reactionType: ReactionType,
  reactionOperation: ReactionOperation,
  userId?: string
): Promise<(event: ActivityEvent) => ActivityEvent> =>
  reactionOperation === ReactionOperation.ADD
    ? addActivityReaction(activityId, reactionType).then((added) => () => added)
    : removeActivityReaction(activityId, reactionType).then(() =>
        withoutViewerReaction(reactionType, userId)
      );

/**
 * The classic feed's writes. Each one updates the cached lists and replies,
 * and the open selection when the change is about it.
 */
export const useFeedActions = (): FeedActions => {
  const { t } = useTranslation();
  const queryClient = useQueryClient();
  const { currentUser } = useApplicationStore();
  const {
    setActiveTask,
    setActiveThread,
    updateSelectedThread,
    updateSelectedTask,
    updateSelectedActivity,
  } = useActivityFeedProvider();
  const currentUserId = currentUser?.id;

  const updateTask = useCallback(
    (task: Task) => {
      updateCachedTasks(queryClient, (tasks) => replaceById(tasks, task));
      // The open drawer renders selectedTask, not the list row.
      updateSelectedTask(replaceSelected(task));
    },
    [queryClient, updateSelectedTask]
  );

  const replaceConversation = useCallback(
    (conversation: Conversation) => {
      updateCachedConversation(
        queryClient,
        conversation.id,
        () => conversation
      );
      updateSelectedThread(replaceSelected(conversation));
    },
    [queryClient, updateSelectedThread]
  );

  const replaceReply = useCallback(
    (threadId: string, reply: ConversationReply) => {
      const update = (replies: ConversationReply[]) =>
        replaceById(replies, reply);
      updateCachedConversation(queryClient, threadId, (conversation) => ({
        ...conversation,
        replies: update(conversation.replies ?? []),
      }));
      updateCachedReplies(queryClient, threadId, update);
    },
    [queryClient]
  );

  const fetchUpdatedThread = useCallback(
    async (id: string, isTask?: boolean) => {
      try {
        if (isTask) {
          const res = await getTaskById(id, { fields: TASK_LIST_FIELDS });
          updateTask(res.data);
        } else {
          const conversation = await getConversation(id);
          setActiveThread(conversation);
          updateCachedConversation(queryClient, id, () => conversation);
        }
      } catch {
        // no need to show error toast
      }
    },
    [queryClient, setActiveThread, updateTask]
  );

  // Here value is the post message and id can be thread id or post id.
  const postFeed = useCallback(
    async (value: string, id: string, isTask?: boolean) => {
      if (!currentUserId) {
        return;
      }

      try {
        if (isTask) {
          const updatedTask = await addTaskComment(id, value);
          setActiveTask(updatedTask);
          updateCachedTasks(queryClient, (tasks) =>
            replaceById(tasks, updatedTask)
          );
        } else {
          const reply = await createConversationReply(id, { message: value });
          addCachedReply(queryClient, id, reply);
          updateCachedConversation(queryClient, id, (conversation) =>
            withReply(conversation, reply, POST_FEED_PAGE_COUNT)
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
    [currentUserId, queryClient, setActiveTask, t]
  );

  const postActivityComment = useCallback(
    async (message: string, activity: ActivityEvent) => {
      try {
        const reply = await createActivityReply(activity.id, { message });
        addCachedReply(queryClient, activity.id, reply);
      } catch (err) {
        showErrorToast(err as AxiosError);
      }
    },
    [queryClient]
  );

  const deleteFeed = useCallback(
    async (threadId: string, postId: string, isThread: boolean) => {
      if (isThread) {
        const data = await deleteConversation(threadId);
        updateCachedConversations(queryClient, (conversations) =>
          conversations.filter((conversation) => conversation.id !== data.id)
        );
        updateSelectedThread((current) =>
          current?.id === data.id ? undefined : current
        );
      } else {
        await deleteConversationReply(threadId, postId);
        updateCachedConversation(queryClient, threadId, (conversation) =>
          withoutReply(conversation, postId)
        );
        updateCachedReplies(queryClient, threadId, (replies) =>
          replies.filter((reply) => reply.id !== postId)
        );
      }
    },
    [queryClient, updateSelectedThread]
  );

  const updateFeed = useCallback(
    async (
      threadId: string,
      postId: string,
      isThread: boolean,
      data: Operation[]
    ) => {
      try {
        if (isThread) {
          replaceConversation(await patchConversation(threadId, data));
        } else {
          replaceReply(
            threadId,
            await patchConversationReply(threadId, postId, data)
          );
        }
      } catch (err) {
        showErrorToast(err as AxiosError);
      }
    },
    [replaceConversation, replaceReply]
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
          replaceConversation(
            await toggleConversationReaction(
              feedId,
              reactionType,
              reactionOperation
            )
          );
        } else {
          replaceReply(
            feedId,
            await toggleReplyReaction(
              feedId,
              post.id,
              reactionType,
              reactionOperation
            )
          );
        }
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    },
    [replaceConversation, replaceReply]
  );

  const updateActivityReaction = useCallback(
    async (
      activityId: string,
      reactionType: ReactionType,
      reactionOperation: ReactionOperation
    ) => {
      try {
        const update = await toggleActivityReaction(
          activityId,
          reactionType,
          reactionOperation,
          currentUserId
        );
        updateCachedActivity(queryClient, (events) =>
          events.map((event) =>
            event.id === activityId ? update(event) : event
          )
        );
        // Keep the right-panel copy in sync, else its reactions go stale when
        // toggled from either the list card or the panel itself.
        updateSelectedActivity((event) =>
          event?.id === activityId ? update(event) : event
        );
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    },
    [queryClient, currentUserId, updateSelectedActivity]
  );

  return useMemo(
    () => ({
      updateTask,
      deleteFeed,
      postFeed,
      postActivityComment,
      fetchUpdatedThread,
      updateFeed,
      updateReactions,
      updateActivityReaction,
    }),
    [
      updateTask,
      deleteFeed,
      postFeed,
      postActivityComment,
      fetchUpdatedThread,
      updateFeed,
      updateReactions,
      updateActivityReaction,
    ]
  );
};
