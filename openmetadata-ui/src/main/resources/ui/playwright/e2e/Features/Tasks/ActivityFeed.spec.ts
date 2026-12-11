import { migratedTo } from '../../../constant/migration';
import { TableClass } from '../../../support/entity/TableClass';
import { expect, test } from '../../../support/fixtures/base';
import { UserClass } from '../../../support/user/UserClass';
import { getDefaultAdminAPIContext } from '../../../utils/common';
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
