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

import { Box, Typography } from '@openmetadata/ui-core-components';
import {
  Check,
  TotalOccurrences,
} from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import classNames from 'classnames';
import { first, isEmpty } from 'lodash';
import { lazy, useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useSearchParams } from 'react-router-dom';
import { observerOptions } from '../../../../constants/Mydata.constants';
import {
  INCIDENT_TASK_ID_PARAM,
  INCIDENT_TASK_TYPES,
} from '../../../../constants/Task.constant';
import { EntityType } from '../../../../enums/entity.enum';
import { useElementInView } from '../../../../hooks/useElementInView';
import { useFqn } from '../../../../hooks/useFqn';
import {
  getIncidentStateId,
  useIncidentHistory,
} from '../../../../hooks/useIncidentHistory';
import { getListTestCaseIncidentByStateId } from '../../../../rest/incidentManagerAPI';
import {
  getTaskById,
  getTaskCounts,
  Task,
  TaskStatusGroup,
} from '../../../../rest/tasksAPI';
import { taskToSelect } from '../../../../utils/TaskListPureUtils';
import { isTaskTerminalStatus } from '../../../../utils/TaskNavigationUtils';
import { showErrorToast } from '../../../../utils/ToastUtils';
import { useActivityFeedProvider } from '../../../ActivityFeed/ActivityFeedProvider/ActivityFeedProvider';
import {
  useFeedTasks,
  useLoadMoreWhenInView,
} from '../../../ActivityFeed/ActivityFeedProvider/useFeedLists';
import withSuspenseFallback from '../../../AppRouter/withSuspenseFallback';
import NoDataPlaceholder from '../../../common/EmptyPlaceholder/NoDataPlaceholder';
import Loader from '../../../common/Loader/Loader';
import InboxTaskListItem from '../../../discovery/personal-space/InboxPage/components/InboxTaskListItem';

// Viewport minus the navbar, the 60px tab bar and an 8px gap.
const PANE_CLASS =
  'tw:h-[calc(100vh-var(--navbar-height)-68px)] tw:w-1/2 tw:shrink-0';

type TaskFilter = 'open' | 'close';

const TaskDetailPanel = withSuspenseFallback(
  lazy(
    () =>
      import(
        '../../../discovery/personal-space/InboxPage/components/TaskDetailPanel'
      )
  )
);

const useLinkedIncidentSelection = (
  decodedFqn: string,
  selectedTask: Task | undefined,
  setActiveTask: (task?: Task) => void,
  setTaskFilter: (filter: TaskFilter) => void
) => {
  const { t } = useTranslation();
  const [searchParams] = useSearchParams();
  const linkedTaskId = searchParams.get(INCIDENT_TASK_ID_PARAM);
  const [loadedTaskLink, setLoadedTaskLink] = useState<string>();
  const taskLink =
    linkedTaskId && decodedFqn ? `${decodedFqn}/${linkedTaskId}` : undefined;
  const isLoadingLinkedTask = Boolean(taskLink && loadedTaskLink !== taskLink);
  const isLinkedTaskSelected = Boolean(
    selectedTask &&
      selectedTask.id === linkedTaskId &&
      selectedTask.about?.fullyQualifiedName === decodedFqn
  );

  useEffect(() => {
    if (!linkedTaskId || !decodedFqn) {
      setLoadedTaskLink(undefined);

      return;
    }

    let cancelled = false;
    getTaskById(linkedTaskId, {
      fields: 'assignees,createdBy,about,comments,payload',
    })
      .then(({ data: incident }) => {
        if (
          cancelled ||
          !INCIDENT_TASK_TYPES.has(incident.type) ||
          incident.about?.type !== EntityType.TEST_CASE ||
          incident.about.fullyQualifiedName !== decodedFqn
        ) {
          return;
        }

        setTaskFilter(isTaskTerminalStatus(incident.status) ? 'close' : 'open');
        setActiveTask(incident);
      })
      .catch((error) => {
        if (!cancelled) {
          showErrorToast(
            error,
            t('server.entity-fetch-error', { entity: t('label.incident') })
          );
        }
      })
      .finally(() => {
        if (!cancelled) {
          setLoadedTaskLink(taskLink);
        }
      });

    return () => {
      cancelled = true;
    };
  }, [decodedFqn, linkedTaskId, setActiveTask, setTaskFilter, t, taskLink]);

  return { isLoadingLinkedTask, isLinkedTaskSelected };
};

const TestCaseIncidentTab = () => {
  const { t } = useTranslation();
  const { fqn: decodedFqn } = useFqn();
  const { selectedTask, setActiveTask } = useActivityFeedProvider();
  const [elementRef, isInView] = useElementInView({
    ...observerOptions,
    root: document.querySelector('#center-container'),
    rootMargin: '0px 0px 2px 0px',
  });
  const [taskFilter, setTaskFilter] = useState<TaskFilter>('open');
  const [openTasksCount, setOpenTasksCount] = useState(0);
  const [closedTasksCount, setClosedTasksCount] = useState(0);
  // A just-resolved incident stays selected even before the closed list holds it.
  const [resolvedTaskId, setResolvedTaskId] = useState<string>();
  const { isLoadingLinkedTask, isLinkedTaskSelected } =
    useLinkedIncidentSelection(
      decodedFqn,
      selectedTask,
      setActiveTask,
      setTaskFilter
    );
  const statusGroup =
    taskFilter === 'open' ? TaskStatusGroup.Open : TaskStatusGroup.Closed;
  const taskList = useFeedTasks({
    entityType: EntityType.TEST_CASE,
    fqn: decodedFqn,
    taskStatusGroup: statusGroup,
    enabled: !isLoadingLinkedTask,
  });
  const { items: tasks } = taskList;
  const loading = taskList.isBusy;
  const isSelectionPinned =
    isLinkedTaskSelected ||
    (resolvedTaskId !== undefined && selectedTask?.id === resolvedTaskId);
  const displayedTasks = useMemo(() => {
    if (
      !isSelectionPinned ||
      !selectedTask ||
      tasks.some(({ id }) => id === selectedTask.id)
    ) {
      return tasks;
    }

    return [selectedTask, ...tasks];
  }, [isSelectionPinned, selectedTask, tasks]);
  const showTaskDetails =
    !isLoadingLinkedTask && (!loading || isSelectionPinned);

  const fetchCounts = useCallback(async () => {
    if (!decodedFqn) {
      return;
    }
    try {
      const counts = await getTaskCounts({ aboutEntity: decodedFqn });
      setOpenTasksCount(counts.open ?? 0);
      setClosedTasksCount(counts.completed ?? 0);
    } catch {
      // Badge counts are a UI affordance; don't block on failure.
    }
  }, [decodedFqn]);

  useEffect(() => {
    if (decodedFqn && !isLoadingLinkedTask) {
      fetchCounts();
    }
  }, [decodedFqn, fetchCounts, isLoadingLinkedTask]);

  useLoadMoreWhenInView(taskList, isInView);

  useEffect(() => {
    const nextTask = taskToSelect(displayedTasks, selectedTask, undefined);
    if (!isLoadingLinkedTask && nextTask) {
      setActiveTask(nextTask);
    }
  }, [displayedTasks, isLoadingLinkedTask, selectedTask, setActiveTask]);

  const loader = useMemo(() => (loading ? <Loader /> : null), [loading]);

  const handleUpdateTaskFilter = (filter: TaskFilter) => {
    setTaskFilter(filter);
  };

  const refreshTasks = () => {
    fetchCounts();
    taskList.refetch();
  };

  // The page header reads the incident's status from this shared history, so
  // publish the latest status after every transition or assignee change.
  const incidentStateId = getIncidentStateId(selectedTask);
  const { addStatuses } = useIncidentHistory(incidentStateId, false);
  const publishIncidentStatus = async () => {
    if (!incidentStateId || !selectedTask) {
      return;
    }
    try {
      // The workflow files every new status under the task id, also for a
      // migrated incident whose older history sits under another state id.
      const { data } = await getListTestCaseIncidentByStateId(selectedTask.id, {
        limit: 1,
      });
      const latest = first(data);
      if (latest) {
        addStatuses([latest]);
      }
    } catch (error) {
      // The header keeps its last status, so say the change did not reach it.
      showErrorToast(error as AxiosError);
    }
  };

  const handleTaskUpdated = () => {
    refreshTasks();
    publishIncidentStatus();
  };

  // Ack and reassign keep the incident open; only a terminal status moves it
  // to the closed list, where it stays selected.
  const handleTaskResolved = (task: Task) => {
    handleTaskUpdated();
    if (isTaskTerminalStatus(task.status)) {
      handleUpdateTaskFilter('close');
      setResolvedTaskId(task.id);
      setActiveTask(task);
    }
  };

  const renderTaskList = () => {
    if (isLoadingLinkedTask || (loading && isEmpty(displayedTasks))) {
      return <Loader />;
    }

    if (isEmpty(displayedTasks)) {
      return (
        <div className="tw:relative tw:min-h-60" data-testid="no-tasks">
          <NoDataPlaceholder
            title={t('label.no-entity', { entity: t('label.task-plural') })}
          />
        </div>
      );
    }

    return (
      <Box className="tw:px-3 tw:pb-3" direction="col" gap={2} id="taskData">
        {displayedTasks.map((task) => (
          <InboxTaskListItem
            isActive={selectedTask?.id === task.id}
            key={task.id}
            task={task}
            onClick={setActiveTask}
          />
        ))}
      </Box>
    );
  };

  const handleOpenCloseTaskClick = (currentFilter: TaskFilter) => {
    if (currentFilter === taskFilter) {
      return;
    }
    handleUpdateTaskFilter(taskFilter === 'close' ? 'open' : 'close');
    setActiveTask();
  };

  return (
    <div
      className="h-full incident-page-issue-tab tw:flex"
      data-testid="issue-tab-container">
      <div
        className={classNames(
          'left-container tw:overflow-y-scroll',
          PANE_CLASS
        )}
        data-testid="left-container"
        id="left-container">
        <div className="d-flex gap-4 p-sm p-x-lg">
          <Typography
            className={classNames(
              'cursor-pointer p-l-xss d-flex items-center',
              {
                'font-medium': taskFilter === 'open',
              }
            )}
            data-testid="open-task"
            onClick={() => handleOpenCloseTaskClick('open')}>
            <TotalOccurrences className="m-r-xss" size={14} /> {openTasksCount}{' '}
            {t('label.open')}
          </Typography>
          <Typography
            className={classNames('cursor-pointer d-flex items-center', {
              'font-medium': taskFilter === 'close',
            })}
            data-testid="closed-task"
            onClick={() => handleOpenCloseTaskClick('close')}>
            <Check className="m-r-xss" size={14} /> {closedTasksCount}{' '}
            {t('label.closed')}
          </Typography>
        </div>

        {renderTaskList()}
        {!isEmpty(tasks) && loader}
        <div
          className="w-full"
          data-testid="observer-element"
          id="observer-element"
          ref={elementRef}
          style={{ height: '2px' }}
        />
      </div>
      <div
        className={classNames(
          'right-container tw:overflow-hidden tw:border-l tw:border-secondary',
          PANE_CLASS
        )}
        data-testid="right-container">
        {loader}
        {showTaskDetails && selectedTask && (
          <TaskDetailPanel
            fallbackTask={selectedTask}
            key={selectedTask.id}
            taskId={selectedTask.id}
            onCommentsChanged={refreshTasks}
            onResolved={handleTaskResolved}
            onTaskUpdated={handleTaskUpdated}
          />
        )}
      </div>
    </div>
  );
};

export default TestCaseIncidentTab;
