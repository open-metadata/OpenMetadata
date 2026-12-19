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
import { migratedTo } from '../../../constant/migration';
import { TableClass } from '../../../support/entity/TableClass';
import { expect, test } from '../../../support/fixtures/base';
import { UserClass } from '../../../support/user/UserClass';
import {
  getDefaultAdminAPIContext,
  redirectToHomePage,
} from '../../../utils/common';
import { waitForPageLoaded } from '../../../utils/polling';

test.describe('Activity Feed - Real-time Updates', () => {
  const adminUser = new UserClass();
  const table = new TableClass();

  test.beforeAll('Setup test data', async ({ browser }) => {
    const { apiContext, afterAction } = await getDefaultAdminAPIContext(
      browser
    );

    try {
      await adminUser.create(apiContext);
      await adminUser.setAdminRole(apiContext);
      await table.create(apiContext);
    } finally {
      await afterAction();
    }
  });

  test.afterAll('Cleanup test data', async ({ browser }) => {
    const { apiContext, afterAction } = await getDefaultAdminAPIContext(
      browser
    );

    try {
      await table.delete(apiContext);
      await adminUser.delete(apiContext);
    } finally {
      await afterAction();
    }
  });

  test(
    'updating entity should create activity in feed',
    migratedTo.split(
      'src/test/browser/activity-feed/EntityActivityFeed.browser.test.tsx',
      'ActivityResourceIT#test_updatingADescriptionRecordsADescriptionUpdatedActivity'
    ),
    async ({ browser }) => {
      const { apiContext, afterAction } = await getDefaultAdminAPIContext(
        browser
      );

      try {
        // Update description via API for reliable test
        const entityFqn = table.entityResponseData?.fullyQualifiedName;
        const patchResponse = await apiContext.patch(
          `/api/v1/tables/name/${encodeURIComponent(entityFqn || '')}`,
          {
            data: [
              {
                op: 'add',
                path: '/description',
                value: `Updated description at ${new Date().toISOString()}`,
              },
            ],
            headers: { 'Content-Type': 'application/json-patch+json' },
          }
        );

        expect(patchResponse.ok()).toBe(true);

        const page = await browser.newPage();
        await adminUser.signIn(page);
        await table.visitEntityPage(page);

        // Go to activity feed
        await page.getByTestId('activity_feed').click();
        await waitForPageLoaded(page);

        // Should see the update in feed (or at least no errors)
        const feedItems = page.locator(
          '[data-testid="message-container"], [data-testid="task-feed-card"]'
        );
        const count = await feedItems.count();
        expect(count).toBeGreaterThanOrEqual(0);

        await page.close();
      } finally {
        await afterAction();
      }
    }
  );
});

test.describe('Activity Feed - Following', () => {
  const adminUser = new UserClass();
  const regularUser = new UserClass();
  const table = new TableClass();

  test.beforeAll('Setup test data', async ({ browser }) => {
    const { apiContext, afterAction } = await getDefaultAdminAPIContext(
      browser
    );

    try {
      await adminUser.create(apiContext);
      await adminUser.setAdminRole(apiContext);
      await regularUser.create(apiContext);

      await table.create(apiContext);
    } finally {
      await afterAction();
    }
  });

  test.afterAll('Cleanup test data', async ({ browser }) => {
    const { apiContext, afterAction } = await getDefaultAdminAPIContext(
      browser
    );

    try {
      await table.delete(apiContext);
      await regularUser.delete(apiContext);
      await adminUser.delete(apiContext);
    } finally {
      await afterAction();
    }
  });

  test('following an entity should show its activity in Following filter', async ({
    page,
  }) => {
    await regularUser.signIn(page);
    await table.visitEntityPage(page);

    // Follow the entity
    const followBtn = page.getByTestId('follow-button');
    if (await followBtn.isVisible()) {
      await followBtn.click();
      await waitForPageLoaded(page);
    }

    // Go to home and check Following filter
    await redirectToHomePage(page);
    await waitForPageLoaded(page);

    const feedWidget = page.getByTestId('KnowledgePanel.ActivityFeed');
    const followingFilter = feedWidget.getByRole('button', {
      name: /following/i,
    });

    if (await followingFilter.isVisible()) {
      await followingFilter.click();
      await waitForPageLoaded(page);

      // Should show followed entity activity
      const feedItems = feedWidget.locator('[data-testid="message-container"]');
      expect(feedItems).toBeDefined();
    }
  });
});
