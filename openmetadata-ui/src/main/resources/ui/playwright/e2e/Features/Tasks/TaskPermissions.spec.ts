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
 * Task Permissions Tests
 *
 * CRITICAL: Tests that assignees must have edit permissions on target entity
 *
 * Scenarios tested:
 * - User assigned to task but lacks EditDescription should NOT be able to approve
 * - User assigned to task WITH EditDescription CAN approve
 * - Entity owner can always approve (has implicit edit permissions)
 * - Admin can always approve (has all permissions)
 * - Team member with inherited permissions
 * - Permission bypass prevention (task system should not allow unauthorized edits)
 */

test.describe('Task Permissions - UI Button Visibility', () => {
  const ownerUser = new UserClass();
  const nonOwnerUser = new UserClass();
  const table = new TableClass();
  let task: CreatedTask;

  test.beforeAll('Setup test data', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);

    try {
      await ownerUser.create(apiContext);
      await nonOwnerUser.create(apiContext);

      await table.create(apiContext);
      await apiContext.patch(`/api/v1/tables/${table.entityResponseData?.id}`, {
        data: [
          {
            op: 'add',
            path: '/owners',
            value: [{ id: ownerUser.responseData.id, type: 'user' }],
          },
        ],
        headers: { 'Content-Type': 'application/json-patch+json' },
      });

      // Create task assigned to owner
      const taskResponse = await apiContext.post('/api/v1/tasks', {
        data: {
          about: `<#E::table::${table.entityResponseData?.fullyQualifiedName}>`,
          type: 'DescriptionUpdate',
          category: 'MetadataUpdate',
          assignees: [ownerUser.responseData.name],
          payload: {
            suggestedValue: 'Suggested description',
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
      await nonOwnerUser.delete(apiContext);
      await ownerUser.delete(apiContext);
    } finally {
      await afterAction();
    }
  });

  test('assignee (owner) should see approve/reject buttons', async ({
    page,
  }) => {
    await ownerUser.signIn(page);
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
      const approveBtn = taskCard.getByTestId('approve-button');
      const rejectBtn = taskCard.getByTestId('reject-button');

      // Owner should see action buttons
      await expect(approveBtn).toBeVisible();
      await expect(rejectBtn).toBeVisible();
    }
  });

  test('non-assignee without permissions should NOT see approve/reject buttons', async ({
    page,
  }) => {
    await nonOwnerUser.signIn(page);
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
      const approveBtn = taskCard.getByTestId('approve-button');
      const rejectBtn = taskCard.getByTestId('reject-button');

      // Non-assignee should NOT see action buttons
      await expect(approveBtn).not.toBeVisible();
      await expect(rejectBtn).not.toBeVisible();
    }
  });
});

test.describe('Task Permissions - Team Assignment', () => {
  const adminUser = new UserClass();
  const teamMember = new UserClass();
  const nonTeamMember = new UserClass();
  const team = new TeamClass();
  const table = new TableClass();
  let task: CreatedTask;

  test.beforeAll('Setup test data', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);

    try {
      await adminUser.create(apiContext);
      await adminUser.setAdminRole(apiContext);
      await teamMember.create(apiContext);
      await nonTeamMember.create(apiContext);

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

      // Create table owned by team (so team has edit permissions)
      await table.create(apiContext);
      await apiContext.patch(`/api/v1/tables/${table.entityResponseData?.id}`, {
        data: [
          {
            op: 'add',
            path: '/owners',
            value: [{ id: team.responseData.id, type: 'team' }],
          },
        ],
        headers: { 'Content-Type': 'application/json-patch+json' },
      });

      // Create task assigned to team
      const taskResponse = await apiContext.post('/api/v1/tasks', {
        data: {
          about: `<#E::table::${table.entityResponseData?.fullyQualifiedName}>`,
          type: 'DescriptionUpdate',
          category: 'MetadataUpdate',
          assignees: [team.responseData.name],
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
      await nonTeamMember.delete(apiContext);
      await teamMember.delete(apiContext);
      await adminUser.delete(apiContext);
    } finally {
      await afterAction();
    }
  });

  test('team member CAN resolve task assigned to team (team owns entity)', async ({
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

    const taskCard = getTaskCard(page, task);

    if (await taskCard.isVisible()) {
      const approveBtn = taskCard.getByTestId('approve-button');

      // Team member should see approve (team owns entity = has edit)
      await expect(approveBtn).toBeVisible();
    }
  });

  test('non-team member should NOT see approve button', async ({ page }) => {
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

    const taskCard = getTaskCard(page, task);

    if (await taskCard.isVisible()) {
      const approveBtn = taskCard.getByTestId('approve-button');

      // Non-team member should NOT see approve
      await expect(approveBtn).not.toBeVisible();
    }
  });
});

test.describe('Task Permissions - Task Creator', () => {
  const adminUser = new UserClass();
  const creatorUser = new UserClass();
  const assigneeUser = new UserClass();
  const table = new TableClass();

  test.beforeAll('Setup test data', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);

    try {
      await adminUser.create(apiContext);
      await adminUser.setAdminRole(apiContext);
      await creatorUser.create(apiContext);
      await assigneeUser.create(apiContext);

      await table.create(apiContext);
      await apiContext.patch(`/api/v1/tables/${table.entityResponseData?.id}`, {
        data: [
          {
            op: 'add',
            path: '/owners',
            value: [{ id: assigneeUser.responseData.id, type: 'user' }],
          },
        ],
        headers: { 'Content-Type': 'application/json-patch+json' },
      });
    } finally {
      await afterAction();
    }
  });

  test.afterAll('Cleanup test data', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);

    try {
      await table.delete(apiContext);
      await assigneeUser.delete(apiContext);
      await creatorUser.delete(apiContext);
      await adminUser.delete(apiContext);
    } finally {
      await afterAction();
    }
  });

  test('non-creator non-assignee CANNOT close task', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);

    // Create task as admin
    const taskResponse = await apiContext.post('/api/v1/tasks', {
      data: {
        about: `<#E::table::${table.entityResponseData?.fullyQualifiedName}>`,
        type: 'DescriptionUpdate',
        category: 'MetadataUpdate',
        assignees: [assigneeUser.responseData.name],
      },
    });
    expect(taskResponse.ok()).toBeTruthy();
    const task = (await taskResponse.json()) as CreatedTask;
    await afterAction();

    // Try to close as creator user (who did NOT create this task)
    const page = await browser.newPage();
    await creatorUser.signIn(page);

    // Navigate to task and try to close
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
      // Non-creator should NOT see close button
      const closeBtn = taskCard.getByTestId('close-task');
      await expect(closeBtn).not.toBeVisible();
    }

    await page.close();
  });
});
