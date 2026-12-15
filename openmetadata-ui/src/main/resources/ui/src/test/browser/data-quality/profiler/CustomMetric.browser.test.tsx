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
 * Custom metrics on a table's profiler: add, edit and delete a table metric
 * and a column metric from the custom-metric drawer, and keyboard navigation
 * of the drawer's column Select on a 250-column table. Ported from
 * `playwright/e2e/Features/CustomMetric.spec.ts`.
 */
import { http, HttpResponse } from 'msw';
import { afterEach, beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  Column,
  CustomMetric,
  DataType,
  Table,
} from '../../../../generated/entity/data/table';
import { queryClient } from '../../../../queryClient';
import {
  entityConfig,
  mountEntityPage,
} from '../../entity-matrix/entityMatrix';
import {
  serveDataQualityReport,
  serveTableProfile,
} from '../../fixtures/dataQuality';
import { ADMIN } from '../../fixtures/personas';
import { makeTable, TABLE_FQN } from '../../fixtures/table';
import { EMPTY_LIST, worker } from '../../msw';
import { closeToasts, withToasts } from '../../session';
import { scaled, suiteTimeout } from '../../timeouts';

interface MetricRequests {
  puts: CustomMetric[];
  deletes: string[];
}

/**
 * PUT and DELETE `/tables/:id/customMetric` as the server keeps them: a PUT
 * adds or replaces the metric by name (on its column when it names one) and
 * both answer with the table carrying its metrics.
 */
const serveCustomMetrics = (initial: Table): MetricRequests => {
  let table = initial;
  const requests: MetricRequests = { puts: [], deletes: [] };
  const upsert = (metrics: CustomMetric[] = [], metric: CustomMetric) => [
    ...metrics.filter(({ name }) => name !== metric.name),
    metric,
  ];
  const onColumn = (
    columnName: string,
    update: (metrics?: CustomMetric[]) => CustomMetric[]
  ) =>
    table.columns.map((column) =>
      column.name === columnName
        ? { ...column, customMetrics: update(column.customMetrics) }
        : column
    );

  worker.use(
    http.put(
      `/api/v1/tables/${initial.id}/customMetric`,
      async ({ request }) => {
        const metric = (await request.json()) as CustomMetric;
        requests.puts.push(metric);
        table = metric.columnName
          ? {
              ...table,
              columns: onColumn(metric.columnName, (metrics) =>
                upsert(metrics, metric)
              ),
            }
          : { ...table, customMetrics: upsert(table.customMetrics, metric) };

        return HttpResponse.json(table);
      }
    ),
    http.delete(
      `/api/v1/tables/${initial.id}/customMetric/*`,
      ({ request }) => {
        const url = new URL(request.url);
        const path = url.pathname.split('/customMetric/')[1];
        requests.deletes.push(`${path}${url.search}`);
        const [first, second] = path.split('/');
        table = second
          ? {
              ...table,
              columns: onColumn(first, (metrics = []) =>
                metrics.filter(({ name }) => name !== second)
              ),
            }
          : {
              ...table,
              customMetrics: (table.customMetrics ?? []).filter(
                ({ name }) => name !== first
              ),
            };

        return HttpResponse.json(table);
      }
    )
  );

  return requests;
};

const byTestId = (id: string) => page.getByTestId(id);
const drawer = () => byTestId('custom-metric-form-drawer');
const form = () => byTestId('custom-metric-form');
const queryEditor = () => drawer().getByCSS('.cm-content');
const columnTrigger = () =>
  byTestId('custom-metric-column').getByRole('button');
const option = (name: string) =>
  page.getByRole('listbox').getByRole('option', { name, exact: true });

const openProfiler = async (tab: string, table: Table) => {
  serveTableProfile(table);
  serveDataQualityReport();
  worker.use(
    http.get('/api/v1/tables/:fqn/columnProfile', () =>
      HttpResponse.json(EMPTY_LIST)
    )
  );
  await mountEntityPage(
    {
      ...entityConfig('Table'),
      make: () => table,
      url: `/table/${encodeURIComponent(TABLE_FQN)}/profiler/${tab}`,
    },
    ADMIN,
    withToasts()
  );

  await expect
    .element(byTestId('profiler-add-table-test-btn'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();
};

const openAddDrawer = async () => {
  await userEvent.click(byTestId('profiler-add-table-test-btn'));
  await userEvent.click(
    page.getByRole('menuitemradio', { name: 'Custom Metric' })
  );

  await expect.element(drawer()).toBeVisible();
};

const openMetricMenu = async (name: string, action: 'Edit' | 'Delete') => {
  await userEvent.click(byTestId(`${name}-custom-metrics-menu`));
  await userEvent.click(page.getByRole('menuitemradio', { name: action }));
};

const expectFormError = (text: string) =>
  expect.element(form().getByText(text, { exact: true })).toBeVisible();

const submit = () => userEvent.click(drawer().getByTestId('submit-button'));

/** Required fields, then the name's length and character rules. */
const validateEmptySubmit = async (isColumnMetric: boolean) => {
  await submit();

  await expectFormError('Name is required');
  await expectFormError('SQL Query is required.');

  if (isColumnMetric) {
    await expectFormError('Column is required.');
  }

  const name = drawer().getByTestId('custom-metric-name');
  await userEvent.fill(name, 'a'.repeat(129));

  await expectFormError('Name size must be between 1 and 128');

  await userEvent.fill(name, '::normalName::');

  await expectFormError(
    'Name cannot contain double colons (::), greater-than (>), double quotes ("), or control characters.'
  );

  await userEvent.clear(name);
};

const createMetric = async (metric: CustomMetric, requests: MetricRequests) => {
  await openAddDrawer();
  await validateEmptySubmit(Boolean(metric.columnName));
  await userEvent.fill(drawer().getByTestId('custom-metric-name'), metric.name);
  if (metric.columnName) {
    await userEvent.click(columnTrigger());
    await userEvent.click(option(metric.columnName));

    await expect.element(columnTrigger()).toHaveTextContent(metric.columnName);
  }
  await userEvent.click(queryEditor());
  await userEvent.keyboard(metric.expression ?? '');
  await submit();

  await expect.poll(() => requests.puts).toHaveLength(1);

  expect(requests.puts[0]).toEqual(metric);

  await expect
    .element(page.getByText(`${metric.name} created successfully.`))
    .toBeVisible();
  await expect.element(drawer()).not.toBeInTheDocument();
  await expect.element(byTestId(`${metric.name}-title`)).toBeVisible();
};

const editMetric = async (
  metric: CustomMetric,
  expression: string,
  requests: MetricRequests
) => {
  await openMetricMenu(metric.name, 'Edit');

  await expect.element(drawer()).toBeVisible();
  await expect
    .element(drawer().getByTestId('custom-metric-name'))
    .toHaveValue(metric.name);
  await expect
    .element(drawer().getByTestId('custom-metric-name'))
    .toBeDisabled();

  await userEvent.fill(queryEditor(), expression);
  await submit();

  await expect.poll(() => requests.puts).toHaveLength(2);

  expect(requests.puts[1]).toEqual({ ...metric, expression });

  await expect
    .element(page.getByText(`${metric.name} updated successfully.`))
    .toBeVisible();
  await expect.element(drawer()).not.toBeInTheDocument();
};

const deleteMetric = async (metric: CustomMetric, requests: MetricRequests) => {
  await openMetricMenu(metric.name, 'Delete');
  await userEvent.click(byTestId('confirm-button'));

  await expect.poll(() => requests.deletes).toHaveLength(1);

  const path = metric.columnName
    ? `${metric.columnName}/${metric.name}`
    : metric.name;

  expect(requests.deletes[0]).toBe(`${path}?recursive=true&hardDelete=true`);

  await expect
    .element(page.getByText(`"${metric.name}" deleted successfully!`))
    .toBeVisible();
  await expect
    .element(byTestId(`${metric.name}-title`))
    .not.toBeInTheDocument();
};

beforeEach(() => {
  queryClient.clear();
});

afterEach(closeToasts);

describe('Profiler › custom metrics', suiteTimeout(150_000), () => {
  test('creates, edits and deletes a table custom metric', async () => {
    const table = makeTable();
    const requests = serveCustomMetrics(table);
    await openProfiler('table-profile', table);

    await openAddDrawer();

    // The drawer keeps the table's profile preview beside the form.
    await expect
      .element(drawer().getByText('Add Table metric', { exact: true }))
      .toBeVisible();
    await expect
      .element(drawer().getByTestId('table-profiler-chart-container'))
      .toBeVisible();

    await userEvent.click(drawer().getByTestId('cancel-button'));

    await expect.element(drawer()).not.toBeInTheDocument();

    const metric = {
      name: 'tableCustomMetric',
      expression: 'SELECT * FROM orders',
    };
    await createMetric(metric, requests);
    await editMetric(metric, 'SELECT COUNT(*) FROM orders', requests);
    await deleteMetric(metric, requests);
  });

  test('creates, edits and deletes a column custom metric', async () => {
    const table = makeTable();
    const requests = serveCustomMetrics(table);
    await openProfiler('column-profile', table);

    await openAddDrawer();

    await expect
      .element(drawer().getByText('Add Column metric', { exact: true }))
      .toBeVisible();
    await expect
      .element(drawer().getByTestId('profiler-tab-container'))
      .toBeVisible();

    await userEvent.click(drawer().getByTestId('cancel-button'));

    await expect.element(drawer()).not.toBeInTheDocument();

    const metric = {
      name: 'columnCustomMetric',
      columnName: table.columns[0].name,
      expression: 'SELECT * FROM orders',
    };
    await createMetric(metric, requests);
    await editMetric(metric, 'SELECT COUNT(*) FROM orders', requests);
    await deleteMetric(metric, requests);
  });
});

const WIDE_COLUMNS: Column[] = Array.from({ length: 250 }, (_, index) => {
  const name = `col_${String(index).padStart(3, '0')}`;

  return {
    name,
    fullyQualifiedName: `${TABLE_FQN}.${name}`,
    dataType: DataType.Varchar,
    dataLength: 50,
  };
});

const expectFocused = (name: string) =>
  expect.element(option(name)).toHaveFocus();

/** The option's whole box lies inside the browser viewport. */
const expectFullyInViewport = (name: string) =>
  expect
    .poll(() => {
      const element = option(name).element();
      const { top, bottom } = element.getBoundingClientRect();

      return top >= 0 && bottom <= window.innerHeight;
    })
    .toBe(true);

describe(
  'Profiler › custom metric column Select',
  suiteTimeout(150_000),
  () => {
    // The app builds with NODE_ENV=test here, under which react-stately's
    // Virtualizer renders every row; VIRT_ON restores the windowing users get.
    beforeEach(() => {
      process.env.VIRT_ON = 'true';
    });

    afterEach(() => {
      delete process.env.VIRT_ON;
    });

    test('windows 250 columns, moves focus by keyboard, commits typeahead and cancels on Escape', async () => {
      const table = makeTable({ columns: WIDE_COLUMNS });
      serveCustomMetrics(table);
      await openProfiler('column-profile', table);
      await openAddDrawer();

      await userEvent.click(columnTrigger());

      await expect.element(page.getByRole('listbox')).toBeVisible();

      await expect
        .poll(
          () => page.getByRole('listbox').getByRole('option').elements().length
        )
        .toBeLessThan(250);

      await userEvent.keyboard('{ArrowDown}');
      await expectFocused('col_000');
      await userEvent.keyboard('{ArrowDown}');
      await expectFocused('col_001');
      await userEvent.keyboard('{ArrowUp}');
      await expectFocused('col_000');
      await userEvent.keyboard('{End}');
      await expectFocused('col_249');
      await expectFullyInViewport('col_249');
      await userEvent.keyboard('{Home}');
      await expectFocused('col_000');
      await userEvent.keyboard('{PageDown}');
      await userEvent.keyboard('{Enter}');

      await expect.element(page.getByRole('listbox')).not.toBeInTheDocument();
      // PageDown moved focus off col_000, and Enter committed whichever column
      // it landed on.
      await expect.element(columnTrigger()).toHaveTextContent(/col_\d{3}/);
      await expect.element(columnTrigger()).not.toHaveTextContent('col_000');

      await userEvent.click(columnTrigger());

      await expect.element(page.getByRole('listbox')).toBeVisible();

      await userEvent.keyboard('{Home}');
      await userEvent.keyboard('col_177');
      await expectFocused('col_177');
      await expectFullyInViewport('col_177');
      await userEvent.keyboard('{Enter}');

      await expect.element(columnTrigger()).toHaveTextContent('col_177');
      await expect.element(page.getByRole('listbox')).not.toBeInTheDocument();

      await userEvent.click(columnTrigger());

      await expect.element(page.getByRole('listbox')).toBeVisible();

      await userEvent.keyboard('{End}');
      await expectFocused('col_249');
      await userEvent.keyboard('{Escape}');

      await expect.element(page.getByRole('listbox')).not.toBeInTheDocument();
      await expect.element(columnTrigger()).toHaveTextContent('col_177');
      await expect.element(columnTrigger()).toHaveFocus();
    });
  }
);
