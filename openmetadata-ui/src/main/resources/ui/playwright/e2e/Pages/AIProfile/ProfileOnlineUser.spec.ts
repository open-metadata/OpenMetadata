/*
 *  Copyright 2026 Collate.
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
import { performAdminLogin } from '../../../utils/admin';
import {
  navigateToMembersPanel,
  openOnlineUsersPanel,
} from '../../../utils/aiProfile';
import { expect, test } from '../../fixtures/pages';

// Ports e2e/Features/OnlineUsers.spec.ts onto the AI-mode Online Users panel.
// The classic antd `.ant-select-dropdown` + positional `td:nth-child` selectors
// are rewritten to the core-ui Select (`getByRole('option')`) and named columns.

test.describe('AI Profile Online Users', () => {
  test.beforeAll(async ({ browser }) => {
    const { afterAction } = await performAdminLogin(browser);
    await afterAction();
  });

  test(
    'Should render the online users table with headers and default window',
    migratedTo.browser(
      'src/test/browser/teams/ProfileMembers.browser.test.tsx'
    ),
    async ({ page }) => {
      await navigateToMembersPanel(page);
      await openOnlineUsersPanel(page);

      await expect(page.getByTestId('online-users-table')).toBeVisible();
      await expect(
        page.getByRole('columnheader', { name: 'Name' })
      ).toBeVisible();
      await expect(
        page.getByRole('columnheader', { name: 'Email' })
      ).toBeVisible();
      await expect(
        page.getByRole('columnheader', { name: 'Last Activity' })
      ).toBeVisible();
      await expect(page.getByTestId('time-window-select')).toContainText(
        'Last 24 hours'
      );
    }
  );

  test(
    'Should filter online users by time window',
    migratedTo.browser(
      'src/test/browser/teams/ProfileMembers.browser.test.tsx'
    ),
    async ({ page }) => {
      await navigateToMembersPanel(page);
      await openOnlineUsersPanel(page);

      const filtered = page.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/users/online') &&
          response.url().includes('timeWindow=60')
      );
      await page.getByTestId('time-window-select').click();
      await page.getByRole('option', { name: 'Last hour' }).click();
      await filtered;

      await expect(page.getByTestId('online-users-table')).toBeVisible();
    }
  );

  // As in classic: Members opens to anyone who may view teams or users, but
  // Online users stays admin-only.
  test('Non-admin users see Members without the Online users section', async ({
    dataConsumerPage,
  }) => {
    await navigateToMembersPanel(dataConsumerPage);

    await expect(
      dataConsumerPage.getByTestId('members-card-users')
    ).toBeVisible();
    await expect(
      dataConsumerPage.getByTestId('members-card-online-users')
    ).toBeHidden();
  });
});
