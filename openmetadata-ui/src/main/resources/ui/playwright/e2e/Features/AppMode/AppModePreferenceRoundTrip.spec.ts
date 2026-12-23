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

import { Page, Response } from '@playwright/test';
import { EXTENDED_TEST_TIMEOUT } from '../../../constant/common';
import { expect, test } from '../../../support/fixtures/isolatedUser';
import { UserClass } from '../../../support/user/UserClass';
import { redirectToHomePage } from '../../../utils/common';
import { switchToAiModeViaSidebarSwitcher } from '../../Utils/appMode';

// The AI sidebar renders two AppModeSwitcher instances (compact rail + expanded
// card); `:visible` narrows to whichever is shown without a positional locator.
const VISIBLE_SWITCHER_TRIGGER =
  '[data-testid="app-mode-switcher-trigger"]:visible';
const VISIBLE_SWITCHER_CARD = '[data-testid="app-mode-switcher-card"]:visible';

const isAppModePreferenceWrite =
  (method: 'PUT' | 'DELETE') => (response: Response) =>
    response.url().includes('/api/v1/users/') &&
    response.url().endsWith('/preferences/appMode') &&
    response.request().method() === method;

/** Reloads the app and returns the preferences the boot-time read gets back. */
const reloadAndReadPreferences = async (page: Page, user: UserClass) => {
  const preferencesResponse = page.waitForResponse(
    (response) =>
      new URL(response.url()).pathname ===
        `/api/v1/users/${user.responseData.id}/preferences` &&
      response.request().method() === 'GET'
  );
  await page.reload();
  const response = await preferencesResponse;

  expect(response.status()).toBe(200);

  return (await response.json()).preferences as {
    type: string;
    config?: { value?: string };
  }[];
};

const openSwitcherAsAi = async (page: Page) => {
  await redirectToHomePage(page);
  await switchToAiModeViaSidebarSwitcher(page);
  await expect(page.getByTestId('ask-sidebar')).toBeVisible();
  await page.locator(VISIBLE_SWITCHER_TRIGGER).click();
  await expect(page.locator(VISIBLE_SWITCHER_CARD)).toBeVisible();
};

test.describe('AppMode — preference round trip', { tag: ['@Platform'] }, () => {
  test('Toggle "remember" ON saves the AI preference', async ({
    freshUserPage,
  }) => {
    test.setTimeout(EXTENDED_TEST_TIMEOUT);
    const { page, user } = freshUserPage;
    await openSwitcherAsAi(page);

    const putResponse = page.waitForResponse(isAppModePreferenceWrite('PUT'));
    await page
      .locator(VISIBLE_SWITCHER_CARD)
      .getByTestId('app-mode-remember-toggle')
      .click();
    const put = await putResponse;

    expect(put.status()).toBe(200);
    expect(put.request().postDataJSON()).toEqual({
      type: 'appMode',
      config: { value: 'ai' },
    });

    const preferences = await reloadAndReadPreferences(page, user);

    expect(preferences).toContainEqual(
      expect.objectContaining({ type: 'appMode', config: { value: 'ai' } })
    );
  });

  test('Toggle "remember" OFF deletes the preference', async ({
    freshUserPage,
  }) => {
    test.setTimeout(EXTENDED_TEST_TIMEOUT);
    const { page, user } = freshUserPage;
    await openSwitcherAsAi(page);

    const rememberToggle = page
      .locator(VISIBLE_SWITCHER_CARD)
      .getByTestId('app-mode-remember-toggle');

    // Tick it on first so there is something to untick.
    const putResponse = page.waitForResponse(isAppModePreferenceWrite('PUT'));
    await rememberToggle.click();

    expect((await putResponse).status()).toBe(200);

    const deleteResponse = page.waitForResponse(
      isAppModePreferenceWrite('DELETE')
    );
    await rememberToggle.click();

    expect((await deleteResponse).status()).toBe(200);

    const preferences = await reloadAndReadPreferences(page, user);

    expect(preferences.map((preference) => preference.type)).not.toContain(
      'appMode'
    );
  });
});
