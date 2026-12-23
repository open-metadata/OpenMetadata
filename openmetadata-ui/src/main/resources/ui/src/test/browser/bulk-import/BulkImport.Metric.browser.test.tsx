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
 * Metric CSV import, export and bulk edit from the metrics list: who gets the
 * controls and routes, the selection that scopes a bulk edit, the bulk edit
 * grid (hydrated from the listing API, never an export job), and what the
 * import and bulk edit pages send. What an import writes is
 * MetricResourceIT's job.
 */
import { http, HttpResponse } from 'msw';
import { unparse } from 'papaparse';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { CsvJobsTrayContainer } from '../../../components/common/EntityImport/CsvJobsTray/CsvJobsTrayContainer.component';
import { Kind } from '../../../generated/api/data/metricHierarchyItem';
import {
  EntityStatus,
  Language,
  Metric,
  MetricGranularity,
  MetricType,
  UnitOfMeasurement,
} from '../../../generated/entity/data/metric';
import { Operation } from '../../../generated/entity/policies/policy';
import { Status } from '../../../generated/type/csvImportResult';
import { TagSource } from '../../../generated/type/tagLabel';
import { queryClient } from '../../../queryClient';
import {
  entityConfig,
  EntityLike,
  header as entityHeader,
  servePickers,
  TEAMS,
  USERS,
} from '../entity-matrix/entityMatrix';
import {
  csvOf,
  ENTITY_UPDATED,
  ImportRequest,
  pushSocket,
  serveCsvExport,
  serveCsvImport,
} from '../fixtures/csvImport';
import { makeMetric } from '../fixtures/dataAssets';
import { DATA_PRODUCTS, DOMAINS } from '../fixtures/domains';
import { serveEntity } from '../fixtures/entityPage';
import { GLOSSARY_TERMS } from '../fixtures/glossary';
import {
  ADMIN,
  DATA_CONSUMER,
  DATA_STEWARD,
  Persona,
  servePersona,
} from '../fixtures/personas';
import { PERSONAL_DATA_PERSONAL } from '../fixtures/tags';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl, renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { withCsvJobs } from './bulkImport';

/** GET /csv/documentation/metric, in the server's order. */
const METRIC_HEADER = [
  'name*',
  'displayName',
  'description',
  'metricType',
  'unitOfMeasurement',
  'customUnitOfMeasurement',
  'granularity',
  'expressionLanguage',
  'expressionCode',
  'relatedMetrics',
  'tags',
  'glossaryTerms',
  'tiers',
  'owners',
  'reviewers',
  'domains',
  'dataProducts',
  'entityStatus',
  'extension',
  'parent',
  'experts',
  'metricGroup',
];

const metric = (i: number, overrides: Partial<Metric> = {}): Metric => {
  const name = `pw_metric_${String(i).padStart(2, '0')}`;

  return {
    id: `00000000-0000-4000-8000-0000000003${String(i).padStart(2, '0')}`,
    name,
    fullyQualifiedName: name,
    displayName: `PW Metric ${i}`,
    description: `Metric ${i}`,
    metricType: MetricType.Count,
    unitOfMeasurement: UnitOfMeasurement.Count,
    granularity: MetricGranularity.Day,
    metricExpression: { language: Language.SQL, code: 'COUNT(*)' },
    entityStatus: EntityStatus.Approved,
    tags: [],
    owners: [],
    ...overrides,
  };
};

const [TERM] = GLOSSARY_TERMS;

/** Every complex field the bulk edit grid renders from the listing. */
const RICH = metric(1, {
  metricType: MetricType.Sum,
  unitOfMeasurement: UnitOfMeasurement.Dollars,
  metricExpression: { language: Language.SQL, code: 'SELECT SUM(amount)' },
  tags: [
    {
      tagFQN: PERSONAL_DATA_PERSONAL.fullyQualifiedName ?? '',
      source: TagSource.Classification,
      labelType: 'Manual',
      state: 'Confirmed',
    },
    {
      tagFQN: TERM.fullyQualifiedName ?? '',
      name: TERM.name,
      source: TagSource.Glossary,
      labelType: 'Manual',
      state: 'Confirmed',
    },
    {
      tagFQN: 'Tier.Tier2',
      source: TagSource.Classification,
      labelType: 'Manual',
      state: 'Confirmed',
    },
  ] as Metric['tags'],
  owners: [USERS[0]],
  reviewers: [TEAMS[0]],
  domains: [{ ...DOMAINS[0], type: 'domain' }],
  dataProducts: [{ ...DATA_PRODUCTS[0], type: 'dataProduct' }],
});

const METRICS = [RICH, metric(2), metric(3), metric(4)];
const [, SECOND, THIRD] = METRICS;

/** A metric only the listing's second page holds. */
const PAGED = metric(9, { name: 'pw_paged_only', displayName: 'Paged only' });

/** The spec's custom role: everything on metrics, nothing else. */
const METRIC_EDITOR: Persona = {
  user: DATA_CONSUMER.user,
  allowed: [],
  allowedOn: {
    metric: [
      Operation.ViewAll,
      Operation.ViewBasic,
      Operation.Create,
      Operation.EditAll,
      Operation.Delete,
    ],
  },
};

/** The spec's custom role: ViewAll on every resource. */
const VIEW_ONLY: Persona = {
  user: DATA_CONSUMER.user,
  allowed: [Operation.ViewAll],
};

const byTestId = (id: string) => page.getByTestId(id);
const button = (name: string | RegExp) =>
  page.getByRole('button', { name, exact: typeof name === 'string' });

interface Served {
  imports: ImportRequest[];
  exports: URL[];
  listings: URL[];
  cancels: string[];
}

/**
 * The metrics list and everything it and the import and bulk edit pages call.
 * `listingPages` is what `GET /metrics?fields=*` answers, page by page: the
 * bulk edit grid hydrates from it.
 */
const serveMetrics = (
  who: Persona,
  {
    listingPages = [METRICS],
    detail = () => ENTITY_UPDATED,
  }: {
    listingPages?: Metric[][];
    detail?: (row: Record<string, string>) => string;
  } = {}
) => {
  const socket = pushSocket();
  servePickers();
  const csv = serveCsvImport(METRIC_HEADER, detail, socket);
  const served: Served = {
    imports: csv.requests,
    exports: serveCsvExport(socket, () => csvOf(METRIC_HEADER)),
    listings: [],
    cancels: [],
  };
  servePersona(who);
  worker.use(
    http.get('/api/v1/metrics/hierarchy', ({ request }) => {
      const q = new URL(request.url).searchParams.get('q') ?? '';
      const hits = METRICS.filter((item) => item.name.includes(q));

      return HttpResponse.json({
        data: hits.map((item) => ({ kind: Kind.Metric, metric: item })),
        paging: { offset: 0, limit: 25, total: hits.length },
      });
    }),
    http.get('/api/v1/metrics/observability/summary', () =>
      HttpResponse.json([])
    ),
    http.get('/api/v1/metrics/:id/observability', () => HttpResponse.json({})),
    http.get('/api/v1/users/name/:name', ({ params }) => {
      const user = USERS.find((item) => item.name === params.name);

      return user
        ? HttpResponse.json(user)
        : HttpResponse.json({ code: 404 }, { status: 404 });
    }),
    http.get('/api/v1/metrics', ({ request }) => {
      const url = new URL(request.url);
      served.listings.push(url);
      const index = Number(url.searchParams.get('after') ?? 0);
      const after =
        index + 1 < listingPages.length ? String(index + 1) : undefined;

      return HttpResponse.json({
        data: listingPages[index],
        paging: { after, total: listingPages.flat().length },
      });
    }),
    http.put('/api/v1/csvAsyncJobs/:jobId/cancel', ({ params }) => {
      served.cancels.push(String(params.jobId));

      return HttpResponse.json({
        jobId: params.jobId,
        status: 'CANCELLING',
      });
    })
  );

  return { served, socket, wrap: withCsvJobs(socket) };
};

const openList = async (who: Persona = ADMIN, options = {}) => {
  const server = serveMetrics(who, options);
  const screen = await renderApp('/metrics', who.user, { wrap: server.wrap });

  await expect
    .element(page.getByText(RICH.displayName ?? ''), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  return { ...server, screen };
};

const search = async (term: string) => {
  await userEvent.fill(byTestId('metric-search').getByRole('textbox'), term);

  // The list keeps its rows until the debounced query lands.
  await expect
    .poll(() => page.getByTestId('metric-name').elements().length)
    .toBe(METRICS.filter((item) => item.name.includes(term)).length);
};

const openActions = async () => {
  await userEvent.click(byTestId('metric-actions'));

  await expect.element(page.getByRole('menu')).toBeVisible();
};

const gridRows = () => page.getByCSS('.rdg-row');
const nameValues = () =>
  page
    .getByCSS('.bulk-edit-name-value')
    .elements()
    .map((cell) => cell.textContent);

/** Bulk edit from the list: the grid opens with `names`, one per row. */
const openBulkEdit = async (names: string[]) => {
  await userEvent.click(byTestId('bulk-edit-metric'));

  await expect.poll(nameValues, { timeout: scaled(60_000) }).toEqual(names);

  expect(currentUrl()).toBe('/bulk/edit/metric/*');
};

/**
 * The first grid row's text at each horizontal scroll position: the grid
 * mounts only the columns in view.
 */
const sweepRow = async () => {
  const grid = page.getByRole('grid').element();
  const seen: string[] = [];
  const chips: string[] = [];
  for (
    let left = 0;
    left <= grid.scrollWidth;
    left += Math.max(1, grid.clientWidth / 2)
  ) {
    grid.scrollLeft = left;
    // The grid renders the newly visible columns on the next frames.
    await new Promise((resolve) => requestAnimationFrame(resolve));
    await new Promise((resolve) => requestAnimationFrame(resolve));
    seen.push(gridRows().first().element().textContent ?? '');
    chips.push(
      ...page
        .getByCSS('.csv-chip-glossary')
        .elements()
        .map((chip) => chip.textContent ?? '')
    );
  }
  grid.scrollLeft = 0;

  return { text: seen.join(' '), chips };
};

const displayNameCell = () =>
  gridRows().first().getByCSS('[aria-colindex="3"]');

const editDisplayName = async (value: string, commit = '{Enter}') => {
  await userEvent.dblClick(displayNameCell());
  const box = page.getByCSS('.rdg-editor-container').getByRole('textbox');
  await userEvent.fill(box, value);
  await (commit === 'blur'
    ? userEvent.click(gridRows().first().getByCSS('[aria-colindex="4"]'))
    : userEvent.keyboard(commit));

  await expect.element(displayNameCell()).toHaveTextContent(value);
};

const summaryCount = (operation: string) =>
  page.getByCSS(`.bulk-edit-operation-summary-count-${operation}`);

const expectSummary = async (counts: Record<string, string>) => {
  for (const [operation, count] of Object.entries(counts)) {
    await expect
      .element(summaryCount(operation))
      .toHaveTextContent(new RegExp(`\\b${count}\\b`));
  }
};

const expectCounts = async (
  processed: string,
  passed: string,
  failed: string
) => {
  await expect
    .element(byTestId('processed-row'), { timeout: scaled(30_000) })
    .toHaveTextContent(processed);
  await expect.element(byTestId('passed-row')).toHaveTextContent(passed);
  await expect.element(byTestId('failed-row')).toHaveTextContent(failed);
};

const csvRow = (cells: Record<string, string>) =>
  METRIC_HEADER.map((column) => cells[column.replaceAll('*', '')] ?? '');

const IMPORTED = csvRow({
  name: 'pw_imported',
  displayName: 'pw_imported display',
  description: 'Metric imported from CSV',
  metricType: 'SUM',
  unitOfMeasurement: 'DOLLARS',
  granularity: 'DAY',
  expressionLanguage: 'SQL',
  expressionCode: 'SUM(order_total)',
  tiers: 'Tier.Tier2',
  owners: `user:${USERS[0].name}`,
});

/** Actions > Import from the list, then the CSV previewed as a dry run. */
const importCsv = async (rows: string[][]) => {
  await openActions();
  await userEvent.click(page.getByRole('menuitemradio', { name: 'Import' }));

  await expect
    .element(byTestId('upload-file-widget'), { timeout: scaled(60_000) })
    .toBeVisible();

  expect(currentUrl()).toBe('/bulk/import/metric/*');

  await userEvent.upload(
    byTestId('upload-file-input'),
    new File([csvOf(METRIC_HEADER, rows)], 'metrics.csv', { type: 'text/csv' })
  );
  await userEvent.click(button('Next: Preview'));

  await expect
    .element(page.getByCSS('.rdg-header-row'), { timeout: scaled(30_000) })
    .toBeVisible();
};

beforeEach(() => {
  queryClient.clear();
});

describe('Metrics list CSV actions', suiteTimeout(240_000), () => {
  test('Export starts exactly one async export job and the tray shows it', async () => {
    const server = serveMetrics(ADMIN);
    const { served } = server;
    worker.use(
      // The tray lists the job the page just started, once there is one.
      http.get('/api/v1/csvAsyncJobs', () =>
        HttpResponse.json(
          served.exports.map((_, index) => ({
            jobId: `export-job-${index + 1}`,
            operation: 'EXPORT',
            entityType: 'metric',
            createdBy: ADMIN.user.name,
            status: 'RUNNING',
            progress: 1,
            total: METRICS.length,
          }))
        )
      )
    );
    await renderApp('/metrics', ADMIN.user, {
      // AuthenticatedApp mounts the tray beside the routes; renderApp does not.
      wrap: (app) =>
        server.wrap(
          <>
            <CsvJobsTrayContainer />
            {app}
          </>
        ),
    });

    await expect
      .element(page.getByText(RICH.displayName ?? ''), {
        timeout: scaled(60_000),
      })
      .toBeVisible();

    await openActions();
    await userEvent.click(page.getByRole('menuitemradio', { name: 'Export' }));

    await expect.poll(() => served.exports).toHaveLength(1);

    await networkIdle();

    expect(served.exports.map((url) => url.pathname)).toEqual([
      '/api/v1/metrics/name/*/exportAsync',
    ]);

    await userEvent.click(page.getByCSS('.csv-jobs-tray-launcher'));

    await expect
      .element(
        page
          .getByCSS('.csv-jobs-tray-item')
          .filter({ hasText: /Exporting Metrics/ })
      )
      .toBeVisible();
  });

  test.each<{ who: Persona; label: string; allowed: boolean }>([
    { who: ADMIN, label: 'admin', allowed: true },
    { who: METRIC_EDITOR, label: 'metric editor', allowed: true },
    { who: DATA_CONSUMER, label: 'data consumer', allowed: false },
    { who: DATA_STEWARD, label: 'data steward', allowed: false },
    { who: VIEW_ONLY, label: 'view only', allowed: false },
  ])(
    '$label: create, bulk edit and the CSV actions shown $allowed',
    async ({ who, allowed }) => {
      await openList(who);
      await networkIdle();

      expect(Boolean(byTestId('create-metric').query())).toBe(allowed);
      expect(Boolean(byTestId('bulk-edit-metric').query())).toBe(allowed);
      expect(Boolean(byTestId('metric-actions').query())).toBe(allowed);

      if (allowed) {
        await openActions();

        await expect
          .element(page.getByRole('menuitemradio', { name: 'Export' }))
          .toBeVisible();
        await expect
          .element(page.getByRole('menuitemradio', { name: 'Import' }))
          .toBeVisible();
      }
    }
  );

  test.each<{ who: Persona; label: string; allowed: boolean }>([
    { who: METRIC_EDITOR, label: 'metric editor', allowed: true },
    { who: DATA_CONSUMER, label: 'data consumer', allowed: false },
    { who: DATA_STEWARD, label: 'data steward', allowed: false },
    { who: VIEW_ONLY, label: 'view only', allowed: false },
  ])(
    '$label opens the metric import and bulk edit URLs: allowed $allowed',
    async ({ who, allowed }) => {
      for (const url of ['/bulk/import/metric/*', '/bulk/edit/metric/*']) {
        queryClient.clear();
        const server = serveMetrics(who);
        const screen = await renderApp(url, who.user, { wrap: server.wrap });

        if (allowed) {
          await expect
            .element(
              url.includes('import')
                ? byTestId('upload-file-widget')
                : page.getByCSS('.rdg-header-row'),
              { timeout: scaled(60_000) }
            )
            .toBeVisible();

          expect(currentUrl()).toBe(url);
        } else {
          await expect
            .poll(currentUrl, { timeout: scaled(60_000) })
            .toBe('/404');
        }

        await screen.unmount();
      }
    }
  );
});

describe('Metrics list selection', suiteTimeout(240_000), () => {
  const headerCheckbox = () => page.getByCSS('thead label[slot="selection"]');

  test('the header checkbox selects every row; unchecking clears it', async () => {
    await openList();
    await userEvent.click(headerCheckbox());

    await expect
      .element(page.getByText(`${METRICS.length} selected`, { exact: true }))
      .toBeVisible();
    await expect.element(byTestId('clear-metric-selection')).toBeVisible();

    await userEvent.click(headerCheckbox());

    await expect
      .element(byTestId('clear-metric-selection'))
      .not.toBeInTheDocument();
    await expect.element(byTestId('metric-search')).toBeVisible();
  });

  test('a row checkbox selects the row without opening it', async () => {
    await openList();
    await userEvent.click(
      page
        .getByRole('row')
        .filter({ hasText: SECOND.displayName })
        .getByCSS('label[slot="selection"]')
    );

    await expect
      .element(page.getByText('1 selected', { exact: true }))
      .toBeVisible();

    expect(currentUrl()).toBe('/metrics');
  });

  test('clicking a row opens the metric', async () => {
    const config = entityConfig('Metric');
    const opened = makeMetric();
    const { wrap } = serveMetrics(ADMIN);
    config.serveExtras(serveEntity(config.endpoint, opened as EntityLike));
    worker.use(
      http.get('/api/v1/metrics/hierarchy', () =>
        HttpResponse.json({
          data: [{ kind: Kind.Metric, metric: { ...RICH, ...opened } }],
          paging: { offset: 0, limit: 25, total: 1 },
        })
      )
    );
    await renderApp('/metrics', ADMIN.user, { wrap });

    const row = page
      .getByRole('row')
      .filter({ has: page.getByTestId('metric-name') });

    await expect.element(row, { timeout: scaled(60_000) }).toBeVisible();

    await userEvent.click(row.getByTestId('metric-status-pill'));

    await expect.poll(currentUrl).toBe(`/metric/${opened.fullyQualifiedName}`);
    await expect
      .element(entityHeader(), { timeout: scaled(60_000) })
      .toBeVisible();
  });
});

describe('Metric bulk edit', suiteTimeout(240_000), () => {
  test('filtered: loads from the listing, validates and updates without an export', async () => {
    const { served } = await openList();
    await search(THIRD.name);
    await openBulkEdit([THIRD.name]);

    expect(served.exports).toHaveLength(0);
    expect(served.listings[0].searchParams.get('fields')).toBe('*');
    expect(served.listings[0].searchParams.get('include')).toBe('non-deleted');

    await expect.element(button('Next')).toBeDisabled();

    await editDisplayName('PW Metric 3 updated');

    await expect.element(button('Next')).toBeEnabled();

    await userEvent.click(button('Next'));
    await expectCounts('1', '1', '0');

    const [dryRun] = served.imports;

    expect(dryRun).toMatchObject({
      path: '/api/v1/metrics/name/*/importAsync',
      dryRun: true,
    });
    expect(dryRun.rows).toHaveLength(2);
    expect(dryRun.rows[1]).toContain('PW Metric 3 updated');

    await userEvent.click(button('Update'));

    await expect.poll(currentUrl, { timeout: scaled(30_000) }).toBe('/metrics');

    expect(served.imports).toHaveLength(2);
    expect(served.imports[1]).toMatchObject({
      dryRun: false,
      csv: dryRun.csv,
    });
  });

  test('a text edit is kept on blur, and Revert Changes undoes it', async () => {
    await openList();
    await search(SECOND.name);
    await openBulkEdit([SECOND.name]);
    await editDisplayName('Kept on blur', 'blur');

    await expect.element(button('Next')).toBeEnabled();

    await userEvent.click(button('Revert Changes'));

    await expect.element(button('Next')).toBeDisabled();
    await expect
      .element(displayNameCell())
      .toHaveTextContent(SECOND.displayName ?? '');
  });

  test('hydrates the filtered metrics across cursor pages', async () => {
    const { served } = await openList(ADMIN, {
      listingPages: [[metric(8, { name: 'pw_paged_skip' })], [PAGED]],
    });
    await search('paged_only');
    await userEvent.click(byTestId('bulk-edit-metric'));

    await expect
      .poll(nameValues, { timeout: scaled(60_000) })
      .toEqual([PAGED.name]);

    expect(served.listings.map((url) => url.searchParams.get('after'))).toEqual(
      [null, '1']
    );
    expect(served.exports).toHaveLength(0);
  });

  test('renders every complex field the listing returns', async () => {
    await openList();
    await search(RICH.name);
    await openBulkEdit([RICH.name]);

    const expected = [
      RICH.displayName ?? '',
      'SELECT SUM(amount)',
      PERSONAL_DATA_PERSONAL.fullyQualifiedName ?? '',
      'Tier2',
      USERS[0].name,
      TEAMS[0].name,
      DOMAINS[0].fullyQualifiedName ?? '',
      DATA_PRODUCTS[0].fullyQualifiedName ?? '',
    ];

    // The grid mounts only the columns in view, so the row is read at each
    // scroll position across its width; the sweep repeats only until the
    // hydrated values have rendered.
    await expect
      .poll(
        async () => {
          const { text, chips } = await sweepRow();
          const missing = expected.filter((value) => !text.includes(value));

          // The glossary term renders as a chip, its hierarchy joined by ' / '.
          return chips.some((chip) => chip.includes(TERM.name))
            ? missing
            : [...missing, `glossary chip ${TERM.name}`];
        },
        { timeout: scaled(30_000) }
      )
      .toEqual([]);
  });

  test('only the selected rows are edited', async () => {
    const { served } = await openList();
    await userEvent.click(
      page
        .getByRole('row')
        .filter({ hasText: SECOND.displayName })
        .getByCSS('label[slot="selection"]')
    );
    await openBulkEdit([SECOND.name]);

    expect(served.exports).toHaveLength(0);
  });

  test('Cancel goes back to the metrics list', async () => {
    await openList();
    await openBulkEdit(METRICS.map((item) => item.name));
    await userEvent.click(button('Cancel'));

    await expect.poll(currentUrl).toBe('/metrics');
    await expect
      .element(page.getByText(RICH.displayName ?? ''), {
        timeout: scaled(30_000),
      })
      .toBeVisible();
  });

  test('badges and the summary follow each row: no change, update, create, skip', async () => {
    await openList();
    await search(SECOND.name);
    await openBulkEdit([SECOND.name]);

    await expect
      .element(page.getByCSS('.bulk-edit-operation-badge-no_change'))
      .toBeVisible();
    await expect.element(byTestId('bulk-edit-operation-summary')).toBeVisible();

    await expectSummary({ no_change: '1', update: '0' });

    await editDisplayName('Badge update');

    await expect
      .element(page.getByCSS('.bulk-edit-operation-badge-update'))
      .toBeVisible();

    await expectSummary({ no_change: '0', update: '1' });

    await userEvent.click(byTestId('bulk-edit-add-metric'));

    await expect.poll(() => gridRows().elements()).toHaveLength(2);
    await expect.element(page.getByCSS('.bulk-edit-error-pill')).toBeVisible();
    await expect
      .element(page.getByCSS('.bulk-edit-operation-badge-skip'))
      .toBeVisible();

    await userEvent.dblClick(gridRows().last().getByCSS('[aria-colindex="2"]'));
    const box = page.getByCSS('.rdg-editor-container').getByRole('textbox');
    await userEvent.fill(box, 'pw_added_metric');
    await userEvent.keyboard('{Enter}');

    await expect
      .element(page.getByCSS('.bulk-edit-operation-badge-create'))
      .toBeVisible();

    await expectSummary({ create: '1' });
  });

  test('a row added and then removed leaves the grid as it was', async () => {
    await openList();
    await search(SECOND.name);
    await openBulkEdit([SECOND.name]);
    await userEvent.click(byTestId('bulk-edit-add-metric'));

    await expect.poll(() => gridRows().elements()).toHaveLength(2);

    await userEvent.click(byTestId('bulk-edit-remove-row'));

    await expect.poll(() => gridRows().elements()).toHaveLength(1);
    await expect
      .element(page.getByCSS('.bulk-edit-error-pill'))
      .not.toBeInTheDocument();
  });

  test('the grid search filters rows; clearing it restores them', async () => {
    await openList();
    await openBulkEdit(METRICS.map((item) => item.name));
    const box = byTestId('bulk-edit-search').getByRole('searchbox');
    await userEvent.fill(box, RICH.name);

    await expect.poll(nameValues).toEqual([RICH.name]);

    await userEvent.fill(box, '');

    await expect.poll(nameValues).toEqual(METRICS.map((item) => item.name));
  });
});

describe('Metric CSV import', suiteTimeout(240_000), () => {
  test('a CSV previews as a dry run and Start Import applies it', async () => {
    const { served } = await openList();
    await importCsv([IMPORTED]);

    await expect
      .element(page.getByRole('gridcell', { name: 'pw_imported', exact: true }))
      .toBeVisible();
    expect(served.imports[0]).toMatchObject({
      path: '/api/v1/metrics/name/*/importAsync',
      dryRun: true,
      rows: [METRIC_HEADER, IMPORTED],
    });

    await userEvent.click(button(/Start Import/i));
    await expectCounts('1', '1', '0');

    expect(served.imports.at(-1)).toMatchObject({
      dryRun: false,
      rows: [METRIC_HEADER, IMPORTED],
    });
  });

  test('rows the server rejects show as failed, with their values', async () => {
    const missingName = csvRow({
      displayName: 'Missing name display',
      metricType: 'SUM',
    });
    const badReferences = csvRow({
      name: 'pw_invalid_refs',
      displayName: 'Invalid references display',
      tags: 'PII.DoesNotExist',
      owners: 'user:missing_user',
    });
    const { socket } = await openList();
    worker.use(
      http.put('*/importAsync', () => {
        socket.emit(
          'csvImportChannel',
          JSON.stringify({ jobId: 'rejected-job', status: 'COMPLETED' })
        );

        return HttpResponse.json({ jobId: 'rejected-job' });
      }),
      http.get('/api/v1/csvAsyncJobs/rejected-job/import-result', () =>
        HttpResponse.json({
          dryRun: true,
          status: Status.Failure,
          numberOfRowsProcessed: 2,
          numberOfRowsPassed: 0,
          numberOfRowsFailed: 2,
          importResultsCsv: unparse(
            [
              ['status', 'details', ...METRIC_HEADER],
              [Status.Failure, '#FIELD_REQUIRED: name', ...missingName],
              [Status.Failure, '#INVALID_FIELD: tags', ...badReferences],
            ],
            { newline: '\n' }
          ),
        })
      )
    );
    await importCsv([missingName, badReferences]);
    await expectCounts('2', '0', '2');

    await expect.element(page.getByText('Missing name display')).toBeVisible();
    await expect
      .element(page.getByText('Invalid references display'))
      .toBeVisible();
  });

  test('Cancel Import mid-flight calls the cancel API', async () => {
    const { served, socket } = await openList();
    await importCsv([IMPORTED]);
    worker.use(
      http.put('*/importAsync', () => {
        socket.emit(
          'csvImportChannel',
          JSON.stringify({ jobId: 'running-job', status: 'STARTED' })
        );

        return HttpResponse.json({
          jobId: 'running-job',
          message: 'Import is in progress.',
        });
      })
    );
    await userEvent.click(button(/Start Import/i));
    const cancel = button('Cancel Import');

    await expect.element(cancel).toBeEnabled();

    await userEvent.click(cancel);

    await expect.poll(() => served.cancels).toEqual(['running-job']);
  });
});
