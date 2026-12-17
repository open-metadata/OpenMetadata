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

import { Task as TaskIcon } from '@openmetadata/ui-core-components/icons';
import { isEmpty } from 'lodash';
import { ReactNode, useCallback, useEffect, useMemo, useRef } from 'react';
import { Task } from '../../../rest/tasksAPI';
import NoDataPlaceholder from '../../common/EmptyPlaceholder/NoDataPlaceholder';
import Loader from '../../common/Loader/Loader';
import { useLinkedTaskId } from '../../discovery/personal-space/InboxPage/useLinkedTaskId';
import TaskFeedCardFromTask from '../TaskFeedCard/TaskFeedCardFromTask.component';
import { openLinkedTask, taskToSelect } from './TaskListV1.utils';

interface TaskListV1Props {
  taskList: Task[];
  isLoading: boolean;
  onTaskClick?: (task: Task) => void;
  activeFeedId?: string;
  emptyPlaceholderText: ReactNode;
  emptyPlaceholderDescription?: ReactNode;
  selectedTask?: Task;
  onAfterClose?: () => void;
  handlePanelResize?: (isFullWidth: boolean) => void;
  isFullWidth?: boolean;
}

const TaskListV1 = ({
  // The ActivityFeedProvider context defaults to `{}`, so this can be undefined
  taskList = [],
  isLoading,
  onTaskClick,
  activeFeedId,
  emptyPlaceholderText,
  emptyPlaceholderDescription,
  selectedTask,
  onAfterClose,
  handlePanelResize,
}: TaskListV1Props) => {
  const linkedTaskId = useLinkedTaskId();
  // The linked task is opened once; afterwards the user's own picks win.
  const openedLinkRef = useRef<string>();
  const pendingLinkRef = useRef<string>();

  useEffect(
    () => () => {
      pendingLinkRef.current = undefined;
    },
    []
  );

  // A task the user picks cancels a linked task still loading.
  const handleTaskPick = useCallback(
    (task: Task) => {
      pendingLinkRef.current = undefined;
      onTaskClick?.(task);
    },
    [onTaskClick]
  );

  useEffect(() => {
    if (!onTaskClick) {
      return;
    }
    // A linked request opens even when no listed task is left, such as one decided since the link.
    if (linkedTaskId && openedLinkRef.current !== linkedTaskId) {
      openedLinkRef.current = linkedTaskId;
      openLinkedTask(
        linkedTaskId,
        taskList,
        selectedTask,
        onTaskClick,
        pendingLinkRef
      );

      return;
    }
    const fallback = taskToSelect(
      taskList,
      selectedTask,
      openedLinkRef.current
    );
    if (fallback) {
      onTaskClick(fallback);
    }
  }, [taskList, selectedTask, onTaskClick, linkedTaskId]);

  useEffect(() => {
    // While a fetch is in flight the list is intentionally empty; collapsing the
    // right panel here would flash the layout on every sub-tab/filter switch.
    if (isLoading) {
      return;
    }
    const showsLinkedTask =
      selectedTask !== undefined && selectedTask.id === openedLinkRef.current;
    if (isEmpty(taskList) && handlePanelResize && !showsLinkedTask) {
      handlePanelResize?.(true);
    } else {
      handlePanelResize?.(false);
    }
  }, [taskList, isLoading, handlePanelResize, selectedTask]);

  const tasks = useMemo(
    () =>
      taskList.map((task) => (
        <TaskFeedCardFromTask
          isActive={activeFeedId === task.id}
          key={task.id}
          task={task}
          onAfterClose={onAfterClose}
          onTaskClick={handleTaskPick}
        />
      )),
    [taskList, activeFeedId, onAfterClose, handleTaskPick]
  );

  if (isLoading) {
    return <Loader />;
  }

  if (isEmpty(taskList) && !isLoading) {
    return (
      <div
        className="p-x-md no-data-placeholder-container h-full"
        data-testid="no-data-placeholder-container"
        id="taskData">
        <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
          <NoDataPlaceholder
            data-testid="no-data-placeholder"
            description={emptyPlaceholderDescription}
            icon={<TaskIcon />}
            title={emptyPlaceholderText}
          />
        </div>
      </div>
    );
  }

  return (
    // Padding lives here, not in .activity-feed-tab-padding: that rule's stylesheet
    // is not loaded on every page that renders this list (e.g. the incident tab).
    <div className="tw:p-5" id="taskData">
      {tasks}
    </div>
  );
};

export default TaskListV1;
