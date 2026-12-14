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
import { QueryClient, useQuery, useQueryClient } from '@tanstack/react-query';
import { differenceBy } from 'lodash';
import { useMemo } from 'react';
import { POST_FEED_PAGE_COUNT } from '../../../constants/Feeds.constants';
import { ActivityEvent } from '../../../generated/entity/activity/activityEvent';
import {
  Conversation,
  ConversationReply,
} from '../../../generated/entity/feed/conversation';
import { listAllThreadReplies } from '../../discovery/personal-space/InboxPage/useActivityReplies';
import { useActivityFeedProvider } from './ActivityFeedProvider';

export const FEED_REPLIES_QUERY_KEY = 'feedReplies';

export interface FeedRepliesTarget {
  conversation?: Conversation;
  activity?: ActivityEvent;
}

export interface FeedReplies {
  replies: ConversationReply[];
  isLoading: boolean;
  /** Every reply is read; until then `replies` may be only the row's latest. */
  isComplete: boolean;
}

type CachedReplies = ConversationReply[] | undefined;

const getThreadKey = (threadId: string) => [FEED_REPLIES_QUERY_KEY, threadId];

/** A list row carries a conversation's latest replies; these are all of them. */
const getRowReplies = (conversation?: Conversation) => {
  const isComplete =
    conversation &&
    (conversation.replyCount <= POST_FEED_PAGE_COUNT ||
      conversation.replies?.length === conversation.replyCount);

  return isComplete ? conversation.replies ?? [] : undefined;
};

/**
 * The open conversation's or activity's replies, read once each time it is
 * opened. A reply posted while they load is kept when they arrive.
 */
export const useFeedReplies = ({
  conversation,
  activity,
}: FeedRepliesTarget): FeedReplies => {
  const queryClient = useQueryClient();
  const { threadVersion } = useActivityFeedProvider();
  const threadId = activity?.id ?? conversation?.id ?? '';
  const rowReplies = activity ? undefined : getRowReplies(conversation);
  const queryKey = [...getThreadKey(threadId), threadVersion];

  const { data, isLoading, isSuccess, isFetching } = useQuery({
    queryKey,
    queryFn: async () => {
      const read = await listAllThreadReplies(
        activity ? { activityId: threadId } : { conversationId: threadId }
      );
      const posted = queryClient.getQueryData<ConversationReply[]>(queryKey);

      return posted ? [...differenceBy(read, posted, 'id'), ...posted] : read;
    },
    enabled: Boolean(threadId) && !rowReplies,
    initialData: rowReplies,
    staleTime: Infinity,
    retry: false,
  });

  const replies = data ?? conversation?.replies;
  const isComplete = isSuccess && !isFetching;

  return useMemo(
    () => ({ replies: replies ?? [], isLoading, isComplete }),
    [replies, isLoading, isComplete]
  );
};

/** Applies a change to a thread's cached replies, once they are there. */
export const updateCachedReplies = (
  queryClient: QueryClient,
  threadId: string,
  update: (replies: ConversationReply[]) => ConversationReply[]
) =>
  queryClient.setQueriesData<CachedReplies>(
    { queryKey: getThreadKey(threadId) },
    (replies) => replies && update(replies)
  );

/** Adds a posted reply to a thread's cached replies, even while they load. */
export const addCachedReply = (
  queryClient: QueryClient,
  threadId: string,
  reply: ConversationReply
) =>
  queryClient.setQueriesData<CachedReplies>(
    { queryKey: getThreadKey(threadId) },
    (replies = []) => [...replies.filter((item) => item.id !== reply.id), reply]
  );
