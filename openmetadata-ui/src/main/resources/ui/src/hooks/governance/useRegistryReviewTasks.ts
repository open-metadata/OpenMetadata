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

import { useQuery } from '@tanstack/react-query';
import type { Task } from '../../rest/tasksAPI';
import { listOpenApprovalTasks } from '../../utils/GlossaryReview/GlossaryReview.utils';

const listRegistryReviewTasks = (aboutEntityIds: string) =>
  listOpenApprovalTasks({
    aboutEntityIds,
    fields: 'about,createdBy,assignees',
    workflowDefinitionName: 'AIAssetApprovalWorkflow',
  });

export const useRegistryReviewTasks = (
  pendingAssetIds: string[],
  currentUserIds: ReadonlySet<string>
) => {
  const aboutEntityIds = [...pendingAssetIds].sort().join(',');
  const { data } = useQuery({
    queryKey: [
      'ai-registry-review-tasks',
      aboutEntityIds,
      [...currentUserIds].sort(),
    ],
    queryFn: () => listRegistryReviewTasks(aboutEntityIds),
    enabled: Boolean(aboutEntityIds) && currentUserIds.size > 0,
  });
  const tasksByAsset = new Map<string, Task>();
  const assignedTasksByAsset = new Map<string, Task>();
  for (const task of data ?? []) {
    const assetId = task.about?.id;
    if (!assetId) {
      continue;
    }
    if (!tasksByAsset.has(assetId)) {
      tasksByAsset.set(assetId, task);
    }
    if (
      !assignedTasksByAsset.has(assetId) &&
      task.assignees?.some(({ id }) => currentUserIds.has(id))
    ) {
      assignedTasksByAsset.set(assetId, task);
    }
  }

  return { tasksByAsset, assignedTasksByAsset };
};
