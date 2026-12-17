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
import { MutableRefObject } from 'react';
import { getTaskById, Task } from '../../../rest/tasksAPI';

// What the task panel shows, as the feed provider fetches a single task.
const LINKED_TASK_FIELDS = 'assignees,createdBy,about,comments,payload';

/**
 * Opens the task a link names, loading it when it is not on the loaded page. A load still in
 * flight is recorded in `pendingLinkRef`; its result is dropped once that is cleared, by the user
 * picking a task or the list unmounting, so a late response never replaces their pick.
 */
export const openLinkedTask = (
  linkedTaskId: string,
  taskList: Task[],
  selectedTask: Task | undefined,
  onTaskClick: (task: Task) => void,
  pendingLinkRef: MutableRefObject<string | undefined>
) => {
  const linked = taskList.find((t) => t.id === linkedTaskId);
  if (linked) {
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
 * The task to select when the selection is gone: the first listed one, unless the selected task is
 * listed or is the linked task, which stays open even when it is not on a loaded page.
 */
export const taskToSelect = (
  taskList: Task[],
  selectedTask: Task | undefined,
  linkedTaskId: string | undefined
): Task | undefined => {
  const listed = taskList.some((t) => t.id === selectedTask?.id);
  const isLinkedTask =
    selectedTask !== undefined && selectedTask.id === linkedTaskId;
  const keepsSelection = selectedTask !== undefined && (listed || isLinkedTask);

  return keepsSelection ? undefined : taskList[0];
};
