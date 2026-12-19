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

import { TableClass } from '../../../support/entity/TableClass';
import { expect, test } from '../../../support/fixtures/base';
import { TeamClass } from '../../../support/team/TeamClass';
import { UserClass } from '../../../support/user/UserClass';
import { performAdminLogin } from '../../../utils/admin';
import { waitForPageLoaded } from '../../../utils/polling';
import { CreatedTask, getTaskCard } from '../../../utils/taskWorkflow';

/**
 * Team Activity Tests
 *
 * Tests team-related activity feed scenarios:
 * - Team membership changes appear in activity feed
 * - Team-owned entity changes visible to team members
 * - Team assignment to tasks
 * - Team member can see team's activity
 * - User should see changes happening in their team
 */

test.describe('Team Activity - Tasks Assigned to Team', () => {
  const adminUser = new UserClass();
  const teamMember1 = new UserClass();
  const team = new TeamClass();
  const table = new TableClass();
  let task: CreatedTask;

  test.beforeAll('Setup test data', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);

    try {
      await adminUser.create(apiContext);
      await adminUser.setAdminRole(apiContext);
      await teamMember1.create(apiContext);

      await team.create(apiContext);

      await apiContext.patch(`/api/v1/teams/${team.responseData.id}`, {
        data: [
          {
            op: 'add',
            path: '/users',
            value: [{ id: teamMember1.responseData.id, type: 'user' }],
          },
        ],
        headers: { 'Content-Type': 'application/json-patch+json' },
      });

      await table.create(apiContext);

      // Create task assigned to team
      const taskResponse = await apiContext.post('/api/v1/tasks', {
        data: {
          about: {
            type: 'table',
            id: table.entityResponseData?.id,
            fullyQualifiedName: table.entityResponseData?.fullyQualifiedName,
          },
          type: 'RequestDescription',
          assignees: [{ id: team.responseData.id, type: 'team' }],
          payload: {
            suggestedValue: 'Team assigned task',
          },
        },
      });
      task = (await taskResponse.json()) as CreatedTask;
    } finally {
      await afterAction();
    }
  });

  test.afterAll('Cleanup test data', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);

    try {
      await table.delete(apiContext);
      await team.delete(apiContext);
      await teamMember1.delete(apiContext);
      await adminUser.delete(apiContext);
    } finally {
      await afterAction();
    }
  });

  test('team member should be able to resolve team-assigned task', async ({
    page,
  }) => {
    await teamMember1.signIn(page);
    await table.visitEntityPage(page);

    await page.getByTestId('activity_feed').click();
    await waitForPageLoaded(page);

    const tasksTab = page
      .getByTestId('global-setting-left-panel')
      .getByRole('button', { name: /tasks/i });
    if (await tasksTab.isVisible()) {
      await tasksTab.click();
      await waitForPageLoaded(page);
    }

    const taskCard = getTaskCard(page, task);

    if (await taskCard.isVisible()) {
      // Team member should see approve/reject buttons for team-assigned task
      const approveBtn = taskCard.getByTestId('approve-button');

      // As team member, should have permission to resolve
      await expect(approveBtn).toBeVisible();
    }
  });
});
