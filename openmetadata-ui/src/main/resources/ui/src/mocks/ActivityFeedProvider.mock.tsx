/*
 *  Copyright 2024 Collate.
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

import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useActivityFeedProvider } from '../components/ActivityFeed/ActivityFeedProvider/ActivityFeedProvider';
import { useFeedActions } from '../components/ActivityFeed/ActivityFeedProvider/useFeedActions';
import {
  useFeedActivity,
  useFeedConversations,
} from '../components/ActivityFeed/ActivityFeedProvider/useFeedLists';
import { useFeedReplies } from '../components/ActivityFeed/ActivityFeedProvider/useFeedReplies';
import { EntityType } from '../enums/entity.enum';
import { ReactionOperation } from '../enums/reactions.enum';
import { ActivityEvent } from '../generated/entity/activity/activityEvent';
import {
  Conversation,
  ConversationReply,
} from '../generated/entity/feed/conversation';
import { ReactionType } from '../generated/type/reaction';

const LOADING_LABEL = 'label.loading';
const ACTIVITY_ID = 'activity-123';

const FEED_LIST_PARAMS = { entityLink: '<#E::table::admin>' };

/** Posts and deletes through the feed actions, and shows a cached conversation list. */
export const DummyChildrenComponent = () => {
  const { t } = useTranslation();
  const { postFeed, deleteFeed } = useFeedActions();
  const { items } = useFeedConversations(FEED_LIST_PARAMS, {
    entityLabel: t('label.conversation-plural'),
  });

  return (
    <div>
      <button
        data-testid="post-feed"
        onClick={() => postFeed('New Post Feed added', '123')}>
        {t('label.post-feed-button')}
      </button>
      <button
        data-testid="delete-feed"
        onClick={() => deleteFeed('123', '456', true)}>
        {t('label.delete-feed-button')}
      </button>
      <span data-testid="conversation-rows">
        {items
          .map(
            (conversation) => `${conversation.id}:${conversation.replyCount}`
          )
          .join(',')}
      </span>
    </div>
  );
};

export const DummyChildrenDeletePostComponent = () => {
  const { t } = useTranslation();
  const { deleteFeed } = useFeedActions();

  const handleDeleteFeed = () => {
    deleteFeed('123', '456', false);
  };

  return (
    <button data-testid="delete-feed" onClick={handleDeleteFeed}>
      {t('delete-feed-button')}
    </button>
  );
};

const MOCK_ACTIVITY_SCOPE = {
  entityType: EntityType.TABLE,
  fqn: 'service.db.schema.table',
  startTs: 0,
};

export const DummyEntityActivityFeedComponent = () => {
  const { t } = useTranslation();
  const { items, isLoading } = useFeedActivity(MOCK_ACTIVITY_SCOPE);

  if (isLoading) {
    return <p data-testid="entity-activity-loading">{t(LOADING_LABEL)}</p>;
  }

  return (
    <div data-testid="entity-activity-feed">
      <span data-testid="entity-activity-count">{items.length}</span>
      <span data-testid="entity-activity-reactions">
        {items[0]?.reactions?.length ?? 0}
      </span>
    </div>
  );
};

export const DummyActivityReactionComponent = () => {
  const { t } = useTranslation();
  const { updateActivityReaction } = useFeedActions();

  const handleAddReaction = () => {
    updateActivityReaction(
      ACTIVITY_ID,
      ReactionType.ThumbsUp,
      ReactionOperation.ADD
    );
  };

  const handleRemoveReaction = () => {
    updateActivityReaction(
      ACTIVITY_ID,
      ReactionType.ThumbsUp,
      ReactionOperation.REMOVE
    );
  };

  return (
    <div>
      <button data-testid="add-reaction" onClick={handleAddReaction}>
        {t('label.add-reaction')}
      </button>
      <button data-testid="remove-reaction" onClick={handleRemoveReaction}>
        {t('label.remove-reaction')}
      </button>
    </div>
  );
};

export const DummyActivityReactionSyncComponent = () => {
  const { t } = useTranslation();
  const { selectedActivity, setActiveActivity } = useActivityFeedProvider();
  const { updateActivityReaction } = useFeedActions();
  const { items: activityEvents } = useFeedActivity(MOCK_ACTIVITY_SCOPE);

  return (
    <div>
      <button
        data-testid="select-activity"
        disabled={activityEvents.length === 0}
        onClick={() => setActiveActivity(activityEvents[0])}>
        {t('label.set-active')}
      </button>
      <button
        data-testid="react"
        onClick={() =>
          updateActivityReaction(
            ACTIVITY_ID,
            ReactionType.ThumbsUp,
            ReactionOperation.ADD
          )
        }>
        {t('label.add-reaction')}
      </button>
      <span data-testid="selected-activity-reactions">
        {selectedActivity?.reactions?.length ?? -1}
      </span>
    </div>
  );
};

export const DummyActivityCommentComponent = ({
  activity,
}: {
  activity: ActivityEvent;
}) => {
  const { t } = useTranslation();
  const { postActivityComment } = useFeedActions();

  const handlePostComment = () => {
    postActivityComment('Test comment', activity);
  };

  return (
    <button data-testid="post-comment" onClick={handlePostComment}>
      {t('label.post-comment')}
    </button>
  );
};

export const DummyActivityReplyEditComponent = ({
  activity,
}: {
  activity: ActivityEvent;
}) => {
  const { t } = useTranslation();
  const { selectedActivity } = useActivityFeedProvider();
  const { updateFeed, deleteFeed } = useFeedActions();
  const { replies } = useFeedReplies({ activity: selectedActivity });

  const handleEdit = () => {
    updateFeed(activity.id, 'reply-1', false, [
      { op: 'replace', path: '/message', value: 'Edited comment' },
    ]);
  };

  return (
    <div>
      <button data-testid="edit-activity-reply" onClick={handleEdit}>
        {t('label.edit')}
      </button>
      <button
        data-testid="delete-activity-reply"
        onClick={() => deleteFeed(activity.id, 'reply-1', false)}>
        {t('label.delete')}
      </button>
      <span data-testid="activity-reply-messages">
        {replies.map((reply) => reply.message).join(',')}
      </span>
    </div>
  );
};

export const DummySetActiveActivityComponent = ({
  activity,
}: {
  activity?: ActivityEvent;
}) => {
  const { t } = useTranslation();
  const { setActiveActivity, selectedActivity } = useActivityFeedProvider();
  const { replies } = useFeedReplies({ activity: selectedActivity });

  const handleSetActive = () => {
    setActiveActivity(activity);
  };

  return (
    <div>
      <button data-testid="set-active" onClick={handleSetActive}>
        {t('label.set-active')}
      </button>
      <span data-testid="selected-activity-id">
        {selectedActivity?.id ?? 'none'}
      </span>
      <span data-testid="activity-reply-count">{replies.length}</span>
    </div>
  );
};

export const DummyActivityDrawerComponent = ({
  activity,
  thread,
}: {
  activity: ActivityEvent;
  thread: Conversation;
}) => {
  const { t } = useTranslation();
  const {
    showActivityDrawer,
    showDrawer,
    hideDrawer,
    isDrawerOpen,
    selectedActivity,
    selectedThread,
  } = useActivityFeedProvider();
  const { replies, isLoading, isComplete } = useFeedReplies({
    activity: selectedActivity,
    conversation: selectedThread,
  });

  return (
    <div>
      <button
        data-testid="open-activity-drawer"
        onClick={() => showActivityDrawer(activity)}>
        {t('label.comment')}
      </button>
      <button
        data-testid="open-thread-drawer"
        onClick={() => showDrawer(thread)}>
        {t('label.reply')}
      </button>
      <button data-testid="hide-drawer" onClick={hideDrawer}>
        {t('label.close')}
      </button>
      <span data-testid="drawer-open">{String(isDrawerOpen)}</span>
      <span data-testid="posts-loading">{String(isLoading)}</span>
      <span data-testid="replies-complete">{String(isComplete)}</span>
      <span data-testid="selected-activity-id">
        {selectedActivity?.id ?? 'none'}
      </span>
      <span data-testid="activity-reply-count">{replies.length}</span>
    </div>
  );
};

const threadPost = { id: 'post', reactions: [] } as unknown as Conversation;
const replyPost = {
  id: 'reply-post',
  reactions: [],
} as unknown as ConversationReply;

export const DummyConversationReactionComponent = () => {
  const { t } = useTranslation();
  const { updateReactions } = useFeedActions();
  const [status, setStatus] = useState<'idle' | 'done' | 'error'>('idle');

  const run = async (isThread: boolean, operation: ReactionOperation) => {
    setStatus('idle');
    try {
      await updateReactions(
        isThread ? threadPost : replyPost,
        'feed-thread',
        isThread,
        ReactionType.ThumbsUp,
        operation
      );
      setStatus('done');
    } catch {
      setStatus('error');
    }
  };

  return (
    <div>
      <button
        data-testid="add-conversation-reaction"
        onClick={() => run(true, ReactionOperation.ADD)}>
        {t('label.add-reaction')}
      </button>
      <button
        data-testid="add-reply-reaction"
        onClick={() => run(false, ReactionOperation.ADD)}>
        {t('label.add-reaction')}
      </button>
      <span data-testid="reaction-call-status">{status}</span>
    </div>
  );
};
