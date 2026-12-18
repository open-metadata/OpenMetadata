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
import { migratedTo } from '../../constant/migration';
import { expect, test as base } from '../../support/fixtures/isolatedUser';
import { PersonaClass } from '../../support/persona/PersonaClass';
import { performAdminLogin } from '../../utils/admin';
import { redirectToHomePage, toastNotification } from '../../utils/common';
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

  test(
    'should show navigation blocker modal when trying to navigate away with unsaved changes',
    migratedTo.browser(
      'src/test/browser/landing-page/LandingPageEditorNavigationBlocker.browser.test.tsx'
    ),
    async ({ adminPage }) => {
      // Navigate to customize landing page
      await navigateToCustomizeLandingPage(adminPage, {
        personaName: persona.responseData.name,
      });

      // Get current URL to verify we're on the customize page
      const customizePageUrl = adminPage.url();

      expect(customizePageUrl).toContain('customize-page');

      // Make changes to trigger unsaved state - remove a widget
      await removeAndCheckWidget(adminPage, {
        widgetKey: 'KnowledgePanel.ActivityFeed',
      });

      // Verify save button becomes enabled (indicating unsaved changes)
      await expect(
        adminPage.locator('[data-testid="save-button"]')
      ).toBeEnabled();

      // Try to navigate to another page by clicking a sidebar link
      await adminPage
        .getByTestId('left-sidebar')
        .getByTestId('app-bar-item-settings')
        .click();

      // Navigation blocker modal should appear
      await expect(
        adminPage.getByTestId('unsaved-changes-modal')
      ).toBeVisible();
      await expect(
        adminPage.getByTestId('unsaved-changes-modal-title')
      ).toHaveText('Unsaved changes');
      await expect(
        adminPage.locator('text=Do you want to save or discard changes?')
      ).toBeVisible();

      // Verify modal has Save and Discard buttons
      await expect(
        adminPage.locator('button:has-text("Save changes")')
      ).toBeVisible();
      await expect(
        adminPage.getByTestId('unsaved-changes-modal-discard')
      ).toBeVisible();
    }
  );

  test(
    'should confirm navigation when "Save changes" is clicked',
    migratedTo.browser(
      'src/test/browser/landing-page/LandingPageEditorNavigationBlocker.browser.test.tsx'
    ),
    async ({ adminPage }) => {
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
      await expect(
        adminPage.getByTestId('unsaved-changes-modal')
      ).toBeVisible();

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
    }
  );

  test(
    'should navigate to new page when "Leave" is clicked',
    migratedTo.browser(
      'src/test/browser/landing-page/LandingPageEditorNavigationBlocker.browser.test.tsx'
    ),
    async ({ adminPage }) => {
      // Navigate to customize landing page
      await navigateToCustomizeLandingPage(adminPage, {
        personaName: persona.responseData.name,
      });

      const originalUrl = adminPage.url();

      // Make changes to trigger unsaved state
      await removeAndCheckWidget(adminPage, {
        widgetKey: 'KnowledgePanel.KPI',
      });

      // Try to navigate to settings page
      await adminPage
        .getByTestId('left-sidebar')
        .getByTestId('app-bar-item-settings')
        .click();

      // Modal should appear
      await expect(
        adminPage.getByTestId('unsaved-changes-modal')
      ).toBeVisible();

      // Click "Discard" button (acts as "Leave")
      await adminPage.getByTestId('unsaved-changes-modal-discard').click();

      // Modal should disappear
      await expect(
        adminPage.getByTestId('unsaved-changes-modal')
      ).not.toBeVisible();

      // Should navigate to the settings page

      // Verify URL changed from customize page
      await expect(adminPage).not.toHaveURL(originalUrl);
      expect(adminPage.url()).toContain('settings');
    }
  );

  test(
    'should not show navigation blocker after saving changes',
    migratedTo.browser(
      'src/test/browser/landing-page/LandingPageEditorNavigationBlocker.browser.test.tsx'
    ),
    async ({ adminPage }) => {
      // Navigate to customize landing page
      await navigateToCustomizeLandingPage(adminPage, {
        personaName: persona.responseData.name,
      });

      // Make changes
      await removeAndCheckWidget(adminPage, {
        widgetKey: 'KnowledgePanel.PlatformHealth',
      });

      // Verify save button is enabled
      await expect(
        adminPage.locator('[data-testid="save-button"]')
      ).toBeEnabled();

      // Save changes.
      // The persona is shared across the tests in this file and an earlier test
      // already saves a layout for it, so this save is an UPDATE
      // (PUT /api/v1/docStore/{id}) rather than a create. A bare
      // '/api/v1/docStore' string is an exact URL match, and '*' does not cross
      // a '/', so both would miss the update and hang until the test timeout.
      const saveResponse = adminPage.waitForResponse('**/api/v1/docStore**');
      await adminPage.locator('[data-testid="save-button"]').click();
      await saveResponse;

      // This test asserts navigation-blocker behaviour, not create-vs-update
      // semantics, so accept either outcome rather than depending on whether a
      // preceding test already created the layout.
      await toastNotification(
        adminPage,
        /Page layout (created|updated) successfully/i
      );
      await expect(
        adminPage.locator('[data-testid="save-button"]')
      ).toBeDisabled();

      // Try to navigate away after saving
      await adminPage
        .getByTestId('left-sidebar')
        .getByTestId('app-bar-item-settings')
        .click();

      // Navigation should happen immediately without modal

      expect(adminPage.url()).toContain('settings');

      // Modal should not appear
      await expect(
        adminPage.getByTestId('unsaved-changes-modal')
      ).not.toBeVisible();
    }
  );

  test(
    'should stay on current page and keep changes when X button is clicked',
    migratedTo.browser(
      'src/test/browser/landing-page/LandingPageEditorNavigationBlocker.browser.test.tsx'
    ),
    async ({ adminPage }) => {
      // Navigate to customize landing page
      await navigateToCustomizeLandingPage(adminPage, {
        personaName: persona.responseData.name,
      });

      const originalUrl = adminPage.url();

      // Make changes to trigger unsaved state
      await removeAndCheckWidget(adminPage, {
        widgetKey: 'KnowledgePanel.DataEstate',
      });

      // Try to navigate away
      await adminPage
        .getByTestId('left-sidebar')
        .getByTestId('app-bar-item-settings')
        .click();

      // Modal should appear
      await expect(
        adminPage.getByTestId('unsaved-changes-modal')
      ).toBeVisible();

      // Click X button to close modal
      await adminPage
        .getByTestId('unsaved-changes-modal')
        .getByRole('button', { name: 'Close' })
        .click();

      // Modal should disappear
      await expect(
        adminPage.getByTestId('unsaved-changes-modal')
      ).not.toBeVisible();

      // Should remain on the same page with unsaved changes
      expect(adminPage.url()).toBe(originalUrl);

      // Verify changes are still there and save button is enabled
      await expect(
        adminPage.locator('[data-testid="KnowledgePanel.DataEstate"]')
      ).not.toBeVisible();
      await expect(
        adminPage.locator('[data-testid="save-button"]')
      ).toBeEnabled();
    }
  );
});
