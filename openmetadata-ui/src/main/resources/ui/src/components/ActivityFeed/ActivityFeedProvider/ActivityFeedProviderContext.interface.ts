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
import { Operation } from 'fast-json-patch';
import { Dispatch, SetStateAction } from 'react';
import { ReactionOperation } from '../../../enums/reactions.enum';
import { ActivityEvent } from '../../../generated/entity/activity/activityEvent';
import {
  Conversation,
  ConversationReply,
} from '../../../generated/entity/feed/conversation';
import { ReactionType } from '../../../generated/type/reaction';
import { Task } from '../../../rest/tasksAPI';

/** The classic feed's selection and drawer; replies and lists live in React Query. */
export interface ActivityFeedSelection {
  selectedActivity: ActivityEvent | undefined;
  selectedThread: Conversation | undefined;
  selectedTask: Task | undefined;
  isDrawerOpen: boolean;
  // Bumped each time a conversation or activity is opened, so its replies are read afresh.
  threadVersion: number;
  userId: string;
}

/** Stable for the provider's life: reading only these never re-renders on a selection. */
export interface ActivityFeedDrawerActions {
  setActiveThread: (thread?: Conversation) => void;
  setActiveTask: (task?: Task) => void;
  setActiveActivity: (activity?: ActivityEvent) => void;
  // Replace the selection without reading its replies again; for write actions.
  updateSelectedThread: Dispatch<SetStateAction<Conversation | undefined>>;
  updateSelectedTask: Dispatch<SetStateAction<Task | undefined>>;
  updateSelectedActivity: Dispatch<SetStateAction<ActivityEvent | undefined>>;
  showDrawer: (thread: Conversation) => void;
  showTaskDrawer: (task: Task) => void;
  showActivityDrawer: (activity: ActivityEvent) => void;
  hideDrawer: () => void;
}

export type ActivityFeedProviderContextType = ActivityFeedSelection &
  ActivityFeedDrawerActions;

export interface FeedActions {
  updateTask: (task: Task) => void;
  deleteFeed: (
    threadId: string,
    postId: string,
    isThread: boolean
  ) => Promise<void>;
  postFeed: (value: string, id: string, isTask?: boolean) => Promise<void>;
  postActivityComment: (
    message: string,
    activity: ActivityEvent
  ) => Promise<void>;
  fetchUpdatedTask: (id: string) => Promise<void>;
  updateFeed: (
    threadId: string,
    postId: string,
    isThread: boolean,
    data: Operation[]
  ) => Promise<void>;
  updateReactions: (
    post: Conversation | ConversationReply,
    feedId: string,
    isThread: boolean,
    reactionType: ReactionType,
    reactionOperation: ReactionOperation
  ) => Promise<void>;
  updateActivityReaction: (
    activityId: string,
    reactionType: ReactionType,
    reactionOperation: ReactionOperation
  ) => Promise<void>;
}
