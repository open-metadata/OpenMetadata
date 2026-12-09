/*
 *  Copyright 2022 Collate.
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

import test, { expect } from '@playwright/test';
import { migratedTo } from '../../constant/migration';
import { GlobalSettingOptions } from '../../constant/settings';
import {
  createNewPage,
  fillDescriptionBox,
  generateRandomUsername,
  redirectToHomePage,
  uuid,
} from '../../utils/common';
import { settingClick } from '../../utils/sidebar';
import { visitUserProfilePage } from '../../utils/user';

const roleName = `Add-Role-test-${uuid()}`;
const user = generateRandomUsername();
const userDisplayName = user.firstName + ' ' + user.lastName;
const userName = user.email.split('@')[0].toLowerCase();

// use the admin user to login
test.use({ storageState: 'playwright/.auth/admin.json' });

test.describe.serial('Add role and assign it to the user', () => {
  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
  });

  test.afterAll('cleanup', async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);

    await apiContext.delete(`/api/v1/roles/name/${roleName}`);
    await apiContext.delete(`/api/v1/users/name/${userName}`);

    await afterAction();
  });

  test('Create role', async ({ page }) => {
    await settingClick(page, GlobalSettingOptions.ROLES);

    await page.click('[data-testid="add-role"]');

    await page.fill('[data-testid="name"]', roleName);
    await fillDescriptionBox(page, `description for ${roleName}`);

    const policiesInput = page.getByTestId('policies').getByRole('combobox');
    for (const policy of ['Data Consumer Policy', 'Data Steward Policy']) {
      await policiesInput.fill('Data');
      await page.getByRole('option', { name: policy, exact: true }).click();
    }
    await policiesInput.press('Escape');

    const policyResponse = page.waitForResponse(`/api/v1/roles`);

    await page.click('[data-testid="submit-btn"]');
    await policyResponse;

    await page.waitForURL(`**/settings/access/roles/${roleName}`, {
      waitUntil: 'domcontentloaded',
    });

    await page.getByTestId('inactive-link').waitFor();

    await expect(page.locator('[data-testid="inactive-link"]')).toHaveText(
      roleName
    );
    await expect(
      page.locator(
        '[data-testid="asset-description-container"] [data-testid="viewer-container"]'
      )
    ).toContainText(`description for ${roleName}`);
  });

  test(
    'Create new user and assign new role to him',
    migratedTo.split(
      'src/test/browser/users/CreateUser.browser.test.tsx',
      'UserResourceIT#test_createUserWithRoles'
    ),
    async ({ page }) => {
      await settingClick(page, GlobalSettingOptions.USERS);

      const initialRolesResponse = page.waitForResponse(
        '/api/v1/roles/search?*'
      );
      await page.click('[data-testid="add-user"]');
      await initialRolesResponse;

      await page.fill('[data-testid="email"]', user.email);
      await page.fill('[data-testid="displayName"]', userDisplayName);
      await fillDescriptionBox(page, 'Adding user');
      const generatePasswordResponse = page.waitForResponse(
        `/api/v1/users/generateRandomPwd`
      );
      await page.click('[data-testid="password-generator"]');
      await generatePasswordResponse;

      await expect(page.getByTestId('generated-password')).toHaveValue(/\S+/);

      const rolesCombobox = page
        .getByTestId('roles-dropdown')
        .getByRole('combobox');
      await rolesCombobox.click();
      const rolesSearchResponse = page.waitForResponse(
        '/api/v1/roles/search?*'
      );
      await rolesCombobox.fill(roleName);
      await rolesSearchResponse;
      await page.getByRole('option', { name: roleName, exact: true }).click();

      await page.keyboard.press('Escape');

      await page.getByTestId('save-user').waitFor({
        state: 'visible',
      });

      const userResponse = page.waitForResponse('/api/v1/users');
      await page.click('[data-testid="save-user"]');
      await userResponse;
    }
  );

  test('Verify assigned role to new user', async ({ page }) => {
    await visitUserProfilePage(page, userName);

    await page.getByTestId('user-profile').waitFor();

    await expect(page.getByTestId('user-profile-roles')).toContainText(
      roleName
    );
  });
});
