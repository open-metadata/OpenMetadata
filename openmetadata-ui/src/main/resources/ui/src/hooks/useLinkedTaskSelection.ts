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
import { MutableRefObject, useCallback, useEffect, useRef } from 'react';
import { getTaskById, Task } from '../rest/tasksAPI';
import { taskToSelect } from '../utils/TaskListPureUtils';

// What the task panel shows, as the feed provider fetches a single task.
const LINKED_TASK_FIELDS = 'assignees,createdBy,about,comments,payload';

interface LinkedTaskSelectionOptions {
  linkedTaskId?: string;
  taskList: Task[];
  selectedTask?: Task;
  isLoading: boolean;
  onTaskClick?: (task: Task) => void;
}

/**
 * Opens the task a link names, loading it when it is not on the loaded page. A load still in
 * flight is recorded in `pendingLinkRef`; its result is dropped once that is cleared or replaced,
 * by a newer link, the user picking a task or the list unmounting, so a late response never
 * replaces what is shown since.
 */
const openLinkedTask = (
  linkedTaskId: string,
  taskList: Task[],
  selectedTask: Task | undefined,
  onTaskClick: (task: Task) => void,
  pendingLinkRef: MutableRefObject<string | undefined>
) => {
  const linked = taskList.find((t) => t.id === linkedTaskId);
  if (linked) {
    pendingLinkRef.current = undefined;
    if (selectedTask?.id !== linked.id) {
      onTaskClick(linked);
    }

    return;
  }
  // The list loads a page at a time, so the linked task may not be on this page yet.
  pendingLinkRef.current = linkedTaskId;
  const settle = (task: Task) => {
    if (pendingLinkRef.current === linkedTaskId) {
      pendingLinkRef.current = undefined;
      onTaskClick(task);
    }
  };
  getTaskById(linkedTaskId, { fields: LINKED_TASK_FIELDS })
    .then(({ data }) => settle(data))
    .catch(() => {
      // A link to a task that cannot be read falls back to the first listed task, if any.
      const [first] = taskList;
      if (first) {
        settle(first);
      } else {
        pendingLinkRef.current = undefined;
      }
    });
};

/**
 * Selects the task a list opens with: the linked task once, then the first listed task whenever
 * the selection is gone. `pickTask` is the user's own pick, which cancels a linked task still
 * loading; `isLinkedTaskShown` tells whether the selection is the linked task.
 */
export const useLinkedTaskSelection = ({
  linkedTaskId,
  taskList,
  selectedTask,
  isLoading,
  onTaskClick,
}: LinkedTaskSelectionOptions) => {
  // The linked task is opened once; afterwards the user's own picks win.
  const openedLinkRef = useRef<string>();
  const pendingLinkRef = useRef<string>();

  useEffect(
    () => () => {
      pendingLinkRef.current = undefined;
    },
    []
  );

  const pickTask = useCallback(
    (task: Task) => {
      pendingLinkRef.current = undefined;
      onTaskClick?.(task);
    },
    [onTaskClick]
  );

  useEffect(() => {
    // The list is empty while it loads, so the link and the fallback wait for the loaded page.
    if (!onTaskClick || isLoading) {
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
  }, [taskList, selectedTask, onTaskClick, linkedTaskId, isLoading]);

  const isLinkedTaskShown = useCallback(
    () =>
      selectedTask !== undefined && selectedTask.id === openedLinkRef.current,
    [selectedTask]
  );

  return { pickTask, isLinkedTaskShown };
};
