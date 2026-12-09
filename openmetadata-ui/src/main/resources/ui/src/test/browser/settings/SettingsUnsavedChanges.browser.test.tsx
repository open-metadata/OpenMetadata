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
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { App } from '../../../generated/entity/applications/app';
import { EMPTY_LIST, worker } from '../msw';
import { scaled, suiteTimeout } from '../timeouts';
import { dataRetentionApp, serveApps } from './applications';
import { serveNoSettingsSource } from './platformSettings';
import { renderSettings, resetSettingsModalAfterEach } from './settingsModal';

resetSettingsModalAfterEach();

const prompt = () => page.getByTestId('unsaved-changes-popover');

// The server's seeded Data Insights app.
const DATA_INSIGHTS = {
  ...dataRetentionApp(),
  id: 'app-data-insights',
  name: 'DataInsightsApplication',
  fullyQualifiedName: 'DataInsightsApplication',
  displayName: 'Data Insights',
  appConfiguration: {
    batchSize: 100,
    recreateDataAssetsIndex: false,
    backfillConfiguration: { enabled: false },
    moduleConfiguration: {
      dataAssets: { enabled: true, entities: ['all'], retention: 90 },
      appAnalytics: { enabled: true },
      costAnalysis: { enabled: true },
    },
  },
  appSchedule: { scheduleTimeline: 'Custom', cronExpression: '0 3 * * *' },
} as App;

const ALERT_NAME = 'unsaved-changes-alert';
// A notification alert to Admins as the server returns it once created.
const ALERT = {
  id: 'alert-unsaved',
  name: ALERT_NAME,
  fullyQualifiedName: ALERT_NAME,
  alertType: 'Notification',
  enabled: true,
  batchSize: 100,
  provider: 'user',
  trigger: { triggerType: 'RealTime' },
  filteringRules: { resources: ['all'], rules: [] },
  input: { filters: [], actions: [] },
  destinations: [
    {
      id: 'destination-admins',
      category: 'Admins',
      type: 'Email',
      config: {},
      enabled: true,
      timeout: 10,
      readTimeout: 12,
    },
  ],
  owners: [],
  version: 0.1,
};

// Forms whose unsaved state is computed from a baseline (schema defaults, the
// loaded alert, the intake rows) must read clean until the user edits them.
const leavesWithoutAsking = async (landmark: string) => {
  await userEvent.click(page.getByTestId('profile-nav-preferences'));

  await expect
    .element(page.getByTestId('profile-content-header'))
    .toHaveTextContent(/Preferences/);
  await expect.element(page.getByTestId(landmark)).not.toBeInTheDocument();
  await expect.element(prompt()).not.toBeInTheDocument();
};

const serveNoIntakeForm = () =>
  worker.use(
    http.get('/api/v1/metadata/types/name/domain/customProperties', () =>
      HttpResponse.json([])
    ),
    http.get('/api/v1/governance/intakeForms', () =>
      HttpResponse.json(EMPTY_LIST)
    )
  );

describe(
  'Settings forms: unsaved-changes baselines',
  suiteTimeout(150_000),
  () => {
    beforeEach(() => {
      serveNoSettingsSource();
    });

    test('an untouched Applications config form leaves without asking', async () => {
      serveApps([DATA_INSIGHTS]);
      await renderSettings('applications/DataInsightsApplication');
      await userEvent.click(page.getByRole('tab', { name: /Configuration/ }), {
        timeout: scaled(30_000),
      });

      await expect.element(page.getByTestId('app-config-footer')).toBeVisible();

      await leavesWithoutAsking('app-config-footer');
    });

    test('an untouched alert edit form leaves without asking', async () => {
      worker.use(
        http.get('/api/v1/events/subscriptions/name/:name', () =>
          HttpResponse.json(ALERT)
        ),
        // What the selected sources allow: the all-sources choice, no conditions.
        http.post(
          '/api/v1/events/subscriptions/capabilities',
          async ({ request }) => {
            const { sources } = (await request.json()) as { sources: string[] };

            return HttpResponse.json({
              alertType: 'Notification',
              sources: [
                {
                  name: 'all',
                  kind: 'all',
                  canJoin: true,
                  selected: sources.includes('all'),
                },
              ],
              filters: [],
              triggers: [],
              recipientCategories: ['Admins', 'Owners', 'Followers', 'Users'],
            });
          }
        )
      );
      await renderSettings(`notification/alerts/edit/${ALERT_NAME}`);

      await expect
        .element(page.getByTestId('save-btn'), { timeout: scaled(30_000) })
        .toBeVisible();

      await leavesWithoutAsking('save-btn');
    });

    test('an intake form edit asks before leaving', async () => {
      serveNoIntakeForm();
      await renderSettings('governance/intake-forms/add/domain');
      await userEvent.click(page.getByTestId('require-displayName'), {
        timeout: scaled(30_000),
      });
      await userEvent.click(page.getByTestId('intake-form-cancel'));

      await expect.element(prompt()).toBeVisible();
      await expect
        .element(page.getByTestId('intake-form-cancel'))
        .toBeInTheDocument();
    });

    test('an intake form edit that is undone leaves without asking', async () => {
      serveNoIntakeForm();
      await renderSettings('governance/intake-forms/add/domain');
      // A field row toggled and toggled back compares equal to how it started.
      const required = page.getByTestId('require-displayName');
      await userEvent.click(required, { timeout: scaled(30_000) });
      await userEvent.click(required);
      await userEvent.click(page.getByTestId('intake-form-cancel'));

      await expect
        .element(page.getByTestId('intake-forms-empty'))
        .toBeVisible();
      await expect
        .element(page.getByTestId('intake-form-cancel'))
        .not.toBeInTheDocument();
      await expect.element(prompt()).not.toBeInTheDocument();
    });
  }
);
