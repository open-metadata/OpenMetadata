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
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { serveSearchSettings } from '../fixtures/searchSettings';
import {
  closeToasts,
  closeToastsAfterEach,
  renderWithToasts,
} from '../session';
import { chooseOption } from '../settings/platformSettings';
import { scaled, suiteTimeout } from '../timeouts';

closeToastsAfterEach();

const MAX_AGGREGATE_SIZE = 'Max Aggregate Size';

const openSearchSettings = async () => {
  const server = serveSearchSettings();
  await renderWithToasts('/settings/preferences/search-settings');

  await expect
    .element(page.getByTestId('enable-roles-polices-in-search-switch'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  return server;
};

const savedGlobals = (
  server: ReturnType<typeof serveSearchSettings>,
  index: number
) => server.setting.puts[index].config_value.globalSettings;

const toastShows = (text: RegExp) =>
  expect
    .element(page.getByTestId('alert-message').filter({ hasText: text }))
    .toBeVisible();

const editMaxAggregateSize = async (value: string) => {
  await userEvent.click(
    page.getByTestId(`global-setting-edit-icon-${MAX_AGGREGATE_SIZE}`)
  );
  await userEvent.fill(page.getByTestId('value-input'), value);
  await userEvent.click(page.getByTestId('inline-save-btn'));
};

describe('Settings › Search settings', suiteTimeout(150_000), () => {
  test('roles and policies, field value boosts and limits save the whole config', async () => {
    const server = await openSearchSettings();

    await userEvent.click(
      page.getByTestId('enable-roles-polices-in-search-switch')
    );

    await expect.poll(() => server.setting.puts.length).toBe(1);

    expect(savedGlobals(server, 0)?.enableAccessControl).toBe(true);

    await toastShows(/Search Settings updated successfully/);

    await userEvent.click(page.getByTestId('add-field-value-boost-btn'));
    const dialog = page.getByTestId('field-value-boost-dialog');

    await expect.element(dialog).toBeVisible();

    await chooseOption('field-select', 'totalVotes');
    await userEvent.fill(dialog.getByRole('slider'), '25.6');

    await expect
      .element(dialog.getByTestId('field-boost-value'))
      .toHaveTextContent('25.6');

    await userEvent.click(dialog.getByTestId('save-field-value-boost'));

    await expect.poll(() => server.setting.puts.length).toBe(2);

    expect(savedGlobals(server, 1)?.fieldValueBoosts).toContainEqual({
      field: 'totalVotes',
      factor: 25.6,
      modifier: 'none',
      missing: 0,
      condition: { range: {} },
    });
    // The earlier toggle is kept, not reverted by the next save.
    expect(savedGlobals(server, 1)?.enableAccessControl).toBe(true);

    await expect.element(dialog).not.toBeInTheDocument();

    await userEvent.click(
      page.getByRole('button', { name: /Field Value Boost/ })
    );
    const row = page.getByRole('row').filter({ hasText: 'totalVotes' });
    await userEvent.click(row.getByTestId('delete-field-value-boost-btn'));

    await expect.poll(() => server.setting.puts.length).toBe(3);

    expect(
      savedGlobals(server, 2)?.fieldValueBoosts?.map(({ field }) => field)
    ).not.toContain('totalVotes');
    await expect.element(row).not.toBeInTheDocument();

    await editMaxAggregateSize('2000');

    await expect.poll(() => server.setting.puts.length).toBe(4);

    expect(savedGlobals(server, 3)?.maxAggregateSize).toBe(2000);
    await expect
      .element(page.getByTestId(`global-setting-value-${MAX_AGGREGATE_SIZE}`))
      .toHaveTextContent('2000');
  });

  test('reset restores the defaults only after the confirmation', async () => {
    const server = await openSearchSettings();
    const maxAggregateSize = page.getByTestId(
      `global-setting-value-${MAX_AGGREGATE_SIZE}`
    );

    await editMaxAggregateSize('2000');

    await expect.element(maxAggregateSize).toHaveTextContent('2000');

    await userEvent.click(page.getByTestId('reset-search-settings-btn'));

    await expect.element(page.getByTestId('body-text')).toBeVisible();

    await userEvent.click(page.getByTestId('cancel'));

    await expect.element(page.getByTestId('body-text')).not.toBeInTheDocument();
    await expect.element(maxAggregateSize).toHaveTextContent('2000');
    expect(server.resets).toBe(0);

    // The edit's toast may still show; the reset's must be the one found.
    closeToasts();
    await userEvent.click(page.getByTestId('reset-search-settings-btn'));
    await userEvent.click(page.getByTestId('save-button'));

    await expect.poll(() => server.resets).toBe(1);

    await toastShows(/Search Settings updated successfully/);

    // The page reads the reset settings back rather than keeping its own copy.
    await expect.element(maxAggregateSize).toHaveTextContent('10000');
  });

  test('turning column indexing off asks first; only Confirm saves it off', async () => {
    const server = await openSearchSettings();
    const toggle = page.getByTestId('enable-column-indexing-switch');
    const columnIndexing = toggle.getByRole('switch');
    const warning = page.getByText(
      'Turning off column indexing deletes the column search index'
    );

    await expect.element(columnIndexing).toBeChecked();

    await userEvent.click(toggle);

    await expect.element(warning).toBeVisible();

    await userEvent.click(page.getByTestId('cancel'));

    await expect.element(warning).not.toBeInTheDocument();
    await expect.element(columnIndexing).toBeChecked();
    expect(server.setting.puts).toEqual([]);

    await userEvent.click(toggle);

    await expect.element(warning).toBeVisible();

    await userEvent.click(page.getByTestId('save-button'));

    await expect.poll(() => server.setting.puts.length).toBe(1);

    expect(savedGlobals(server, 0)?.enableColumnIndexing).toBe(false);
    await expect.element(warning).not.toBeInTheDocument();
    await expect.element(columnIndexing).not.toBeChecked();
  });
});
