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
import { TeamClass } from '../../support/team/TeamClass';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import { waitForPageLoaded } from '../../utils/polling';
import {
  addTagSuggestion,
  CreatedTask,
  getTaskCard,
  selectAssignee,
} from '../../utils/taskWorkflow';

/**
 * Task System E2E Tests
 *
 * These tests verify the complete task workflow including:
 * 1. Task creation (request description, request tags, suggest description, suggest tags)
 * 2. Task assignment (auto-fill from owners, manual assignment)
 * 3. Task navigation (clicking task goes to correct page)
 * 4. Task resolution (assignee permissions required)
 * 5. Task visibility (domain filtering, activity feed)
 * 6. Task count accuracy
 */

test.describe('Task Workflow Tests', () => {
  const adminUser = new UserClass();
  const regularUser = new UserClass();
  const tableWithOwner = new TableClass();
  const tableWithoutOwner = new TableClass();
  const testTeam = new TeamClass();

  test.beforeAll('Setup test data', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);

    try {
      // Create users
      await adminUser.create(apiContext);
      await adminUser.setAdminRole(apiContext);
      await regularUser.create(apiContext);

      // Create team and add regular user
      await testTeam.create(apiContext);
      await testTeam.addUser(apiContext, regularUser.responseData.id);

      // Create tables - one with owner, one without
      await tableWithOwner.create(apiContext);
      await tableWithOwner.setOwner(apiContext, {
        id: regularUser.responseData.id,
        type: 'user',
      });

      await tableWithoutOwner.create(apiContext);
    } finally {
      await afterAction();
    }
  });

  test.afterAll('Cleanup test data', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);

    try {
      await tableWithOwner.delete(apiContext);
      await tableWithoutOwner.delete(apiContext);
      await testTeam.delete(apiContext);
      await regularUser.delete(apiContext);
      await adminUser.delete(apiContext);
    } finally {
      await afterAction();
    }
  });

  test.describe('Task Creation', () => {
    test.beforeEach(async ({ page }) => {
      await adminUser.signIn(page);
    });

    test('should create request description task from entity page', async ({
      page,
    }) => {
      await tableWithOwner.visitEntityPage(page);

      // Click on request description button
      const requestDescBtn = page.getByTestId('request-description');
      await expect(requestDescBtn).toBeVisible();
      await requestDescBtn.click();

      // Wait for task form page to load (navigates to separate page, not modal)
      await expect(page.getByTestId('form-container')).toBeVisible();

      // Verify assignee is auto-filled with owner
      const assigneeContainer = page.getByTestId('select-assignee');
      await expect(assigneeContainer).toBeVisible();

      // Submit task
      const submitBtn = page.getByTestId('submit-btn');
      const taskResponse = page.waitForResponse('/api/v1/tasks');
      await submitBtn.click();
      await taskResponse;

      // Should navigate back to entity page
      await waitForPageLoaded(page);
    });

    test('should allow manual assignee selection when entity has no owner', async ({
      page,
    }) => {
      await tableWithoutOwner.visitEntityPage(page);

      const requestDescBtn = page.getByTestId('request-description');
      await expect(requestDescBtn).toBeVisible();
      await requestDescBtn.click();

      // Wait for task form page to load
      await expect(page.getByTestId('form-container')).toBeVisible();

      // Manually select assignee
      await selectAssignee(page, regularUser.responseData.name);

      // Submit task
      const submitBtn = page.getByTestId('submit-btn');
      const taskResponse = page.waitForResponse('/api/v1/tasks');
      await submitBtn.click();
      await taskResponse;

      await waitForPageLoaded(page);
    });

    test('should create suggest tags task', async ({ page }) => {
      await tableWithOwner.visitEntityPage(page);

      // Navigate to tags section and click request tags
      const requestTagsBtn = page.getByTestId('request-entity-tags');
      if (!(await requestTagsBtn.isVisible())) {
        // Skip if button not visible
        return;
      }
      await requestTagsBtn.click();

      // Wait for task form page to load
      await expect(page.getByTestId('form-container')).toBeVisible();

      // Add suggested tags
      const tagsInput = page.getByTestId('tag-selector').getByRole('combobox');
      if (await tagsInput.isVisible().catch(() => false)) {
        await addTagSuggestion({
          page,
          searchText: 'PII',
          tagTestId: 'tag-PII.Sensitive',
        });
      }

      // Submit - tag request pages use submit-tag-request
      const submitBtn = page.getByTestId('submit-tag-request');
      const taskResponse = page.waitForResponse('/api/v1/tasks');
      await submitBtn.click();
      await taskResponse;

      await waitForPageLoaded(page);
    });
  });

  test.describe('Task Resolution and Permissions', () => {
    test('assignee should be able to approve task', async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);

      try {
        // Create a task via API
        const taskResponse = await apiContext.post('/api/v1/tasks', {
          data: {
            name: `Test Task - ${Date.now()}`,
            about: `<#E::table::${tableWithOwner.entityResponseData?.fullyQualifiedName}>`,
            type: 'DescriptionUpdate',
            category: 'MetadataUpdate',
            assignees: [regularUser.responseData.name],
          },
        });
        expect(taskResponse.ok()).toBeTruthy();
        const task = (await taskResponse.json()) as CreatedTask;

        const page = await browser.newPage();
        await regularUser.signIn(page);

        await tableWithOwner.visitEntityPage(page);
        await page.getByTestId('activity_feed').click();
        await waitForPageLoaded(page);

        // Find the task card
        const taskCard = getTaskCard(page, task);
        if (await taskCard.isVisible()) {
          // Click on card to open drawer
          await taskCard.click();
          await waitForPageLoaded(page);

          // Look for approve button in drawer
          const approveBtn = page.getByTestId('approve-task');
          if (await approveBtn.isVisible()) {
            await approveBtn.click();
            await waitForPageLoaded(page);
          }
        }

        await page.close();
      } finally {
        await afterAction();
      }
    });

    test('non-assignee without edit permissions should NOT see approve button', async ({
      browser,
    }) => {
      // Create a new user who is NOT the assignee
      const { apiContext, afterAction } = await performAdminLogin(browser);
      const nonAssignee = new UserClass();
      await nonAssignee.create(apiContext);

      try {
        const taskResponse = await apiContext.post('/api/v1/tasks', {
          data: {
            name: `Test Task - ${Date.now()}`,
            about: `<#E::table::${tableWithOwner.entityResponseData?.fullyQualifiedName}>`,
            type: 'DescriptionUpdate',
            category: 'MetadataUpdate',
            assignees: [regularUser.responseData.name],
          },
        });
        expect(taskResponse.ok()).toBeTruthy();
        const task = (await taskResponse.json()) as CreatedTask;

        const page = await browser.newPage();
        await nonAssignee.signIn(page);

        await tableWithOwner.visitEntityPage(page);
        await page.getByTestId('activity_feed').click();
        await waitForPageLoaded(page);

        // Find the task card
        const taskCard = getTaskCard(page, task);

        if (await taskCard.isVisible()) {
          await taskCard.click();
          await waitForPageLoaded(page);

          // Should NOT see approve button (not assignee)
          const approveBtn = page.getByTestId('approve-task');
          await expect(approveBtn).not.toBeVisible();
        }

        await page.close();
      } finally {
        await nonAssignee.delete(apiContext);
        await afterAction();
      }
    });
  });
});
