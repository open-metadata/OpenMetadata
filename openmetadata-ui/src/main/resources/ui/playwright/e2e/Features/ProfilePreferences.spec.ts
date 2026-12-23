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

import { expect, Page } from '@playwright/test';
import { test } from '../../support/fixtures/base';
import { redirectToHomePage } from '../../utils/common';
import { enableAiAppMode } from '../Utils/appMode';

test.use({ storageState: 'playwright/.auth/admin.json' });

// Everything on this page is per device (localStorage / cookie), so each test's
// fresh browser context keeps them from leaking between tests or workers.
const openPreferences = async (page: Page) => {
  await enableAiAppMode(page);
  await redirectToHomePage(page, false);
  await page.getByTestId('ask-ai-user-menu-trigger').click();
  await page.getByTestId('ai-user-menu-profile').click();
  await page.getByTestId('profile-nav-preferences').click();
  await expect(page.getByTestId('preferences-panel')).toBeVisible();
};

test.describe(
  'Profile Preferences',
  { tag: ['@Platform', '@Features'] },
  () => {
    test('language: choosing a language reloads the app in it', async ({
      page,
    }) => {
      await openPreferences(page);
      await page.getByTestId('language-preference').getByRole('button').click();
      await page.getByRole('option', { name: /FR$/ }).click();

      await expect(page.getByTestId('preferences-panel')).toBeVisible({
        timeout: 30_000,
      });
      await expect(page.getByText('Langue et région')).toBeVisible();
    });
  }
);
