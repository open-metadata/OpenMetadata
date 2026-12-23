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
/**
 * The legacy Preferences › Profiler Configuration page
 * (`/settings/preferences/profiler-configuration`). The platform-settings
 * version of the same form is in ProfilePlatformSettings.browser.test.tsx.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  DataType,
  MetricType,
} from '../../../generated/configuration/profilerConfiguration';
import { worker } from '../msw';
import { currentUrl } from '../renderWithApp';
import { closeToastsAfterEach, renderWithToasts } from '../session';
import { scaled, suiteTimeout } from '../timeouts';
import { serveSetting } from './settingsModal';

closeToastsAfterEach();

/** What a fresh server stores: no metric rows, sample data stored and read. */
const FRESH = {
  metricConfiguration: [] as Record<string, unknown>[],
  sampleDataConfig: { storeSampleData: true, readSampleData: true },
};

const byTestId = (id: string) => page.getByTestId(id);

/** Opens the page from its Preferences card, as a user does. */
const openFromPreferences = async () => {
  await userEvent.click(byTestId('preferences.profiler-configuration'));

  await expect
    .element(byTestId('add-fields'), { timeout: scaled(30_000) })
    .toBeVisible();
};

const openDataTypes = (row: number) =>
  userEvent.click(byTestId(`profiler-data-type-${row}`).getByRole('button'));

const dataTypeOption = (name: string) =>
  page.getByRole('option', { name, exact: true });

const pickDataType = async (row: number, name: string) => {
  await openDataTypes(row);
  await userEvent.click(dataTypeOption(name));
};

/**
 * Ticks metrics by id. `all` is the tree's root; a metric sits under it,
 * collapsed, so it is searched for by its label and ticked once the search
 * shows it.
 */
const pickMetrics = async (row: number, metrics: [string, string?][]) => {
  const input = byTestId(`profiler-metrics-${row}`).getByRole('combobox');
  await userEvent.click(input);
  for (const [id, label] of metrics) {
    if (label) {
      await userEvent.fill(input, label);
    }
    const node = byTestId(`tree-node-${id}`);
    await userEvent.click(node);

    await expect.element(node).toHaveAttribute('data-selected', 'true');
  }
  await userEvent.keyboard('{Escape}');
};

const toggle = (id: string) => byTestId(id).getByRole('switch');

describe('Preferences › Profiler Configuration', suiteTimeout(150_000), () => {
  test('validates, disables picked data types, saves the rows and removes them', async () => {
    const settings = serveSetting('profilerConfiguration', FRESH);
    await renderWithToasts('/settings/preferences');
    await openFromPreferences();

    await userEvent.click(byTestId('add-fields'));
    await userEvent.click(byTestId('save-button'));

    await expect
      .element(page.getByText(/^Data Type is required\.?$/))
      .toBeVisible();

    expect(settings.puts).toEqual([]);

    await userEvent.click(byTestId('cancel-button'));

    await expect.poll(currentUrl).toBe('/settings/preferences');

    await openFromPreferences();

    // Cancel left the unsaved row unsaved.
    expect(settings.puts).toEqual([]);

    await userEvent.click(byTestId('add-fields'));
    await pickDataType(0, 'AGG_STATE');
    await pickMetrics(0, [['all']]);

    await userEvent.click(byTestId('add-fields'));
    await openDataTypes(1);

    await expect
      .element(dataTypeOption('AGG_STATE'))
      .toHaveAttribute('aria-disabled', 'true');

    await userEvent.click(dataTypeOption('AGGREGATEFUNCTION'));
    await pickMetrics(1, [
      ['columnCount', 'Column Count'],
      ['columnNames', 'Column Names'],
    ]);

    await userEvent.click(byTestId('add-fields'));
    await openDataTypes(2);

    await expect
      .element(dataTypeOption('AGG_STATE'))
      .toHaveAttribute('aria-disabled', 'true');
    await expect
      .element(dataTypeOption('AGGREGATEFUNCTION'))
      .toHaveAttribute('aria-disabled', 'true');

    await userEvent.click(dataTypeOption('ARRAY'));
    await pickMetrics(2, [['all']]);
    await userEvent.click(
      byTestId('profiler-disabled-2').getByTestId('disabled-switch')
    );
    await userEvent.click(byTestId('save-button'));

    await expect.poll(() => settings.puts).toHaveLength(1);

    expect(settings.puts[0]).toEqual({
      config_type: 'profilerConfiguration',
      config_value: {
        metricConfiguration: [
          { dataType: 'AGG_STATE', metrics: Object.values(MetricType) },
          {
            dataType: 'AGGREGATEFUNCTION',
            metrics: ['columnCount', 'columnNames'],
          },
          {
            dataType: 'ARRAY',
            metrics: Object.values(MetricType),
            disabled: true,
          },
        ],
        sampleDataConfig: { storeSampleData: true, readSampleData: true },
      },
    });

    await expect
      .element(page.getByText(/Profiler Configuration updated successfully/))
      .toBeVisible();

    for (const row of [2, 1, 0]) {
      await userEvent.click(byTestId(`remove-filter-${row}`));
    }
    await userEvent.click(byTestId('save-button'));

    await expect.poll(() => settings.puts).toHaveLength(2);

    expect(settings.puts[1].config_value).toEqual(FRESH);
  });

  test('turning store on turns read on; otherwise the toggles are independent and saved', async () => {
    const settings = serveSetting('profilerConfiguration', FRESH);
    await renderWithToasts('/settings/preferences');
    await openFromPreferences();

    await expect
      .element(byTestId('sample-data-ingestion-config'))
      .toBeVisible();
    await expect.element(toggle('store-sample-data-switch')).toBeChecked();
    await expect.element(toggle('read-sample-data-switch')).toBeChecked();

    await userEvent.click(byTestId('store-sample-data-switch'));
    await userEvent.click(byTestId('read-sample-data-switch'));

    await expect.element(toggle('store-sample-data-switch')).not.toBeChecked();
    await expect.element(toggle('read-sample-data-switch')).not.toBeChecked();

    await userEvent.click(byTestId('store-sample-data-switch'));

    await expect.element(toggle('store-sample-data-switch')).toBeChecked();
    await expect.element(toggle('read-sample-data-switch')).toBeChecked();

    await userEvent.click(byTestId('store-sample-data-switch'));

    await expect.element(toggle('store-sample-data-switch')).not.toBeChecked();
    await expect.element(toggle('read-sample-data-switch')).toBeChecked();

    await userEvent.click(byTestId('store-sample-data-switch'));
    await userEvent.click(byTestId('read-sample-data-switch'));

    await expect.element(toggle('store-sample-data-switch')).toBeChecked();
    await expect.element(toggle('read-sample-data-switch')).not.toBeChecked();

    await userEvent.click(byTestId('save-button'));

    await expect.poll(() => settings.puts).toHaveLength(1);

    expect(settings.puts[0].config_value.sampleDataConfig).toEqual({
      storeSampleData: true,
      readSampleData: false,
    });

    await expect
      .element(page.getByText(/Profiler Configuration updated successfully/))
      .toBeVisible();
  });

  // https://github.com/open-metadata/OpenMetadata/issues/40503: saving the
  // empty form shown after a failed load wiped the stored rules.
  test('a failed load shows an error with Reload and no Save; Reload restores the stored rules', async () => {
    const stored = {
      metricConfiguration: [
        {
          dataType: DataType.Int,
          metrics: [MetricType.Mean, MetricType.Max, MetricType.Min],
        },
        {
          dataType: DataType.Varchar,
          metrics: [MetricType.MaxLength],
          disabled: true,
        },
      ],
      sampleDataConfig: { storeSampleData: true, readSampleData: true },
    };
    const settings = serveSetting('profilerConfiguration', stored);
    let failLoad = true;
    worker.use(
      http.get('/api/v1/system/settings/profilerConfiguration', () =>
        failLoad
          ? HttpResponse.json(
              { code: 500, message: 'Settings store is unavailable' },
              { status: 500 }
            )
          : undefined
      )
    );
    await renderWithToasts('/settings/preferences');
    await userEvent.click(byTestId('preferences.profiler-configuration'));

    await expect
      .element(byTestId('profiler-config-load-error'), {
        timeout: scaled(30_000),
      })
      .toBeVisible();
    await expect
      .element(page.getByText('Error while fetching Profiler Configuration'))
      .toBeVisible();
    await expect
      .element(page.getByText('Settings store is unavailable'))
      .toBeVisible();
    await expect.element(byTestId('breadcrumb')).toBeVisible();
    await expect.element(byTestId('save-button')).not.toBeInTheDocument();
    await expect.element(byTestId('add-fields')).not.toBeInTheDocument();

    failLoad = false;
    await userEvent.click(page.getByRole('button', { name: 'Reload' }));

    await expect
      .element(byTestId('profiler-data-type-1'), { timeout: scaled(30_000) })
      .toHaveTextContent('VARCHAR');
    await expect
      .element(byTestId('profiler-data-type-0'))
      .toHaveTextContent('INT');

    expect(settings.puts).toEqual([]);

    await userEvent.click(byTestId('save-button'));

    await expect.poll(() => settings.puts).toHaveLength(1);

    expect(settings.puts[0].config_value).toEqual(stored);
  });
});
