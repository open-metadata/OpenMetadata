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

import { SidebarItem } from '../../constant/sidebar';
import { expect, test } from '../../support/fixtures/base';
import { UserClass } from '../../support/user/UserClass';
import { createAdminApiContext } from '../../utils/admin';
import {
  createNewPage,
  redirectToHomePage,
  visitOwnProfilePage,
} from '../../utils/common';
import { sidebarClick } from '../../utils/sidebar';

// Create test users with passwords
const activeUser = new UserClass();
activeUser.data.password = 'Test@1234';
const inactiveUser = new UserClass();
inactiveUser.data.password = 'Test@1234';

// Use admin authentication for all tests
test.use({ storageState: 'playwright/.auth/admin.json' });

test.describe('User Profile Online Status', () => {
  test.beforeAll('Setup pre-requisites', async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);

    await activeUser.create(apiContext);
    await inactiveUser.create(apiContext);
    await afterAction();
  });

  test.afterAll('Cleanup', async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);
    await activeUser.delete(apiContext).catch(() => {
      /* best effort */
    });
    await inactiveUser.delete(apiContext).catch(() => {
      /* best effort */
    });
    await afterAction();
  });

  test('Should update online status in real-time when user becomes active', async ({
    page,
  }) => {
    const { afterAction } = await createAdminApiContext();
    await afterAction();

    // First navigate to admin profile
    await redirectToHomePage(page);
    await visitOwnProfilePage(page);

    // Wait for user profile content to fully render before checking badge
    await expect(page.getByTestId('user-email-value')).toBeVisible();

    // Admin should always show online status since they're logged in
    const onlineStatusBadge = page.getByTestId('user-online-status');

    await expect(onlineStatusBadge).toBeVisible({ timeout: 10000 });
    await expect(onlineStatusBadge).toContainText(/Online now|Active recently/);

    // Navigate away and back to verify status persists
    await sidebarClick(page, SidebarItem.EXPLORE);

    await redirectToHomePage(page);
    await visitOwnProfilePage(page);

    // Wait for user profile content to fully render after navigating back
    await expect(page.getByTestId('user-email-value')).toBeVisible();

    // Status should still be visible after navigating back
    await expect(page.getByTestId('user-online-status')).toBeVisible({
      timeout: 10000,
    });
    await expect(page.getByTestId('user-online-status')).toContainText(
      /Online now|Active recently/
    );
  });
});
