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
import { GlobalSettingOptions } from '../../constant/settings';
import { TableClass } from '../../support/entity/TableClass';
import { expect, test as base } from '../../support/fixtures/base';
import { AdminClass } from '../../support/user/AdminClass';
import { performAdminLogin } from '../../utils/admin';
import {
  getApiContext,
  redirectToHomePage,
  toastNotification,
  uuid,
} from '../../utils/common';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import {
  mockEntitySearchSettings,
  openMatchingFieldsPanel,
  restoreDefaultSearchSettings,
  selectSettingOption,
  setSliderValue,
} from '../../utils/searchSettingUtils';
import { settingClick } from '../../utils/sidebar';
import { enableAiAppMode } from '../Utils/appMode';
import { expectSurfaceTheme, expectTheme, seedTheme } from '../Utils/theme';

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

// A minimal, valid /search/preview response with a single marker hit, used to
// make preview responses deterministic and distinguishable in the ordering test.
const buildDatabasePreviewResponse = (marker: 'fresh' | 'stale') => {
  const name = `${marker}_result`;
  const fullyQualifiedName = `pw_race_service.${name}`;

  return {
    took: 1,
    timed_out: false,
    _shards: { total: 1, successful: 1, skipped: 0, failed: 0 },
    hits: {
      total: { relation: 'eq', value: 1 },
      max_score: 1,
      hits: [
        {
          _id: `pw-race-${marker}`,
          _index: 'database_search_index',
          _score: 1,
          sort: [1, name],
          _source: {
            id: `00000000-0000-0000-0000-0000000000${
              marker === 'fresh' ? '01' : '02'
            }`,
            name,
            fullyQualifiedName,
            displayName: `${marker.toUpperCase()}-RESULT`,
            description: `${marker} marker`,
            entityType: 'database',
            serviceType: 'Mysql',
            deleted: false,
            service: {
              id: '00000000-0000-0000-0000-0000000000aa',
              type: 'databaseService',
              name: 'pw_race_service',
              fullyQualifiedName: 'pw_race_service',
              displayName: 'pw_race_service',
              deleted: false,
            },
            fqnParts: [fullyQualifiedName, 'pw_race_service'],
            owners: [],
            domains: [],
            followers: [],
            tags: [],
            entityStatus: 'Unprocessed',
          },
        },
      ],
    },
    aggregations: {},
  };
};

const getDatabaseNgramBoost = (request: { postDataJSON: () => unknown }) => {
  const body = request.postDataJSON() as {
    searchSettings?: {
      assetTypeConfigurations?: {
        assetType: string;
        searchFields?: { field: string; boost: number }[];
      }[];
    };
  };

  return (
    body?.searchSettings?.assetTypeConfigurations
      ?.find((config) => config.assetType === 'database')
      ?.searchFields?.find((field) => field.field === 'name.ngram')?.boost ?? 0
  );
};

test.describe('Search Settings', () => {
  test.beforeAll(async ({ browser }) => {
    adminUser = new AdminClass();

    const { apiContext, afterAction } = await performAdminLogin(browser);
    await adminUser.create(apiContext);
    await afterAction();
  });

  test.afterAll(async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    await adminUser.delete(apiContext);
    await afterAction();
  });

  test.describe('Search Settings Tests', PLAYWRIGHT_BASIC_TEST_TAG_OBJ, () => {
    test.beforeEach(async ({ page }) => {
      await redirectToHomePage(page);
    });

    test(
      'Update global search settings',
      migratedTo.browser(
        'src/test/browser/search-settings/SearchSettings.browser.test.tsx'
      ),
      async ({ page }) => {
        await settingClick(page, GlobalSettingOptions.SEARCH_SETTINGS);

        const enableRolesPolicesInSearchSwitch = page.getByTestId(
          'enable-roles-polices-in-search-switch'
        );

        await enableRolesPolicesInSearchSwitch.click();
        await toastNotification(page, /Search Settings updated successfully/);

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
      }
    );

    // Confirming would delete the column index that later specs search, so this stops at Cancel.
    test(
      'Column indexing asks for confirmation before turning off',
      migratedTo.browser(
        'src/test/browser/search-settings/SearchSettings.browser.test.tsx'
      ),
      async ({ page }) => {
        await settingClick(page, GlobalSettingOptions.SEARCH_SETTINGS);

        const columnIndexingToggle = page.getByTestId(
          'enable-column-indexing-switch'
        );
        const columnIndexingSwitch = columnIndexingToggle.getByRole('switch');

        await expect(columnIndexingSwitch).toBeChecked();

        await columnIndexingToggle.click();

        await expect(
          page.getByText(
            'Turning off column indexing deletes the column search index'
          )
        ).toBeVisible();

        await page.getByTestId('cancel').click();

        await expect(page.getByTestId('save-button')).not.toBeVisible();
        await expect(columnIndexingSwitch).toBeChecked();

        await page.reload();
        await waitForAllLoadersToDisappear(page);

        await expect(columnIndexingSwitch).toBeChecked();
      }
    );

    test(
      'Update entity search settings',
      migratedTo.browser(
        'src/test/browser/search-settings/EntitySearchSettings.browser.test.tsx'
      ),
      async ({ page }) => {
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

        const fieldContainers = page.getByTestId('field-container-header');
        const firstFieldContainer = fieldContainers.first();
        await firstFieldContainer.click();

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
      }
    );

    test(
      'Highlight toggle is offered for analyzed fields',
      migratedTo.split(
        'src/test/browser/search-settings/EntitySearchSettings.browser.test.tsx',
        'HighlightFieldSaveValidationIT#savingAnAnalyzedHighlightFieldIsAccepted'
      ),
      async ({ page }) => {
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
      }
    );

    test(
      'Restore default search settings',
      migratedTo.split(
        'src/test/browser/search-settings/EntitySearchSettings.browser.test.tsx',
        'SystemResourceIT#test_resetSearchSettingsToDefault'
      ),
      async ({ page }) => {
        await settingClick(page, GlobalSettingOptions.SEARCH_SETTINGS);

        const tableCard = page.getByTestId(mockEntitySearchSettings.key);

        await tableCard.click();

        await expect(page).toHaveURL(
          new RegExp(mockEntitySearchSettings.url + '$')
        );

        const restoreDefaultsBtn = page.getByTestId('restore-defaults-btn');
        await restoreDefaultsBtn.click();

        await restoreDefaultSearchSettings(page);

        await toastNotification(page, /Search Settings restored successfully/);
      }
    );

    test(
      'Reset global search settings to default via confirmation modal',
      migratedTo.split(
        'src/test/browser/search-settings/SearchSettings.browser.test.tsx',
        'SystemResourceIT#test_resetSearchSettingsToDefault'
      ),
      async ({ page }) => {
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
      }
    );
  });

  test.describe(
    'Search Settings theme in AI mode',
    PLAYWRIGHT_BASIC_TEST_TAG_OBJ,
    () => {
      // Classic mode is light-only, so dark surfaces are only reachable in AI mode.
      test.beforeEach(async ({ page }) => {
        await enableAiAppMode(page);
      });

      for (const theme of ['light', 'dark'] as const) {
        // Regression for #35821: ranking cards stayed white in dark mode.
        test(
          `ranking cards follow the ${theme} theme`,
          migratedTo.browser(
            'src/test/browser/search-settings/EntitySearchSettings.browser.test.tsx'
          ),
          async ({ page }) => {
            await seedTheme(page, theme);
            // AI mode serves settings only in the settings modal
            // (ADR:2026-10-21-settings-pages-are-classic-only).
            await page.goto('/my-data#platform-settings/search/tables', {
              waitUntil: 'domcontentloaded',
            });
            // Sign-in already landed on /my-data, so the goto above is only a
            // hash change: no document load, so the AI-mode and theme init
            // scripts never ran. Reload to boot the app with them applied.
            await page.reload({ waitUntil: 'domcontentloaded' });
            await waitForAllLoadersToDisappear(page);

            const rankingSignals = page
              .getByTestId('ai-profile-page')
              .getByTestId('ranking-signals');

            await expect(rankingSignals).toBeVisible();
            await expectTheme(page, theme);
            await expectSurfaceTheme(rankingSignals, theme);
          }
        );
      }
    }
  );

  test.describe('Search Preview test', () => {
    const table1 = new TableClass();
    const table2 = new TableClass();
    // Override properties to include "ranking" keyword
    table1.entity.name = `${table1.entity.name}-ranking`;
    table1.entity.displayName = `${table1.entity.name}`;
    table2.entity.description = `This is a ${table1.entity.name} test table for search settings verification`;

    test.beforeAll('Setup pre-requests', async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      // Create tables with the customized properties
      await table1.create(apiContext);
      await table2.create(apiContext);
      await afterAction();
    });

    test.afterAll('Cleanup', async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      await table1.delete(apiContext);
      await table2.delete(apiContext);
      await afterAction();
    });

    test(
      'Search preview for searchable table',
      migratedTo.split(
        'src/test/browser/search-settings/EntitySearchSettings.browser.test.tsx',
        'SearchRelevancyPreviewIT#searchFieldsSelectWhichFieldMatches'
      ),
      async ({ page }) => {
        await redirectToHomePage(page);
        await settingClick(page, GlobalSettingOptions.SEARCH_SETTINGS);

        const tableCard = page.getByTestId(mockEntitySearchSettings.key);
        await tableCard.click();

        await expect(page).toHaveURL(
          new RegExp(mockEntitySearchSettings.url + '$')
        );

        await waitForAllLoadersToDisappear(page);

        await openMatchingFieldsPanel(page);

        const descriptionField = page.getByTestId(
          `field-configuration-panel-description`
        );
        await descriptionField.click();
        await setSliderValue(
          page,
          'field-weight-slider',
          68,
          0,
          100,
          'field-weight-value'
        );

        const previewResponse = page.waitForResponse('/api/v1/search/preview');
        await page.getByTestId('highlight-field-switch').click();
        await previewResponse;

        await expect(
          page.getByTestId('highlight-field-switch').getByRole('switch')
        ).not.toBeChecked();

        // The shell also renders a searchbar; preview queries belong to this page.
        const searchInput = page
          .getByTestId('page-layout-v1')
          .getByTestId('searchbar');
        const searchPreviewResponse = page.waitForResponse(
          (response) =>
            response.url().endsWith('/api/v1/search/preview') &&
            response.request().method() === 'POST' &&
            response.request().postDataJSON()?.query === table1.entity.name
        );
        await searchInput.fill(table1.entity.name);
        expect((await searchPreviewResponse).status()).toBe(200);

        await waitForAllLoadersToDisappear(page);

        const searchResultsContainer = page.locator(
          '.search-results-container'
        );

        // Get the search result cards
        const searchCards = searchResultsContainer.locator('.search-card');

        // Find the card where the title exactly matches the entity name
        const matchedCard = searchCards.filter({
          has: page.getByTestId('entity-header-display-name').filter({
            hasText: table1.entity.name,
          }),
        });

        // Assert that it exists
        await expect(matchedCard).toHaveCount(1);

        // Optionally, check the description inside that card
        await expect(
          matchedCard.getByTestId('entity-header-display-name')
        ).toHaveText(table1.entity.name);

        // Find the card where the description matches table2's entity description
        const cardWithDescription = searchCards.filter({
          has: page.getByTestId('description-text').filter({
            hasText: table2.entity.description,
          }),
        });

        // Assert that such a card exists
        await expect(cardWithDescription).toHaveCount(1);

        // Optionally, verify the description text
        await expect(
          cardWithDescription.getByTestId('description-text')
        ).toHaveText(table2.entity.description);
      }
    );
  });

  test.describe(
    'Search Preview Consistency Tests',
    PLAYWRIGHT_BASIC_TEST_TAG_OBJ,
    () => {
      test.beforeEach(async ({ page }) => {
        await redirectToHomePage(page);
      });

      test.afterEach(async ({ page }) => {
        await restoreDefaultSearchSettings(page);
      });

      test(
        'Preview config reflects reverted n-gram weight after save',
        migratedTo.browser(
          'src/test/browser/search-settings/EntitySearchSettings.browser.test.tsx'
        ),
        async ({ page }) => {
          await settingClick(page, GlobalSettingOptions.SEARCH_SETTINGS);
          const tableCard = page.getByTestId(mockEntitySearchSettings.key);

          // Register before navigation so the on-load preview request is captured.
          const initialPreviewPromise = page.waitForResponse((r) =>
            r.url().includes('/api/v1/search/preview')
          );

          await tableCard.click();

          await expect(page).toHaveURL(
            new RegExp(mockEntitySearchSettings.url + '$')
          );
          await waitForAllLoadersToDisappear(page);

          const initialPreviewResponse = await initialPreviewPromise;
          expect(initialPreviewResponse.status()).toBe(200);

          const initialNgramBoost =
            initialPreviewResponse
              .request()
              .postDataJSON()
              ?.searchSettings?.assetTypeConfigurations?.find(
                (c: { assetType: string }) => c.assetType === 'table'
              )
              ?.searchFields?.find(
                (f: { field: string }) => f.field === 'name.ngram'
              )?.boost ?? 0;

          await openMatchingFieldsPanel(page);

          // Expand the name.ngram field configuration panel.
          const ngramPanel = page.getByTestId(
            'field-configuration-panel-name.ngram'
          );
          await ngramPanel.click();

          // Change n-gram weight to 5 and save.
          await setSliderValue(
            page,
            'field-weight-slider',
            5,
            0,
            100,
            'field-weight-value'
          );

          await expect(page.getByTestId('save-btn')).toBeEnabled();

          const saveResponse = page.waitForResponse(
            (r) =>
              r.url().includes('/api/v1/system/settings') &&
              r.request().method() === 'PUT'
          );
          await page.getByTestId('save-btn').click();
          expect((await saveResponse).status()).toBe(200);
          await toastNotification(page, /Search Settings updated successfully/);

          // Scope the predicate to the reverted boost value so a stale post-save
          // preview response (boost=5) can never satisfy the promise.
          const revertedPreviewPromise = page.waitForResponse((r) => {
            if (!r.url().includes('/api/v1/search/preview')) {
              return false;
            }
            const boost = r
              .request()
              .postDataJSON()
              ?.searchSettings?.assetTypeConfigurations?.find(
                (c: { assetType: string }) => c.assetType === 'table'
              )
              ?.searchFields?.find(
                (f: { field: string }) => f.field === 'name.ngram'
              )?.boost;

            return boost === initialNgramBoost;
          });

          await setSliderValue(
            page,
            'field-weight-slider',
            initialNgramBoost,
            0,
            100,
            'field-weight-value'
          );

          const revertedPreviewResponse = await revertedPreviewPromise;
          expect(revertedPreviewResponse.status()).toBe(200);
        }
      );

      test(
        'Preview config updates when restore defaults returns empty search fields',
        migratedTo.browser(
          'src/test/browser/search-settings/EntitySearchSettings.browser.test.tsx'
        ),
        async ({ page }) => {
          await settingClick(page, GlobalSettingOptions.SEARCH_SETTINGS);
          const tableCard = page.getByTestId(mockEntitySearchSettings.key);
          await tableCard.click();

          await expect(page).toHaveURL(
            new RegExp(mockEntitySearchSettings.url + '$')
          );
          await waitForAllLoadersToDisappear(page);

          await page.getByTestId('restore-defaults-btn').click();
          await toastNotification(
            page,
            /Search Settings restored successfully/
          );

          // Reload so the page re-fetches the restored config and triggers preview.
          const previewPromise = page.waitForResponse('/api/v1/search/preview');
          await page.reload({ waitUntil: 'domcontentloaded' });
          const previewResponse = await previewPromise;
          await waitForAllLoadersToDisappear(page);

          const body = previewResponse.request().postDataJSON();

          // After restore the preview API must be called — body must be present.
          expect(body).not.toBeNull();
          expect(body?.searchSettings?.assetTypeConfigurations).toBeDefined();
        }
      );
    }
  );

  test.describe(
    'Search Preview Ordering',
    PLAYWRIGHT_BASIC_TEST_TAG_OBJ,
    () => {
      test.beforeEach(async ({ page }) => {
        await redirectToHomePage(page);
      });

      // A slow, superseded preview request (high n-gram) must NOT overwrite the
      // latest one (n-gram reverted to 0). Without a latest-wins guard in
      // SearchPreview.fetchAssets the last-resolved response wins instead of the
      // last-issued one, and the preview shows a stale ranking while the slider
      // reads a different weight.
      test(
        'Latest preview config wins when a superseded request resolves late',
        migratedTo.browser(
          'src/test/browser/search-settings/EntitySearchSettings.browser.test.tsx'
        ),
        async ({ page }) => {
          const STALE_BOOST_THRESHOLD = 50;
          const STALE_DELAY_MS = 2000;

          // The high-n-gram request is delayed so it resolves after the reverted
          // one. Every non-stale request is served immediately. Bodies are marked so
          // the test can assert exactly which response the preview rendered.
          await page.route('**/api/v1/search/preview', async (route) => {
            const isStale =
              getDatabaseNgramBoost(route.request()) >= STALE_BOOST_THRESHOLD;

            if (isStale) {
              await new Promise((resolve) =>
                setTimeout(resolve, STALE_DELAY_MS)
              );
            }

            await route.fulfill({
              status: 200,
              contentType: 'application/json',
              body: JSON.stringify(
                buildDatabasePreviewResponse(isStale ? 'stale' : 'fresh')
              ),
            });
          });

          await settingClick(page, GlobalSettingOptions.SEARCH_SETTINGS);
          await page
            .getByTestId('preferences.search-settings.databases')
            .click();

          await expect(page).toHaveURL(
            /settings\/preferences\/search-settings\/databases$/
          );
          await waitForAllLoadersToDisappear(page);

          await page
            .getByTestId('page-layout-v1')
            .getByTestId('searchbar')
            .fill('test');

          const freshCard = page.getByTestId(
            'table-data-card_pw_race_service.fresh_result'
          );
          const staleCard = page.getByTestId(
            'table-data-card_pw_race_service.stale_result'
          );

          // Baseline: the fresh (current-config) response is what the preview shows.
          await expect(freshCard).toBeVisible();

          await openMatchingFieldsPanel(page);
          await page
            .getByTestId('field-configuration-panel-name.ngram')
            .click();

          const ngramSliderHandle = page
            .getByTestId('field-configuration-panel-name.ngram')
            .getByTestId('field-weight-slider')
            .getByRole('slider');

          // Register before triggering so the delayed stale request and response
          // are both observed.
          const stalePreviewRequest = page.waitForRequest(
            (request) =>
              request.url().includes('/api/v1/search/preview') &&
              getDatabaseNgramBoost(request) >= STALE_BOOST_THRESHOLD
          );
          const stalePreviewResponse = page.waitForResponse(
            (response) =>
              response.url().includes('/api/v1/search/preview') &&
              getDatabaseNgramBoost(response.request()) >= STALE_BOOST_THRESHOLD
          );

          // End -> max weight fires the slow "stale" request (delayed by the route);
          // Home -> 0 weight fires the fast "fresh" request, issued last.
          await ngramSliderHandle.focus();
          await page.keyboard.press('End');
          await stalePreviewRequest;
          await page.keyboard.press('Home');

          // Wait until the delayed stale response has been delivered, then give the
          // app a bounded moment to commit it. Without the fix the stale results
          // would have replaced the fresh ones by now; with the fix the response is
          // dropped and produces no observable change, so there is no positive
          // signal to await instead — a short, bounded settle is required here.
          await stalePreviewResponse;
          // eslint-disable-next-line playwright/no-wait-for-timeout
          await page.waitForTimeout(1000);

          // The latest (reverted) config must win: fresh stays, stale never renders.
          await expect(freshCard).toBeVisible();
          await expect(staleCard).toHaveCount(0);
        }
      );
    }
  );

  test.describe('Column Search Settings Tests', () => {
    test.beforeEach(async ({ page }) => {
      await redirectToHomePage(page);
    });

    test(
      'Configure column search field settings',
      migratedTo.browser(
        'src/test/browser/search-settings/EntitySearchSettings.browser.test.tsx'
      ),
      async ({ page }) => {
        await settingClick(page, GlobalSettingOptions.SEARCH_SETTINGS);

        const columnCard = page.getByTestId(
          'preferences.search-settings.column'
        );
        await columnCard.click();

        await expect(page).toHaveURL(
          /settings\/preferences\/search-settings\/column$/
        );

        await openMatchingFieldsPanel(page);

        const fieldContainers = page.getByTestId('field-container-header');
        const firstFieldContainer = fieldContainers.first();
        await firstFieldContainer.click();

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

        await openMatchingFieldsPanel(page);

        await firstFieldContainer.click();
        await expect(highlightToggle.getByRole('switch')).toBeChecked({
          checked: !wasHighlighted,
        });
      }
    );

    test(
      'Search preview displays column results correctly',
      migratedTo.split(
        'src/test/browser/search-settings/EntitySearchSettings.browser.test.tsx',
        'SearchRelevancyPreviewIT#previewSearchesTheColumnIndex'
      ),
      async ({ page }) => {
        const { apiContext, afterAction } = await getApiContext(page);
        const columnTable = new TableClass();
        const uniqueColumnName = `test_column_${uuid()}`;

        columnTable.entity.columns[0].name = uniqueColumnName;
        columnTable.entity.columns[0].description = `Unique column for testing search preview`;

        try {
          await columnTable.create(apiContext);

          await redirectToHomePage(page);
          await settingClick(page, GlobalSettingOptions.SEARCH_SETTINGS);

          const columnCard = page.getByTestId(
            'preferences.search-settings.column'
          );
          await columnCard.click();

          const searchInput = page
            .getByTestId('page-layout-v1')
            .getByTestId('searchbar');
          const previewResponse = page.waitForResponse(
            (response) =>
              response.url().endsWith('/api/v1/search/preview') &&
              response.request().method() === 'POST' &&
              response.request().postDataJSON()?.query === uniqueColumnName
          );
          await searchInput.fill(uniqueColumnName);
          expect((await previewResponse).status()).toBe(200);

          const searchResultsContainer = page.locator(
            '.search-results-container'
          );
          const matchedCard = searchResultsContainer
            .locator('.search-card')
            .filter({
              has: page.getByTestId('entity-header-display-name').filter({
                hasText: uniqueColumnName,
              }),
            });

          await expect(matchedCard).toHaveCount(1);
        } finally {
          await columnTable.delete(apiContext);
          await afterAction();
        }
      }
    );
  });
});
