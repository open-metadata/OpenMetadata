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
import type { Task } from '../generated/entity/tasks/task';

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

/** True when `candidate` is a later write of the task than `current`. */
export const isNewerTask = (
  candidate: Task | undefined,
  current: Task | undefined
): boolean => (candidate?.updatedAt ?? 0) > (current?.updatedAt ?? 0);
