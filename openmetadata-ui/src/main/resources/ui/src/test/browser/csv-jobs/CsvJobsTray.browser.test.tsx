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
import { page, userEvent } from 'vitest/browser';
import { CSV_JOBS_REFRESH_EVENT } from '../../../components/common/EntityImport/CsvJobsTray/CsvJobsTray.constants';
import { CsvJobsTrayContainer } from '../../../components/common/EntityImport/CsvJobsTray/CsvJobsTrayContainer.component';
import { CsvAsyncJob } from '../../../rest/csvAPI';
import { recordDownloads } from '../data-contracts/dataContract';
import { worker } from '../msw';
import { renderWithApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const RUNNING_EXPORT: CsvAsyncJob = {
  jobId: 'tray-export-running',
  operation: 'EXPORT',
  entityType: 'metric',
  createdBy: 'admin',
  status: 'RUNNING',
  progress: 5,
  total: 18,
};

const COMPLETED_EXPORT: CsvAsyncJob = {
  ...RUNNING_EXPORT,
  status: 'COMPLETED',
  progress: 18,
};

const RUNNING_IMPORT: CsvAsyncJob = {
  jobId: 'tray-import-running',
  operation: 'IMPORT',
  entityType: 'metric',
  createdBy: 'admin',
  status: 'RUNNING',
  progress: 3,
  total: 10,
};

/**
 * `GET /csvAsyncJobs` answers with whatever `jobs` holds at the time, or with
 * `later.jobs` from list request number `later.from` on; `/cancel` and
 * `/result` record their calls.
 */
const serveJobs = (
  initial: CsvAsyncJob[],
  later?: { from: number; jobs: CsvAsyncJob[] }
) => {
  const server = {
    jobs: initial,
    listRequests: 0,
    cancels: [] as string[],
    results: [] as string[],
  };
  worker.use(
    http.get('/api/v1/csvAsyncJobs', () => {
      server.listRequests += 1;
      const useLater = later && server.listRequests >= later.from;

      return HttpResponse.json(useLater ? later.jobs : server.jobs);
    }),
    http.put('/api/v1/csvAsyncJobs/:jobId/cancel', ({ params }) => {
      const jobId = String(params.jobId);
      server.cancels.push(jobId);
      const job = server.jobs.find((item) => item.jobId === jobId);

      return HttpResponse.json({ ...job, status: 'CANCELLING' });
    }),
    http.get('/api/v1/csvAsyncJobs/:jobId/result', ({ params }) => {
      server.results.push(String(params.jobId));

      return new HttpResponse('name,displayName\ntest_metric,Test Metric', {
        headers: { 'Content-Type': 'text/csv' },
      });
    })
  );

  return server;
};

type JobsServer = ReturnType<typeof serveJobs>;

/** What a page does after starting an export or import. */
const announceJob = () =>
  globalThis.dispatchEvent(new Event(CSV_JOBS_REFRESH_EVENT));

const launcher = () => page.getByCSS('.csv-jobs-tray-launcher');
const popover = () => page.getByCSS('.csv-jobs-tray-popover');
const tray = () => page.getByCSS('.csv-jobs-tray');
const items = (variant = '') => page.getByCSS(`.csv-jobs-tray-item${variant}`);

/** Mounts the tray the way the app does: lazily, on the first job event. */
const mountTray = async (server: JobsServer) => {
  await renderWithApp(<CsvJobsTrayContainer />, { url: '/', path: '/' });
  announceJob();

  await expect.element(launcher(), { timeout: scaled(90_000) }).toBeVisible();

  expect(server.listRequests).toBe(1);
};

const openTray = async () => {
  await userEvent.click(launcher());

  await expect.element(popover()).toBeVisible();
};

/** The server now reports `jobs`; a page announcing a job makes the tray read them. */
const refreshWith = (server: JobsServer, jobs: CsvAsyncJob[]) => {
  server.jobs = jobs;
  announceJob();
};

let downloads: ReturnType<typeof recordDownloads> | undefined;

afterEach(() => downloads?.stop());

describe('CSV jobs tray', suiteTimeout(120_000), () => {
  test('shows a running export job and its progress', async () => {
    const server = serveJobs([RUNNING_EXPORT]);
    await mountTray(server);
    await openTray();

    await expect.element(items('-running')).toBeVisible();
    await expect.element(page.getByText(/Exporting Metrics/i)).toBeVisible();
    await expect.element(page.getByText('5 of 18 · 28%')).toBeVisible();
  });

  test('shows an import job', async () => {
    const server = serveJobs([RUNNING_IMPORT]);
    await mountTray(server);
    await openTray();

    await expect.element(page.getByText(/Importing Metrics/i)).toBeVisible();
  });

  test('cancels a running job', async () => {
    const server = serveJobs([RUNNING_EXPORT]);
    await mountTray(server);
    await openTray();
    await userEvent.click(
      page.getByCSS('.csv-jobs-tray-action').filter({ hasText: 'Cancel' })
    );

    await expect.poll(() => server.cancels).toEqual([RUNNING_EXPORT.jobId]);
  });

  test('downloads a completed export', async () => {
    downloads = recordDownloads();
    const server = serveJobs([RUNNING_EXPORT]);
    await mountTray(server);
    await openTray();
    refreshWith(server, [
      { ...RUNNING_EXPORT, status: 'COMPLETED', progress: 18 },
    ]);

    await expect.element(items('-success')).toBeVisible();

    await userEvent.click(
      page.getByCSS('.csv-jobs-tray-action').filter({ hasText: 'Download' })
    );

    await expect
      .poll(() => downloads?.files)
      .toEqual([`metric-${RUNNING_EXPORT.jobId}.csv`]);

    expect(server.results).toEqual([RUNNING_EXPORT.jobId]);
  });

  test('marks a failed import as an error that can be dismissed', async () => {
    const server = serveJobs([RUNNING_IMPORT]);
    await mountTray(server);
    await openTray();
    refreshWith(server, [
      {
        ...RUNNING_IMPORT,
        status: 'FAILED',
        error: 'Invalid CSV format',
        progress: 0,
        total: 0,
      },
    ]);

    await expect.element(items('-error')).toBeVisible();
    await expect
      .element(items('-error'))
      .toHaveTextContent(/Invalid CSV format/);
    await expect.element(page.getByCSS('.csv-jobs-tray-dismiss')).toBeVisible();
  });

  test('dismissing the only completed import hides the tray', async () => {
    const server = serveJobs([RUNNING_IMPORT]);
    await mountTray(server);
    await openTray();
    refreshWith(server, [
      { ...RUNNING_IMPORT, status: 'COMPLETED', progress: 10 },
    ]);

    await expect.element(items('-success')).toBeVisible();

    await userEvent.click(page.getByCSS('.csv-jobs-tray-dismiss'));

    await expect.element(tray()).not.toBeInTheDocument();
  });

  test('lists several jobs together', async () => {
    const server = serveJobs([RUNNING_EXPORT, RUNNING_IMPORT]);
    await mountTray(server);

    await expect.element(launcher()).toHaveTextContent(/2/);

    await openTray();

    expect(items().all()).toHaveLength(2);
    await expect.element(page.getByText(/Exporting Metrics/i)).toBeVisible();
    await expect.element(page.getByText(/Importing Metrics/i)).toBeVisible();
  });

  test('Clear completed removes finished jobs and hides the tray', async () => {
    const server = serveJobs([RUNNING_EXPORT]);
    await mountTray(server);
    await openTray();
    refreshWith(server, [
      { ...RUNNING_EXPORT, status: 'COMPLETED', progress: 18 },
    ]);

    await expect.element(items('-success')).toBeVisible();

    await userEvent.click(page.getByCSS('.csv-jobs-tray-clear'));

    await expect.element(tray()).not.toBeInTheDocument();
  });

  test('shows a lineage export like any other export', async () => {
    const lineageJob: CsvAsyncJob = {
      ...RUNNING_EXPORT,
      entityType: 'lineage',
      jobId: 'tray-lineage-export',
    };
    const server = serveJobs([lineageJob]);
    await mountTray(server);
    await openTray();
    refreshWith(server, [{ ...lineageJob, status: 'COMPLETED', progress: 18 }]);

    await expect.element(page.getByText(/Exported Lineage/i)).toBeVisible();
    await expect
      .element(page.getByRole('button', { name: /download/i }))
      .toBeVisible();
  });

  // An Explore export's job carries the search index it ran on, not an entity
  // type, so the All tab's `all` must still read as data assets.
  test('names an Explore export of every asset as data assets', async () => {
    const searchJob: CsvAsyncJob = {
      ...RUNNING_EXPORT,
      entityType: 'all',
      jobId: 'tray-search-export',
    };
    const server = serveJobs([searchJob]);
    await mountTray(server);
    await openTray();
    refreshWith(server, [{ ...searchJob, status: 'COMPLETED', progress: 18 }]);

    await expect.element(page.getByText(/Exported Data Assets/i)).toBeVisible();
  });

  test('names a security service export after its service type', async () => {
    const serviceJob: CsvAsyncJob = {
      ...RUNNING_EXPORT,
      entityType: 'securityService',
      jobId: 'tray-security-service-export',
    };
    const server = serveJobs([serviceJob]);
    await mountTray(server);
    await openTray();
    refreshWith(server, [{ ...serviceJob, status: 'COMPLETED', progress: 18 }]);

    await expect
      .element(page.getByText(/Exported Security Services/i))
      .toBeVisible();
  });

  // A job type with no label key reads as its own name instead of a missing
  // translation key.
  test('names an export of an unlabelled type after the type', async () => {
    const unlabelledJob: CsvAsyncJob = {
      ...RUNNING_EXPORT,
      entityType: 'pipelineService',
      jobId: 'tray-unlabelled-export',
    };
    const server = serveJobs([unlabelledJob]);
    await mountTray(server);
    await openTray();
    refreshWith(server, [
      { ...unlabelledJob, status: 'COMPLETED', progress: 18 },
    ]);

    await expect
      .element(page.getByText(/Exported Pipeline Service/i))
      .toBeVisible();
  });

  // The completion event only reaches sockets held by the server that ran the
  // job; the tray re-reads the jobs a moment after an action, so a job that
  // finishes just after it still completes without any socket event.
  test('reaches Completed from the follow-up read, without a websocket event', async () => {
    // Reads: 1 mount, 2 open, 3 the announce, 4 its follow-up 2 s later.
    const server = serveJobs([RUNNING_EXPORT], {
      from: 4,
      jobs: [COMPLETED_EXPORT],
    });
    await mountTray(server);
    await openTray();

    // Opening the tray reads the jobs; wait for that read before counting.
    await expect.poll(() => server.listRequests).toBe(2);
    await expect.element(items('-running')).toBeVisible();

    announceJob();

    await expect.element(items('-success')).toBeVisible();
    await expect
      .element(page.getByRole('button', { name: /download/i }))
      .toBeVisible();

    expect(server.listRequests).toBe(4);
  });

  test('opens itself for the download when a minimised job completes', async () => {
    // Reads: 1 mount, 2 the announce, 3 its follow-up 2 s later.
    const server = serveJobs([RUNNING_EXPORT], {
      from: 3,
      jobs: [COMPLETED_EXPORT],
    });
    await mountTray(server);

    await expect.element(popover()).not.toBeInTheDocument();

    announceJob();

    await expect.element(popover()).toBeVisible();
    await expect
      .element(page.getByRole('button', { name: /download/i }))
      .toBeVisible();

    expect(server.listRequests).toBe(3);
  });
});
