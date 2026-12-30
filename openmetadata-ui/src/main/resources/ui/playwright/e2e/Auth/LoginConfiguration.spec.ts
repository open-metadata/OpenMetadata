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
import { Page } from '@playwright/test';
import { PLAYWRIGHT_BASIC_TEST_TAG_OBJ } from '../../constant/config';
import { GlobalSettingOptions } from '../../constant/settings';
import { expect, test } from '../../support/fixtures/base';
import {
  createNewPage,
  redirectToHomePage,
  toastNotification,
} from '../../utils/common';
import { settingClick } from '../../utils/sidebar';
import { waitForResponseWithStatus } from '../../utils/waitHelpers';

// use the admin user to login
test.use({ storageState: 'playwright/.auth/admin.json' });
test.describe.configure({ mode: 'serial' });

const LOGIN_CONFIG_SETTING_API = '/api/v1/system/settings/loginConfiguration';

const settingsSaveResponse = (page: Page) =>
  waitForResponseWithStatus(
    page,
    (response) =>
      response.request().method() === 'PUT' &&
      response.url().includes('/api/v1/system/settings'),
    200
  );

const expectSavedLoginConfig = async (
  page: Page,
  responsePromise: ReturnType<typeof settingsSaveResponse>,
  expected: {
    maxLoginFailAttempts: number;
    accessBlockTime: number;
    jwtTokenExpiryTime: number;
  }
) => {
  const response = await responsePromise;
  const payload = await response.json();

  expect(payload.config_value.maxLoginFailAttempts).toBe(
    expected.maxLoginFailAttempts
  );
  expect(payload.config_value.accessBlockTime).toBe(expected.accessBlockTime);
  expect(payload.config_value.jwtTokenExpiryTime).toBe(
    expected.jwtTokenExpiryTime
  );

  await toastNotification(page, 'Login Configuration updated successfully.');
};

test.describe(
  'Login configuration',
  // `@sso` alongside `@basic` — runs under `sso-auth` project (see
  // playwright.config.ts testMatch); SSO nightly's Basic leg picks
  // it up via `--grep @basic`.
  { tag: [PLAYWRIGHT_BASIC_TEST_TAG_OBJ.tag, '@sso'] },
  () => {
    // The login settings are server-wide. The reset test may never run if the
    // update test fails, so put back whatever was there before.
    let originalSetting: unknown;

    test.beforeAll(async ({ browser }) => {
      const { apiContext, afterAction } = await createNewPage(browser);
      try {
        const response = await apiContext.get(LOGIN_CONFIG_SETTING_API);
        expect(response.ok()).toBe(true);
        originalSetting = await response.json();
      } finally {
        await afterAction();
      }
    });

    test.afterAll(async ({ browser }) => {
      // Nothing was captured if beforeAll failed; don't add a second failure.
      if (originalSetting === undefined) {
        return;
      }
      const { apiContext, afterAction } = await createNewPage(browser);
      try {
        const response = await apiContext.put('/api/v1/system/settings', {
          data: originalSetting,
        });
        expect(response.ok()).toBe(true);
      } finally {
        await afterAction();
      }
    });

    test.beforeEach(async ({ page }) => {
      await redirectToHomePage(page);
      await settingClick(page, GlobalSettingOptions.LOGIN_CONFIGURATION);
      await expect(page.getByTestId('edit-button')).toBeVisible();
    });

    test('update login configuration should work', async ({ page }) => {
      // Click the edit button
      await page.getByTestId('edit-button').click();

      // Clear and update JWT Token Expiry Time
      await page.locator('[data-testid="jwtTokenExpiryTime"]').clear();
      await page.locator('[data-testid="jwtTokenExpiryTime"]').fill('5000');
      await page.locator('[data-testid="jwtTokenExpiryTime"]').press('Tab');

      // Clear and update Access Block Time
      await page.locator('[data-testid="accessBlockTime"]').clear();
      await page.locator('[data-testid="accessBlockTime"]').fill('500');
      await page.locator('[data-testid="accessBlockTime"]').press('Tab');

      // Clear and update Max Login Fail Attempts
      await page.locator('[data-testid="maxLoginFailAttempts"]').clear();
      await page.locator('[data-testid="maxLoginFailAttempts"]').fill('5');
      await page.locator('[data-testid="maxLoginFailAttempts"]').press('Tab');

      // Wait for the settings API call to complete
      const settingsResponsePromise = settingsSaveResponse(page);

      // Click the save button
      await page.getByTestId('save-button').click();

      await expectSavedLoginConfig(page, settingsResponsePromise, {
        maxLoginFailAttempts: 5,
        accessBlockTime: 500,
        jwtTokenExpiryTime: 5000,
      });

      // Assert the updated values
      await expect(
        page.locator('[data-testid="max-login-fail-attampts"]')
      ).toHaveText('5');
      await expect(
        page.locator('[data-testid="access-block-time"]')
      ).toHaveText('500 Seconds');
      await expect(
        page.locator('[data-testid="jwt-token-expiry-time"]')
      ).toHaveText('5000 Seconds');
    });

    test('reset login configuration should work', async ({ page }) => {
      // Click the edit button
      await page.getByTestId('edit-button').click();

      // Reset JWT Token Expiry Time
      await page.locator('[data-testid="jwtTokenExpiryTime"]').clear();
      await page.fill('[data-testid="jwtTokenExpiryTime"]', '3600');
      await page.locator('[data-testid="jwtTokenExpiryTime"]').press('Tab');

      // Reset Access Block Time
      await page.locator('[data-testid="accessBlockTime"]').clear();
      await page.fill('[data-testid="accessBlockTime"]', '600');
      await page.locator('[data-testid="accessBlockTime"]').press('Tab');

      // Reset Max Login Fail Attempts
      await page.locator('[data-testid="maxLoginFailAttempts"]').clear();
      await page.fill('[data-testid="maxLoginFailAttempts"]', '3');
      await page.locator('[data-testid="maxLoginFailAttempts"]').press('Tab');

      const settingsResponsePromise = settingsSaveResponse(page);

      // Click the save button
      await page.getByTestId('save-button').click();

      await expectSavedLoginConfig(page, settingsResponsePromise, {
        maxLoginFailAttempts: 3,
        accessBlockTime: 600,
        jwtTokenExpiryTime: 3600,
      });

      // Assert the updated values
      await expect(
        page.locator('[data-testid="max-login-fail-attampts"]')
      ).toHaveText(/3/);
    });
  }
);
