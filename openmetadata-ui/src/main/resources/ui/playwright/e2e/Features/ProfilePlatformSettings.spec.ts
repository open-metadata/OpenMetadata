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

import { expect, Page, Response } from '@playwright/test';
import { TableClass } from '../../support/entity/TableClass';
import { test } from '../../support/fixtures/base';
import {
  chooseSelectOption,
  getApiContext,
  redirectToHomePage,
  uuid,
} from '../../utils/common';
import {
  clickAndWaitFor,
  waitForResponseWithStatus,
} from '../../utils/waitHelpers';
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

const fillField = async (page: Page, testId: string, value: string) => {
  await page.getByTestId(testId).locator('input').fill(value);
};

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
    test('data quality: adds, edits and deletes a custom dimension', async ({
      page,
    }) => {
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
        const created = await clickAndWaitFor(
          page,
          page.getByTestId('save-button'),
          '**/api/v1/dataQuality/dimensions',
          201
        );
        const dimensionPath = `/api/v1/dataQuality/dimensions/${
          (await created.json()).id
        }`;
        const isDimensionWrite =
          (method: 'PATCH' | 'DELETE') => (response: Response) =>
            new URL(response.url()).pathname === dimensionPath &&
            response.request().method() === method;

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
        const renamed = waitForResponseWithStatus(
          page,
          isDimensionWrite('PATCH'),
          200
        );
        await page.getByTestId('save-button').click();
        await renamed;
        await expect(row).toContainText('PW Renamed');

        await page.getByTestId(`delete-${name}`).click();
        await expect(
          page.getByTestId('delete-dimension-popover')
        ).toBeVisible();
        const deleted = waitForResponseWithStatus(
          page,
          isDimensionWrite('DELETE'),
          200
        );
        await page.getByTestId('delete-dimension-popover-confirm').click();
        await deleted;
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
    });

    test('learning resources: adds, edits and deletes a resource', async ({
      page,
    }) => {
      // Create, edit and delete against the real API, behind a list load.
      test.slow();
      // Learning resources are entities with unique names, so this runs
      // against the real API and cleans up after itself.
      const name = `pw-resource-${uuid()}`;
      await openPlatformSettings(page);

      try {
        await openCard(page, 'learning-resources');
        await expect(page.getByTestId('learning-resources-table')).toBeVisible({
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

        await page.getByTestId('search-resources').locator('input').fill(name);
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
        const edited = await clickAndWaitFor(
          page,
          page.getByTestId('save-button'),
          '**/api/v1/learning/resources'
        );
        expect((await edited.json()).description).toBe('Edited by Playwright.');

        await page.getByTestId('search-resources').locator('input').fill(name);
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
    });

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
