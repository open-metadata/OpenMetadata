/*
 *  Copyright 2025 Collate.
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

import { TableClass } from '../../support/entity/TableClass';
import { expect, test } from '../../support/fixtures/base';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import {
  CreatedTask,
  getTaskCard,
  openEntityTasksTab,
} from '../../utils/taskWorkflow';
import { waitForResponseWithStatus } from '../../utils/waitHelpers';

test.describe('Task Workflow Tests', () => {
  const regularUser = new UserClass();
  const tableWithOwner = new TableClass();

  test.beforeAll('Setup test data', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);

    try {
      // UserClass.create gives the user the shipped Data Consumer role.
      await regularUser.create(apiContext);
      await tableWithOwner.create(apiContext);
      await tableWithOwner.setOwner(apiContext, {
        id: regularUser.responseData.id,
        type: 'user',
      });
    } finally {
      await afterAction();
    }
  });

  test.afterAll('Cleanup test data', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);

    try {
      await tableWithOwner.delete(apiContext);
      await regularUser.delete(apiContext);
    } finally {
      await afterAction();
    }
  });

  test.describe('Task Resolution and Permissions', () => {
    // The Data Consumer owner is allowed to resolve by the seeded policies,
    // which only a real server applies.
    test('assignee should be able to approve task', async ({
      page,
      browser,
    }) => {
      const suggestedDescription = `Approved by its owner ${Date.now()}`;
      const { apiContext, afterAction } = await performAdminLogin(browser);

      try {
        const taskResponse = await apiContext.post('/api/v1/tasks', {
          data: {
            about: `<#E::table::${tableWithOwner.entityResponseData?.fullyQualifiedName}>`,
            type: 'DescriptionUpdate',
            category: 'MetadataUpdate',
            assignees: [regularUser.responseData.name],
            payload: {
              fieldPath: 'description',
              newDescription: suggestedDescription,
            },
          },
        });
        expect(taskResponse.ok()).toBeTruthy();
        const task = (await taskResponse.json()) as CreatedTask;

        await regularUser.signIn(page);
        await tableWithOwner.visitEntityPage(page);
        await openEntityTasksTab(page);

        const taskCard = getTaskCard(page, task);
        await expect(taskCard).toBeVisible();

        const resolveResponse = waitForResponseWithStatus(
          page,
          (response) =>
            response.url().includes(`/api/v1/tasks/${task.id}/resolve`) &&
            response.request().method() === 'POST',
          200
        );
        await taskCard.getByTestId('approve-button').click();
        await resolveResponse;

        await expect
          .poll(async () => {
            const tableResponse = await apiContext.get(
              `/api/v1/tables/${tableWithOwner.entityResponseData?.id}`
            );

            return (await tableResponse.json()).description;
          })
          .toContain(suggestedDescription);
      } finally {
        await afterAction();
      }
    });
  });
});
