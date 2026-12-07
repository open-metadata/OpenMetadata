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
import { migratedTo } from '../../constant/migration';
import { TableClass } from '../../support/entity/TableClass';
import { test } from '../../support/fixtures/base';
import {
  chooseSelectOption,
  getApiContext,
  redirectToHomePage,
  selectOptionWithRetry,
  toastNotification,
  uuid,
} from '../../utils/common';
import {
  clickAndWaitFor,
  waitForResponseWithStatus,
} from '../../utils/waitHelpers';
import { enableAiAppMode } from '../Utils/appMode';

// Moved to a cheaper layer; deleted once the replacement is validated.
const MIGRATED = migratedTo.browser(
  'src/test/browser/settings/ProfilePlatformSettings.browser.test.tsx'
);

test.use({ storageState: 'playwright/.auth/admin.json' });

const SETTINGS_PUT = '**/api/v1/system/settings';
const ENTITY_RULE_PATCH =
  '**/api/v1/system/settings/entityRulesSettings/rules/**';

type PatchOp = { op: string; path: string; value: unknown };

type SettingState = {
  value?: Record<string, unknown>;
  puts: Record<string, unknown>[];
  patches: PatchOp[][];
};

/**
 * Settings here are tenant-wide (email, lineage depth, app mode…), and sibling
 * workers read them. Saving is therefore stubbed per page: the PUT is captured
 * and echoed, and the GET serves what was saved, so the UI round-trip is real
 * while the server state never changes. Until something is saved (and with no
 * `initial`), the GET passes through to the real backend.
 */
const stubSettingRoundTrip = async (
  page: Page,
  configType: string,
  {
    getUrl = `**/api/v1/system/settings/${configType}`,
    wrapGet = true,
    initial,
  }: {
    getUrl?: string;
    wrapGet?: boolean;
    initial?: Record<string, unknown>;
  } = {}
): Promise<SettingState> => {
  const state: SettingState = { value: initial, puts: [], patches: [] };

  await page.route(getUrl, async (route) => {
    const method = route.request().method();
    // `appConfiguration` is saved with an RFC 6902 PATCH on this same typed
    // endpoint, so capture it here and apply it to the value the GET serves.
    if (method === 'PATCH') {
      const ops = route.request().postDataJSON() as PatchOp[];
      state.patches.push(ops);
      state.value = ops.reduce(
        (value, { path, value: opValue }) => ({
          ...value,
          [path.replace(/^\//, '')]: opValue,
        }),
        state.value ?? {}
      );
      await route.fulfill({
        json: { config_type: configType, config_value: state.value },
      });

      return;
    }
    if (method !== 'GET' || state.value === undefined) {
      await route.fallback();

      return;
    }
    await route.fulfill({
      json: wrapGet
        ? { config_type: configType, config_value: state.value }
        : state.value,
    });
  });

  await page.route(SETTINGS_PUT, async (route) => {
    const body = route.request().postDataJSON() as Record<string, unknown>;
    if (
      route.request().method() !== 'PUT' ||
      body?.config_type !== configType
    ) {
      await route.fallback();

      return;
    }
    state.puts.push(body);
    state.value = body.config_value as Record<string, unknown>;
    await route.fulfill({ json: body });
  });

  return state;
};

const openPlatformSettings = async (page: Page) => {
  await enableAiAppMode(page);
  // Only the user menu is needed; home-page widget loaders are irrelevant here.
  await redirectToHomePage(page, false);
  await page.getByTestId('ask-ai-user-menu-trigger').click();
  await page.getByTestId('ai-user-menu-profile').click();
  await expect(page.getByTestId('ai-profile-page')).toBeVisible();
  await page.getByTestId('profile-nav-platform-settings').click();
  await expect(page.getByTestId('platform-settings-landing')).toBeVisible();
};

const card = (page: Page, id: string) =>
  page.getByTestId(`platform-settings-card-${id}`);

// No global loader wait here: widgets on the page behind the modal keep their
// own loaders, so each test asserts on the page content instead.
const openCard = async (page: Page, id: string) => {
  await card(page, id).click();
};

// `/system/status` probes the DB, search and the pipeline service, so it can
// take well past the default expect timeout on a busy backend.
const openHealthCheck = (page: Page) =>
  clickAndWaitFor(page, card(page, 'health-check'), '**/api/v1/system/status');

const header = (page: Page) => page.getByTestId('profile-content-header');

const fillField = async (page: Page, testId: string, value: string) => {
  await page.getByTestId(testId).locator('input').fill(value);
};

const saveSettings = (page: Page) =>
  clickAndWaitFor(page, page.getByTestId('save-button'), SETTINGS_PUT);

const IMAGE_HOST = 'https://cdn.example.org';
const FAVICON_URL = `${IMAGE_HOST}/favicon.svg`;
const DARK_LOGO_URL = `${IMAGE_HOST}/logo-dark.svg`;
const SVG_IMAGE =
  '<svg xmlns="http://www.w3.org/2000/svg" width="40" height="40"><rect width="40" height="40" fill="#f79009"/></svg>';

// The app-mode and table & schema cards write one key of `appConfiguration`
// with a JSON Patch on the typed endpoint, not the generic settings PUT.
const saveAppConfiguration = async (page: Page) => {
  const saved = waitForResponseWithStatus(
    page,
    (response) =>
      response.url().endsWith('/api/v1/system/settings/appConfiguration') &&
      response.request().method() === 'PATCH',
    200
  );
  await page.getByTestId('save-button').click();
  await saved;
};

test.describe(
  'Profile Platform Settings',
  { tag: ['@Platform', '@Features'] },
  () => {
    test(
      'glossary: propagation preference survives a reload',
      MIGRATED,
      async ({ page }) => {
        const settings = await stubSettingRoundTrip(page, 'glossarySettings', {
          initial: { enableTagPropagation: true },
        });

        await test.step('Open the glossary preference', async () => {
          await openPlatformSettings(page);
          await openCard(page, 'glossary');
          await expect(page.getByTestId('glossary-settings')).toBeVisible();
        });

        await test.step('Disable propagation and reload', async () => {
          const toggle = page.getByRole('switch', {
            name: /Propagate glossary tags/,
          });
          await expect(toggle).toBeChecked();
          const saved = waitForResponseWithStatus(
            page,
            (response) =>
              response.url().endsWith('/api/v1/system/settings') &&
              response.request().method() === 'PUT',
            200
          );
          await toggle.press('Space');
          await saved;
          await expect(toggle).not.toBeChecked();
          expect(settings.puts).toEqual([
            {
              config_type: 'glossarySettings',
              config_value: { enableTagPropagation: false },
            },
          ]);

          await page.reload();
          await expect(page.getByTestId('glossary-settings')).toBeVisible();
          await expect(toggle).not.toBeChecked();
        });
      }
    );

    test(
      'landing lists every legacy Preferences page and each one opens',
      MIGRATED,
      async ({ page }) => {
        // Health is covered on its own below; here it only has to open.
        await page.route('**/api/v1/system/status', (route) =>
          route.fulfill({
            json: { database: { passed: true, message: 'Connected' } },
          })
        );
        await openPlatformSettings(page);

        const pages: [string, string][] = [
          ['theme', 'theme-settings'],
          ['email', 'email-settings'],
          ['login-configuration', 'login-settings'],
          ['health-check', 'health-check-settings'],
          ['profiler-configuration', 'profiler-settings'],
          ['data-quality', 'data-quality-settings'],
          ['lineage', 'lineage-settings'],
          ['brand-url', 'brand-url-settings'],
          ['learning-resources', 'learning-resources-settings'],
          ['search', 'search-settings'],
          ['app-mode', 'default-app-mode-page'],
          ['table-schema', 'table-schema-settings'],
          ['time-format', 'time-format-settings'],
          ['glossary', 'glossary-settings'],
        ];

        for (const [cardId, contentTestId] of pages) {
          await test.step(`opens ${cardId}`, async () => {
            if (cardId === 'health-check') {
              await openHealthCheck(page);
            } else {
              await openCard(page, cardId);
            }
            // Each page loads its own settings; on a shared backend that can
            // queue behind sibling workers (e.g. a real /system/status probe).
            await expect(page.getByTestId(contentTestId)).toBeVisible({
              timeout: 30_000,
            });
            await header(page)
              .getByLabel('Breadcrumb')
              .getByText('Platform Settings', { exact: true })
              .click();
            await expect(
              page.getByTestId('platform-settings-landing')
            ).toBeVisible();
          });
        }
      }
    );

    test(
      'email: edit, save and see the change in the read-only view',
      MIGRATED,
      async ({ page }) => {
        const settings = await stubSettingRoundTrip(
          page,
          'emailConfiguration',
          {
            initial: {
              serverEndpoint: 'smtp.example.com',
              serverPort: 587,
              senderMail: 'noreply@example.com',
              transportationStrategy: 'SMTP_TLS',
              enableSmtpServer: false,
            },
          }
        );
        await openPlatformSettings(page);
        await openCard(page, 'email');

        await expect(page.getByTestId('server-endpoint-value')).toHaveText(
          'smtp.example.com'
        );

        await header(page).getByTestId('edit-button').click();
        await expect(page.getByTestId('email-config-form')).toBeVisible();
        await expect(
          page.getByTestId('server-endpoint-input').locator('input')
        ).toHaveValue('smtp.example.com');

        await fillField(page, 'emailing-entity-input', 'Platform Team');
        await saveSettings(page);
        await toastNotification(page, /updated successfully/);

        expect(settings.puts).toHaveLength(1);
        expect(settings.puts[0].config_value).toMatchObject({
          emailingEntity: 'Platform Team',
          serverEndpoint: 'smtp.example.com',
          serverPort: 587,
        });
        await expect(page.getByTestId('emailing-entity-value')).toHaveText(
          'Platform Team'
        );
      }
    );

    test('email: required fields block saving', MIGRATED, async ({ page }) => {
      const settings = await stubSettingRoundTrip(page, 'emailConfiguration', {
        initial: { serverEndpoint: 'smtp.example.com', serverPort: 587 },
      });
      await openPlatformSettings(page);
      await openCard(page, 'email');
      await header(page).getByTestId('edit-button').click();

      await page.getByTestId('save-button').click();

      await expect(
        page.getByText('Sender Email is required', { exact: true })
      ).toBeVisible();
      expect(settings.puts).toHaveLength(0);
    });

    test(
      'email: show hint reveals the field documentation',
      MIGRATED,
      async ({ page }) => {
        await stubSettingRoundTrip(page, 'emailConfiguration', {
          initial: { serverEndpoint: 'smtp.example.com', serverPort: 587 },
        });
        await openPlatformSettings(page);
        await openCard(page, 'email');
        // Hints come from EmailConfiguration.md; focus before it lands and the
        // field has no doc registered yet.
        await clickAndWaitFor(
          page,
          header(page).getByTestId('edit-button'),
          '**/EmailConfiguration.md'
        );

        await header(page).getByTestId('show-hint-toggle').click();
        await page
          .getByTestId('server-endpoint-input')
          .locator('input')
          .focus();

        await expect(
          page.getByText('Endpoint of the SMTP server', { exact: false })
        ).toBeVisible();
      }
    );

    test(
      'email: test email validates the address',
      MIGRATED,
      async ({ page }) => {
        await stubSettingRoundTrip(page, 'emailConfiguration', {
          initial: { senderMail: 'noreply@example.com' },
        });
        await openPlatformSettings(page);
        await openCard(page, 'email');

        await header(page).getByTestId('test-email-button').click();
        const popover = page.getByTestId('test-email-popover');
        await expect(popover).toBeVisible();

        await popover
          .getByTestId('test-email-input')
          .locator('input')
          .fill('nope');
        await popover.getByTestId('test-email-popover-confirm').click();

        await expect(popover.getByText('Email is invalid.')).toBeVisible();
      }
    );

    test(
      'health check: shows every status step and refreshes',
      MIGRATED,
      async ({ page }) => {
        // Two real `/system/status` round trips, each probing DB, search and
        // the pipeline service.
        test.slow();
        await openPlatformSettings(page);
        await openHealthCheck(page);

        await expect(page.getByTestId('database')).toBeVisible();
        await expect(page.getByTestId('searchInstance')).toBeVisible();
        await expect(page.getByTestId('passing-count')).toBeVisible();

        await clickAndWaitFor(
          page,
          header(page).getByTestId('refresh-health-check'),
          '**/api/v1/system/status'
        );
        await expect(page.getByTestId('database')).toBeVisible();
      }
    );

    test(
      'brand URL: rejects an invalid URL and saves a valid one',
      MIGRATED,
      async ({ page }) => {
        const settings = await stubSettingRoundTrip(
          page,
          'openMetadataBaseUrlConfiguration',
          { initial: { openMetadataUrl: 'http://localhost:8585' } }
        );
        await openPlatformSettings(page);
        await openCard(page, 'brand-url');

        await expect(page.getByTestId('open-metadata-url')).toHaveText(
          'http://localhost:8585'
        );
        await header(page).getByTestId('edit-button').click();

        await fillField(page, 'open-metadata-url-input', 'example.org');
        await page.getByTestId('save-button').click();
        await expect(page.getByText('Invalid URL format')).toBeVisible();
        expect(settings.puts).toHaveLength(0);

        await fillField(
          page,
          'open-metadata-url-input',
          'https://om.example.org'
        );
        await saveSettings(page);

        expect(settings.puts[0].config_value).toEqual({
          openMetadataUrl: 'https://om.example.org',
        });
        await expect(page.getByTestId('open-metadata-url')).toHaveText(
          'https://om.example.org'
        );
      }
    );

    test(
      'login configuration: saves the limits',
      MIGRATED,
      async ({ page }) => {
        const settings = await stubSettingRoundTrip(
          page,
          'loginConfiguration',
          {
            getUrl: '**/api/v1/system/config/loginConfig',
            wrapGet: false,
            initial: {
              maxLoginFailAttempts: 3,
              accessBlockTime: 600,
              jwtTokenExpiryTime: 3600,
            },
          }
        );
        await openPlatformSettings(page);
        await openCard(page, 'login-configuration');

        await expect(page.getByTestId('max-login-fail-attampts')).toHaveText(
          '3'
        );
        await header(page).getByTestId('edit-button').click();

        await fillField(page, 'maxLoginFailAttempts', '5');
        await saveSettings(page);

        expect(settings.puts[0].config_value).toEqual({
          maxLoginFailAttempts: 5,
          accessBlockTime: 600,
          jwtTokenExpiryTime: 3600,
        });
        await expect(page.getByTestId('max-login-fail-attampts')).toHaveText(
          '5'
        );
      }
    );

    test('lineage: saves depths and layer', MIGRATED, async ({ page }) => {
      // The form does not edit it, but the settings PUT replaces the whole
      // value, so the save has to send it back.
      const graphPerformanceConfig = {
        enableCaching: false,
        cacheTTLSeconds: 600,
      };
      const settings = await stubSettingRoundTrip(page, 'lineageSettings', {
        initial: {
          upstreamDepth: 2,
          downstreamDepth: 2,
          lineageLayer: 'EntityLineage',
          pipelineViewMode: 'Node',
          graphPerformanceConfig,
        },
      });
      await openPlatformSettings(page);
      await openCard(page, 'lineage');

      await expect(page.getByTestId('upstream-depth-value')).toHaveText('2');
      await header(page).getByTestId('edit-button').click();
      await expect(
        page.getByTestId('field-upstream').locator('input')
      ).toHaveValue('2');

      await fillField(page, 'field-upstream', '4');
      await chooseSelectOption(
        page.getByTestId('field-lineage-layer'),
        page.getByRole('option', { name: 'Column Level Lineage', exact: true })
      );
      await saveSettings(page);

      expect(settings.puts[0].config_value).toEqual({
        upstreamDepth: 4,
        downstreamDepth: 2,
        lineageLayer: 'ColumnLevelLineage',
        pipelineViewMode: 'Node',
        graphPerformanceConfig,
      });
      await expect(page.getByTestId('upstream-depth-value')).toHaveText('4');
      await expect(page.getByTestId('lineage-layer-value')).toHaveText(
        'Column Level Lineage'
      );
    });

    test(
      'lineage: asks before leaving unsaved edits, and only Discard drops them',
      MIGRATED,
      async ({ page }) => {
        const settings = await stubSettingRoundTrip(page, 'lineageSettings', {
          initial: {
            upstreamDepth: 2,
            downstreamDepth: 2,
            lineageLayer: 'EntityLineage',
            pipelineViewMode: 'Node',
          },
        });
        await openPlatformSettings(page);
        await openCard(page, 'lineage');
        await header(page).getByTestId('edit-button').click();
        await fillField(page, 'field-upstream', '4');

        // Switching sidebar item is held until the user decides.
        await page.getByTestId('profile-nav-bots').click();
        const prompt = page.getByTestId('unsaved-changes-popover');
        await expect(prompt).toBeVisible();
        await prompt.getByTestId('unsaved-changes-popover-cancel').click();
        await expect(prompt).toBeHidden();
        await expect(
          page.getByTestId('field-upstream').locator('input')
        ).toHaveValue('4');

        // Esc is held the same way; Discard then closes without saving.
        await page.keyboard.press('Escape');
        await expect(prompt).toBeVisible();
        await prompt.getByTestId('unsaved-changes-popover-confirm').click();
        await expect(page.getByTestId('ai-profile-page')).toBeHidden();
        expect(settings.puts).toHaveLength(0);
      }
    );

    test(
      'browser Back walks the opened views and never reopens a saved form',
      MIGRATED,
      async ({ page }) => {
        await stubSettingRoundTrip(page, 'lineageSettings', {
          initial: {
            upstreamDepth: 2,
            downstreamDepth: 2,
            lineageLayer: 'EntityLineage',
            pipelineViewMode: 'Node',
          },
        });
        await openPlatformSettings(page);
        await openCard(page, 'lineage');
        await expect(page.getByTestId('upstream-depth-value')).toHaveText('2');

        await page.goBack();
        await expect(
          page.getByTestId('platform-settings-landing')
        ).toBeVisible();

        await page.goForward();
        await header(page).getByTestId('edit-button').click();
        await fillField(page, 'field-upstream', '3');
        await saveSettings(page);
        await expect(page.getByTestId('upstream-depth-value')).toHaveText('3');

        // Save replaced the editor's entry, so Back stays on the page view.
        await page.goBack();
        await expect(page.getByTestId('upstream-depth-value')).toHaveText('3');
        await expect(page.getByTestId('field-upstream')).toBeHidden();

        await page.goBack();
        await expect(
          page.getByTestId('platform-settings-landing')
        ).toBeVisible();
      }
    );

    test(
      'default app mode: saves the selected mode',
      MIGRATED,
      async ({ page }) => {
        const settings = await stubSettingRoundTrip(page, 'appConfiguration', {
          initial: { defaultAppMode: null },
        });
        await openPlatformSettings(page);
        await openCard(page, 'app-mode');

        await expect(page.getByTestId('default-app-mode-value')).toHaveText(
          'No default'
        );
        await header(page).getByTestId('edit-button').click();

        const save = page.getByTestId('save-button');
        await expect(save).toBeDisabled();

        await page.getByTestId('app-mode-option-classic').click();
        await saveAppConfiguration(page);

        expect(settings.patches[0]).toEqual([
          { op: 'add', path: '/defaultAppMode', value: 'classic' },
        ]);
        await expect(page.getByTestId('default-app-mode-value')).toHaveText(
          'Classic'
        );
      }
    );

    test(
      'default time format: saves the selected format',
      MIGRATED,
      async ({ page }) => {
        const settings = await stubSettingRoundTrip(page, 'appConfiguration', {
          initial: { defaultTimeFormat: '12h' },
        });
        await openPlatformSettings(page);
        await openCard(page, 'time-format');

        await expect(page.getByTestId('default-time-format-value')).toHaveText(
          '12-hour format'
        );
        await header(page).getByTestId('edit-button').click();

        const save = page.getByTestId('save-button');
        await expect(save).toBeDisabled();

        await page.getByTestId('time-format-option-24h').click();
        await saveAppConfiguration(page);

        expect(settings.patches[0]).toEqual([
          { op: 'add', path: '/defaultTimeFormat', value: '24h' },
        ]);
        await expect(page.getByTestId('default-time-format-value')).toHaveText(
          '24-hour format'
        );
      }
    );
    test(
      'theme: saves colours and logo, and Reset clears them',
      MIGRATED,
      async ({ page }) => {
        const settings = await stubSettingRoundTrip(
          page,
          'customUiThemePreference'
        );
        // The form loads each edited logo URL as an image before it lets you save.
        await page.route(`${IMAGE_HOST}/**`, (route) =>
          route.fulfill({
            contentType: 'image/svg+xml',
            headers: { 'Access-Control-Allow-Origin': '*' },
            body: SVG_IMAGE,
          })
        );
        await openPlatformSettings(page);
        await openCard(page, 'theme');
        await expect(page.getByTestId('theme-settings')).toBeVisible();

        await header(page).getByTestId('edit-button').click();
        await page.getByTestId('infoColor-color-input').fill('#123456');

        // An invalid URL is flagged as it is typed and blocks Save.
        await fillField(page, 'customFaviconUrlPath', 'favicon.ico');
        await expect(page.getByTestId('customFaviconUrlPath-error')).toHaveText(
          'Enter a full URL starting with https://'
        );
        await expect(page.getByTestId('save-button')).toBeDisabled();
        expect(settings.puts).toHaveLength(0);

        await fillField(page, 'customFaviconUrlPath', FAVICON_URL);
        await page.getByTestId('customLogoDarkUrlPath-add').click();
        await fillField(page, 'customLogoDarkUrlPath', DARK_LOGO_URL);
        await expect(
          page.getByTestId('customLogoDarkUrlPath-preview')
        ).toHaveAttribute('src', DARK_LOGO_URL);
        // Save waits until every edited URL has loaded as an image.
        await expect(page.getByTestId('save-button')).toBeEnabled();
        await saveSettings(page);

        expect(settings.puts[0].config_value).toMatchObject({
          customLogoConfig: {
            customFaviconUrlPath: FAVICON_URL,
            customLogoDarkUrlPath: DARK_LOGO_URL,
          },
          customTheme: { infoColor: '#123456' },
        });
        await expect(page.getByTestId('infoColor-value')).toHaveText('#123456');
        await expect(
          page.getByTestId('customLogoDarkUrlPath-preview')
        ).toHaveAttribute('src', DARK_LOGO_URL);

        await clickAndWaitFor(
          page,
          header(page).getByTestId('reset-button'),
          SETTINGS_PUT
        );
        expect(settings.puts[1].config_value).toMatchObject({
          customTheme: { infoColor: '', primaryColor: '' },
          customLogoConfig: {
            customFaviconUrlPath: '',
            customLogoDarkUrlPath: '',
          },
        });
      }
    );

    test(
      'profiler configuration: edits metric rows and sample data',
      MIGRATED,
      async ({ page }) => {
        const settings = await stubSettingRoundTrip(
          page,
          'profilerConfiguration',
          {
            initial: {
              metricConfiguration: [
                { dataType: 'INT', metrics: ['max', 'min'], disabled: false },
                { dataType: 'ARRAY', disabled: true },
              ],
              sampleDataConfig: {
                storeSampleData: false,
                readSampleData: true,
              },
            },
          }
        );
        await openPlatformSettings(page);
        await openCard(page, 'profiler-configuration');

        await expect(page.getByTestId('metric-row-INT')).toContainText('Max');
        await expect(page.getByTestId('metric-row-ARRAY')).toContainText(
          'Disabled'
        );

        await header(page).getByTestId('edit-button').click();
        await page.getByTestId('remove-filter-1').click();
        await page.getByTestId('add-fields').click();
        await chooseSelectOption(
          page.getByTestId('metric-row-1').getByTestId('data-type-select'),
          page.getByRole('option', { name: 'STRING', exact: true })
        );
        await page.getByTestId('store-sample-data-switch').click();
        await saveSettings(page);

        expect(settings.puts[0].config_value).toEqual({
          metricConfiguration: [
            { dataType: 'INT', metrics: ['max', 'min'], disabled: false },
            { dataType: 'STRING', disabled: false },
          ],
          sampleDataConfig: { storeSampleData: true, readSampleData: true },
        });
        await expect(page.getByTestId('metric-row-STRING')).toBeVisible();
        await expect(page.getByTestId('store-sample-data-value')).toHaveText(
          'Enabled'
        );
      }
    );

    test(
      'profiler configuration: "All" metrics excludes every other metric',
      MIGRATED,
      async ({ page }) => {
        const settings = await stubSettingRoundTrip(
          page,
          'profilerConfiguration',
          {
            initial: {
              metricConfiguration: [
                { dataType: 'INT', metrics: ['max', 'min'], disabled: false },
              ],
              sampleDataConfig: {
                storeSampleData: false,
                readSampleData: true,
              },
            },
          }
        );
        await openPlatformSettings(page);
        await openCard(page, 'profiler-configuration');
        await expect(page.getByTestId('metric-row-INT')).toContainText('Max');
        await header(page).getByTestId('edit-button').click();

        const metricSelect = page
          .getByTestId('metric-row-0')
          .getByTestId('metric-type-select');
        const chips = metricSelect.getByTestId('autocomplete-selected-item');
        const metricInput = metricSelect.getByRole('combobox');
        const pickMetric = (name: string) =>
          selectOptionWithRetry(
            metricInput,
            page.getByRole('option', { name, exact: true }),
            () => metricInput.fill(name)
          );

        await test.step('Picking "All" clears the other metrics', async () => {
          await pickMetric('All');

          await expect(chips).toHaveCount(1);
          await expect(chips).toContainText('All');
        });

        await test.step('Picking a metric clears "All"', async () => {
          await pickMetric('Max');

          await expect(chips).toHaveCount(1);
          await expect(chips).toContainText('Max');
        });

        await saveSettings(page);

        expect(settings.puts[0].config_value).toMatchObject({
          metricConfiguration: [
            { dataType: 'INT', metrics: ['max'], disabled: false },
          ],
        });
      }
    );

    test(
      'data quality: adds, edits and deletes a custom dimension',
      MIGRATED,
      async ({ page }) => {
        // Create, edit and delete against the real API, behind a list load.
        test.slow();
        // Dimensions are entities with unique names, so this runs against the
        // real API and cleans up after itself.
        const name = `pw_dimension_${uuid()}`;
        await openPlatformSettings(page);

        try {
          await openCard(page, 'data-quality');
          await expect(page.getByTestId('dimensions-table')).toBeVisible({
            timeout: 30_000,
          });

          await header(page).getByTestId('add-dimension').click();
          await fillField(page, 'dimension-name', name);
          await fillField(page, 'dimension-display-name', 'PW Dimension');
          await page.getByTestId('dimension-color-2').click();
          await clickAndWaitFor(
            page,
            page.getByTestId('save-button'),
            '**/api/v1/dataQuality/dimensions',
            201
          );

          const row = page.getByTestId(`dimension-${name}`);
          await expect(row).toContainText('PW Dimension');
          await expect(row).toContainText('Custom');

          await clickAndWaitFor(
            page,
            page.getByTestId(`edit-${name}`),
            /\/api\/v1\/dataQuality\/dimensions\?/
          );
          await expect(
            page.getByTestId('dimension-name').locator('input')
          ).toBeDisabled();
          await fillField(page, 'dimension-display-name', 'PW Renamed');
          await clickAndWaitFor(
            page,
            page.getByTestId('save-button'),
            '**/api/v1/dataQuality/dimensions/*'
          );
          await expect(row).toContainText('PW Renamed');

          await page.getByTestId(`delete-${name}`).click();
          await expect(
            page.getByTestId('delete-dimension-popover')
          ).toBeVisible();
          await clickAndWaitFor(
            page,
            page.getByTestId('delete-dimension-popover-confirm'),
            '**/api/v1/dataQuality/dimensions/*'
          );
          await expect(row).toHaveCount(0);
        } finally {
          const { apiContext, afterAction } = await getApiContext(page);
          const list = await apiContext.get(
            '/api/v1/dataQuality/dimensions?limit=1000'
          );
          const leftover = ((await list.json()).data ?? []).find(
            (dimension: { name: string }) => dimension.name === name
          );
          if (leftover) {
            await apiContext.delete(
              `/api/v1/dataQuality/dimensions/${leftover.id}?hardDelete=true`
            );
          }
          await afterAction();
        }
      }
    );
    test(
      'data asset rules: toggling a rule patches only that rule',
      MIGRATED,
      async ({ page }) => {
        const rule = {
          name: 'Single Domain',
          description: 'One domain per asset.',
          enabled: false,
          rule: '{"==":[1,1]}',
        };
        const settings = await stubSettingRoundTrip(
          page,
          'entityRulesSettings',
          {
            initial: { entitySemantics: [rule] },
          }
        );
        // The rule patch is stubbed too: entity rules are tenant-wide, and this
        // rule does not exist on the real backend.
        const rulePatches: { url: string; ops: PatchOp[] }[] = [];
        await page.route(ENTITY_RULE_PATCH, async (route) => {
          rulePatches.push({
            url: route.request().url(),
            ops: route.request().postDataJSON() as PatchOp[],
          });
          await route.fulfill({
            json: {
              config_type: 'entityRulesSettings',
              config_value: { entitySemantics: [{ ...rule, enabled: true }] },
            },
          });
        });
        await openPlatformSettings(page);
        await openCard(page, 'data-asset-rules');

        await expect(
          page.getByTestId('data-asset-rule-Single Domain')
        ).toContainText('One domain per asset.');
        await clickAndWaitFor(
          page,
          page.getByTestId('toggle-Single Domain'),
          ENTITY_RULE_PATCH
        );

        expect(rulePatches).toEqual([
          {
            url: expect.stringContaining(
              '/api/v1/system/settings/entityRulesSettings/rules/Single%20Domain'
            ),
            ops: [{ op: 'replace', path: '/enabled', value: true }],
          },
        ]);
        expect(settings.puts).toHaveLength(0);
      }
    );

    test(
      'data asset rules: empty state offers no Add, as adding is unsupported',
      MIGRATED,
      async ({ page }) => {
        await stubSettingRoundTrip(page, 'entityRulesSettings', {
          initial: { entitySemantics: [] },
        });
        await openPlatformSettings(page);
        await openCard(page, 'data-asset-rules');

        const emptyState = page.getByTestId('data-asset-rules-empty');
        await expect(emptyState).toBeVisible();
        await expect(emptyState.getByRole('button')).toHaveCount(0);
      }
    );

    test(
      'learning resources: adds, edits and deletes a resource',
      MIGRATED,
      async ({ page }) => {
        // Create, edit and delete against the real API, behind a list load.
        test.slow();
        // Learning resources are entities with unique names, so this runs
        // against the real API and cleans up after itself.
        const name = `pw-resource-${uuid()}`;
        await openPlatformSettings(page);

        try {
          await openCard(page, 'learning-resources');
          await expect(
            page.getByTestId('learning-resources-table')
          ).toBeVisible({
            timeout: 30_000,
          });

          await header(page).getByTestId('create-resource').click();
          await fillField(page, 'name-input', name);
          await page
            .getByTestId('description-input')
            .locator('textarea')
            .fill('Created by Playwright.');
          await chooseSelectOption(
            page.getByTestId('resource-type-select'),
            page.getByRole('option', { name: 'Video', exact: true })
          );
          // chooseSelectOption, not fill-then-click: the form panel scrolls, and
          // the scroll Playwright makes before clicking an option closes an open
          // react-aria popover, leaving the click waiting on a detached option.
          for (const [testId, option] of [
            ['categories-select', 'Discovery'],
            ['contexts-select', 'Glossary'],
          ]) {
            await chooseSelectOption(
              page.getByTestId(testId),
              page.getByRole('option', { name: option, exact: true })
            );
            await expect(page.getByTestId(testId)).toContainText(option);
          }
          await fillField(
            page,
            'source-url-input',
            'https://www.youtube.com/watch?v=pw-test'
          );
          await clickAndWaitFor(
            page,
            page.getByTestId('save-button'),
            '**/api/v1/learning/resources',
            201
          );

          await page
            .getByTestId('search-resources')
            .locator('input')
            .fill(name);
          const row = page.getByTestId(name);
          await expect(row).toBeVisible();

          await clickAndWaitFor(
            page,
            page.getByTestId(`edit-${name}`),
            '**/api/v1/learning/resources/*'
          );
          await expect(
            page.getByTestId('name-input').locator('input')
          ).toBeDisabled();
          await page
            .getByTestId('description-input')
            .locator('textarea')
            .fill('Edited by Playwright.');
          await clickAndWaitFor(
            page,
            page.getByTestId('save-button'),
            '**/api/v1/learning/resources'
          );

          await page
            .getByTestId('search-resources')
            .locator('input')
            .fill(name);
          await page.getByTestId(`delete-${name}`).click();
          await clickAndWaitFor(
            page,
            page.getByTestId('delete-learning-resource-popover-confirm'),
            '**/api/v1/learning/resources/*'
          );
          await expect(row).toHaveCount(0);
        } finally {
          const { apiContext, afterAction } = await getApiContext(page);
          const existing = await apiContext.get(
            `/api/v1/learning/resources/name/${encodeURIComponent(
              name
            )}?include=all`
          );
          if (existing.ok()) {
            const { id } = await existing.json();
            await apiContext.delete(
              `/api/v1/learning/resources/${id}?hardDelete=true`
            );
          }
          await afterAction();
        }
      }
    );

    test(
      'search: global settings save the full config on each change',
      MIGRATED,
      async ({ page }) => {
        const settings = await stubSettingRoundTrip(page, 'searchSettings');
        await openPlatformSettings(page);
        await openCard(page, 'search');
        await expect(page.getByTestId('search-settings')).toBeVisible({
          timeout: 30_000,
        });

        const accessControl = page
          .getByTestId('enable-roles-polices-in-search-switch')
          .locator('input');
        const wasEnabled = await accessControl.isChecked();
        await clickAndWaitFor(
          page,
          page.getByTestId('enable-roles-polices-in-search-switch'),
          SETTINGS_PUT
        );

        const saved = settings.puts[0].config_value as {
          globalSettings: { enableAccessControl: boolean };
          assetTypeConfigurations: unknown[];
        };

        expect(saved.globalSettings.enableAccessControl).toBe(!wasEnabled);
        // The whole document is saved, not just the changed flag.
        expect(saved.assetTypeConfigurations.length).toBeGreaterThan(0);

        await page.getByTestId('global-setting-edit-maxResultHits').click();
        const input = page.getByTestId('global-setting-input-maxResultHits');
        await input.fill('50');
        await expect(
          page.getByTestId('global-setting-save-maxResultHits')
        ).toBeDisabled();
        await input.fill('500');
        await clickAndWaitFor(
          page,
          page.getByTestId('global-setting-save-maxResultHits'),
          SETTINGS_PUT
        );

        expect(
          (settings.puts[1].config_value as { globalSettings: object })
            .globalSettings
        ).toEqual(expect.objectContaining({ maxResultHits: 500 }));
        await expect(
          page.getByTestId('global-setting-value-maxResultHits')
        ).toHaveText('500');
      }
    );

    test(
      'search: reset restores the defaults only after confirmation',
      MIGRATED,
      async ({ page }) => {
        // Never reset the shared tenant's settings.
        let resets = 0;
        await page.route(
          '**/api/v1/system/settings/reset/searchSettings',
          (route) => {
            resets += 1;

            return route.fulfill({ json: {} });
          }
        );
        await openPlatformSettings(page);
        await openCard(page, 'search');
        await expect(page.getByTestId('search-settings')).toBeVisible({
          timeout: 30_000,
        });

        await header(page).getByTestId('reset-search-settings-btn').click();
        await page.getByTestId('reset-search-settings-popover-cancel').click();
        expect(resets).toBe(0);

        await header(page).getByTestId('reset-search-settings-btn').click();
        await clickAndWaitFor(
          page,
          page.getByTestId('reset-search-settings-popover-confirm'),
          '**/api/v1/system/settings/reset/searchSettings'
        );
        expect(resets).toBe(1);
        await toastNotification(page, /updated successfully/);
      }
    );

    test(
      'search: an entity page previews the draft and saves it',
      MIGRATED,
      async ({ page }) => {
        const settings = await stubSettingRoundTrip(page, 'searchSettings');
        await openPlatformSettings(page);
        await openCard(page, 'search');
        await page.getByTestId('search-entity-card-tables').click();

        await expect(page.getByTestId('entity-search-settings')).toBeVisible({
          timeout: 30_000,
        });
        await expect(header(page)).toContainText('Table');
        await expect(page.getByTestId('ranking-settings')).toBeVisible();
        await expect(page.getByTestId('search-preview')).toBeVisible();
        await expect(header(page).getByTestId('save-btn')).toBeDisabled();

        // A field the default table configuration always matches on.
        const fieldName = 'displayName.keyword';
        const field = page.getByTestId(
          `field-configuration-panel-${fieldName}`
        );

        // Removing a field re-runs the preview with the unsaved draft.
        const previewWithoutField = page.waitForRequest((request) => {
          if (!request.url().includes('/api/v1/search/preview')) {
            return false;
          }
          const table = (
            request.postDataJSON() as {
              searchSettings: {
                assetTypeConfigurations: {
                  assetType: string;
                  searchFields?: { field: string }[];
                }[];
              };
            }
          ).searchSettings.assetTypeConfigurations.find(
            (config) => config.assetType === 'table'
          );

          return !table?.searchFields?.some(
            (field) => field.field === fieldName
          );
        });
        await field.getByTestId('delete-search-field').click();
        await previewWithoutField;
        await expect(field).toHaveCount(0);

        await clickAndWaitFor(
          page,
          header(page).getByTestId('save-btn'),
          SETTINGS_PUT
        );

        const table = (
          settings.puts[0].config_value as {
            assetTypeConfigurations: {
              assetType: string;
              searchFields: { field: string }[];
            }[];
          }
        ).assetTypeConfigurations.find(
          (config) => config.assetType === 'table'
        );

        expect(table?.searchFields.map((field) => field.field)).not.toContain(
          fieldName
        );
        await expect(header(page).getByTestId('save-btn')).toBeDisabled();

        await header(page)
          .getByLabel('Breadcrumb')
          .getByText('Search', { exact: true })
          .click();
        await expect(page.getByTestId('search-settings')).toBeVisible();
      }
    );

    test('table & schema: the default column order saves and table pages open in it', async ({
      page,
    }) => {
      // Creates a table and reloads into it, behind the settings round trip.
      test.slow();
      // appConfiguration is tenant-wide: stub it, and start from a stored app
      // mode so the save can be checked for keeping it.
      const settings = await stubSettingRoundTrip(page, 'appConfiguration', {
        initial: { defaultAppMode: 'ai' },
      });
      await openPlatformSettings(page);
      // The API context reads the session token, so it needs the app loaded.
      const table = new TableClass();
      const { apiContext, afterAction } = await getApiContext(page);
      await table.create(apiContext);

      try {
        await openCard(page, 'table-schema');
        await expect(page.getByTestId('default-column-order-value')).toHaveText(
          'Alphabetical (A → Z)'
        );

        await header(page).getByTestId('edit-button').click();
        await expect(page.getByTestId('save-button')).toBeDisabled();
        await page.getByTestId('column-order-option-sourceOrder').click();
        await saveAppConfiguration(page);

        expect(settings.patches[0]).toEqual([
          { op: 'add', path: '/defaultColumnOrder', value: 'sourceOrder' },
        ]);
        // The patch carries only its own key, so the stored app mode survives.
        expect(settings.value).toEqual({
          defaultAppMode: 'ai',
          defaultColumnOrder: 'sourceOrder',
        });
        await expect(page.getByTestId('default-column-order-value')).toHaveText(
          'Original Order'
        );

        // A fresh load reads the stored default at login.
        const fqn = table.entityResponseData.fullyQualifiedName ?? '';
        const columnsInSourceOrder = page.waitForRequest(
          (request) =>
            request.url().includes('/columns') &&
            new URL(request.url()).searchParams.get('sortBy') ===
              'ordinalPosition'
        );
        await page.goto(`/table/${encodeURIComponent(fqn)}`);
        await columnsInSourceOrder;
      } finally {
        await table.delete(apiContext);
        await afterAction();
      }
    });
  }
);
