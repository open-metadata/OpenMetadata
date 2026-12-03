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

import { expect, Page } from '@playwright/test';
import { PLAYWRIGHT_BASIC_TEST_TAG_OBJ } from '../../constant/config';
import { migratedTo } from '../../constant/migration';
import { SidebarItem } from '../../constant/sidebar';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import { redirectToHomePage } from '../../utils/common';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import { getCellByName } from '../../utils/scopedLocators';
import { sidebarClick } from '../../utils/sidebar';
import { test } from '../fixtures/pages';

const BROWSER_TEST = migratedTo.browser(
  'src/pages/OnlineUsersPage/OnlineUsersPage.browser.test.tsx'
);

let testUser: UserClass;

const ONLINE_USERS_PATH = '/settings/members/online-users';

const navigateToOnlineUsersPage = async (page: Page) => {
  const onlineUsersRes = page.waitForResponse(
    (response) =>
      response.url().includes('/api/v1/users/online') &&
      response.request().method() === 'GET'
  );

  await page.goto(ONLINE_USERS_PATH, { waitUntil: 'domcontentloaded' });
  await page.waitForURL(`**${ONLINE_USERS_PATH}**`, {
    waitUntil: 'domcontentloaded',
  });
  const onlineUsersResponse = await onlineUsersRes;

  expect(onlineUsersResponse.status()).toBe(200);

  await waitForAllLoadersToDisappear(page);

  await expect(page.getByTestId('online-users-page')).toBeVisible();
  await expect(page.getByTestId('online-users-table')).toBeVisible();
};

test.describe('Online Users Feature', PLAYWRIGHT_BASIC_TEST_TAG_OBJ, () => {
  test.beforeAll(async ({ browser }) => {
    testUser = new UserClass();

    const { apiContext, afterAction } = await performAdminLogin(browser);
    await testUser.create(apiContext);
    await afterAction();
  });

  test.afterAll(async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    await testUser.delete(apiContext);
    await afterAction();
  });

  test(
    'Should show online users under Settings > Members > Online Users for admins',
    BROWSER_TEST,
    async ({ page }) => {
      await navigateToOnlineUsersPage(page);

      // Verify we're on the Online Users page
      await expect(
        page.getByRole('heading', { name: 'Online Users' })
      ).toBeVisible();

      // Verify the online users table is displayed
      await expect(page.getByTestId('online-users-table')).toBeVisible();

      // Verify table headers
      await expect(
        page.getByRole('columnheader').filter({ hasText: 'Name' })
      ).toBeVisible();
      await expect(
        page.getByRole('columnheader').filter({ hasText: 'Email' })
      ).toBeVisible();
      await expect(
        page.getByRole('columnheader').filter({ hasText: 'Last Activity' })
      ).toBeVisible();
      await expect(
        page.getByRole('columnheader').filter({ hasText: 'Teams' })
      ).toBeVisible();
      await expect(
        page.getByRole('columnheader').filter({ hasText: 'Roles' })
      ).toBeVisible();

      // Check for time filter dropdown (labeled as "Time window:")
      await expect(page.getByText('Time window:')).toBeVisible();

      // Current selection should show "Last 24 hours" by default
      const timeFilterDropdown = page.getByTestId('time-window-select');

      await expect(timeFilterDropdown.getByRole('button')).toHaveText(
        'Last 24 hours'
      );
    }
  );

  test('Should update user activity time when user navigates', async ({
    browser,
    page,
  }) => {
    const userPage = await browser.newPage();
    try {
      await testUser.signIn(userPage);
      await redirectToHomePage(userPage);
      await sidebarClick(userPage, SidebarItem.EXPLORE);
      await waitForAllLoadersToDisappear(userPage);
    } finally {
      await userPage.close();
    }

    await navigateToOnlineUsersPage(page);

    const displayName = testUser.responseData.displayName;
    const searchResponse = page.waitForResponse(
      '/api/v1/search/query?q=*&index=user&from=0&size=*'
    );
    await page.getByTestId('searchbar').fill(displayName);
    await searchResponse;
    await waitForAllLoadersToDisappear(page);

    const userCell = getCellByName(page, displayName).first();
    await expect(userCell).toBeVisible();

    const userRow = page.locator('tr').filter({ has: userCell });
    const activityCell = userRow.locator('td:nth-child(3)');

    await expect(activityCell).toHaveText(
      /(Online now|\d+\s+(seconds?|minutes?)\s+ago)/
    );
  });

  test(
    'Should not show bots in online users list',
    migratedTo.javaIT(
      'UserResourceIT#test_listOnlineUsers_allTimeWindow_includesUserWithNoActivity'
    ),
    async ({ page }) => {
      await navigateToOnlineUsersPage(page);

      // Verify bot users are not shown (ingestion-bot should not be visible)
      const rowTexts = await page.locator('tbody tr').allTextContents();

      // Check each row doesn't contain bot users
      for (const rowText of rowTexts) {
        expect(rowText).not.toContain('ingestion-bot');
      }
    }
  );

  test('Should filter users by time window', BROWSER_TEST, async ({ page }) => {
    await navigateToOnlineUsersPage(page);

    const timeFilterDropdown = page.getByTestId('time-window-select');

    // Verify default filter is "Last 24 hours"
    await expect(timeFilterDropdown.getByRole('button')).toHaveText(
      'Last 24 hours'
    );

    // Click on the time filter dropdown
    await timeFilterDropdown.click();

    await expect(
      page.getByRole('option', { name: 'Last 5 minutes' })
    ).toBeVisible();
    await expect(page.getByRole('option', { name: 'Last hour' })).toBeVisible();
    await expect(
      page.getByRole('option', { name: 'Last 24 hours' })
    ).toBeVisible();

    const onlineRes = page.waitForResponse(
      '/api/v1/users/online?timeWindow=60&*'
    );

    // Select a different time window
    await page.getByRole('option', { name: 'Last hour' }).click();
    const onlineResponse = await onlineRes;

    expect(onlineResponse.status()).toBe(200);

    // Verify the filter has changed
    await expect(timeFilterDropdown.getByRole('button')).toHaveText(
      'Last hour'
    );

    // The table should exist (with or without data)
    await expect(page.getByTestId('online-users-table')).toBeVisible();
  });

  test(
    'Non-admin users should not see Online Users page',
    BROWSER_TEST,
    async ({ dataConsumerPage }) => {
      await redirectToHomePage(dataConsumerPage);
      await sidebarClick(dataConsumerPage, SidebarItem.SETTINGS);

      await dataConsumerPage.getByTestId('members').click();
      await waitForAllLoadersToDisappear(dataConsumerPage);

      await expect(
        dataConsumerPage.getByTestId('members.online-users')
      ).toBeHidden();
    }
  );

  test(
    'Should show correct last activity format',
    BROWSER_TEST,
    async ({ page }) => {
      await navigateToOnlineUsersPage(page);
      // Check various time formats in the Last Activity column
      const activityCells = page.locator('tbody tr td:nth-child(3)');
      const count = await activityCells.count();

      // If no users are online within the time window, that's ok - just skip
      if (count === 0) {
        // Check that "No data" message is shown
        await expect(page.getByText('No data')).toBeVisible();

        return;
      }

      // Check first few activity times
      const activityTexts = (await activityCells.allTextContents()).slice(0, 3);

      for (const text of activityTexts) {
        // Should contain either "Online now" or time format like "51 minutes ago"
        expect(text).toMatch(
          /(Online now|\d+\s+(minutes?|hours?|days?)\s+ago)/
        );
      }
    }
  );

  test('Should show user displayName in online users table', async ({
    browser,
    page,
  }) => {
    test.slow(); // Mark this test as slow since it involves multiple logins and navigation
    await test.step('Visit Explore Page as New User', async () => {
      const userPage = await browser.newPage();
      await testUser.signIn(userPage);
      await redirectToHomePage(userPage);

      // 1 step - go to explore page using new user
      await sidebarClick(userPage, SidebarItem.EXPLORE);
      await waitForAllLoadersToDisappear(userPage);

      await userPage.close();
    });

    await test.step('Verify Online User as Admin', async () => {
      const displayName = testUser.responseData.displayName;

      // 2 step - go to online user page and check that user display name should present
      await navigateToOnlineUsersPage(page);

      // Search for the user to ensure it is visible in the list
      const searchResponse = page.waitForResponse(
        '/api/v1/search/query?q=*&index=user&from=0&size=*'
      );
      await page.getByTestId('searchbar').fill(displayName);
      await searchResponse;

      await waitForAllLoadersToDisappear(page);

      await expect(
        getCellByName(page, displayName).filter({ visible: true })
      ).not.toHaveCount(0);

      // Search by email should surface the same user
      const emailSearchResponse = page.waitForResponse(
        '/api/v1/search/query?q=*&index=user&from=0&size=*'
      );
      await page.getByTestId('searchbar').fill(testUser.data.email);
      await emailSearchResponse;

      await waitForAllLoadersToDisappear(page);

      await expect(
        getCellByName(page, displayName).filter({ visible: true })
      ).not.toHaveCount(0);
    });
  });
});
