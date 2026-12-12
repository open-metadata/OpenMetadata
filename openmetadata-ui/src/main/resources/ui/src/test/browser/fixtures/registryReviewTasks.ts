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

import { http, HttpResponse } from 'msw';
import { worker } from '../msw';
import { named, uid } from './entities';
import { ADMIN_USER } from './user';

export const serveConcurrentApprovalTasks = (
  about: {
    id: string;
    type: string;
  },
  assignees = [{ id: ADMIN_USER.id, type: 'user' }]
) => {
  const registryId = uid('00000001', 1);
  const editId = uid('00000001', 2);
  const registryTask = {
    ...named('approval', 11),
    category: 'Approval',
    type: 'RequestApproval',
    status: 'Open',
    workflowDefinitionId: registryId,
    about,
    assignees,
    createdAt: new Date(2024, 4, 15, 10).getTime(),
    createdBy: { ...named('sara', 10), type: 'user', displayName: 'Sara Chen' },
  };
  const metadataEdit = {
    ...registryTask,
    id: uid('00000000', 12),
    workflowDefinitionId: editId,
    payload: { changeRequestId: uid('00000002', 1) },
  };
  const requests: URLSearchParams[] = [];
  worker.use(
    http.get('/api/v1/tasks', ({ request }) => {
      const params = new URL(request.url).searchParams;
      requests.push(params);
      const workflow = params.get('workflowDefinitionName');
      const assetIds = params.get('aboutEntityIds')?.split(',');
      const data = [metadataEdit, registryTask]
        .filter((task) => assetIds?.includes(task.about.id))
        .filter((task) =>
          (['category', 'type', 'status'] as const).every(
            (key) => params.get(key) === task[key]
          )
        )
        .filter(
          (task) =>
            !workflow ||
            (workflow === 'AIAssetApprovalWorkflow' &&
              task.workflowDefinitionId === registryId)
        );

      return HttpResponse.json({ data, paging: { total: data.length } });
    })
  );

  return { registryTask, requests };
};
