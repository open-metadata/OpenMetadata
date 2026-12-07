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
import { useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { EntityType } from '../../../enums/entity.enum';
import { FeedFilter } from '../../../enums/mydata.enum';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { TaskStatusGroup } from '../../../rest/tasksAPI';
import {
  getFeedConversationParams,
  useFeedConversations,
  useFeedTasks,
} from '../ActivityFeedProvider/useFeedLists';

interface ActivityFeedTabListScope {
  isTaskTab: boolean;
  filterType?: FeedFilter;
  entityType: EntityType;
  fqn: string;
  taskStatusGroup: TaskStatusGroup;
  // The user whose profile is open, on a user page.
  profileUserId?: string;
}

/**
 * The Activity tab's two lists. Only the one its sub-tab shows is read: Tasks
 * reads the tasks, All and Mentions read the conversations.
 */
export const useActivityFeedTabLists = ({
  isTaskTab,
  filterType,
  entityType,
  fqn,
  taskStatusGroup,
  profileUserId,
}: ActivityFeedTabListScope) => {
  const { t } = useTranslation();
  const { currentUser } = useApplicationStore();
  const hasEntity = Boolean(fqn);

  const conversationParams = useMemo(
    () =>
      getFeedConversationParams({
        filterType,
        entityType,
        fqn,
        profileUserId,
        currentUserId: currentUser?.id,
      }),
    [filterType, entityType, fqn, profileUserId, currentUser?.id]
  );

  const taskList = useFeedTasks({
    filterType,
    entityType,
    fqn,
    taskStatusGroup,
    enabled: hasEntity && isTaskTab,
  });
  const conversationList = useFeedConversations(conversationParams, {
    enabled: hasEntity && !isTaskTab,
    entityLabel: t('label.activity-feed'),
  });

  return {
    taskList,
    conversationList,
    activeList: isTaskTab ? taskList : conversationList,
  };
};
