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

import { isEmpty } from 'lodash';
import { ReactNode, useEffect, useMemo } from 'react';
import { ReactComponent as FeedEmptyIcon } from '../../../assets/svg/ic-task-empty.svg';
import { useLinkedTaskSelection } from '../../../hooks/useLinkedTaskSelection';
import { Task } from '../../../rest/tasksAPI';
import NoDataPlaceholder from '../../common/EmptyPlaceholder/NoDataPlaceholder';
import Loader from '../../common/Loader/Loader';
import { useLinkedTaskId } from '../../discovery/personal-space/InboxPage/useLinkedTaskId';
import TaskFeedCardFromTask from '../TaskFeedCard/TaskFeedCardFromTask.component';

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
  const { pickTask, isLinkedTaskShown } = useLinkedTaskSelection({
    linkedTaskId,
    taskList,
    selectedTask,
    isLoading,
    onTaskClick,
  });

  useEffect(() => {
    // While a fetch is in flight the list is intentionally empty; collapsing the
    // right panel here would flash the layout on every sub-tab/filter switch.
    if (isLoading) {
      return;
    }
    if (isEmpty(taskList) && handlePanelResize && !isLinkedTaskShown()) {
      handlePanelResize?.(true);
    } else {
      handlePanelResize?.(false);
    }
  }, [taskList, isLoading, handlePanelResize, isLinkedTaskShown]);

  const tasks = useMemo(
    () =>
      taskList.map((task) => (
        <TaskFeedCardFromTask
          isActive={activeFeedId === task.id}
          key={task.id}
          task={task}
          onAfterClose={onAfterClose}
          onTaskClick={pickTask}
        />
      )),
    [taskList, activeFeedId, onAfterClose, pickTask]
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
            icon={<FeedEmptyIcon height={140} width={140} />}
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
