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
import { Operation } from 'fast-json-patch';
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { page, userEvent } from 'vitest/browser';
import {
  DataQualityDimension,
  ProviderType,
} from '../../../generated/tests/dataQualityDimension';
import { DATA_CONSUMER, servePersona } from '../fixtures/personas';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { signInWithPassword } from '../session';
import { scaled, suiteTimeout } from '../timeouts';
import {
  card,
  chooseOption,
  fieldInput,
  fillField,
  header,
  SEARCH_SETTINGS,
  serveDimensions,
  serveLearningResources,
  serveNoSettingsSource,
} from './platformSettings';
import {
  renderSettings,
  resetSettingsModalAfterEach,
  serveSetting,
  SettingState,
} from './settingsModal';

resetSettingsModalAfterEach();

const LINEAGE = {
  upstreamDepth: 2,
  downstreamDepth: 2,
  lineageLayer: 'EntityLineage',
  pipelineViewMode: 'Node',
};

const PROFILER = {
  metricConfiguration: [
    { dataType: 'INT', metrics: ['max', 'min'], disabled: false },
  ],
  sampleDataConfig: { storeSampleData: false, readSampleData: true },
};

// What a fresh server stores before anyone customises the theme.
const THEME = {
  customLogoConfig: {
    customLogoUrlPath: '',
    customMonogramUrlPath: '',
    customFaviconUrlPath: '',
  },
  customTheme: {
    primaryColor: '',
    errorColor: '',
    successColor: '',
    warningColor: '',
    infoColor: '',
  },
};

const IMAGE_HOST = 'https://cdn.example.org';
const FAVICON_URL = `${IMAGE_HOST}/favicon.svg`;
const DARK_LOGO_URL = `${IMAGE_HOST}/logo-dark.svg`;
const SVG_IMAGE =
  '<svg xmlns="http://www.w3.org/2000/svg" width="40" height="40"><rect width="40" height="40" fill="#f79009"/></svg>';

const COMPLETENESS: DataQualityDimension = {
  id: 'dimension-completeness',
  name: 'Completeness',
  fullyQualifiedName: 'Completeness',
  displayName: 'Completeness',
  provider: ProviderType.System,
  style: { color: '#7F56D9' },
};

interface PreviewBody {
  searchSettings: {
    assetTypeConfigurations: {
      assetType: string;
      searchFields?: { field: string }[];
    }[];
  };
}

const saveButton = () => page.getByTestId('save-button');

const toast = (text: string | RegExp) =>
  expect.element(page.getByText(text).first()).toBeVisible();

const openPage = async (pageId: string, ready: string) => {
  await renderSettings('platform-settings');
  await userEvent.click(card(pageId));

  await expect
    .element(page.getByTestId(ready), { timeout: scaled(30_000) })
    .toBeVisible();
};

const edit = () => userEvent.click(header().getByTestId('edit-button'));

const LOAD_ERROR = 'Settings store is unavailable';

/** Fails GETs of `url` while `fails` is set, then lets them reach the handler below. */
const failLoads = (url: string) => {
  const load = { fails: true };
  worker.use(
    http.get(url, () =>
      load.fails
        ? HttpResponse.json({ code: 500, message: LOAD_ERROR }, { status: 500 })
        : undefined
    )
  );

  return load;
};

const reloadButton = () => page.getByRole('button', { name: 'Reload' });

const settingUrl = (configType: string) =>
  `/api/v1/system/settings/${configType}`;

const LOGIN_URL = '/api/v1/system/config/loginConfig';

interface StoredSetting {
  pageId: string;
  url: string;
  serve: () => Pick<SettingState<Record<string, unknown>>, 'puts' | 'patches'>;
  /** Test ids rendered only from a loaded setting. */
  view: string;
  form: string;
}

const STORED_SETTINGS: StoredSetting[] = [
  {
    pageId: 'email',
    url: settingUrl('emailConfiguration'),
    serve: () =>
      serveSetting('emailConfiguration', {
        serverEndpoint: 'smtp.example.com',
        serverPort: 587,
        senderMail: 'noreply@example.com',
      }),
    view: 'server-endpoint-value',
    form: 'email-config-form',
  },
  {
    pageId: 'login-configuration',
    url: LOGIN_URL,
    serve: () =>
      serveSetting(
        'loginConfiguration',
        {
          maxLoginFailAttempts: 3,
          accessBlockTime: 600,
          jwtTokenExpiryTime: 3600,
        },
        { getUrl: LOGIN_URL, wrapGet: false }
      ),
    view: 'max-login-fail-attampts',
    form: 'custom-login-config-form',
  },
  {
    pageId: 'profiler-configuration',
    url: settingUrl('profilerConfiguration'),
    serve: () => serveSetting('profilerConfiguration', PROFILER),
    view: 'metric-row-INT',
    form: 'metric-row-0',
  },
  {
    pageId: 'brand-url',
    url: settingUrl('openMetadataBaseUrlConfiguration'),
    serve: () =>
      serveSetting('openMetadataBaseUrlConfiguration', {
        openMetadataUrl: 'http://localhost:8585',
      }),
    view: 'open-metadata-url',
    form: 'brand-url-form',
  },
  {
    pageId: 'lineage',
    url: settingUrl('lineageSettings'),
    serve: () => serveSetting('lineageSettings', LINEAGE),
    view: 'upstream-depth-value',
    form: 'lineage-config-form',
  },
  {
    pageId: 'app-mode',
    url: settingUrl('appConfiguration'),
    serve: () => serveSetting('appConfiguration', { defaultAppMode: 'ai' }),
    view: 'default-app-mode-value',
    form: 'app-mode-form',
  },
  {
    pageId: 'table-schema',
    url: settingUrl('appConfiguration'),
    serve: () =>
      serveSetting('appConfiguration', { defaultColumnOrder: 'alphabetical' }),
    view: 'default-column-order-value',
    form: 'table-schema-form',
  },
  {
    pageId: 'metrics',
    url: settingUrl('appConfiguration'),
    serve: () =>
      serveSetting('appConfiguration', {
        metricSettings: { customUnits: ['kWh'] },
      }),
    view: 'metric-settings',
    form: 'metric-settings-form',
  },
  {
    pageId: 'time-format',
    url: settingUrl('appConfiguration'),
    serve: () => serveSetting('appConfiguration', { defaultTimeFormat: '24h' }),
    view: 'default-time-format-value',
    form: 'time-format-form',
  },
];

describe('Profile › Platform Settings', suiteTimeout(180_000), () => {
  beforeEach(() => {
    // The login page is listed only for providers that sign in with a password.
    signInWithPassword();
    serveNoSettingsSource();
  });

  test('glossary: propagation preference survives a reload', async () => {
    const settings = serveSetting('glossarySettings', {
      enableTagPropagation: true,
    });
    await openPage('glossary', 'glossary-settings');

    const toggle = page.getByRole('switch', {
      name: /Propagate glossary tags/,
    });

    await expect.element(toggle).toBeChecked();

    // The switch input is visually hidden; keyboard it as a user would.
    (toggle.element() as HTMLElement).focus();
    await userEvent.keyboard(' ');

    await expect
      .poll(() => settings.puts)
      .toEqual([
        {
          config_type: 'glossarySettings',
          config_value: { enableTagPropagation: false },
        },
      ]);
    await expect.element(toggle).not.toBeChecked();

    // A fresh mount reads the stored value back.
    await cleanup();
    await renderSettings('platform-settings/glossary');

    await expect.element(page.getByTestId('glossary-settings')).toBeVisible();
    await expect.element(toggle).not.toBeChecked();
  });

  test('email: edit, save and see the change in the read-only view', async () => {
    const settings = serveSetting('emailConfiguration', {
      serverEndpoint: 'smtp.example.com',
      serverPort: 587,
      senderMail: 'noreply@example.com',
      transportationStrategy: 'SMTP_TLS',
      enableSmtpServer: false,
    });
    await openPage('email', 'server-endpoint-value');

    await expect
      .element(page.getByTestId('server-endpoint-value'))
      .toHaveTextContent('smtp.example.com');

    await edit();

    await expect.element(page.getByTestId('email-config-form')).toBeVisible();
    await expect
      .element(fieldInput('server-endpoint-input'))
      .toHaveValue('smtp.example.com');

    await fillField('emailing-entity-input', 'Platform Team');
    await userEvent.click(saveButton());

    await expect.poll(() => settings.puts.length).toBe(1);

    expect(settings.puts[0].config_value).toMatchObject({
      emailingEntity: 'Platform Team',
      serverEndpoint: 'smtp.example.com',
      serverPort: 587,
    });

    await toast(/updated successfully/);

    await expect
      .element(page.getByTestId('emailing-entity-value'))
      .toHaveTextContent('Platform Team');
  });

  test('email: required fields block saving', async () => {
    const settings = serveSetting('emailConfiguration', {
      serverEndpoint: 'smtp.example.com',
      serverPort: 587,
    });
    await openPage('email', 'server-endpoint-value');
    await edit();

    await expect.element(page.getByTestId('email-config-form')).toBeVisible();

    await userEvent.click(saveButton());

    await expect
      .element(page.getByText('Sender Email is required', { exact: true }))
      .toBeVisible();
    expect(settings.puts).toHaveLength(0);
  });

  test('email: show hint reveals the field documentation', async () => {
    serveSetting('emailConfiguration', {
      serverEndpoint: 'smtp.example.com',
      serverPort: 587,
    });
    await openPage('email', 'server-endpoint-value');
    await edit();

    await expect.element(page.getByTestId('email-config-form')).toBeVisible();

    const hint = page.getByText('Endpoint of the SMTP server');

    await expect.element(hint).not.toBeInTheDocument();

    await userEvent.click(header().getByTestId('show-hint-toggle'));
    await userEvent.click(fieldInput('server-endpoint-input'));

    await expect.element(hint.first()).toBeVisible();
  });

  test('email: test email validates the address', async () => {
    serveSetting('emailConfiguration', { senderMail: 'noreply@example.com' });
    await openPage('email', 'sender-email-value');

    await userEvent.click(header().getByTestId('test-email-button'));
    const popover = page.getByTestId('test-email-popover');

    await expect.element(popover).toBeVisible();

    await userEvent.fill(
      popover.getByTestId('test-email-input').getByCSS('input'),
      'nope'
    );
    await userEvent.click(popover.getByTestId('test-email-popover-confirm'));

    await expect.element(popover.getByText('Email is invalid.')).toBeVisible();
  });

  test('health check: shows every status step and refreshes', async () => {
    let statusRequests = 0;
    worker.use(
      http.get('/api/v1/system/status', () => {
        statusRequests += 1;

        return HttpResponse.json({
          database: { passed: true, message: 'Connected' },
          searchInstance: { passed: true, message: 'Connected' },
          pipelineServiceClient: { passed: true, message: 'Connected' },
          jwks: { passed: true, message: 'Valid' },
          migrations: { passed: true, message: 'Up to date' },
        });
      })
    );
    await openPage('health-check', 'database');

    await expect.element(page.getByTestId('searchInstance')).toBeVisible();
    await expect.element(page.getByTestId('passing-count')).toBeVisible();
    expect(statusRequests).toBe(1);

    await userEvent.click(header().getByTestId('refresh-health-check'));

    await expect.poll(() => statusRequests).toBe(2);
    await expect.element(page.getByTestId('database')).toBeVisible();
  });

  test('brand URL: rejects an invalid URL and saves a valid one', async () => {
    const settings = serveSetting('openMetadataBaseUrlConfiguration', {
      openMetadataUrl: 'http://localhost:8585',
    });
    await openPage('brand-url', 'open-metadata-url');

    await expect
      .element(page.getByTestId('open-metadata-url'))
      .toHaveTextContent('http://localhost:8585');

    await edit();
    await fillField('open-metadata-url-input', 'example.org');
    await userEvent.click(saveButton());

    await expect.element(page.getByText('Invalid URL format')).toBeVisible();
    expect(settings.puts).toHaveLength(0);

    await fillField('open-metadata-url-input', 'https://om.example.org');
    await userEvent.click(saveButton());

    await expect.poll(() => settings.puts.length).toBe(1);

    expect(settings.puts[0].config_value).toEqual({
      openMetadataUrl: 'https://om.example.org',
    });
    await expect
      .element(page.getByTestId('open-metadata-url'))
      .toHaveTextContent('https://om.example.org');
  });

  test('login configuration: saves the limits', async () => {
    const settings = serveSetting(
      'loginConfiguration',
      {
        maxLoginFailAttempts: 3,
        accessBlockTime: 600,
        jwtTokenExpiryTime: 3600,
      },
      { getUrl: '/api/v1/system/config/loginConfig', wrapGet: false }
    );
    await openPage('login-configuration', 'max-login-fail-attampts');

    await expect
      .element(page.getByTestId('max-login-fail-attampts'))
      .toHaveTextContent('3');

    await edit();
    await fillField('maxLoginFailAttempts', '5');
    await userEvent.click(saveButton());

    await expect.poll(() => settings.puts.length).toBe(1);

    expect(settings.puts[0].config_value).toEqual({
      maxLoginFailAttempts: 5,
      accessBlockTime: 600,
      jwtTokenExpiryTime: 3600,
    });
    await expect
      .element(page.getByTestId('max-login-fail-attampts'))
      .toHaveTextContent('5');
  });

  test('lineage: saves depths and layer', async () => {
    // Not edited by the form, but the PUT replaces the whole value.
    const graphPerformanceConfig = {
      enableCaching: false,
      cacheTTLSeconds: 600,
    };
    const settings = serveSetting('lineageSettings', {
      ...LINEAGE,
      graphPerformanceConfig,
    });
    await openPage('lineage', 'upstream-depth-value');

    await expect
      .element(page.getByTestId('upstream-depth-value'))
      .toHaveTextContent('2');

    await edit();

    await expect.element(fieldInput('field-upstream')).toHaveValue(2);

    await fillField('field-upstream', '4');
    await chooseOption('field-lineage-layer', 'Column Level Lineage');
    await userEvent.click(saveButton());

    await expect.poll(() => settings.puts.length).toBe(1);

    expect(settings.puts[0].config_value).toEqual({
      upstreamDepth: 4,
      downstreamDepth: 2,
      lineageLayer: 'ColumnLevelLineage',
      pipelineViewMode: 'Node',
      graphPerformanceConfig,
    });
    await expect
      .element(page.getByTestId('upstream-depth-value'))
      .toHaveTextContent('4');
    await expect
      .element(page.getByTestId('lineage-layer-value'))
      .toHaveTextContent('Column Level Lineage');
  });

  test('lineage: asks before leaving unsaved edits, and only Discard drops them', async () => {
    const settings = serveSetting('lineageSettings', LINEAGE);
    await openPage('lineage', 'upstream-depth-value');
    await edit();
    await fillField('field-upstream', '4');

    // Switching sidebar item is held until the user decides.
    await userEvent.click(page.getByTestId('profile-nav-bots'));
    const prompt = page.getByTestId('unsaved-changes-popover');

    await expect.element(prompt).toBeVisible();

    await userEvent.click(prompt.getByTestId('unsaved-changes-popover-cancel'));

    await expect.element(prompt).not.toBeInTheDocument();
    await expect.element(fieldInput('field-upstream')).toHaveValue(4);

    // Esc is held the same way; Discard then closes without saving.
    await userEvent.keyboard('{Escape}');

    await expect.element(prompt).toBeVisible();

    await userEvent.click(
      prompt.getByTestId('unsaved-changes-popover-confirm')
    );

    await expect
      .element(page.getByTestId('ai-profile-page'))
      .not.toBeInTheDocument();
    expect(settings.puts).toHaveLength(0);
  });

  test('browser Back walks the opened views and never reopens a saved form', async () => {
    serveSetting('lineageSettings', LINEAGE);
    await openPage('lineage', 'upstream-depth-value');

    history.back();

    await expect
      .element(page.getByTestId('platform-settings-landing'))
      .toBeVisible();

    history.forward();

    await expect
      .element(page.getByTestId('upstream-depth-value'))
      .toHaveTextContent('2');

    await edit();
    await fillField('field-upstream', '3');
    await userEvent.click(saveButton());

    await expect
      .element(page.getByTestId('upstream-depth-value'))
      .toHaveTextContent('3');

    // Save replaced the editor's entry, so Back stays on the page view.
    history.back();

    await expect
      .element(page.getByTestId('upstream-depth-value'))
      .toHaveTextContent('3');
    await expect
      .element(page.getByTestId('field-upstream'))
      .not.toBeInTheDocument();

    history.back();

    await expect
      .element(page.getByTestId('platform-settings-landing'))
      .toBeVisible();
  });

  test('default app mode: saves the selected mode', async () => {
    const settings = serveSetting('appConfiguration', { defaultAppMode: null });
    await openPage('app-mode', 'default-app-mode-value');

    await expect
      .element(page.getByTestId('default-app-mode-value'))
      .toHaveTextContent('No default');

    await edit();

    await expect.element(saveButton()).toBeDisabled();

    await userEvent.click(page.getByTestId('app-mode-option-classic'));
    await userEvent.click(saveButton());

    await expect
      .poll(() => settings.patches)
      .toEqual([[{ op: 'add', path: '/defaultAppMode', value: 'classic' }]]);
    await expect
      .element(page.getByTestId('default-app-mode-value'))
      .toHaveTextContent('Classic');
  });

  test('a non-admin cannot open the Metrics editor from a direct Platform Settings link', async () => {
    servePersona(DATA_CONSUMER);
    await renderSettings('platform-settings/metrics/edit', DATA_CONSUMER.user);
    await networkIdle();

    await expect.element(page.getByTestId('profile-nav-profile')).toBeVisible();
    await expect
      .element(page.getByTestId('profile-nav-platform-settings'))
      .not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('metric-settings-form'))
      .not.toBeInTheDocument();
  });

  test('a non-admin opening the classic Metrics settings URL is denied', async () => {
    servePersona(DATA_CONSUMER);
    await renderApp('/settings/preferences/metrics', DATA_CONSUMER.user);

    await expect
      .element(page.getByTestId('permission-error-placeholder'), {
        timeout: scaled(60_000),
      })
      .toBeVisible();
    await expect
      .element(page.getByTestId('metric-settings-form'))
      .not.toBeInTheDocument();
  });

  test('the classic Metrics settings page names itself and links back to Preferences', async () => {
    serveSetting('appConfiguration', {});
    await renderApp('/settings/preferences/metrics');

    await expect
      .element(page.getByTestId('metric-settings-form'), {
        timeout: scaled(60_000),
      })
      .toBeVisible();
    await expect
      .element(page.getByRole('heading', { name: 'Metrics', exact: true }))
      .toBeVisible();
    await expect
      .element(
        page
          .getByTestId('breadcrumb')
          .getByRole('link', { name: 'Preferences', exact: true })
      )
      .toBeVisible();
  });

  test('saves reusable metric units without overwriting other preferences', async () => {
    const settings = serveSetting('appConfiguration', {
      defaultTimeFormat: '24h',
    });
    await openPage('metrics', 'metric-settings');
    await edit();
    const units = page.getByRole('textbox', {
      name: 'Custom units (one per line)',
    });
    await userEvent.fill(units, ' EUR ');

    await expect.element(saveButton()).toBeDisabled();

    await userEvent.fill(units, ' kWh ');
    await chooseOption('defaultUnit', 'kWh');
    await chooseOption('defaultType', 'Sum');
    await chooseOption('defaultGranularity', 'Month');
    await userEvent.click(saveButton());

    await expect
      .poll(() => settings.patches)
      .toEqual([
        [
          {
            op: 'add',
            path: '/metricSettings',
            value: {
              customUnits: ['kWh'],
              defaultUnit: 'kWh',
              defaultType: 'SUM',
              defaultGranularity: 'MONTH',
            },
          },
        ],
      ]);
    await expect
      .element(page.getByTestId('metric-settings'))
      .toHaveTextContent('kWh');
  });

  test('removing the default unit clears only that default and preserves the other preferences', async () => {
    const settings = serveSetting('appConfiguration', {
      defaultTimeFormat: '24h',
      metricSettings: {
        customUnits: ['kWh', 'kg'],
        defaultUnit: 'kWh',
        defaultType: 'SUM',
        defaultGranularity: 'MONTH',
      },
    });
    await renderSettings('platform-settings/metrics/edit');
    const units = page.getByRole('textbox', {
      name: 'Custom units (one per line)',
    });

    await expect.element(units).toHaveValue('kWh\nkg');
    await expect
      .element(page.getByTestId('defaultUnit').getByRole('button'))
      .toHaveTextContent('kWh');

    await userEvent.fill(units, 'kg\n KG ');

    await expect.element(saveButton()).toBeDisabled();

    await userEvent.fill(units, 'kg');

    await expect
      .element(page.getByTestId('defaultUnit').getByRole('button'))
      .toHaveTextContent('None');

    await userEvent.click(saveButton());

    await expect.element(page.getByTestId('metric-settings')).toBeVisible();
    expect(settings.value).toEqual({
      defaultTimeFormat: '24h',
      metricSettings: {
        customUnits: ['kg'],
        defaultType: 'SUM',
        defaultGranularity: 'MONTH',
      },
    });
  });

  test('default time format: saves the selected format', async () => {
    const settings = serveSetting('appConfiguration', {
      defaultTimeFormat: '12h',
    });
    await openPage('time-format', 'default-time-format-value');

    await expect
      .element(page.getByTestId('default-time-format-value'))
      .toHaveTextContent('12-hour format');

    await edit();

    await expect.element(saveButton()).toBeDisabled();

    await userEvent.click(page.getByTestId('time-format-option-24h'));
    await userEvent.click(saveButton());

    await expect
      .poll(() => settings.patches)
      .toEqual([[{ op: 'add', path: '/defaultTimeFormat', value: '24h' }]]);
    await expect
      .element(page.getByTestId('default-time-format-value'))
      .toHaveTextContent('24-hour format');
  });

  test('landing lists every legacy Preferences page and each one opens', async () => {
    serveSetting('customUiThemePreference', THEME);
    serveSetting('emailConfiguration', { senderMail: 'noreply@example.com' });
    serveSetting(
      'loginConfiguration',
      {
        maxLoginFailAttempts: 3,
        accessBlockTime: 600,
        jwtTokenExpiryTime: 3600,
      },
      { getUrl: '/api/v1/system/config/loginConfig', wrapGet: false }
    );
    worker.use(
      http.get('/api/v1/system/status', () =>
        HttpResponse.json({ database: { passed: true, message: 'Connected' } })
      )
    );
    serveSetting('profilerConfiguration', PROFILER);
    serveDimensions([]);
    serveSetting('lineageSettings', LINEAGE);
    serveSetting('openMetadataBaseUrlConfiguration', {
      openMetadataUrl: 'http://localhost:8585',
    });
    serveLearningResources();
    serveSetting('searchSettings', SEARCH_SETTINGS);
    serveSetting('appConfiguration', {});
    serveSetting('glossarySettings', { enableTagPropagation: true });

    await renderSettings('platform-settings');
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
      ['metrics', 'metric-settings'],
      ['time-format', 'time-format-settings'],
      ['glossary', 'glossary-settings'],
    ];

    for (const [cardId, contentTestId] of pages) {
      await userEvent.click(card(cardId));

      await expect.element(page.getByTestId(contentTestId)).toBeVisible();

      await userEvent.click(
        header()
          .getByLabelText('Breadcrumb')
          .getByText('Platform Settings', { exact: true })
      );

      await expect
        .element(page.getByTestId('platform-settings-landing'))
        .toBeVisible();
    }
  });

  test('theme: saves colours and logo, and Reset clears them', async () => {
    const settings = serveSetting('customUiThemePreference', THEME);
    // The form loads each edited logo URL as an image before it lets you save.
    worker.use(
      http.get(`${IMAGE_HOST}/*`, () =>
        HttpResponse.text(SVG_IMAGE, {
          headers: {
            'Content-Type': 'image/svg+xml',
            'Access-Control-Allow-Origin': '*',
          },
        })
      )
    );
    await openPage('theme', 'theme-settings');
    await edit();
    await userEvent.fill(page.getByTestId('infoColor-color-input'), '#123456');

    // An invalid URL is flagged as it is typed and blocks Save.
    await fillField('customFaviconUrlPath', 'favicon.ico');

    await expect
      .element(page.getByTestId('customFaviconUrlPath-error'))
      .toHaveTextContent('Enter a full URL starting with https://');
    await expect.element(saveButton()).toBeDisabled();

    await fillField('customFaviconUrlPath', FAVICON_URL);
    await userEvent.click(page.getByTestId('customLogoDarkUrlPath-add'));
    await fillField('customLogoDarkUrlPath', DARK_LOGO_URL);

    await expect
      .element(page.getByTestId('customLogoDarkUrlPath-preview'))
      .toHaveAttribute('src', DARK_LOGO_URL);
    // Save waits until every edited URL has loaded as an image.
    await expect.element(saveButton()).toBeEnabled();

    await userEvent.click(saveButton());

    await expect.poll(() => settings.puts.length).toBe(1);

    expect(settings.puts[0].config_value).toMatchObject({
      customLogoConfig: {
        customFaviconUrlPath: FAVICON_URL,
        customLogoDarkUrlPath: DARK_LOGO_URL,
      },
      customTheme: { infoColor: '#123456' },
    });
    await expect
      .element(page.getByTestId('infoColor-value'))
      .toHaveTextContent('#123456');
    await expect
      .element(page.getByTestId('customLogoDarkUrlPath-preview'))
      .toHaveAttribute('src', DARK_LOGO_URL);

    await userEvent.click(header().getByTestId('reset-button'));

    await expect.poll(() => settings.puts.length).toBe(2);

    expect(settings.puts[1].config_value).toMatchObject({
      customTheme: { infoColor: '', primaryColor: '' },
      customLogoConfig: { customFaviconUrlPath: '', customLogoDarkUrlPath: '' },
    });
  });

  test('profiler configuration: edits metric rows and sample data', async () => {
    const settings = serveSetting('profilerConfiguration', {
      metricConfiguration: [
        { dataType: 'INT', metrics: ['max', 'min'], disabled: false },
        { dataType: 'ARRAY', disabled: true },
      ],
      sampleDataConfig: { storeSampleData: false, readSampleData: true },
    });
    await openPage('profiler-configuration', 'metric-row-INT');

    await expect
      .element(page.getByTestId('metric-row-INT'))
      .toHaveTextContent('Max');
    await expect
      .element(page.getByTestId('metric-row-ARRAY'))
      .toHaveTextContent('Disabled');

    await edit();
    await userEvent.click(page.getByTestId('remove-filter-1'));
    await userEvent.click(page.getByTestId('add-fields'));
    await userEvent.click(
      page
        .getByTestId('metric-row-1')
        .getByTestId('data-type-select')
        .getByRole('button')
    );
    await userEvent.click(
      page.getByRole('option', { name: 'STRING', exact: true })
    );
    await userEvent.click(page.getByTestId('store-sample-data-switch'));
    await userEvent.click(saveButton());

    await expect.poll(() => settings.puts.length).toBe(1);

    expect(settings.puts[0].config_value).toEqual({
      metricConfiguration: [
        { dataType: 'INT', metrics: ['max', 'min'], disabled: false },
        { dataType: 'STRING', disabled: false },
      ],
      sampleDataConfig: { storeSampleData: true, readSampleData: true },
    });
    await expect.element(page.getByTestId('metric-row-STRING')).toBeVisible();
    await expect
      .element(page.getByTestId('store-sample-data-value'))
      .toHaveTextContent('Enabled');
  });

  test('profiler configuration: "All" metrics excludes every other metric', async () => {
    const settings = serveSetting('profilerConfiguration', {
      metricConfiguration: [
        { dataType: 'INT', metrics: ['max', 'min'], disabled: false },
      ],
      sampleDataConfig: { storeSampleData: false, readSampleData: true },
    });
    await openPage('profiler-configuration', 'metric-row-INT');
    await edit();

    const metricSelect = page
      .getByTestId('metric-row-0')
      .getByTestId('metric-type-select');
    const chips = metricSelect.getByTestId('autocomplete-selected-item');
    const metricInput = metricSelect.getByRole('combobox');
    const pickMetric = async (name: string) => {
      await userEvent.fill(metricInput, name);
      await userEvent.click(page.getByRole('option', { name, exact: true }));
    };

    await expect.poll(() => chips.elements().length).toBe(2);

    await pickMetric('All');

    await expect.poll(() => chips.elements().length).toBe(1);
    await expect.element(chips.first()).toHaveTextContent('All');

    await pickMetric('Max');

    await expect.element(chips.first()).toHaveTextContent('Max');
    expect(chips.elements()).toHaveLength(1);

    await userEvent.keyboard('{Escape}');
    await userEvent.click(saveButton());

    await expect.poll(() => settings.puts.length).toBe(1);

    expect(settings.puts[0].config_value).toMatchObject({
      metricConfiguration: [
        { dataType: 'INT', metrics: ['max'], disabled: false },
      ],
    });
  });

  test('data quality: adds, edits and deletes a custom dimension', async () => {
    const name = 'pw_dimension';
    const store = serveDimensions([COMPLETENESS]);
    await openPage('data-quality', 'dimensions-table');

    await userEvent.click(header().getByTestId('add-dimension'));
    await fillField('dimension-name', name);
    await fillField('dimension-display-name', 'PW Dimension');
    await userEvent.click(page.getByTestId('dimension-color-2'));
    await userEvent.click(saveButton());

    const row = page.getByTestId(`dimension-${name}`);

    await expect.element(row).toHaveTextContent('PW Dimension');
    await expect.element(row).toHaveTextContent('Custom');
    expect(store.dimensions[1]).toMatchObject({
      name,
      displayName: 'PW Dimension',
    });
    // The third swatch (green) of the palette.
    expect(store.dimensions[1].style?.color).toBe('#067647');

    await userEvent.click(page.getByTestId(`edit-${name}`));

    await expect.element(fieldInput('dimension-name')).toBeDisabled();

    await fillField('dimension-display-name', 'PW Renamed');
    await userEvent.click(saveButton());

    await expect.element(row).toHaveTextContent('PW Renamed');
    expect(store.patches).toEqual([
      [{ op: 'replace', path: '/displayName', value: 'PW Renamed' }],
    ]);

    await userEvent.click(page.getByTestId(`delete-${name}`));

    await expect
      .element(page.getByTestId('delete-dimension-popover'))
      .toBeVisible();

    await userEvent.click(page.getByTestId('delete-dimension-popover-confirm'));

    await expect.element(row).not.toBeInTheDocument();
    await expect
      .element(page.getByTestId(`dimension-${COMPLETENESS.name}`))
      .toBeVisible();
    expect(store.dimensions.map(({ name }) => name)).toEqual([
      COMPLETENESS.name,
    ]);
  });

  test('data asset rules: toggling a rule patches only that rule', async () => {
    const rule = {
      name: 'Single Domain',
      description: 'One domain per asset.',
      enabled: false,
      rule: '{"==":[1,1]}',
    };
    const settings = serveSetting('entityRulesSettings', {
      entitySemantics: [rule],
    });
    const rulePatches: { url: string; ops: Operation[] }[] = [];
    worker.use(
      http.patch(
        '/api/v1/system/settings/entityRulesSettings/rules/:name',
        async ({ request }) => {
          rulePatches.push({
            url: request.url,
            ops: (await request.json()) as Operation[],
          });

          return HttpResponse.json({
            config_type: 'entityRulesSettings',
            config_value: { entitySemantics: [{ ...rule, enabled: true }] },
          });
        }
      )
    );
    await openPage('data-asset-rules', 'data-asset-rule-Single Domain');

    await expect
      .element(page.getByTestId('data-asset-rule-Single Domain'))
      .toHaveTextContent('One domain per asset.');

    await userEvent.click(page.getByTestId('toggle-Single Domain'));

    await expect
      .poll(() => rulePatches)
      .toEqual([
        {
          url: expect.stringContaining(
            '/api/v1/system/settings/entityRulesSettings/rules/Single%20Domain'
          ),
          ops: [{ op: 'replace', path: '/enabled', value: true }],
        },
      ]);
    expect(settings.puts).toHaveLength(0);
  });

  test('data asset rules: empty state offers no Add, as adding is unsupported', async () => {
    serveSetting('entityRulesSettings', { entitySemantics: [] });
    await openPage('data-asset-rules', 'data-asset-rules-empty');

    const emptyState = page.getByTestId('data-asset-rules-empty');

    await expect.element(emptyState).toBeVisible();
    expect(emptyState.getByRole('button').elements()).toHaveLength(0);
  });

  test('learning resources: adds, edits and deletes a resource', async () => {
    const name = 'pw-resource';
    const store = serveLearningResources();
    await openPage('learning-resources', 'learning-resources-table');

    await userEvent.click(header().getByTestId('create-resource'));
    await fillField('name-input', name);
    await userEvent.fill(
      page.getByTestId('description-input').getByCSS('textarea'),
      'Created by a browser test.'
    );
    await chooseOption('resource-type-select', 'Video');
    for (const [testId, option] of [
      ['categories-select', 'Discovery'],
      ['contexts-select', 'Glossary'],
    ]) {
      // Multi-selects: a combobox whose listbox stays open after a pick.
      await userEvent.click(page.getByTestId(testId).getByRole('combobox'));
      await userEvent.click(
        page.getByRole('option', { name: option, exact: true })
      );
      await userEvent.keyboard('{Escape}');

      await expect.element(page.getByTestId(testId)).toHaveTextContent(option);
    }
    await fillField(
      'source-url-input',
      'https://www.youtube.com/watch?v=pw-test'
    );
    await userEvent.click(saveButton());

    await expect.poll(() => store.creates.length).toBe(1);

    expect(store.creates[0]).toMatchObject({
      name,
      description: 'Created by a browser test.',
      resourceType: 'Video',
      categories: ['Discovery'],
      contexts: [{ pageId: 'glossary' }],
      source: { url: 'https://www.youtube.com/watch?v=pw-test' },
    });

    await userEvent.fill(
      page.getByTestId('search-resources').getByCSS('input'),
      name
    );
    const row = page.getByTestId(name);

    await expect.element(row).toBeVisible();
    await expect.poll(() => store.searches.at(-1)).toBe(name);

    await networkIdle();

    await userEvent.click(page.getByTestId(`edit-${name}`));

    await expect.element(fieldInput('name-input')).toBeDisabled();

    await userEvent.fill(
      page.getByTestId('description-input').getByCSS('textarea'),
      'Edited by a browser test.'
    );
    const listLoadsBeforeSave = store.searches.length;
    await userEvent.click(saveButton());

    await expect.poll(() => store.updates.length).toBe(1);

    expect(store.updates[0]).toMatchObject({
      name,
      description: 'Edited by a browser test.',
    });

    await userEvent.fill(
      page.getByTestId('search-resources').getByCSS('input'),
      name
    );

    // The list reloads on return from the form (and after the search
    // debounce); act on the row once the filtered list has settled.
    await expect
      .poll(() => store.searches.slice(listLoadsBeforeSave).at(-1))
      .toBe(name);

    await networkIdle();
    await userEvent.click(page.getByTestId(`delete-${name}`));
    await userEvent.click(
      page.getByTestId('delete-learning-resource-popover-confirm')
    );

    await expect.element(row).not.toBeInTheDocument();
    expect(store.deletes).toEqual(['resource-1']);
  });

  test('search: global settings save the full config on each change', async () => {
    const settings = serveSetting('searchSettings', SEARCH_SETTINGS);
    await openPage('search', 'search-settings');

    await expect
      .element(page.getByTestId('enable-roles-polices-in-search-switch'))
      .not.toBeInTheDocument();

    await userEvent.click(
      page.getByTestId('global-setting-edit-maxResultHits')
    );
    const input = page.getByTestId('global-setting-input-maxResultHits');
    await userEvent.fill(input, '50');

    await expect
      .element(page.getByTestId('global-setting-save-maxResultHits'))
      .toBeDisabled();

    await userEvent.fill(input, '500');
    await userEvent.click(
      page.getByTestId('global-setting-save-maxResultHits')
    );

    await expect.poll(() => settings.puts.length).toBe(1);

    const saved = settings.puts[0].config_value;

    expect(saved.globalSettings).toEqual(
      expect.objectContaining({ maxResultHits: 500 })
    );
    // The whole document is saved, not just the changed limit.
    expect(saved.assetTypeConfigurations).toEqual(
      SEARCH_SETTINGS.assetTypeConfigurations
    );
    await expect
      .element(page.getByTestId('global-setting-value-maxResultHits'))
      .toHaveTextContent('500');
  });

  test('search: reset restores the defaults only after confirmation', async () => {
    serveSetting('searchSettings', SEARCH_SETTINGS);
    let resets = 0;
    worker.use(
      http.put('/api/v1/system/settings/reset/searchSettings', () => {
        resets += 1;

        return HttpResponse.json({
          config_type: 'searchSettings',
          config_value: SEARCH_SETTINGS,
        });
      })
    );
    await openPage('search', 'search-settings');

    await userEvent.click(header().getByTestId('reset-search-settings-btn'));
    await userEvent.click(
      page.getByTestId('reset-search-settings-popover-cancel')
    );

    await expect
      .element(page.getByTestId('reset-search-settings-popover'))
      .not.toBeInTheDocument();
    expect(resets).toBe(0);

    await userEvent.click(header().getByTestId('reset-search-settings-btn'));
    await userEvent.click(
      page.getByTestId('reset-search-settings-popover-confirm')
    );

    await expect.poll(() => resets).toBe(1);

    await toast(/updated successfully/);
  });

  test('search: an entity page previews the draft and saves it', async () => {
    const settings = serveSetting('searchSettings', SEARCH_SETTINGS);
    const previews: PreviewBody[] = [];
    worker.use(
      http.post('/api/v1/search/preview', async ({ request }) => {
        previews.push((await request.json()) as PreviewBody);

        return HttpResponse.json({
          hits: { total: { value: 0 }, hits: [] },
          aggregations: {},
        });
      }),
      http.get('/api/v1/metadata/types/name/table/customProperties', () =>
        HttpResponse.json([])
      )
    );
    await openPage('search', 'search-settings');
    await userEvent.click(page.getByTestId('search-entity-card-tables'));

    await expect
      .element(page.getByTestId('entity-search-settings'))
      .toBeVisible();
    await expect.element(header()).toHaveTextContent('Table');
    await expect.element(page.getByTestId('ranking-settings')).toBeVisible();
    await expect.element(page.getByTestId('search-preview')).toBeVisible();
    await expect.element(header().getByTestId('save-btn')).toBeDisabled();

    const fieldName = 'displayName.keyword';
    const field = page.getByTestId(`field-configuration-panel-${fieldName}`);
    const tableFields = (body: PreviewBody) =>
      body.searchSettings.assetTypeConfigurations
        .find(({ assetType }) => assetType === 'table')
        ?.searchFields?.map(({ field }) => field);

    await expect.poll(() => previews.length).toBeGreaterThan(0);

    expect(tableFields(previews[previews.length - 1])).toContain(fieldName);

    // Removing a field re-runs the preview with the unsaved draft.
    await userEvent.click(field.getByTestId('delete-search-field'));

    await expect.element(field).not.toBeInTheDocument();
    await expect
      .poll(() => tableFields(previews[previews.length - 1]))
      .not.toContain(fieldName);

    await userEvent.click(header().getByTestId('save-btn'));

    await expect.poll(() => settings.puts.length).toBe(1);

    const table = settings.puts[0].config_value.assetTypeConfigurations.find(
      ({ assetType }) => assetType === 'table'
    );

    expect(table?.searchFields.map(({ field }) => field)).toEqual([
      'name.keyword',
      'name',
      'description',
    ]);
    await expect.element(header().getByTestId('save-btn')).toBeDisabled();

    await userEvent.click(
      header().getByLabelText('Breadcrumb').getByText('Search', { exact: true })
    );

    await expect.element(page.getByTestId('search-settings')).toBeVisible();
  });

  // https://github.com/open-metadata/OpenMetadata/issues/40533: a form shown
  // with its defaults after a failed load replaced the stored setting on Save.
  test.each(STORED_SETTINGS)(
    '$pageId: a form that fails to load shows an error with Reload and no Save',
    async ({ pageId, url, serve, form }) => {
      const settings = serve();
      const load = failLoads(url);
      await renderSettings(`platform-settings/${pageId}/edit`);

      await expect.element(reloadButton()).toBeVisible();

      await toast(LOAD_ERROR);

      await expect.element(page.getByTestId(form)).not.toBeInTheDocument();
      await expect.element(saveButton()).not.toBeInTheDocument();

      load.fails = false;
      await userEvent.click(reloadButton());

      await expect.element(page.getByTestId(form)).toBeVisible();
      await expect.element(saveButton()).toBeVisible();
      expect(settings.puts).toEqual([]);
      expect(settings.patches).toEqual([]);
    }
  );

  test.each(STORED_SETTINGS)(
    '$pageId: a view that fails to load shows an error with Reload and no Edit',
    async ({ pageId, url, serve, view }) => {
      serve();
      const load = failLoads(url);
      await renderSettings(`platform-settings/${pageId}`);

      await expect.element(reloadButton()).toBeVisible();

      // Some views also hold Edit back until the settings source has loaded.
      await networkIdle();

      await expect.element(page.getByTestId(view)).not.toBeInTheDocument();
      await expect
        .element(header().getByTestId('edit-button'))
        .not.toBeInTheDocument();

      load.fails = false;
      await userEvent.click(reloadButton());

      await expect.element(page.getByTestId(view)).toBeVisible();
      await expect.element(header().getByTestId('edit-button')).toBeVisible();
    }
  );

  test('email: nothing stored still offers Add, unlike a failed load', async () => {
    worker.use(
      http.get(
        settingUrl('emailConfiguration'),
        () => new HttpResponse(null, { status: 204 })
      )
    );
    await openPage('email', 'email-config-empty');
    await edit();

    await expect.element(page.getByTestId('email-config-form')).toBeVisible();
    await expect.element(saveButton()).toBeVisible();
  });

  test('health check: a failed refresh shows an error, not the last status', async () => {
    worker.use(
      http.get('/api/v1/system/status', () =>
        HttpResponse.json({ database: { passed: true, message: 'Connected' } })
      )
    );
    await openPage('health-check', 'database');

    const load = failLoads('/api/v1/system/status');
    await userEvent.click(header().getByTestId('refresh-health-check'));

    await expect.element(reloadButton()).toBeVisible();
    await expect
      .element(page.getByTestId('passing-count'))
      .not.toBeInTheDocument();

    load.fails = false;
    await userEvent.click(reloadButton());

    await expect.element(page.getByTestId('database')).toBeVisible();
  });

  test('data quality: a dimension can be added while the list fails to load', async () => {
    serveDimensions([COMPLETENESS]);
    failLoads('/api/v1/dataQuality/dimensions');
    await renderSettings('platform-settings/data-quality/edit');

    await toast(LOAD_ERROR);

    await expect.element(page.getByTestId('dimension-form')).toBeVisible();
    await expect.element(saveButton()).toBeVisible();
    await expect.element(reloadButton()).not.toBeInTheDocument();
  });

  test.each([
    ['list', 'data-quality', `dimension-${COMPLETENESS.name}`],
    ['edit form', `data-quality/edit/${COMPLETENESS.name}`, 'dimension-form'],
  ])(
    'data quality: a failed load of the %s shows an error with Reload',
    async (_, path, content) => {
      serveDimensions([COMPLETENESS]);
      const load = failLoads('/api/v1/dataQuality/dimensions');
      await renderSettings(`platform-settings/${path}`);

      await expect.element(reloadButton()).toBeVisible();
      await expect.element(page.getByTestId(content)).not.toBeInTheDocument();
      await expect.element(saveButton()).not.toBeInTheDocument();

      load.fails = false;
      await userEvent.click(reloadButton());

      await expect.element(page.getByTestId(content)).toBeVisible();
    }
  );
});
