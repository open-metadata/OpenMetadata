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
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { getTaskById, Task, TaskStatusGroup } from '../../../rest/tasksAPI';
import { isTaskOpen } from '../../discovery/personal-space/InboxPage/inbox.utils';
import { useLinkedTaskId } from '../../discovery/personal-space/InboxPage/useLinkedTaskId';
import { isTaskAboutEntity } from './ActivityFeedTab.utils';

const LINKED_TASK_FIELDS = 'assignees,createdBy,about,comments,payload';

interface UseLinkedEntityTaskOptions {
  entityType: string;
  fqn: string;
  isTaskActiveTab: boolean;
  loading: boolean;
  tasks: Task[];
  taskFilter: TaskStatusGroup;
  setTaskFilter: (filter: TaskStatusGroup) => void;
  setActiveTask: (task?: Task) => void;
}

/**
 * Opens an entity's classic Tasks list on the task a link names (`?taskId=`,
 * e.g. a registry review). A task outside the loaded page is fetched and, once
 * it proves to be about this entity, pinned first in the list, which is what
 * keeps TaskListV1 from re-selecting the top row over it. A closed task moves
 * the list to Closed (ADR:2026-11-16-a-link-to-a-closed-inbox-task-opens-the-closed-tab).
 * Only each link's first resolution decides; a response that lands after the
 * entity, link or filter changed, or after the viewer picked a task, is dropped.
 */
export const useLinkedEntityTask = ({
  entityType,
  fqn,
  isTaskActiveTab,
  loading,
  tasks,
  taskFilter,
  setTaskFilter,
  setActiveTask,
}: UseLinkedEntityTaskOptions) => {
  const linkedTaskId = useLinkedTaskId();
  // Keyed by entity, so a pin never shows on another asset's page, even for
  // the render before the reset below runs.
  const entityKey = `${entityType}|${fqn}`;
  const [pinned, setPinned] = useState<{ entityKey: string; task: Task }>();
  const pinnedTask = pinned?.entityKey === entityKey ? pinned.task : undefined;
  const settledLinkedTaskIdRef = useRef<string>();
  const hasUserChosenRef = useRef(false);
  // What a linked-task response was asked for; one answering an older link,
  // entity, filter or sub-tab is stale.
  const requestKey = `${entityType}|${fqn}|${linkedTaskId}|${taskFilter}|${isTaskActiveTab}`;
  const requestKeyRef = useRef(requestKey);
  requestKeyRef.current = requestKey;

  useEffect(() => {
    settledLinkedTaskIdRef.current = undefined;
    hasUserChosenRef.current = false;
    setPinned(undefined);
  }, [linkedTaskId, entityType, fqn]);

  useEffect(() => {
    // The task list query starts loading as soon as the Tasks tab enables it,
    // so a settled list is the current entity's and filter's.
    const isListSettled = isTaskActiveTab && !loading && Boolean(fqn);
    if (
      !isListSettled ||
      !linkedTaskId ||
      settledLinkedTaskIdRef.current === linkedTaskId
    ) {
      return;
    }
    settledLinkedTaskIdRef.current = linkedTaskId;
    const listedTask = tasks.find((task) => task.id === linkedTaskId);
    if (listedTask) {
      setActiveTask(listedTask);

      return;
    }
    const sentKey = requestKey;
    getTaskById(linkedTaskId, { fields: LINKED_TASK_FIELDS })
      .then(({ data }) => {
        if (
          sentKey !== requestKeyRef.current ||
          hasUserChosenRef.current ||
          !isTaskAboutEntity(data, entityType, fqn)
        ) {
          return;
        }
        const linkedFilter = isTaskOpen(data)
          ? TaskStatusGroup.Open
          : TaskStatusGroup.Closed;
        setPinned({ entityKey: `${entityType}|${fqn}`, task: data });
        if (linkedFilter === taskFilter) {
          setActiveTask(data);
        } else {
          setTaskFilter(linkedFilter);
        }
      })
      .catch(() => {
        // The list still opens on its first task.
      });
  }, [
    linkedTaskId,
    isTaskActiveTab,
    loading,
    tasks,
    taskFilter,
    entityType,
    fqn,
    requestKey,
    setActiveTask,
    setTaskFilter,
  ]);

  const isPinnedInFilter =
    pinnedTask !== undefined &&
    isTaskOpen(pinnedTask) === (taskFilter === TaskStatusGroup.Open);

  const taskList = useMemo(
    () =>
      isPinnedInFilter && pinnedTask
        ? [pinnedTask, ...tasks.filter((task) => task.id !== pinnedTask.id)]
        : tasks,
    [isPinnedInFilter, pinnedTask, tasks]
  );

  const topTaskIdRef = useRef<string>();
  topTaskIdRef.current = taskList[0]?.id;

  // TaskListV1 only ever auto-selects the top row, so any other pick is the
  // viewer's, and a late linked-task response must not override it. Stable, so
  // passing it down does not re-render every task card when the list changes.
  const markTaskChosen = useCallback((task?: Task) => {
    if (task && task.id !== topTaskIdRef.current) {
      hasUserChosenRef.current = true;
    }
  }, []);

  // A closed task's list is refetched; a pin kept past that would put a
  // resolved review back on top of the Open list.
  const clearPinnedTask = useCallback(() => setPinned(undefined), []);

  return { taskList, markTaskChosen, clearPinnedTask };
};
