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
import { TableClass } from '../../support/entity/TableClass';
import { test } from '../../support/fixtures/base';
import { getApiContext, redirectToHomePage } from '../../utils/common';
import { waitForResponseWithStatus } from '../../utils/waitHelpers';
import { enableAiAppMode } from '../Utils/appMode';

test.use({ storageState: 'playwright/.auth/admin.json' });

const SETTINGS_PUT = '**/api/v1/system/settings';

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

const header = (page: Page) => page.getByTestId('profile-content-header');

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
