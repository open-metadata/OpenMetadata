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
import { GlobalSettingOptions } from '../../constant/settings';
import { expect, test as base } from '../../support/fixtures/base';
import { AdminClass } from '../../support/user/AdminClass';
import { performAdminLogin } from '../../utils/admin';
import { redirectToHomePage, toastNotification } from '../../utils/common';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import {
  mockEntitySearchSettings,
  openMatchingFieldsPanel,
  selectSettingOption,
  setSliderValue,
} from '../../utils/searchSettingUtils';
import { settingClick } from '../../utils/sidebar';

let adminUser: AdminClass;

// Using separate admin use fixture to avoid conflicts while asserting
// toast notifications for search settings update in tests.
const test = base.extend<{ page: Page }>({
  page: async ({ browser }, use) => {
    const adminPage = await browser.newPage();
    await adminUser.signIn(adminPage);
    await use(adminPage);
    await adminPage.close();
  },
});

test.describe('Search Settings', () => {
  test.beforeAll(async ({ browser }) => {
    adminUser = new AdminClass();

    const { apiContext, afterAction } = await performAdminLogin(browser);
    await adminUser.create(apiContext);
    await afterAction();
  });

  // Search settings are server-wide: put the shipped defaults back so later specs rank as usual.
  test.afterAll(async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    try {
      const reset = await apiContext.put(
        '/api/v1/system/settings/reset/searchSettings'
      );
      await adminUser.delete(apiContext);
      expect(reset.status()).toBe(200);
    } finally {
      await afterAction();
    }
  });

  test.describe('Search Settings Tests', PLAYWRIGHT_BASIC_TEST_TAG_OBJ, () => {
    test.beforeEach(async ({ page }) => {
      await redirectToHomePage(page);
    });

    test('Update global search settings', async ({ page }) => {
      await settingClick(page, GlobalSettingOptions.SEARCH_SETTINGS);

      await expect(
        page.getByTestId('enable-roles-polices-in-search-switch')
      ).toHaveCount(0);

      // Add and remove field value boost
      await page.getByTestId('add-field-value-boost-btn').click();

      const modal = page.getByTestId('field-value-boost-dialog');

      await modal.waitFor({ state: 'visible' });

      await selectSettingOption(
        page,
        modal.getByTestId('field-select'),
        'totalVotes'
      );

      await modal.getByRole('slider').fill('25.6');

      await expect(modal.getByTestId('field-boost-value')).toHaveText('25.6');

      await modal.getByTestId('save-field-value-boost').click();

      await toastNotification(page, /Search Settings updated successfully/);

      await page
        .locator('.field-value-boost-panel')
        .filter({ hasText: 'Field Value Boost' })
        .click();

      await page
        .locator('[data-row-key="totalVotes"]')
        .getByTestId('delete-field-value-boost-btn')
        .click();

      await toastNotification(page, /Search Settings updated successfully/);

      const globalSettingEditIcon = page.getByTestId(
        'global-setting-edit-icon-Max Aggregate Size'
      );
      await globalSettingEditIcon.click();

      await page.getByTestId('value-input').fill('2000');

      await page.getByTestId('inline-save-btn').click();
      await toastNotification(page, /Search Settings updated successfully/);

      await expect(
        page.getByTestId(`global-setting-value-Max Aggregate Size`)
      ).toHaveText('2000');
    });

    test('Update entity search settings', async ({ page }) => {
      await settingClick(page, GlobalSettingOptions.SEARCH_SETTINGS);

      const tableCard = page.getByTestId(mockEntitySearchSettings.key);

      await tableCard.click();

      await expect(page).toHaveURL(
        new RegExp(mockEntitySearchSettings.url + '$')
      );

      await expect(
        page.getByTestId('entity-search-settings-header')
      ).toBeVisible();

      await openMatchingFieldsPanel(page);

      const descriptionField = page.getByTestId(
        'field-configuration-panel-description'
      );
      await descriptionField.click();

      // Highlight Field
      const highlightFieldToggle = page.getByTestId('highlight-field-switch');
      await highlightFieldToggle.click();

      // Field Weight
      await setSliderValue(
        page,
        'field-weight-slider',
        8,
        0,
        100,
        'field-weight-value'
      );

      // Match Type
      const matchTypeSelect = page.getByTestId('match-type-select');
      await selectSettingOption(page, matchTypeSelect, 'Fuzzy Match');

      // Score Mode
      const scoreModeSelect = page.getByTestId('score-mode-select');
      await selectSettingOption(page, scoreModeSelect, 'Max');

      // Boost Mode
      const boostModeSelect = page.getByTestId('boost-mode-select');
      await selectSettingOption(page, boostModeSelect, 'Replace');

      // Save
      await page.getByTestId('save-btn').click();

      await toastNotification(page, /Search Settings updated successfully/);

      await expect(scoreModeSelect.getByRole('button')).toHaveText('Max');
      await expect(boostModeSelect.getByRole('button')).toHaveText('Replace');
    });

    test('Highlight toggle is offered for analyzed fields', async ({
      page,
    }) => {
      // The highlight toggle is driven by allowedFields[].highlight, which the server derives from
      // the index mapping. Nothing in the shipped settings is unhighlightable, so every toggle here
      // must be enabled. A backend that stops annotating the flag serves the schema default (false)
      // for every field and silently disables all of them — the Jest test cannot catch that,
      // because it supplies entityFields as props.
      const settingsResponse = page.waitForResponse(
        '/api/v1/system/settings/searchSettings'
      );
      await settingClick(page, GlobalSettingOptions.SEARCH_SETTINGS);

      const tableCard = page.getByTestId(mockEntitySearchSettings.key);
      await tableCard.click();

      expect((await settingsResponse).status()).toBe(200);
      await waitForAllLoadersToDisappear(page);

      await expect(
        page.getByTestId('entity-search-settings-header')
      ).toBeVisible();

      await openMatchingFieldsPanel(page);
      // Named field rather than whichever row happens to render first: the assertion below is
      // that the server annotates `highlight`, which only means something on a field the index
      // mapping can actually highlight -- an analyzed text field such as `description`.
      await page.getByTestId('field-configuration-panel-description').click();

      const highlightFieldToggle = page
        .getByTestId('highlight-field-switch')
        .getByRole('switch');

      await expect(highlightFieldToggle).toBeAttached();
      await expect(highlightFieldToggle).toBeEnabled();

      // Saving must not disable it. The page takes the PUT response straight into app state, so an
      // endpoint that serves searchSettings without deriving `highlight` greys out every toggle the
      // moment you hit Save, while the server goes on highlighting the field. Checking after a
      // reload would miss it entirely — a reload re-reads the GET, which was always annotated.
      await setSliderValue(
        page,
        'field-weight-slider',
        7,
        0,
        100,
        'field-weight-value'
      );

      const saveSettings = page.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/system/settings') &&
          response.request().method() === 'PUT'
      );
      await page.getByTestId('save-btn').click();
      await saveSettings;

      await toastNotification(page, /Search Settings updated successfully/);

      await expect(highlightFieldToggle).toBeEnabled();
    });

    test('Restore default search settings', async ({ page }) => {
      await settingClick(page, GlobalSettingOptions.SEARCH_SETTINGS);

      await page.getByTestId(mockEntitySearchSettings.key).click();

      await expect(page).toHaveURL(
        new RegExp(mockEntitySearchSettings.url + '$')
      );

      const scoreModeSelect = page.getByTestId('score-mode-select');
      const boostModeSelect = page.getByTestId('boost-mode-select');

      // The mode selects live inside the Matching Fields accordion.
      await openMatchingFieldsPanel(page);

      // Move away from the shipped table defaults (sum / multiply) so the reset has something to undo.
      await selectSettingOption(page, scoreModeSelect, 'Max');
      await selectSettingOption(page, boostModeSelect, 'Replace');
      const saveSettings = page.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/system/settings') &&
          response.request().method() === 'PUT'
      );
      await page.getByTestId('save-btn').click();
      expect((await saveSettings).status()).toBe(200);
      await toastNotification(page, /Search Settings updated successfully/);

      const resetResponse = page.waitForResponse(
        (response) =>
          response
            .url()
            .includes('/api/v1/system/settings/reset/searchSettings') &&
          response.request().method() === 'PUT'
      );
      await page.getByTestId('restore-defaults-btn').click();
      expect((await resetResponse).status()).toBe(200);

      await toastNotification(page, /Search Settings restored successfully/);

      await openMatchingFieldsPanel(page);

      await expect(scoreModeSelect.getByRole('button')).toHaveText('Sum');
      await expect(boostModeSelect.getByRole('button')).toHaveText('Multiply');

      await page.reload({ waitUntil: 'domcontentloaded' });
      await waitForAllLoadersToDisappear(page);
      await openMatchingFieldsPanel(page);

      await expect(scoreModeSelect.getByRole('button')).toHaveText('Sum');
      await expect(boostModeSelect.getByRole('button')).toHaveText('Multiply');
    });

    test('Reset global search settings to default via confirmation modal', async ({
      page,
    }) => {
      await settingClick(page, GlobalSettingOptions.SEARCH_SETTINGS);

      await page
        .getByTestId('global-setting-edit-icon-Max Aggregate Size')
        .click();
      await page.getByTestId('value-input').fill('2000');
      await page.getByTestId('inline-save-btn').click();
      await toastNotification(page, /Search Settings updated successfully/);

      await expect(
        page.getByTestId('global-setting-value-Max Aggregate Size')
      ).toHaveText('2000');

      // Cancelling the confirmation must leave the customized value intact.
      await page.getByTestId('reset-search-settings-btn').click();

      await expect(page.getByTestId('save-button')).toBeVisible();

      await page.getByTestId('cancel').click();

      await expect(page.getByTestId('body-text')).not.toBeAttached();
      await expect(
        page.getByTestId('global-setting-value-Max Aggregate Size')
      ).toHaveText('2000');

      // Confirming the reset must restore the default value.
      await page.getByTestId('reset-search-settings-btn').click();

      await expect(page.getByTestId('save-button')).toBeVisible();

      const resetResponse = page.waitForResponse(
        (response) =>
          response
            .url()
            .includes('/api/v1/system/settings/reset/searchSettings') &&
          response.request().method() === 'PUT'
      );
      await page.getByTestId('save-button').click();
      await resetResponse;

      await toastNotification(page, /Search Settings updated successfully/);

      await expect(
        page.getByTestId('global-setting-value-Max Aggregate Size')
      ).toHaveText('10000');
    });
  });

  test.describe('Column Search Settings Tests', () => {
    test.beforeEach(async ({ page }) => {
      await redirectToHomePage(page);
    });

    test('Configure column search field settings', async ({ page }) => {
      await settingClick(page, GlobalSettingOptions.SEARCH_SETTINGS);

      const columnCard = page.getByTestId('preferences.search-settings.column');
      await columnCard.click();

      await expect(page).toHaveURL(
        /settings\/preferences\/search-settings\/column$/
      );

      await openMatchingFieldsPanel(page);

      const descriptionField = page.getByTestId(
        'field-configuration-panel-description'
      );
      await descriptionField.click();

      const highlightToggle = page.getByTestId('highlight-field-switch');
      const wasHighlighted = await highlightToggle
        .getByRole('switch')
        .isChecked();
      await highlightToggle.click();

      await setSliderValue(
        page,
        'field-weight-slider',
        15,
        0,
        100,
        'field-weight-value'
      );

      const matchTypeSelect = page.getByTestId('match-type-select');
      await selectSettingOption(page, matchTypeSelect, 'Exact Match');

      const saveSettings = page.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/system/settings') &&
          response.request().method() === 'PUT'
      );

      await page.getByTestId('save-btn').click();
      await saveSettings;

      const previewResponse = page.waitForResponse('/api/v1/search/preview');
      await page.reload({ waitUntil: 'domcontentloaded' });
      await previewResponse;
      await waitForAllLoadersToDisappear(page);
      await openMatchingFieldsPanel(page);
      await descriptionField.click();
      await expect(highlightToggle.getByRole('switch')).toBeChecked({
        checked: !wasHighlighted,
      });
    });
  });
});
