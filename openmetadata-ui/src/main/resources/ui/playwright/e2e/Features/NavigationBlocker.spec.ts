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
import { Page } from '@playwright/test';
import { PLAYWRIGHT_BASIC_TEST_TAG_OBJ } from '../../constant/config';
import { expect, test as base } from '../../support/fixtures/isolatedUser';
import { PersonaClass } from '../../support/persona/PersonaClass';
import { performAdminLogin } from '../../utils/admin';
import { redirectToHomePage } from '../../utils/common';
import {
  navigateToCustomizeLandingPage,
  removeAndCheckWidget,
  setUserDefaultPersona,
} from '../../utils/customizeLandingPage';

const persona = new PersonaClass();

// The worker's isolated admin (created, signed in once and deleted by the
// fixture) owns this file's persona, so no other test's account is touched.
const test = base.extend<{ adminPage: Page }>({
  adminPage: async ({ isolatedUserPage }, use) => {
    await use(isolatedUserPage);
  },
});

test.use({ isolatedUserOptions: { isAdmin: true } });

test.beforeAll(
  'Setup pre-requests',
  async ({ browser, isolatedUserSession }) => {
    const { afterAction, apiContext } = await performAdminLogin(browser);
    await persona.create(apiContext, [
      isolatedUserSession.user.responseData.id,
    ]);
    await afterAction();
  }
);

test.afterAll('Cleanup', async ({ browser }) => {
  const { afterAction, apiContext } = await performAdminLogin(browser);
  await persona.delete(apiContext);
  await afterAction();
});

test.describe('Navigation Blocker Tests', PLAYWRIGHT_BASIC_TEST_TAG_OBJ, () => {
  test.describe.configure({ mode: 'default' });

  test.beforeEach(async ({ adminPage }) => {
    await redirectToHomePage(adminPage);
    await setUserDefaultPersona(adminPage, persona.responseData.displayName);
  });

  test('should confirm navigation when "Save changes" is clicked', async ({
    adminPage,
  }) => {
    // Navigate to customize landing page
    await navigateToCustomizeLandingPage(adminPage, {
      personaName: persona.responseData.name,
    });

    // Make changes to trigger unsaved state
    await removeAndCheckWidget(adminPage, {
      widgetKey: 'KnowledgePanel.YoursAndFollowed',
    });

    // Try to navigate away
    await adminPage
      .getByTestId('left-sidebar')
      .getByTestId('app-bar-item-settings')
      .click();

    // Modal should appear
    await expect(adminPage.getByTestId('unsaved-changes-modal')).toBeVisible();

    // Click "Save changes" button (should save changes and then navigate)
    const saveResponse = adminPage.waitForResponse('api/v1/docStore*');
    await adminPage.locator('button:has-text("Save changes")').click();

    // Wait for save operation to complete
    await saveResponse;

    // Modal should disappear and navigate to settings
    await expect(
      adminPage.getByTestId('unsaved-changes-modal')
    ).not.toBeVisible();

    // Should navigate to the settings page
    await expect(adminPage).toHaveURL(/settings/);

    // Verify changes were saved by going back to customize page
    await navigateToCustomizeLandingPage(adminPage, {
      personaName: persona.responseData.name,
    });

    // Verify the widget was removed (changes were saved)
    await expect(
      adminPage.locator('[data-testid="KnowledgePanel.YoursAndFollowed"]')
    ).not.toBeVisible();

    // Verify save button is disabled (no unsaved changes)
    await expect(
      adminPage.locator('[data-testid="save-button"]')
    ).toBeDisabled();
  });
});
