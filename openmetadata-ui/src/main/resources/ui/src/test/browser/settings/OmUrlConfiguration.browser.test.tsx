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
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { worker } from '../msw';
import { closeToastsAfterEach, renderWithToasts } from '../session';
import { scaled, suiteTimeout } from '../timeouts';
import { serveNoSettingsSource, serveSettingsSource } from './platformSettings';
import { serveSetting } from './settingsModal';

const CONFIG_TYPE = 'openMetadataBaseUrlConfiguration';
const SAVED_URL = 'https://metadata.example.com';
const OM_URL_PAGE = '/settings/preferences/om-url-config';

closeToastsAfterEach();

const shownUrl = () => page.getByTestId('open-metadata-url');

const openPage = async () => {
  await renderWithToasts(OM_URL_PAGE);

  await expect
    .element(shownUrl(), { timeout: scaled(90_000) })
    .toHaveTextContent(SAVED_URL);
};

const editUrl = async (url: string) => {
  await userEvent.click(page.getByTestId('edit-button'));

  // The edit page loads the setting itself; typing before it arrives is overwritten.
  await expect
    .element(page.getByTestId('open-metadata-url-input'), {
      timeout: scaled(90_000),
    })
    .toHaveValue(SAVED_URL);

  await userEvent.fill(page.getByTestId('open-metadata-url-input'), url);
  await userEvent.click(page.getByTestId('save-button'));
};

describe('Settings › OM URL configuration', suiteTimeout(150_000), () => {
  test('saves a new URL and shows it', async () => {
    serveNoSettingsSource();
    const setting = serveSetting(CONFIG_TYPE, { openMetadataUrl: SAVED_URL });
    await openPage();
    await editUrl('http://localhost:8080');

    await expect
      .element(
        page.getByText(
          /(OpenMetadata|Collate) URL Configuration updated successfully./
        )
      )
      .toBeVisible();
    await expect.element(shownUrl()).toHaveTextContent('http://localhost:8080');

    expect(setting.puts).toEqual([
      {
        config_type: CONFIG_TYPE,
        config_value: { openMetadataUrl: 'http://localhost:8080' },
      },
    ]);
  });

  test('rejects a URL without a scheme before saving', async () => {
    serveNoSettingsSource();
    const setting = serveSetting(CONFIG_TYPE, { openMetadataUrl: SAVED_URL });
    await openPage();
    await editUrl('example.org');

    await expect.element(page.getByText('Invalid URL format')).toBeVisible();

    expect(setting.puts).toEqual([]);
  });

  test('cannot be edited when the deployment configuration sets it', async () => {
    serveSettingsSource([
      {
        configType: CONFIG_TYPE,
        source: 'ENV',
        sourceVariable: 'SERVER_URL_CONFIG_SOURCE',
        editable: false,
        managedPaths: ['/openMetadataUrl'],
      },
    ]);
    serveSetting(CONFIG_TYPE, { openMetadataUrl: SAVED_URL });
    await openPage();

    await expect
      .element(page.getByTestId('settings-source-env-alert'))
      .toHaveTextContent(/SERVER_URL_CONFIG_SOURCE=ENV/);
    await expect
      .element(page.getByTestId('edit-button'))
      .not.toBeInTheDocument();
  });

  test('takes the deployment value when the saved one overrides it', async () => {
    const adopts = serveSettingsSource([
      {
        configType: CONFIG_TYPE,
        source: 'AUTO',
        sourceVariable: 'SERVER_URL_CONFIG_SOURCE',
        editable: true,
        overriddenFields: [
          { path: '/openMetadataUrl', envVariable: 'OPENMETADATA_SERVER_URL' },
        ],
      },
    ]);
    // Adopting replaces the stored URL with the deployment's, so the page must read it again.
    let servedUrl = SAVED_URL;
    worker.use(
      http.get(`/api/v1/system/settings/${CONFIG_TYPE}`, () =>
        HttpResponse.json({
          config_type: CONFIG_TYPE,
          config_value: { openMetadataUrl: servedUrl },
        })
      )
    );
    await openPage();
    const overriddenAlert = page.getByTestId(
      'settings-source-overridden-alert'
    );

    await expect
      .element(overriddenAlert)
      .toHaveTextContent('/openMetadataUrl (set by OPENMETADATA_SERVER_URL)');
    await expect.element(page.getByTestId('edit-button')).toBeVisible();

    await userEvent.click(
      overriddenAlert.getByRole('button', { name: 'Use deployment value' })
    );
    const dialog = page.getByRole('dialog');

    await expect.element(dialog).toBeVisible();

    servedUrl = 'https://deployment.example.com';
    await userEvent.click(
      dialog.getByRole('button', { name: 'Use deployment value' })
    );

    await expect
      .element(shownUrl())
      .toHaveTextContent('https://deployment.example.com');
    await expect.element(overriddenAlert).not.toBeInTheDocument();
    await expect.element(dialog).not.toBeInTheDocument();

    expect(adopts).toEqual([
      { configType: CONFIG_TYPE, paths: ['/openMetadataUrl'] },
    ]);
  });
});
