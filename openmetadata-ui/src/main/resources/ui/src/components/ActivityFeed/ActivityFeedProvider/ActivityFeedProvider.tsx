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

import {
  createContext,
  lazy,
  ReactNode,
  useCallback,
  useContext,
  useMemo,
  useReducer,
  useState,
} from 'react';
import { ActivityEvent } from '../../../generated/entity/activity/activityEvent';
import { Conversation } from '../../../generated/entity/feed/conversation';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { useIsAiMode } from '../../../hooks/useAppMode';
import { Task } from '../../../rest/tasksAPI';
import withSuspenseFallback from '../../AppRouter/withSuspenseFallback';
import {
  ActivityFeedDrawerActions,
  ActivityFeedProviderContextType,
  ActivityFeedSelection,
} from './ActivityFeedProviderContext.interface';
const ActivityFeedDrawer = withSuspenseFallback(
  lazy(() => import('../ActivityFeedDrawer/ActivityFeedDrawer'))
);

const ConversationDrawer = withSuspenseFallback(
  lazy(
    () => import('../../activity-feed/ConversationDrawer/ConversationDrawer')
  )
);

interface Props {
  children: ReactNode;
  // To override current userId in case of User profile page
  // Will update logic to ser userID from props later
  user?: string;
}

export const ActivityFeedContext = createContext({} as ActivityFeedSelection);

const ActivityFeedActionsContext = createContext(
  {} as ActivityFeedDrawerActions
);

// One count across every provider: replies are cached per version with
// staleTime Infinity, and a provider mounted later (each list-mode
// ConversationDrawer brings its own) must not reuse an earlier one's key.
let lastThreadVersion = 0;
const nextVersion = () => ++lastThreadVersion;

const ActivityFeedProvider = ({ children, user }: Props) => {
  const [selectedActivity, setSelectedActivity] = useState<ActivityEvent>();
  const [selectedThread, setSelectedThread] = useState<Conversation>();
  const [selectedTask, setSelectedTask] = useState<Task>();
  const [isDrawerOpen, setIsDrawerOpen] = useState(false);
  const [threadVersion, bumpThreadVersion] = useReducer(nextVersion, 0);
  const { currentUser } = useApplicationStore();
  const isAiMode = useIsAiMode();
  const userId = user ?? currentUser?.id ?? '';

  const setActiveThread = useCallback((active?: Conversation) => {
    setSelectedThread(active);
    if (active) {
      bumpThreadVersion();
    }
  }, []);

  const setActiveTask = useCallback((active?: Task) => {
    setSelectedTask(active);
  }, []);

  const setActiveActivity = useCallback((activity?: ActivityEvent) => {
    setSelectedActivity(activity);
    if (activity) {
      bumpThreadVersion();
    }
  }, []);

  const showTaskDrawer = useCallback((task: Task) => {
    setIsDrawerOpen(true);
    setSelectedTask(task);
    setSelectedThread(undefined);
    setSelectedActivity(undefined);
  }, []);

  // The drawer shows an activity ahead of a thread, and closing it keeps the
  // activity selected, so opening a conversation drops it here.
  const showDrawer = useCallback(
    (thread: Conversation) => {
      setIsDrawerOpen(true);
      setSelectedActivity(undefined);
      setActiveThread(thread);
      setSelectedTask(undefined);
    },
    [setActiveThread]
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

  // Leaves the selection alone: the entity Activity tab's side panel shows the
  // same thread or activity the drawer opened on.
  const hideDrawer = useCallback(() => {
    setIsDrawerOpen(false);
  }, []);

  const renderDrawer = () => {
    if (!isDrawerOpen) {
      return null;
    }
    // Tasks, and everything in classic mode, keep the feed drawer; AI mode
    // has the one conversation drawer.
    if (selectedTask || !isAiMode) {
      return <ActivityFeedDrawer open />;
    }
    if (selectedActivity) {
      return (
        <ConversationDrawer
          open
          activity={selectedActivity}
          onClose={hideDrawer}
        />
      );
    }
    if (selectedThread) {
      return (
        <ConversationDrawer
          open
          conversation={selectedThread}
          onClose={hideDrawer}
        />
      );
    }

    return null;
  };

  const actions = useMemo(
    () => ({
      showDrawer,
      showTaskDrawer,
      showActivityDrawer,
      hideDrawer,
      setActiveThread,
      setActiveTask,
      setActiveActivity,
      updateSelectedThread: setSelectedThread,
      updateSelectedTask: setSelectedTask,
      updateSelectedActivity: setSelectedActivity,
    }),
    [
      showDrawer,
      showTaskDrawer,
      showActivityDrawer,
      hideDrawer,
      setActiveThread,
      setActiveTask,
      setActiveActivity,
    ]
  );

  const selection = useMemo(
    () => ({
      selectedThread,
      selectedTask,
      selectedActivity,
      isDrawerOpen,
      threadVersion,
      userId,
    }),
    [
      selectedThread,
      selectedTask,
      selectedActivity,
      isDrawerOpen,
      threadVersion,
      userId,
    ]
  );

  return (
    <ActivityFeedActionsContext.Provider value={actions}>
      <ActivityFeedContext.Provider value={selection}>
        {children}
        {renderDrawer()}
      </ActivityFeedContext.Provider>
    </ActivityFeedActionsContext.Provider>
  );
};

/** The drawer actions alone, for components that must not re-render on a selection. */
export const useActivityFeedActions = () =>
  useContext(ActivityFeedActionsContext);

export const useActivityFeedProvider = (): ActivityFeedProviderContextType => ({
  ...useContext(ActivityFeedContext),
  ...useActivityFeedActions(),
});

export default ActivityFeedProvider;
