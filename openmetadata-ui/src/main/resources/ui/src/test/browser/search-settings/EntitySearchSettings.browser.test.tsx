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
import { AI_APP_MODE } from '../../../constants/appMode.constants';
import { PreviewSearchRequest } from '../../../generated/api/search/previewSearchRequest';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { useAppModeStore } from '../../../hooks/useAppMode';
import { uid } from '../fixtures/entities';
import {
  assetConfig,
  fieldBoost,
  PreviewHit,
  SEARCH_SETTINGS_DEFAULTS,
  serveSearchSettings,
  ServeSearchSettingsOptions,
} from '../fixtures/searchSettings';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl } from '../renderWithApp';
import { renderWithToasts, signInWithPassword } from '../session';
import {
  chooseOption,
  serveNoSettingsSource,
} from '../settings/platformSettings';
import {
  renderSettings,
  resetSettingsModalAfterEach,
} from '../settings/settingsModal';
import { scaled, suiteTimeout } from '../timeouts';

resetSettingsModalAfterEach();

const SETTINGS_URL = '/settings/preferences/search-settings';

const SCHEMA_FQN = 'sample_data.ecommerce_db.shopify';

/** Where a table or column hit lives, as the search index stores it. */
const HIERARCHY = {
  serviceType: 'Mysql',
  service: {
    id: uid('00000000', 901),
    type: 'databaseService',
    name: 'sample_data',
    fullyQualifiedName: 'sample_data',
  },
  database: {
    id: uid('00000000', 902),
    type: 'database',
    name: 'ecommerce_db',
    fullyQualifiedName: 'sample_data.ecommerce_db',
  },
  databaseSchema: {
    id: uid('00000000', 903),
    type: 'databaseSchema',
    name: 'shopify',
    fullyQualifiedName: SCHEMA_FQN,
  },
};

const tableHit = (
  index: number,
  name: string,
  extra: Partial<PreviewHit> = {}
): PreviewHit => ({
  _index: 'table_search_index',
  _id: uid('00000000', index),
  _source: {
    ...HIERARCHY,
    id: uid('00000000', index),
    name,
    displayName: name,
    fullyQualifiedName: `${SCHEMA_FQN}.${name}`,
    description: `The ${name} table`,
    entityType: 'table',
    deleted: false,
    tags: [],
    owners: [],
  },
  ...extra,
});

const waitForEntityPage = async (
  server: ReturnType<typeof serveSearchSettings>
) => {
  await expect
    .element(page.getByTestId('entity-search-settings-header'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();
  // The preview runs once the settings are in; edits before it would race it.
  await expect.poll(() => server.answered).toBeGreaterThan(0);
};

const openEntityPage = async (
  fqn: string,
  options?: ServeSearchSettingsOptions
) => {
  const server = serveSearchSettings(options);
  await renderWithToasts(`${SETTINGS_URL}/${fqn}`);
  await waitForEntityPage(server);

  return server;
};

const field = (name: string) =>
  page.getByTestId(`field-configuration-panel-${name}`);

const openMatchingFields = async () => {
  await userEvent.click(page.getByRole('button', { name: 'Matching Fields' }));

  await expect
    .element(field('name').getByTestId('field-container-header'))
    .toBeVisible();
};

const openField = async (name: string) => {
  await userEvent.click(field(name).getByTestId('field-container-header'));

  await expect
    .element(field(name).getByTestId('field-weight-slider'))
    .toBeVisible();
};

const setWeight = (name: string, weight: number) =>
  userEvent.fill(field(name).getByRole('slider'), String(weight));

const highlightSwitch = (name: string) =>
  field(name).getByTestId('highlight-field-switch').getByRole('switch');

// The switch input is visually hidden; the user clicks its label.
const toggleHighlight = (name: string) =>
  userEvent.click(field(name).getByTestId('highlight-field-switch'));

const save = () => userEvent.click(page.getByTestId('save-btn'));

const toast = (text: RegExp) =>
  page.getByTestId('alert-message').filter({ hasText: text });

const lastPreview = (server: ReturnType<typeof serveSearchSettings>) =>
  server.previews[server.previews.length - 1];

const search = (text: string) =>
  userEvent.fill(
    page.getByTestId('page-layout-v1').getByTestId('searchbar'),
    text
  );

/** Resolves when `release` is called, so a test decides when a request answers. */
const deferred = () => {
  let release = () => undefined as void;
  const promise = new Promise<void>((resolve) => {
    release = resolve;
  });

  return { promise, release };
};

describe('Settings › Entity search settings', suiteTimeout(180_000), () => {
  test('registry asset cards open their own search index and save skill weights', async () => {
    const server = serveSearchSettings();
    const config = server.setting.value;
    config.assetTypeConfigurations?.push({
      assetType: 'aiSkill',
      searchFields: [{ field: 'name', boost: 4 }],
    });
    await renderWithToasts(SETTINGS_URL);
    for (const path of [
      'aiApplications',
      'llmModels',
      'mcpServers',
      'promptTemplates',
      'aiSkills',
    ]) {
      await expect
        .element(page.getByTestId(`preferences.search-settings.${path}`))
        .toBeVisible();
    }
    await userEvent.click(
      page.getByTestId('preferences.search-settings.aiSkills')
    );
    await waitForEntityPage(server);

    expect(lastPreview(server).index).toBe('aiSkill');

    await openMatchingFields();
    await openField('name');
    await setWeight('name', 9);
    await save();

    await expect.poll(() => server.setting.puts.length).toBe(1);
    expect(
      assetConfig(server.setting.puts[0].config_value, 'aiSkill')?.searchFields
    ).toContainEqual(expect.objectContaining({ field: 'name', boost: 9 }));
  });

  test('matching field, score and boost mode edits are saved for tables', async () => {
    const server = serveSearchSettings();
    await renderWithToasts(SETTINGS_URL);
    const tablesCard = page.getByTestId('preferences.search-settings.tables');

    await expect.element(tablesCard, { timeout: scaled(60_000) }).toBeVisible();

    await userEvent.click(tablesCard);
    await waitForEntityPage(server);

    expect(currentUrl()).toBe(`${SETTINGS_URL}/tables`);
    await expect
      .element(page.getByTestId('entity-search-settings-header'))
      .toHaveTextContent('Table');

    await openMatchingFields();
    await openField('name');
    await toggleHighlight('name');
    await setWeight('name', 8);

    await expect
      .element(field('name').getByTestId('field-weight-value'))
      .toHaveTextContent('8');

    await chooseOption('match-type-select', 'Fuzzy Match');
    await chooseOption('score-mode-select', 'Max');
    await chooseOption('boost-mode-select', 'Replace');
    await save();

    await expect.poll(() => server.setting.puts.length).toBe(1);

    const table = assetConfig(server.setting.puts[0].config_value, 'table');

    expect(table?.searchFields).toContainEqual({
      field: 'name',
      boost: 8,
      matchType: 'fuzzy',
    });
    expect(table?.highlightFields).not.toContain('name');
    expect(table?.scoreMode).toBe('max');
    expect(table?.boostMode).toBe('replace');
    await expect
      .element(toast(/Search Settings updated successfully/))
      .toBeVisible();
    await expect
      .element(page.getByTestId('score-mode-select').getByRole('button'))
      .toHaveTextContent('Max');
    await expect
      .element(page.getByTestId('boost-mode-select').getByRole('button'))
      .toHaveTextContent('Replace');
    await expect.element(page.getByTestId('save-btn')).toBeDisabled();
  });

  test('an analyzed field keeps its highlight toggle enabled across a save', async () => {
    const server = await openEntityPage('tables');

    await openMatchingFields();
    await openField('description');

    await expect.element(highlightSwitch('description')).toBeEnabled();

    await setWeight('description', 7);
    await save();

    await expect.poll(() => server.setting.puts.length).toBe(1);
    await expect.element(page.getByTestId('save-btn')).toBeDisabled();
    // The page takes the PUT response into its state; the flag must survive it.
    await expect.element(highlightSwitch('description')).toBeEnabled();
  });

  test('restore defaults resets the settings on the server and on screen', async () => {
    const server = await openEntityPage('tables');
    const weight = field('description').getByTestId('field-weight-value');
    const matchType = field('description')
      .getByTestId('match-type-select')
      .getByRole('button');

    await openMatchingFields();
    await openField('description');

    await expect.element(weight).toHaveTextContent('2');
    await expect.element(matchType).toHaveTextContent('Standard Match');

    await setWeight('description', 7);
    await chooseOption('match-type-select', 'Exact Match');

    await expect.element(weight).toHaveTextContent('7');
    await expect.element(matchType).toHaveTextContent('Exact Match');
    await expect.element(page.getByTestId('save-btn')).toBeEnabled();

    await userEvent.click(page.getByTestId('restore-defaults-btn'));

    await expect.poll(() => server.resets).toBe(1);
    await expect
      .element(toast(/Search Settings restored successfully/))
      .toBeVisible();
    await expect.element(weight).toHaveTextContent('2');
    await expect.element(matchType).toHaveTextContent('Standard Match');
    await expect.element(page.getByTestId('save-btn')).toBeDisabled();
    expect(server.setting.puts).toEqual([]);
  });

  test('restore defaults with no search fields sends the restored config to the preview', async () => {
    const server = await openEntityPage('tables');
    const restored = structuredClone(SEARCH_SETTINGS_DEFAULTS);
    restored.assetTypeConfigurations = restored.assetTypeConfigurations?.map(
      (config) =>
        config.assetType === 'table' ? { ...config, searchFields: [] } : config
    );
    worker.use(
      http.put('/api/v1/system/settings/reset/searchSettings', () =>
        HttpResponse.json(restored)
      )
    );
    const previewed = server.previews.length;

    expect(
      assetConfig(lastPreview(server).searchSettings, 'table')?.searchFields
    ).not.toEqual([]);

    await userEvent.click(page.getByTestId('restore-defaults-btn'));

    await expect
      .element(toast(/Search Settings restored successfully/))
      .toBeVisible();
    await expect
      .poll(() =>
        server.previews
          .slice(previewed)
          .map(({ searchSettings }) => assetConfig(searchSettings, 'table'))
      )
      .toContainEqual(expect.objectContaining({ searchFields: [] }));
  });

  test('ranking settings show the configured stages and signals', async () => {
    await openEntityPage('tables');

    await expect.element(page.getByTestId('ranking-settings')).toBeVisible();
    await expect
      .element(page.getByTestId('ranking-stage-exactName'))
      .toHaveTextContent('Exact Name');
    await expect
      .element(page.getByTestId('ranking-stage-closeName'))
      .toHaveTextContent('Close Name');
    await expect
      .element(page.getByTestId('ranking-stage-prefixName'))
      .toHaveTextContent('Prefix Name');
    // The match type is what tells the prefix stage apart from the other name stages.
    await expect
      .element(page.getByTestId('ranking-stage-prefixName'))
      .toHaveTextContent('Prefix (2<70%)');
    await expect
      .element(page.getByTestId('ranking-signals'))
      .toHaveTextContent(/Tier|votes/);
  });

  test('ranking details ask the preview to explain and show why a result ranks', async () => {
    const query = 'provider address in texas';
    const server = await openEntityPage('tables', {
      hits: (body) =>
        body.query === query
          ? [
              tableHit(1, 'provider_address_texas', {
                _score: 212.5,
                matched_queries: ['ranking:exactName:name.keyword'],
                ...(body.explain
                  ? {
                      _explanation: {
                        value: 212.5,
                        description: 'sum of:',
                        details: [
                          {
                            value: 200,
                            description:
                              'weight(name.keyword:provider_address_texas in 0) [PerFieldSimilarity], result of:',
                            details: [],
                          },
                        ],
                      },
                    }
                  : {}),
              }),
            ]
          : [],
    });
    const card = page.getByTestId(
      'table-data-card_sample_data.ecommerce_db.shopify.provider_address_texas'
    );

    await search(query);

    await expect.element(card).toBeVisible();
    expect(lastPreview(server)).toEqual(
      expect.objectContaining({ query, explain: false })
    );
    await expect
      .element(page.getByTestId('ranking-details'))
      .not.toBeInTheDocument();

    await userEvent.click(page.getByTestId('ranking-details-switch'));

    await expect
      .poll(() => lastPreview(server))
      .toEqual(expect.objectContaining({ query, explain: true }));

    const details = card.getByTestId('ranking-details');

    await expect.element(details).toBeVisible();
    await expect.element(details).toHaveTextContent('Exact name');
    await expect.element(details).toHaveTextContent('Score: 212.5');
  });

  test('the preview runs the typed query with the unsaved field settings', async () => {
    const server = await openEntityPage('tables', {
      hits: (body) =>
        body.query
          ? [
              tableHit(2, 'orders_ranking'),
              tableHit(3, 'customers', {
                _source: {
                  ...tableHit(3, 'customers')._source,
                  description: 'Joins to orders_ranking on customer id',
                },
              }),
            ]
          : [],
    });

    await openMatchingFields();
    await openField('description');
    await setWeight('description', 68);

    await expect
      .poll(() =>
        fieldBoost(lastPreview(server)?.searchSettings, 'table', 'description')
      )
      .toBe(68);

    await toggleHighlight('description');

    await expect.element(highlightSwitch('description')).not.toBeChecked();
    await expect
      .poll(
        () =>
          assetConfig(lastPreview(server)?.searchSettings, 'table')
            ?.highlightFields
      )
      .not.toContain('description');

    await search('orders_ranking');

    await expect.poll(() => lastPreview(server)?.query).toBe('orders_ranking');
    expect(lastPreview(server)).toEqual(
      expect.objectContaining({ index: 'table', from: 0 })
    );
    expect(
      fieldBoost(lastPreview(server).searchSettings, 'table', 'description')
    ).toBe(68);

    const results = page.getByCSS('.search-results-container');

    await expect
      .element(
        results.getByTestId(
          'table-data-card_sample_data.ecommerce_db.shopify.orders_ranking'
        )
      )
      .toBeVisible();
    await expect
      .element(results.getByText('Joins to orders_ranking on customer id'))
      .toBeVisible();
  });

  test('the preview follows an n-gram weight reverted after a save', async () => {
    const server = await openEntityPage('tables');
    const initial = fieldBoost(
      lastPreview(server).searchSettings,
      'table',
      'name.ngram'
    );

    expect(initial).toBe(1);

    await openMatchingFields();
    await openField('name.ngram');
    await setWeight('name.ngram', 5);

    await expect.element(page.getByTestId('save-btn')).toBeEnabled();

    await save();

    await expect.poll(() => server.setting.puts.length).toBe(1);

    expect(
      fieldBoost(server.setting.puts[0].config_value, 'table', 'name.ngram')
    ).toBe(5);

    await setWeight('name.ngram', 1);

    await expect
      .poll(() =>
        fieldBoost(lastPreview(server).searchSettings, 'table', 'name.ngram')
      )
      .toBe(1);
  });

  test('a superseded preview that answers late never replaces the latest one', async () => {
    const late = deferred();
    const isStale = (body: PreviewSearchRequest) =>
      (fieldBoost(body.searchSettings, 'table', 'name.ngram') ?? 0) >= 50;
    const server = await openEntityPage('tables', {
      hits: (body) =>
        body.query
          ? [
              isStale(body)
                ? tableHit(4, 'stale_result')
                : tableHit(5, 'fresh_result'),
            ]
          : [],
      hold: (body) => (isStale(body) ? late.promise : undefined),
    });
    const freshCard = page.getByTestId(
      'table-data-card_sample_data.ecommerce_db.shopify.fresh_result'
    );
    const staleCard = page.getByTestId(
      'table-data-card_sample_data.ecommerce_db.shopify.stale_result'
    );

    await search('test');

    await expect.element(freshCard).toBeVisible();

    await openMatchingFields();
    await openField('name.ngram');
    await setWeight('name.ngram', 100);

    await expect.poll(() => isStale(lastPreview(server))).toBe(true);

    await setWeight('name.ngram', 0);

    // Every preview but the held one has answered, the latest included.
    await expect
      .poll(() => [
        server.previews.length - server.answered,
        isStale(lastPreview(server)),
      ])
      .toEqual([1, false]);

    late.release();

    await expect.poll(() => server.answered).toBe(server.previews.length);

    await networkIdle();

    await expect.element(staleCard).not.toBeInTheDocument();
    await expect.element(freshCard).toBeVisible();
  });

  test('column field settings are saved and read back', async () => {
    const server = await openEntityPage('column');

    await openMatchingFields();
    await openField('name');

    await expect.element(highlightSwitch('name')).not.toBeChecked();

    await toggleHighlight('name');
    await setWeight('name', 15);
    await chooseOption('match-type-select', 'Exact Match');
    await save();

    await expect.poll(() => server.setting.puts.length).toBe(1);

    const column = assetConfig(
      server.setting.puts[0].config_value,
      'tableColumn'
    );

    expect(column?.searchFields).toContainEqual({
      field: 'name',
      boost: 15,
      matchType: 'exact',
    });
    expect(column?.highlightFields).toContain('name');

    // A fresh visit reads the settings from the server, not from the app store.
    await cleanup();
    useApplicationStore.setState({ appPreferences: {} });
    await renderWithToasts(`${SETTINGS_URL}/column`);
    await waitForEntityPage(server);
    await openMatchingFields();
    await openField('name');

    await expect.element(highlightSwitch('name')).toBeChecked();
    await expect
      .element(field('name').getByTestId('field-weight-value'))
      .toHaveTextContent('15');
    await expect
      .element(
        field('name').getByTestId('match-type-select').getByRole('button')
      )
      .toHaveTextContent('Exact Match');
  });

  test('the column preview searches the column index and lists matching columns', async () => {
    const columnName = 'test_column_unique';
    const columnFqn = `sample_data.ecommerce_db.shopify.orders.${columnName}`;
    const server = await openEntityPage('column', {
      hits: (body) =>
        body.query === columnName
          ? [
              {
                _index: 'column_search_index',
                _id: uid('00000000', 6),
                _source: {
                  ...HIERARCHY,
                  id: uid('00000000', 6),
                  name: columnName,
                  displayName: columnName,
                  fullyQualifiedName: columnFqn,
                  description: 'Unique column for testing search preview',
                  entityType: 'tableColumn',
                  dataType: 'VARCHAR',
                  deleted: false,
                  tags: [],
                  table: {
                    id: uid('00000000', 7),
                    type: 'table',
                    name: 'orders',
                    fullyQualifiedName:
                      'sample_data.ecommerce_db.shopify.orders',
                  },
                },
              },
            ]
          : [],
    });

    await search(columnName);

    const card = page.getByTestId(`table-data-card_${columnFqn}`);

    await expect.element(card).toBeVisible();
    await expect
      .element(card.getByTestId('entity-header-display-name'))
      .toHaveTextContent(columnName);
    expect(lastPreview(server)).toEqual(
      expect.objectContaining({ index: 'tableColumn', query: columnName })
    );
  });
});

const isDark = () => document.documentElement.classList.contains('dark-mode');

/**
 * Luminance of the first opaque background behind `element`: the surface the
 * content is painted on. A 1x1 canvas normalises any CSS colour to sRGB.
 */
const surfaceLuminance = (element: Element) => {
  const context = document
    .createElement('canvas')
    .getContext('2d', { willReadFrequently: true });
  let node: Element | null = element;
  while (node && context) {
    context.clearRect(0, 0, 1, 1);
    context.fillStyle = getComputedStyle(node).backgroundColor;
    context.fillRect(0, 0, 1, 1);
    const [r, g, b, a] = context.getImageData(0, 0, 1, 1).data;
    if (a === 255) {
      return (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255;
    }
    node = node.parentElement;
  }

  return null;
};

describe(
  'Settings › Entity search settings theme in AI mode',
  suiteTimeout(120_000),
  () => {
    afterEach(() => {
      document.documentElement.classList.remove('dark-mode');
    });

    test('the AI settings card previews the selected registry index', async () => {
      useAppModeStore.setState({ currentMode: AI_APP_MODE });
      signInWithPassword();
      serveNoSettingsSource();
      const server = serveSearchSettings();
      server.setting.value.assetTypeConfigurations?.push({
        assetType: 'llmModel',
        searchFields: [{ field: 'name', boost: 4 }],
      });
      await renderSettings('platform-settings/search');
      await userEvent.click(page.getByTestId('search-entity-card-llmModels'));

      await expect.poll(() => lastPreview(server)?.index).toBe('llmModel');
    });

    // Regression for #35821: the ranking cards stayed white in dark mode.
    test.each(['light', 'dark'] as const)(
      'ranking cards follow the %s theme',
      async (theme) => {
        localStorage.setItem('ui-theme', theme);
        useAppModeStore.setState({ currentMode: AI_APP_MODE });
        signInWithPassword();
        serveNoSettingsSource();
        serveSearchSettings();
        await renderSettings('platform-settings/search/tables');

        const signals = page
          .getByTestId('ai-profile-page')
          .getByTestId('ranking-signals');

        await expect
          .element(signals, { timeout: scaled(30_000) })
          .toBeVisible();

        expect(isDark()).toBe(theme === 'dark');

        const luminance = () =>
          surfaceLuminance(signals.element()) ?? Number.NaN;

        if (theme === 'dark') {
          await expect.poll(luminance).toBeLessThan(0.3);
        } else {
          await expect.poll(luminance).toBeGreaterThan(0.7);
        }
      }
    );
  }
);
