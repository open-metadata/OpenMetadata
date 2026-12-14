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
 * An external app's Recent Runs: the run's Logs button opens the shared
 * LogViewerModal, which reads that run's logs from the app's logs endpoint.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { App, AppType } from '../../../generated/entity/applications/app';
import { worker } from '../msw';
import { scaled, suiteTimeout } from '../timeouts';
import { dataRetentionApp, serveApps } from './applications';
import { serveNoSettingsSource } from './platformSettings';
import { renderSettings, resetSettingsModalAfterEach } from './settingsModal';

resetSettingsModalAfterEach();

const APP = 'ExternalLogsApplication';
const RUN_ID = '33333333-3333-3333-3333-333333333333';
const LOG_TEXT = Array.from(
  { length: 20 },
  (_, i) => `external-app-marker log line ${i + 1}`
).join('\n');

const externalApp = (): App => ({
  ...dataRetentionApp(),
  id: 'app-external-logs',
  name: APP,
  fullyQualifiedName: APP,
  displayName: 'External Logs',
  appType: AppType.External,
});

/** One finished run, and the logs endpoint, recording each `runId` asked for. */
const serveRunAndLogs = () => {
  const logRequests: (string | null)[] = [];
  const now = Date.now();
  worker.use(
    http.get(`/api/v1/apps/name/${APP}/status`, () =>
      HttpResponse.json({
        data: [
          {
            appId: 'app-external-logs',
            appName: APP,
            runType: 'Scheduled',
            status: 'success',
            timestamp: now - 60_000,
            startTime: now - 60_000,
            endTime: now,
            executionTime: 60_000,
            properties: { pipelineRunId: RUN_ID },
          },
        ],
        paging: { total: 1 },
      })
    ),
    http.get(`/api/v1/apps/name/${APP}/logs`, ({ request }) => {
      logRequests.push(new URL(request.url).searchParams.get('runId'));

      return HttpResponse.json({ application_task: LOG_TEXT, total: 20 });
    })
  );

  return logRequests;
};

describe('Applications › external app run logs', suiteTimeout(180_000), () => {
  beforeEach(() => {
    serveNoSettingsSource();
    serveApps([externalApp()]);
  });

  test('the run Logs button opens that run’s logs in the modal, and Close hides it', async () => {
    const logRequests = serveRunAndLogs();
    await renderSettings('applications');
    const card = page.getByTestId('external-logs-application-card');

    await expect.element(card, { timeout: scaled(90_000) }).toBeVisible();

    await userEvent.click(card.getByTestId('config-btn'));
    await userEvent.click(page.getByRole('tab', { name: 'Recent Runs' }));
    await userEvent.click(page.getByTestId('logs'));

    await expect.element(page.getByTestId('log-viewer-title')).toBeVisible();
    await expect
      .element(page.getByTestId('log-viewer-body'))
      .toHaveTextContent('external-app-marker log line 1');

    expect(logRequests).toContain(RUN_ID);

    await userEvent.click(page.getByTestId('log-viewer-close'));

    await expect
      .element(page.getByTestId('log-viewer-title'))
      .not.toBeInTheDocument();
  });
});
