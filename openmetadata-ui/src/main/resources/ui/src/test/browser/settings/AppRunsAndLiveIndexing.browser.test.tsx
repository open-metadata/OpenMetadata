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
import { SearchIndexRetryRecord } from '../../../rest/applicationAPI';
import { worker } from '../msw';
import { scaled, suiteTimeout } from '../timeouts';
import {
  dataInsightsApp,
  dataInsightsReportApp,
  dataRetentionApp,
  serveApps,
} from './applications';
import { serveNoSettingsSource } from './platformSettings';
import { renderSettings, resetSettingsModalAfterEach } from './settingsModal';

resetSettingsModalAfterEach();

const RUN_ID = 'pipeline-run-0001';
const SEARCH_INDEXING = 'SearchIndexingApplication';

/** Data Insights as installed: it can be interrupted while running. */
const interruptibleApp = (): App => ({
  ...dataInsightsApp(),
  supportsInterrupt: true,
});

const searchIndexingApp = (): App => ({
  ...dataRetentionApp(),
  id: 'app-search-indexing',
  name: SEARCH_INDEXING,
  fullyQualifiedName: SEARCH_INDEXING,
  displayName: 'Search Indexing',
});

/** One run in progress, as `GET /apps/name/{name}/status` lists it. */
const serveRunningRun = (app: App) => {
  const startedAt = Date.now() - 60_000;
  worker.use(
    http.get(`/api/v1/apps/name/${app.name}/status`, () =>
      HttpResponse.json({
        data: [
          {
            appId: app.id,
            appName: app.name,
            runType: 'Scheduled',
            status: 'running',
            timestamp: startedAt,
            startTime: startedAt,
            properties: { pipelineRunId: RUN_ID },
          },
        ],
        paging: { total: 1 },
      })
    )
  );
};

/** `POST /apps/stop/{name}`, recording each request's `runId`. */
const serveStop = (app: App) => {
  const stops: (string | null)[] = [];
  worker.use(
    http.post(`/api/v1/apps/stop/${app.name}`, ({ request }) => {
      stops.push(new URL(request.url).searchParams.get('runId'));

      return HttpResponse.json({});
    })
  );

  return stops;
};

/** The retry queue as `GET /apps/name/SearchIndexingApplication/live-indexing-queue` pages it. */
const serveRetryQueue = (records: SearchIndexRetryRecord[]) => {
  const requests: URLSearchParams[] = [];
  worker.use(
    http.get(
      `/api/v1/apps/name/${SEARCH_INDEXING}/live-indexing-queue`,
      ({ request }) => {
        const params = new URL(request.url).searchParams;
        requests.push(params);
        const offset = Number(params.get('offset') ?? 0);
        const limit = Number(params.get('limit') ?? 10);

        return HttpResponse.json({
          data: records.slice(offset, offset + limit),
          paging: { offset, total: records.length },
        });
      }
    )
  );

  return requests;
};

const record = (
  i: number,
  entityType: string,
  entityFqn: string,
  status: string,
  retryCount: number,
  failureReason: string
): SearchIndexRetryRecord => ({
  entityId: `e2e00000-0000-4000-8000-${String(i).padStart(12, '0')}`,
  entityFqn,
  failureReason,
  status,
  entityType,
  retryCount,
  claimedAt: null,
});

const openApp = async (card: string) => {
  await renderSettings('applications');

  await expect
    .element(page.getByTestId(card), { timeout: scaled(90_000) })
    .toBeVisible();

  await userEvent.click(page.getByTestId(card).getByTestId('config-btn'));

  await expect.element(page.getByTestId('app-detail')).toBeVisible();
};

const openTab = async (name: string) => {
  await userEvent.click(page.getByRole('tab', { name }));

  await expect
    .element(page.getByRole('tab', { name, selected: true }))
    .toBeVisible();
};

const stopModal = () => page.getByTestId('stop-modal');

describe('Profile › Applications › Recent Runs', suiteTimeout(180_000), () => {
  beforeEach(() => {
    serveNoSettingsSource();
    serveApps([interruptibleApp()]);
    serveRunningRun(interruptibleApp());
  });

  test('offers Stop on a running run of an app that supports interrupt', async () => {
    await openApp('data-insights-application-card');
    await openTab('Recent Runs');

    await expect.element(page.getByTestId('stop-button')).toBeVisible();
  });

  test('stops the run it was opened from, passing its runId', async () => {
    const stops = serveStop(interruptibleApp());
    await openApp('data-insights-application-card');
    await openTab('Recent Runs');
    await userEvent.click(page.getByTestId('stop-button'));

    await expect.element(stopModal()).toBeVisible();

    await userEvent.click(stopModal().getByRole('button', { name: 'Confirm' }));

    await expect.element(stopModal()).not.toBeInTheDocument();

    expect(stops).toEqual([RUN_ID]);
  });

  test('closes the stop modal on Cancel without stopping', async () => {
    const stops = serveStop(interruptibleApp());
    await openApp('data-insights-application-card');
    await openTab('Recent Runs');
    await userEvent.click(page.getByTestId('stop-button'));

    await expect.element(stopModal()).toBeVisible();

    await userEvent.click(stopModal().getByRole('button', { name: 'Cancel' }));

    await expect.element(stopModal()).not.toBeInTheDocument();

    expect(stops).toEqual([]);
  });
});

describe(
  'Profile › Applications › Live Indexing',
  suiteTimeout(180_000),
  () => {
    beforeEach(() => {
      serveNoSettingsSource();
      serveApps([searchIndexingApp(), dataInsightsReportApp()]);
      // Search Indexing's Configuration tab lists the indexed entity types.
      worker.use(
        http.get('/api/v1/search/entityTypes', () =>
          HttpResponse.json(['table', 'topic'])
        )
      );
    });

    test('lists the retry queue with its columns', async () => {
      const requests = serveRetryQueue([
        record(
          1,
          'table',
          'svc.db.schema.failed_table_1',
          'PENDING',
          0,
          'Connection refused: search cluster unavailable'
        ),
      ]);
      await openApp('search-indexing-application-card');
      await openTab('Live Indexing');

      const grid = page.getByRole('grid');

      for (const column of [
        'Entity Type',
        'Entity FQN',
        'Status',
        'Retry Count',
        'Failure Reason',
      ]) {
        await expect
          .element(grid.getByRole('columnheader', { name: column }))
          .toBeVisible();
      }

      await expect
        .element(grid.getByText('svc.db.schema.failed_table_1'))
        .toBeVisible();

      expect(requests.at(-1)?.get('offset')).toBe('0');
    });

    test('says every entity is indexed when the queue is empty', async () => {
      serveRetryQueue([]);
      await openApp('search-indexing-application-card');
      await openTab('Live Indexing');

      await expect
        .element(
          page.getByText(
            'No live indexing retry records found. All entities are indexed successfully.'
          )
        )
        .toBeVisible();
    });

    test('shows each record with its type, status badge and failure reason', async () => {
      serveRetryQueue([
        record(
          1,
          'table',
          'service.db.schema.pending_table',
          'PENDING',
          0,
          'Connection timeout'
        ),
        record(
          2,
          'table',
          'service.db.schema.failed_table',
          'FAILED',
          3,
          'Mapper conflict'
        ),
        record(
          3,
          'topic',
          'service.topic_retry',
          'PENDING_RETRY_1',
          1,
          'Bulk queue full'
        ),
      ]);
      await openApp('search-indexing-application-card');
      await openTab('Live Indexing');

      const grid = page.getByRole('grid');

      for (const [fqn, status, reason] of [
        ['service.db.schema.pending_table', 'PENDING', 'Connection timeout'],
        ['service.db.schema.failed_table', 'FAILED', 'Mapper conflict'],
        ['service.topic_retry', 'PENDING_RETRY_1', 'Bulk queue full'],
      ]) {
        const row = grid.getByRole('row').filter({ hasText: fqn });

        await expect
          .element(row.getByTestId('retry-status'))
          .toHaveTextContent(status);
        await expect.element(row.getByText(reason)).toBeVisible();
      }

      await expect
        .element(grid.getByText('topic', { exact: true }))
        .toBeVisible();
      expect(grid.getByTestId('retry-status').all()).toHaveLength(3);
    });

    test('has no Live Indexing tab on other applications', async () => {
      await openApp('data-insights-report-application-card');

      await expect
        .element(page.getByRole('tab', { name: 'Recent Runs' }))
        .toBeVisible();
      await expect
        .element(page.getByRole('tab', { name: 'Live Indexing' }))
        .not.toBeInTheDocument();
    });
  }
);
