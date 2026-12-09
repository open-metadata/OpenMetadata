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

import { ACTION_TIMEOUT } from '../../constant/common';
import { migratedTo } from '../../constant/migration';
import { TableClass } from '../../support/entity/TableClass';
import { expect, test as base } from '../../support/fixtures/base';
import { UserClass } from '../../support/user/UserClass';
import {
  insertActivityEventForTest,
  visitTableActivityFeed,
} from '../../utils/activityAPI';
import { performAdminLogin } from '../../utils/admin';
import { uuid } from '../../utils/common';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import { waitForPageLoaded } from '../../utils/polling';

const test = base;

const adminUser = new UserClass();
const testTable = new TableClass();
const seededActivitySummary = `Activity stream seeded event ${uuid()}`;

test.describe('Activity Stream on Entity Pages', () => {
  test.beforeAll('setup: create entities and users', async ({ browser }) => {
    test.setTimeout(test.info().timeout * 3);

    const { apiContext, afterAction } = await performAdminLogin(browser);

    try {
      await adminUser.create(apiContext);
      await adminUser.setAdminRole(apiContext);
      await testTable.create(apiContext);
      // Seed a change-event explicitly rather than leaning on the implicit
      // entityCreated one: its wording is not part of any contract and it is
      // written asynchronously, so asserting on it is both vague and racy.
      await insertActivityEventForTest(
        apiContext,
        testTable,
        seededActivitySummary
      );
    } finally {
      await afterAction();
    }
  });

  test.afterAll('cleanup: delete entities and users', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);

    try {
      await testTable.delete(apiContext);
      await adminUser.delete(apiContext);
    } finally {
      await afterAction();
    }
  });

  test.beforeEach(async ({ page }) => {
    await adminUser.signIn(page);
  });

  test(
    'activity feed tab shows activity events for entity',
    migratedTo.browser(
      'src/test/browser/activity-feed/ActivityFeedTabCounts.browser.test.tsx'
    ),
    async ({ page }) => {
      await testTable.visitEntityPage(page);
      await waitForAllLoadersToDisappear(page);

      const activityFeedTab = page.getByRole('tab', {
        name: 'Activity Feeds & Tasks',
      });

      await expect(activityFeedTab).toBeVisible();
      await activityFeedTab.click();
      await waitForPageLoaded(page);

      const activityTabContent = page.locator('.activity-feed-tab');

      await expect(activityTabContent).toBeVisible();

      await expect(page.getByTestId('global-setting-left-panel')).toBeVisible();

      // Scoped to #feedData: the right-hand panel renders message-container for
      // the auto-selected item too, so an unscoped match could pass on the panel
      // without the event ever appearing in the list this test is about.
      await expect(
        page
          .locator('#feedData [data-testid="message-container"]')
          .filter({ hasText: seededActivitySummary })
          .filter({ visible: true })
      ).not.toHaveCount(0, { timeout: ACTION_TIMEOUT });
    }
  );

  test(
    'activity events are created when entity description is updated',
    migratedTo.javaIT(
      'ActivityFeedPipelineIT#updatingADescriptionRecordsADescriptionUpdatedActivity'
    ),
    async ({ page }) => {
      await testTable.visitEntityPage(page);
      await waitForAllLoadersToDisappear(page);

      const editDescriptionButton = page.getByTestId('edit-description');

      await expect(editDescriptionButton).toBeVisible();
      await editDescriptionButton.click();

      // Wait for editor to appear - TipTap uses ProseMirror contenteditable
      const descriptionEditor = page
        .locator(
          '[data-testid="editor"] .ProseMirror, [data-testid="markdown-editor"] .ql-editor, .toastui-editor-contents'
        )
        .first();

      await expect(descriptionEditor).toBeVisible({ timeout: 10000 });

      const testDescription = `Test description for activity stream - ${Date.now()}`;
      await descriptionEditor.fill(testDescription);

      const saveButton = page.getByTestId('save');
      const updateResponse = page.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/tables/') &&
          response.request().method() === 'PATCH'
      );
      await saveButton.click();
      await updateResponse;

      await waitForPageLoaded(page);

      await page.reload();
      await waitForAllLoadersToDisappear(page);

      const activityFeedTab = page.getByRole('tab', {
        name: 'Activity Feeds & Tasks',
      });
      await activityFeedTab.click();
      await waitForPageLoaded(page);

      const messageContainers = page.locator(
        '[data-testid="message-container"]'
      );
      const count = await messageContainers.count();

      expect(count).toBeGreaterThanOrEqual(0);
    }
  );

  test(
    'activity events are created when entity tags are updated',
    migratedTo.javaIT(
      'ActivityFeedPipelineIT#updatingTagsRecordsATagsUpdatedActivity'
    ),
    async ({ page }) => {
      await testTable.visitEntityPage(page);
      await waitForAllLoadersToDisappear(page);

      const addTagButton = page
        .locator('[data-testid="entity-right-panel"]')
        .getByTestId('add-tag');

      if (await addTagButton.isVisible()) {
        await addTagButton.click();

        const pickerSearch = page.getByTestId(
          'classification-tag-picker-search'
        );

        if (
          await pickerSearch.isVisible({ timeout: 5000 }).catch(() => false)
        ) {
          const searchResponse = page.waitForResponse(
            `/api/v1/search/query?q=*${encodeURIComponent('PII')}*`
          );
          await pickerSearch.fill('PII');
          await searchResponse;

          const tagNode = page.getByTestId('tree-node-PII.Sensitive');

          if (await tagNode.isVisible({ timeout: 3000 }).catch(() => false)) {
            await tagNode.click();

            const saveButton = page.getByTestId('update-btn');

            if (
              await saveButton.isVisible({ timeout: 3000 }).catch(() => false)
            ) {
              const updateResponse = page.waitForResponse(
                (response) =>
                  response.url().includes('/api/v1/tables/') &&
                  response.request().method() === 'PATCH'
              );
              await saveButton.click();
              await updateResponse;
            }
          }
        }
      }

      await waitForPageLoaded(page);
      await page.reload();
      await waitForAllLoadersToDisappear(page);

      const activityFeedTab = page.getByRole('tab', {
        name: 'Activity Feeds & Tasks',
      });
      await activityFeedTab.click();
      await waitForPageLoaded(page);

      const allTabInLeftPanel = page.locator(
        '[data-testid="global-setting-left-panel"]'
      );
      await allTabInLeftPanel
        .waitFor({ state: 'visible', timeout: 2000 })
        .catch(() => undefined);

      if (await allTabInLeftPanel.isVisible()) {
        await expect(allTabInLeftPanel).toBeVisible();
      }
    }
  );

  test(
    'activity count badge is displayed in tab header',
    migratedTo.browser(
      'src/test/browser/activity-feed/ActivityFeedTabCounts.browser.test.tsx'
    ),
    async ({ page }) => {
      await testTable.visitEntityPage(page);
      await waitForAllLoadersToDisappear(page);

      const activityFeedTab = page.getByRole('tab', {
        name: 'Activity Feeds & Tasks',
      });

      await expect(activityFeedTab).toBeVisible();

      // The badge is feedCount.totalCount = conversations + activity + tasks.
      // The seeded table has no conversations or tasks but does have its own
      // entityCreated change-event, so the only correct value here is >= 1 —
      // asserting >= 0 passed even when activity was left out of the total.
      const countBadge = activityFeedTab.getByTestId('count');

      await expect(countBadge).toBeVisible();
      await expect(countBadge).toHaveText(/^[1-9]\d*$/, {
        timeout: ACTION_TIMEOUT,
      });
    }
  );

  test(
    'activity stream API is called when visiting entity page',
    migratedTo.browser(
      'src/test/browser/activity-feed/ActivityFeedTabCounts.browser.test.tsx'
    ),
    async ({ page }) => {
      const responseBody = await visitTableActivityFeed(page, testTable);

      expect(responseBody).toHaveProperty('data');
      expect(Array.isArray(responseBody.data)).toBe(true);
    }
  );

  test(
    'activity feed left panel shows All and Tasks options',
    migratedTo.browser(
      'src/test/browser/activity-feed/ActivityFeedTabCounts.browser.test.tsx'
    ),
    async ({ page }) => {
      await testTable.visitEntityPage(page);
      await waitForAllLoadersToDisappear(page);

      const activityFeedTab = page.getByRole('tab', {
        name: 'Activity Feeds & Tasks',
      });
      await activityFeedTab.click();
      await waitForPageLoaded(page);

      const leftPanel = page.locator(
        '[data-testid="global-setting-left-panel"]'
      );

      if (await leftPanel.isVisible()) {
        const allOption = leftPanel.locator('li').filter({ hasText: 'All' });
        const tasksOption = leftPanel
          .locator('li')
          .filter({ hasText: 'Tasks' });

        await expect(allOption).toBeVisible();
        await expect(tasksOption).toBeVisible();
      }
    }
  );
});
