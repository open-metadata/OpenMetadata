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
 * Explore's export: the scope modal, the count each scope exports and the
 * request the page sends for it, and the background job it starts.
 * Replaces the browser half of playwright/e2e/Features/SearchExport.spec.ts;
 * that the job's CSV holds exactly the rows the scope asks for, and the job
 * lifecycle, are CsvAsyncJobResourceIT's.
 */
import { isEqual } from 'lodash';
import { http, HttpResponse } from 'msw';
import { Socket } from 'socket.io-client';
import { afterEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { CsvJobsTrayContainer } from '../../../components/common/EntityImport/CsvJobsTray/CsvJobsTrayContainer.component';
import { SOCKET_EVENTS } from '../../../constants/constants';
import { WebSocketContext } from '../../../context/WebSocketProvider/WebSocketProvider';
import { CsvAsyncJob } from '../../../rest/csvAPI';
import {
  openExplore,
  queryFilterOf,
  serveExplore,
} from '../advanced-search/queryBuilder';
import { pushSocket } from '../fixtures/csvImport';
import { uid } from '../fixtures/entities';
import { matchesQueryFilter } from '../fixtures/search';
import { makeTable } from '../fixtures/table';
import { recordDownloads } from '../knowledge-graph/knowledgeGraph';
import { worker } from '../msw';
import { closeToasts, withToasts } from '../session';
import { scaled, suiteTimeout } from '../timeouts';

const SERVICE = 'pw_export_service';

const TABLES = [1, 2, 3].map((i) => ({
  ...makeTable({
    id: uid('7d8e9f0a', i),
    name: `pw_orders_${i}`,
    displayName: `pw_orders_${i}`,
    fullyQualifiedName: `${SERVICE}.db.schema.pw_orders_${i}`,
  }),
  // Only the first two belong to the service the filter test narrows to.
  service: {
    id: uid('7d8e9f0b', i),
    type: 'databaseService',
    name: i < 3 ? SERVICE : 'pw_other_service',
    displayName: i < 3 ? SERVICE : 'pw_other_service',
  },
  entityType: 'table',
}));
const TOPICS = [1, 2].map((i) => ({
  id: uid('7d8e9f0c', i),
  name: `pw_orders_events_${i}`,
  displayName: `pw_orders_events_${i}`,
  fullyQualifiedName: `pw_kafka.pw_orders_events_${i}`,
  entityType: 'topic',
}));

const SERVICE_FILTER = {
  query: {
    bool: {
      must: [
        {
          bool: {
            should: [{ term: { 'service.displayName.keyword': SERVICE } }],
          },
        },
      ],
    },
  },
};

const JOB_ID = 'pw-search-export-job';

/**
 * The entity-type buckets for one request: each type's documents that match
 * its `query_filter`, so a count the page asks for without the filter comes
 * back unfiltered.
 */
const entityTypeBuckets = (params: URLSearchParams) =>
  Object.entries({ table: TABLES, topic: TOPICS }).map(([key, docs]) => ({
    key,
    doc_count: docs.filter((doc) =>
      matchesQueryFilter(doc, params.get('query_filter'))
    ).length,
  }));

/**
 * Serves Explore over the tables and topics, the entity-type buckets the
 * modal reads its tab count from, and the export endpoint, recording each
 * export it is asked for.
 */
const serveExport = ({
  dataAsset = [...TABLES, ...TOPICS],
}: {
  /** What browsing lists: it reads the unified index whatever the tab. */
  dataAsset?: Array<(typeof TABLES)[number] | (typeof TOPICS)[number]>;
} = {}) => {
  const { searches } = serveExplore({
    corpus: {
      table: TABLES,
      topic: TOPICS,
      dataAsset,
    },
    aggregations: (params) => ({ entityType: entityTypeBuckets(params) }),
    applyQueryFilter: true,
  });
  const exports: URLSearchParams[] = [];
  worker.use(
    http.get('/api/v1/search/entityTypeCounts', ({ request }) => {
      const buckets = entityTypeBuckets(new URL(request.url).searchParams);

      return HttpResponse.json({
        hits: {
          total: {
            value: buckets.reduce((sum, { doc_count }) => sum + doc_count, 0),
          },
          hits: [],
        },
        aggregations: { 'sterms#entityType': { buckets } },
      });
    }),
    http.get('/api/v1/search/export/async', ({ request }) => {
      exports.push(new URL(request.url).searchParams);

      return HttpResponse.json(
        { jobId: JOB_ID, message: 'Export started' },
        { status: 202 }
      );
    })
  );

  return { exports, searches };
};

const modal = () => page.getByTestId('export-scope-modal');
const visibleCard = () => modal().getByTestId('export-scope-visible-card');
const exportButton = () => modal().getByRole('button', { name: 'Export' });

const openExportModal = async () => {
  await userEvent.click(page.getByRole('button', { name: 'Tools' }));
  await userEvent.click(page.getByRole('menuitemradio', { name: 'Export' }));

  await expect.element(modal()).toBeVisible();
};

/** Picks the Visible results scope and waits for its count. */
const pickVisible = async (count: number) => {
  await userEvent.click(visibleCard());

  await expect
    .element(modal().getByRole('radio', { name: 'Visible results' }))
    .toBeChecked();
  await expect
    .element(modal().getByTestId('export-scope-visible-count'))
    .toHaveTextContent(`(${count} Results)`);
};

const startExport = async (exports: URLSearchParams[]) => {
  await userEvent.click(exportButton());

  await expect.poll(() => exports).toHaveLength(1);
  await expect.element(page.getByText(/^Export started/).first()).toBeVisible();
  await expect.element(modal()).not.toBeInTheDocument();

  return exports[0];
};

const exportParams = (params: URLSearchParams) =>
  Object.fromEntries(
    ['q', 'index', 'size', 'from'].map((key) => [key, params.get(key)])
  );

const tabBadge = (tab: string) =>
  page.getByTestId(tab).getByTestId('filter-count');

describe('Explore export', suiteTimeout(180_000), () => {
  let downloads: ReturnType<typeof recordDownloads> | undefined;

  afterEach(() => {
    closeToasts();
    downloads?.stop();
    downloads = undefined;
  });

  test('the Tools menu opens the scope modal with All assets picked, and Cancel closes it', async () => {
    serveExport();
    await openExplore('/explore/tables');

    await userEvent.click(page.getByRole('button', { name: 'Tools' }));

    await expect
      .element(page.getByRole('menuitemradio', { name: 'Export' }))
      .toHaveTextContent('Export');

    await userEvent.keyboard('{Escape}');
    await openExportModal();

    await expect
      .element(modal().getByTestId('export-scope-modal-title'))
      .toHaveTextContent('Export');
    await expect.element(modal().getByText('Export Scope')).toBeVisible();
    await expect.element(visibleCard()).toBeVisible();
    await expect
      .element(modal().getByTestId('export-scope-all-card'))
      .toBeVisible();
    await expect
      .element(modal().getByRole('radio', { name: 'All assets' }))
      .toBeChecked();

    await userEvent.click(visibleCard());

    await expect
      .element(modal().getByRole('radio', { name: 'Visible results' }))
      .toBeChecked();

    await userEvent.click(modal().getByRole('button', { name: 'Cancel' }));

    await expect.element(modal()).not.toBeInTheDocument();
  });

  test(
    "a search's visible export asks for the open tab's count, the count its tab shows",
    async () => {
      const { exports } = serveExport();
      await openExplore(
        '/explore/tables?search=pw_orders',
        undefined,
        withToasts()
      );

      await expect
        .element(tabBadge('tables-tab'), { timeout: scaled(30_000) })
        .toHaveTextContent(new RegExp(`^${TABLES.length}$`));

      await openExportModal();
      await pickVisible(TABLES.length);
      const sent = await startExport(exports);

      expect(exportParams(sent)).toEqual({
        q: 'pw_orders',
        index: 'table',
        size: `${TABLES.length}`,
        from: null,
      });
    },
    scaled(90_000)
  );

  test(
    "a filtered search's visible export carries the filter and the filtered count",
    async () => {
      const filtered = TABLES.filter(
        (table) => table.service.name === SERVICE
      ).length;

      // Fewer than all the tables, so a count asked for without the filter
      // shows a different number.
      expect(filtered).toBeLessThan(TABLES.length);

      const { exports, searches } = serveExport();
      // Opened with the filter in the URL: that picking a service in the
      // dropdown writes this quickFilter and sends its query_filter is
      // ExploreQuickFilters.browser.test.tsx's.
      await openExplore(
        `/explore/tables?search=pw_orders&quickFilter=${encodeURIComponent(
          JSON.stringify(SERVICE_FILTER)
        )}`,
        undefined,
        withToasts()
      );

      await expect
        .element(tabBadge('tables-tab'), { timeout: scaled(30_000) })
        .toHaveTextContent(new RegExp(`^${filtered}$`));

      await openExportModal();
      await pickVisible(filtered);
      const sent = await startExport(exports);

      expect(exportParams(sent)).toEqual({
        q: 'pw_orders',
        index: 'table',
        size: `${filtered}`,
        from: null,
      });
      expect(queryFilterOf(sent)).toEqual(SERVICE_FILTER);

      // Every count the page asks for, the modal's included, carries the filter.
      const counts = searches
        .filter(
          (params) =>
            params.get('index') === 'dataAsset' && params.get('size') === '0'
        )
        .map(queryFilterOf);

      expect(counts.length).toBeGreaterThan(0);
      expect(counts.every((filter) => isEqual(filter, SERVICE_FILTER))).toBe(
        true
      );
    },
    scaled(90_000)
  );

  test(
    "browsing, the visible export asks for the page's rows from its first row",
    async () => {
      const { exports } = serveExport({ dataAsset: TOPICS });
      // The summary panel opens the first result.
      worker.use(
        http.get('/api/v1/topics/name/:fqn', ({ params }) =>
          HttpResponse.json(
            TOPICS.find((topic) => topic.fullyQualifiedName === params.fqn)
          )
        )
      );
      await openExplore('/explore/topics', undefined, withToasts());

      await expect
        .poll(
          () =>
            page.getByCSS('[data-testid^="table-data-card_"]').elements()
              .length,
          { timeout: scaled(30_000) }
        )
        .toBe(TOPICS.length);

      await openExportModal();
      await pickVisible(TOPICS.length);
      const sent = await startExport(exports);

      // Browsing reads the unified index whatever the tab, and so does its export.
      expect(exportParams(sent)).toEqual({
        q: '*',
        index: 'dataAsset',
        size: `${TOPICS.length}`,
        from: '0',
      });
    },
    scaled(90_000)
  );

  test(
    'over 200,000 matching assets, All assets cannot be exported',
    async () => {
      serveExport();
      worker.use(
        http.get('/api/v1/search/query', ({ request }) => {
          const params = new URL(request.url).searchParams;

          return params.get('index') === 'dataAsset' &&
            params.get('size') === '0'
            ? HttpResponse.json({
                hits: { total: { value: 200001, relation: 'eq' }, hits: [] },
                aggregations: {},
              })
            : undefined;
        })
      );
      await openExplore('/explore/tables');

      await openExportModal();

      await expect
        .element(
          modal().getByText(
            'Export is limited to 200000 assets. Please refine your filters or choose visible results.'
          )
        )
        .toBeVisible();
      await expect.element(exportButton()).toBeDisabled();
    },
    scaled(90_000)
  );

  test(
    'an export runs as a background job whose CSV downloads from the jobs tray with a BOM',
    async () => {
      const { exports } = serveExport();
      const results: string[] = [];
      const socket = pushSocket();
      const job: CsvAsyncJob = {
        jobId: JOB_ID,
        operation: 'EXPORT',
        entityType: 'search',
        createdBy: 'admin',
        status: 'RUNNING',
        progress: 2,
        total: 5,
      };
      worker.use(
        http.get('/api/v1/csvAsyncJobs', () =>
          HttpResponse.json(exports.length ? [job] : [])
        ),
        http.get('/api/v1/csvAsyncJobs/:jobId/result', ({ params }) => {
          results.push(String(params.jobId));

          return new HttpResponse('name,displayName\npw_orders_1,pw_orders_1', {
            headers: { 'Content-Type': 'text/csv' },
          });
        })
      );
      downloads = recordDownloads();
      // The signed-in app mounts the tray beside the routes.
      await openExplore(
        '/explore/tables?search=pw_orders',
        undefined,
        withToasts({
          wrap: (app) => (
            <WebSocketContext.Provider
              value={{ socket: socket as unknown as Socket }}>
              {app}
              <CsvJobsTrayContainer />
            </WebSocketContext.Provider>
          ),
        })
      );

      await openExportModal();
      await startExport(exports);

      // While the job runs the tray stays closed behind its launcher (the
      // launcher renders only while the tray is closed).
      const launcher = page.getByCSS('.csv-jobs-tray-launcher');

      await expect
        .element(launcher, { timeout: scaled(30_000) })
        .toHaveTextContent('1 jobs running');

      await userEvent.click(launcher);
      const row = page.getByTestId(`csv-job-${JOB_ID}`);

      await expect
        .element(row.getByRole('button', { name: 'Cancel' }))
        .toBeVisible();

      await userEvent.click(page.getByTestId('csv-jobs-tray-close'));

      await expect.element(launcher).toBeVisible();

      // While the tray is closed only a push makes it refetch its jobs, so the
      // finished state reaches it through the export channel.
      job.status = 'COMPLETED';
      job.progress = job.total;
      socket.emit(
        SOCKET_EVENTS.CSV_EXPORT_CHANNEL,
        JSON.stringify({ jobId: JOB_ID, status: 'COMPLETED' })
      );

      // A finished job opens the tray by itself, even after it was closed.
      await expect
        .element(page.getByCSS('.csv-jobs-tray-popover'), {
          timeout: scaled(30_000),
        })
        .toBeVisible();
      await expect.element(row).toHaveTextContent('Exported search');
      await expect
        .element(row)
        .toHaveTextContent(`Completed · ${job.total} processed`);

      await userEvent.click(row.getByRole('button', { name: 'Download' }));

      await expect.poll(() => downloads?.files.length).toBe(1);

      const [file] = downloads?.files ?? [];
      const bytes = new Uint8Array(await file.blob.arrayBuffer());

      expect(file.name).toBe(`search-${JOB_ID}.csv`);
      expect([...bytes.subarray(0, 3)]).toEqual([0xef, 0xbb, 0xbf]);
      expect(results).toEqual([JOB_ID]);
    },
    scaled(90_000)
  );
});
