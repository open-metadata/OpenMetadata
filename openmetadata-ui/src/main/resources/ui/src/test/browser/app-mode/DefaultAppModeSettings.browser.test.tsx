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
import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, test } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { page, userEvent } from 'vitest/browser';
import { User } from '../../../generated/entity/teams/user';
import { queryClient } from '../../../queryClient';
import { DATA_CONSUMER, servePersona } from '../fixtures/personas';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const PREFERENCES_URL = '/settings/preferences';
const APP_MODE_SETTINGS_URL = '/settings/preferences/appMode';
const MENU_ENTRY = 'preferences.appMode';

type JsonPatchOp = { op: string; path: string; value?: unknown };

/**
 * The tenant-wide `appConfiguration` row as SystemResource serves it: GET
 * returns it, PATCH applies the JSON patch and returns the result.
 */
const serveAppConfiguration = (defaultAppMode: string | null) => {
  const state = {
    value: { defaultAppMode } as Record<string, unknown>,
    patches: [] as JsonPatchOp[][],
  };
  const settings = () => ({
    config_type: 'appConfiguration',
    config_value: state.value,
  });
  worker.use(
    // Stored in the database only: no deployment-managed source.
    http.get('/api/v1/system/settings/source', () =>
      HttpResponse.json({ settings: [] })
    ),
    http.get('/api/v1/system/settings/appConfiguration', () =>
      HttpResponse.json(settings())
    ),
    http.patch(
      '/api/v1/system/settings/appConfiguration',
      async ({ request }) => {
        const ops = (await request.json()) as JsonPatchOp[];
        state.patches.push(ops);
        ops.forEach(({ op, path, value }) => {
          if (op === 'add' || op === 'replace') {
            state.value = { ...state.value, [path.slice(1)]: value };
          }
        });

        return HttpResponse.json(settings());
      }
    )
  );

  return state;
};

const radio = (value: string) =>
  page.getByTestId(`app-mode-option-${value}`).getByRole('radio');

const openSettings = async () => {
  await renderApp(APP_MODE_SETTINGS_URL);

  await expect
    .element(page.getByTestId('app-mode-radio-group'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();
};

/** Renders as a Data Consumer and resolves once its permissions are served. */
const asDataConsumer = async (url: string) => {
  servePersona(DATA_CONSUMER);
  let permissionsServed = false;
  worker.use(
    // Falls through to servePersona's handler.
    http.get('/api/v1/permissions', () => {
      permissionsServed = true;
    })
  );
  await renderApp(url, DATA_CONSUMER.user as User);

  await expect.poll(() => permissionsServed).toBe(true);

  await networkIdle();
};

describe(
  'Settings › Preferences › Default App Mode',
  suiteTimeout(120_000),
  () => {
    afterEach(() => {
      // Permissions are cached in the app-wide query client across tests.
      queryClient.clear();
    });

    test('an admin sees the App Mode entry under Preferences', async () => {
      await renderApp(PREFERENCES_URL);

      const entry = page.getByTestId(MENU_ENTRY);

      await expect.element(entry, { timeout: scaled(60_000) }).toBeVisible();
      await expect
        .element(entry.getByText('Default App Mode', { exact: true }))
        .toBeVisible();
    });

    test('a non-admin does not see the App Mode entry under Preferences', async () => {
      await asDataConsumer(PREFERENCES_URL);

      // The heading comes from the same filtered menu as the entries, so once
      // it shows the entry list is final; the admin test shows the entry
      // renders here.
      await expect
        .element(page.getByTestId('heading'), { timeout: scaled(60_000) })
        .toHaveTextContent('Preferences');
      await expect
        .element(page.getByTestId(MENU_ENTRY))
        .not.toBeInTheDocument();
    });

    test('a non-admin opening the App Mode route gets the permission placeholder', async () => {
      await asDataConsumer(APP_MODE_SETTINGS_URL);

      await expect
        .element(page.getByTestId('permission-error-placeholder'), {
          timeout: scaled(60_000),
        })
        .toBeVisible();
      await expect
        .element(page.getByTestId('app-mode-radio-group'))
        .not.toBeInTheDocument();
    });

    test('Save stays disabled until the selection changes', async () => {
      serveAppConfiguration(null);
      await openSettings();
      const save = page.getByTestId('save-app-mode-settings');

      await expect.element(radio('null')).toBeChecked();
      await expect.element(save).toBeDisabled();

      await userEvent.click(page.getByTestId('app-mode-option-ai'));

      await expect.element(radio('ai')).toBeChecked();
      await expect.element(save).toBeEnabled();
    });

    test('Save PATCHes the tenant default and the page reads it back when reopened', async () => {
      const server = serveAppConfiguration(null);
      await openSettings();
      await userEvent.click(page.getByTestId('app-mode-option-ai'));
      await userEvent.click(page.getByTestId('save-app-mode-settings'));

      await expect.poll(() => server.patches).toHaveLength(1);

      expect(server.patches[0]).toEqual([
        { op: 'add', path: '/defaultAppMode', value: 'ai' },
      ]);

      // Reopening the page re-reads the setting, as a reload does.
      await expect
        .element(page.getByTestId('save-app-mode-settings'))
        .toBeDisabled();

      await cleanup();
      await openSettings();

      await expect.element(radio('ai')).toBeChecked();
    });
  }
);
