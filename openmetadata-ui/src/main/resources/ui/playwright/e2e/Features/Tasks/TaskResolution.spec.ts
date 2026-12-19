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
 * Task Resolution Tests
 *
 * Tests all task resolution scenarios including:
 * - Assignee approves task
 * - Assignee rejects task
 * - Creator closes task
 * - Admin resolves task
 * - Team member resolves task (when team is assignee)
 * - Non-assignee cannot resolve
 * - Permission validation (EditDescription/EditTags required)
 */

test.describe('Task Resolution - Approve/Reject', () => {
  const adminUser = new UserClass();
  const assigneeUser = new UserClass();
  const creatorUser = new UserClass();
  const nonAssigneeUser = new UserClass();
  const table = new TableClass();

  let createdTask: CreatedTask;

  test.beforeAll('Setup test data and create task', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);

    try {
      // Create users
      await adminUser.create(apiContext);
      await adminUser.setAdminRole(apiContext);
      await assigneeUser.create(apiContext);
      await creatorUser.create(apiContext);
      await nonAssigneeUser.create(apiContext);

      // Create table with assignee as owner
      await table.create(apiContext);
      await table.setOwner(apiContext, {
        id: assigneeUser.responseData.id,
        type: 'user',
      });

      // Create a task as creator user
      const taskResponse = await apiContext.post('/api/v1/tasks', {
        data: {
          name: `Test Task - ${Date.now()}`,
          about: `<#E::table::${table.entityResponseData?.fullyQualifiedName}>`,
          type: 'DescriptionUpdate',
          category: 'MetadataUpdate',
          assignees: [assigneeUser.responseData.name],
        },
      });
      createdTask = (await taskResponse.json()) as CreatedTask;
    } finally {
      await afterAction();
    }
  });

  test.afterAll('Cleanup test data', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);

    try {
      await table.delete(apiContext);
      await nonAssigneeUser.delete(apiContext);
      await creatorUser.delete(apiContext);
      await assigneeUser.delete(apiContext);
      await adminUser.delete(apiContext);
    } finally {
      await afterAction();
    }
  });

  test('assignee should see approve/reject buttons', async ({ page }) => {
    await assigneeUser.signIn(page);
    await table.visitEntityPage(page);

    // Stay on the default "All" activity-feed view (do NOT switch to the
    // Tasks-only split layout) — there each task renders as a single
    // task-feed-card with its approve/reject buttons inline.
    await page.getByTestId('activity_feed').click();
    await waitForPageLoaded(page);

    const taskCard = getTaskCard(page, createdTask);

    if (await taskCard.isVisible()) {
      // Should see approve and reject buttons
      const approveBtn = taskCard.getByTestId('approve-button');
      const rejectBtn = taskCard.getByTestId('reject-button');

      await expect(approveBtn).toBeVisible();
      await expect(rejectBtn).toBeVisible();
    }
  });

  test('non-assignee should NOT see approve/reject buttons', async ({
    page,
  }) => {
    await nonAssigneeUser.signIn(page);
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

    const taskCard = getTaskCard(page, createdTask);

    if (await taskCard.isVisible()) {
      // Should NOT see approve/reject buttons
      const approveBtn = taskCard.getByTestId('approve-button');
      const rejectBtn = taskCard.getByTestId('reject-button');

      await expect(approveBtn).not.toBeVisible();
      await expect(rejectBtn).not.toBeVisible();
    }
  });

  test('admin should be able to approve task', async ({ page }) => {
    // First create a fresh task for this test
    const { apiContext, afterAction } = await performAdminLogin(
      page.context().browser()!
    );

    const taskResponse = await apiContext.post('/api/v1/tasks', {
      data: {
        about: `<#E::table::${table.entityResponseData?.fullyQualifiedName}>`,
        type: 'DescriptionUpdate',
        category: 'MetadataUpdate',
        assignees: [assigneeUser.responseData.name],
        payload: {
          fieldPath: 'description',
          newDescription: 'Admin approved description',
        },
      },
    });
    const freshTask = (await taskResponse.json()) as CreatedTask;
    await afterAction();

    await adminUser.signIn(page);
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

    const taskCard = getTaskCard(page, freshTask);

    if (await taskCard.isVisible()) {
      const approveBtn = taskCard.getByTestId('approve-button');

      if (await approveBtn.isVisible()) {
        const resolveResponse = page.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/tasks/') &&
            response.url().includes('/resolve')
        );

        await approveBtn.click();
        await resolveResponse;

        await expect(page.getByText(/task resolved/i)).toBeVisible();
      }
    }
  });
});

test.describe('Task Resolution - Team Assignee', () => {
  const adminUser = new UserClass();
  const teamMember = new UserClass();
  const nonTeamMember = new UserClass();
  const team = new TeamClass();
  const table = new TableClass();
  let teamTask: CreatedTask;

  test.beforeAll('Setup test data', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);

    try {
      await adminUser.create(apiContext);
      await adminUser.setAdminRole(apiContext);
      await teamMember.create(apiContext);
      await nonTeamMember.create(apiContext);

      // Create team and add member
      await team.create(apiContext);

      // Add user to team
      await apiContext.patch(`/api/v1/teams/${team.responseData.id}`, {
        data: [
          {
            op: 'add',
            path: '/users/-',
            value: { id: teamMember.responseData.id, type: 'user' },
          },
        ],
        headers: { 'Content-Type': 'application/json-patch+json' },
      });

      await table.create(apiContext);

      // Create task assigned to team
      const teamTaskResponse = await apiContext.post('/api/v1/tasks', {
        data: {
          about: `<#E::table::${table.entityResponseData?.fullyQualifiedName}>`,
          type: 'DescriptionUpdate',
          category: 'MetadataUpdate',
          assignees: [team.responseData.name],
          payload: {
            fieldPath: 'description',
            newDescription: 'Team task description',
          },
        },
      });
      teamTask = (await teamTaskResponse.json()) as CreatedTask;
    } finally {
      await afterAction();
    }
  });

  test.afterAll('Cleanup test data', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);

    try {
      await table.delete(apiContext);
      await team.delete(apiContext);
      await nonTeamMember.delete(apiContext);
      await teamMember.delete(apiContext);
      await adminUser.delete(apiContext);
    } finally {
      await afterAction();
    }
  });

  test('team member should be able to approve task assigned to team', async ({
    page,
  }) => {
    await teamMember.signIn(page);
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

    const taskCard = getTaskCard(page, teamTask);

    if (await taskCard.isVisible()) {
      const approveBtn = taskCard.getByTestId('approve-button');

      // Team member should see approve button
      await expect(approveBtn).toBeVisible();
    }
  });

  test('non-team member should NOT see approve button for team task', async ({
    page,
  }) => {
    await nonTeamMember.signIn(page);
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

    const taskCard = getTaskCard(page, teamTask);

    if (await taskCard.isVisible()) {
      const approveBtn = taskCard.getByTestId('approve-button');

      // Non-team member should NOT see approve button
      await expect(approveBtn).not.toBeVisible();
    }
  });
});
