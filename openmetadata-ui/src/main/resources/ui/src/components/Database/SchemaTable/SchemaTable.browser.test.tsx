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
 * UI integration test (POC): the Table page's Schema tab with its REAL
 * children — TableV2, Searchbar, NextPrevious, sort menu, tag cells — in a
 * real Chromium. Only the network is mocked (MSW).
 *
 * Replaces, without a backend, what Playwright's Pagination.spec.ts
 * ("should test pagination on Table columns", "...complete flow with
 * search") checks after seeding 20+ entities through the API.
 */
import { delay, http, HttpResponse } from 'msw';
import { useState } from 'react';
import { describe, expect, test } from 'vitest';
import { page, server, userEvent } from 'vitest/browser';
import { EntityType } from '../../../enums/entity.enum';
import { DataType, Table } from '../../../generated/entity/data/table';
import { saveDescription } from '../../../test/browser/entity-matrix/entityMatrix';
import {
  ALL_COLUMNS,
  makeColumn,
  makeTable,
  pageOf,
  serveColumns,
  TABLE_FQN,
} from '../../../test/browser/fixtures/table';
import { worker } from '../../../test/browser/msw';
import { networkIdle } from '../../../test/browser/network';
import { currentUrl, renderWithApp } from '../../../test/browser/renderWithApp';
import { DEFAULT_ENTITY_PERMISSION } from '../../../utils/PermissionsUtils';
import { GenericProvider } from '../../Customization/GenericProvider/GenericProvider';
import SchemaTable from './SchemaTable.component';

type ColumnsRequest = { path: string; params: URLSearchParams };

/** Serves the column list/search endpoints from the fixture and records each call. */
const mockColumnsApi = (columns = ALL_COLUMNS) => {
  const calls: ColumnsRequest[] = [];
  const respond = (request: Request, source = columns) => {
    const url = new URL(request.url);
    calls.push({ path: url.pathname, params: url.searchParams });
    const offset = Number(url.searchParams.get('offset') ?? 0);
    const limit = Number(url.searchParams.get('limit') ?? 50);
    const order = url.searchParams.get('sortOrder');
    const sorted = order === 'desc' ? [...source].reverse() : source;

    return HttpResponse.json(pageOf(sorted, { offset, limit }));
  };

  worker.use(
    http.get('/api/v1/tables/name/:fqn/columns', ({ request }) =>
      respond(request)
    ),
    http.get('/api/v1/tables/name/:fqn/columns/search', ({ request }) => {
      const params = new URL(request.url).searchParams;
      const q = params.get('q') ?? '';
      const missingDescription = params.get('hasDescription') === 'false';
      const dataTypes = params.get('dataTypes')?.split(',');

      return respond(
        request,
        columns.filter(
          (c) =>
            c.name.includes(q) &&
            (!missingDescription || !c.description) &&
            (!dataTypes || dataTypes.includes(c.dataType))
        )
      );
    })
  );

  return calls;
};

const renderSchemaTab = (
  search = '?pageSize=25',
  permissions = { ...DEFAULT_ENTITY_PERMISSION, ViewAll: true },
  table = makeTable()
) =>
  renderWithApp(
    <GenericProvider<Table>
      data={table}
      permissions={permissions}
      type={EntityType.TABLE}
      onUpdate={async () => undefined}>
      <SchemaTable />
    </GenericProvider>,
    { url: `/table/${TABLE_FQN}${search}`, path: '/table/:fqn/*' }
  );

const rows = () =>
  page.getByTestId('entity-table').getByRole('row').elements().slice(1);

const showOnlyColumnsWithNoDescription = async () => {
  await userEvent.click(
    page
      .getByRole('columnheader', { name: /^Description\b/ })
      .getByTestId('filter-icon')
  );
  await userEvent.click(
    page
      .getByTestId('filter-dropdown')
      .getByText('No description', { exact: true })
  );
};

/** Columns order_col_001.. with no description, served like the real server. */
const serveUndescribedColumns = (count: number) =>
  serveColumns(
    'tables',
    Array.from({ length: count }, (_, i) =>
      makeColumn(i + 1, { description: undefined })
    )
  );

const describeColumn = (name: string) =>
  saveDescription(
    page
      .getByCSS(`[data-row-key="${TABLE_FQN}.${name}"]`)
      .getByTestId('description')
      .getByTestId('edit-button'),
    `Documented ${name}`
  );

const EDITOR_PERMISSIONS = {
  ...DEFAULT_ENTITY_PERMISSION,
  ViewAll: true,
  EditDescription: true,
};

describe('Table page › Schema tab (UI integration)', () => {
  test('first page renders from the columns API with the page size from the URL', async () => {
    const calls = mockColumnsApi();
    renderSchemaTab();

    await expect.element(page.getByText('order_col_001')).toBeVisible();
    await expect
      .element(page.getByTestId('page-indicator'))
      .toHaveTextContent('1');
    expect(calls[0].params.get('limit')).toBe('25');
    expect(calls[0].params.get('offset')).toBe('0');
    expect(page.getByText('order_col_026').query()).toBeNull();
  });

  test('Next / Previous request the right offset, swap rows and keep the URL in sync', async () => {
    const calls = mockColumnsApi();
    renderSchemaTab();

    await expect.element(page.getByText('order_col_001')).toBeVisible();

    await userEvent.click(page.getByTestId('next'));

    await expect.element(page.getByText('order_col_026')).toBeVisible();
    expect(page.getByText('order_col_001').query()).toBeNull();
    expect(calls.at(-1)?.params.get('offset')).toBe('25');
    await expect.poll(currentUrl).toContain('currentPage=2');

    await userEvent.click(page.getByTestId('previous'));

    await expect.element(page.getByText('order_col_001')).toBeVisible();
    expect(calls.at(-1)?.params.get('offset')).toBe('0');
  });

  test('deep link to page 3 loads that page directly', async () => {
    const calls = mockColumnsApi();
    renderSchemaTab('?pageSize=25&currentPage=3');

    await expect.element(page.getByText('order_col_051')).toBeVisible();
    expect(calls[0].params.get('offset')).toBe('50');
  });

  test('column link with no page opens on the page holding that column and highlights it', async () => {
    const calls = mockColumnsApi();
    // The deep link also opens the column detail panel, which loads the column on its own.
    worker.use(
      http.get('/api/v1/columns/name/:fqn', () =>
        HttpResponse.json(ALL_COLUMNS[59])
      )
    );
    renderWithApp(
      <GenericProvider<Table>
        data={makeTable({ columns: ALL_COLUMNS })}
        permissions={{ ...DEFAULT_ENTITY_PERMISSION, ViewAll: true }}
        type={EntityType.TABLE}
        onUpdate={async () => undefined}>
        <SchemaTable />
      </GenericProvider>,
      {
        url: `/table/${TABLE_FQN}.order_col_060?pageSize=25`,
        path: '/table/:fqn/*',
      }
    );

    await expect
      .element(page.getByTestId('entity-table').getByText('order_col_060'))
      .toBeVisible();
    await expect
      .poll(() =>
        document.querySelector('.highlighted-row')?.getAttribute('data-row-key')
      )
      .toBe(`${TABLE_FQN}.order_col_060`);
    expect(calls.map((c) => c.params.get('offset'))).toEqual(['50']);
    await expect.poll(currentUrl).toContain('currentPage=3');
  });

  test('searching switches to the search endpoint and resets to page 1', async () => {
    const calls = mockColumnsApi();
    renderSchemaTab('?pageSize=25&currentPage=2');

    await expect.element(page.getByText('order_col_026')).toBeVisible();

    await userEvent.fill(
      page.getByPlaceholder(/find in table/i),
      'order_col_11'
    );
    await userEvent.keyboard('{Enter}');

    await expect.element(page.getByText('order_col_110')).toBeVisible();

    const last = calls[calls.length - 1];

    expect(last.path).toMatch(/\/columns\/search$/);
    expect(last.params.get('q')).toBe('order_col_11');
    expect(last.params.get('offset')).toBe('0');
    await expect.poll(currentUrl).toContain('columnSearch=order_col_11');
    expect(rows()).toHaveLength(10); // order_col_110..119
  });

  test('a slow page-1 list that lands after the search does not replace the hits', async () => {
    const calls = mockColumnsApi();
    renderSchemaTab('?pageSize=25&currentPage=2');

    await expect.element(page.getByText('order_col_026')).toBeVisible();

    // Searching also resets to page 1; hold any plain page-1 list back so it
    // answers after the search does.
    worker.use(
      http.get('/api/v1/tables/name/:fqn/columns', async ({ request }) => {
        await delay(500);

        return HttpResponse.json(
          pageOf(ALL_COLUMNS, {
            offset: Number(new URL(request.url).searchParams.get('offset')),
            limit: 25,
          })
        );
      })
    );
    await userEvent.fill(
      page.getByPlaceholder(/find in table/i),
      'order_col_11'
    );
    await userEvent.keyboard('{Enter}');

    await expect.element(page.getByText('order_col_110')).toBeVisible();

    await networkIdle();

    expect(calls.at(-1)?.path).toMatch(/\/columns\/search$/);
    await expect.element(page.getByText('order_col_110')).toBeVisible();
    expect(rows()).toHaveLength(10);
  });

  test('empty search result shows the placeholder, not a stale page', async () => {
    mockColumnsApi();
    renderSchemaTab();

    await expect.element(page.getByText('order_col_001')).toBeVisible();

    await userEvent.fill(
      page.getByPlaceholder(/find in table/i),
      'does_not_exist'
    );
    await userEvent.keyboard('{Enter}');

    await expect
      .element(page.getByText('order_col_001'))
      .not.toBeInTheDocument();
    await expect
      .element(
        page.getByTestId('entity-table').getByTestId('search-error-placeholder')
      )
      .toBeVisible();
  });

  test('the Description filter asks the search endpoint for columns with no description', async () => {
    // order_col_081 sits on page 4, so only a server-side filter can return it.
    const columns = ALL_COLUMNS.map((column) =>
      ['order_col_003', 'order_col_081'].includes(column.name)
        ? { ...column, description: undefined }
        : column
    );
    const calls = mockColumnsApi(columns);
    renderSchemaTab('?pageSize=25&currentPage=2');

    await expect.element(page.getByText('order_col_026')).toBeVisible();

    await showOnlyColumnsWithNoDescription();

    await expect.element(page.getByText('order_col_081')).toBeVisible();

    const last = calls[calls.length - 1];

    expect(last.path).toMatch(/\/columns\/search$/);
    expect(last.params.get('hasDescription')).toBe('false');
    expect(last.params.get('offset')).toBe('0');
    expect(rows()).toHaveLength(2);
  });

  test('the Type filter asks the search endpoint for the chosen data types', async () => {
    // order_col_081 sits on page 4, so only a server-side filter can return it.
    const columns = ALL_COLUMNS.map((column) =>
      column.name === 'order_col_081'
        ? { ...column, dataType: DataType.Int, dataTypeDisplay: 'int' }
        : column
    );
    const calls = mockColumnsApi(columns);
    renderSchemaTab(
      '?pageSize=25&currentPage=2',
      undefined,
      makeTable({ columns })
    );

    await expect.element(page.getByText('order_col_026')).toBeVisible();

    await userEvent.click(
      page
        .getByRole('columnheader', { name: /^Type\b/ })
        .getByTestId('filter-icon')
    );
    await userEvent.click(
      page.getByTestId('filter-dropdown').getByText('INT', { exact: true })
    );

    await expect.element(page.getByText('order_col_081')).toBeVisible();

    const last = calls[calls.length - 1];

    expect(last.path).toMatch(/\/columns\/search$/);
    expect(last.params.get('dataTypes')).toBe('INT');
    expect(last.params.get('offset')).toBe('0');
    expect(rows()).toHaveLength(1);
  });

  test('describing a column with the filter on refetches, so the next match is not skipped', async () => {
    const columns = serveUndescribedColumns(60);
    renderSchemaTab('?pageSize=25', EDITOR_PERMISSIONS);

    await expect.element(page.getByText('order_col_001')).toBeVisible();

    await showOnlyColumnsWithNoDescription();

    await expect
      .poll(() => columns.searches.at(-1)?.get('hasDescription'))
      .toBe('false');

    await describeColumn('order_col_001');

    await expect.poll(() => columns.updates).toHaveLength(1);
    // order_col_026 moves up to page 1; without a refetch, page 2 would start
    // at order_col_027 and order_col_026 would never be listed.
    await expect.element(page.getByText('order_col_026')).toBeVisible();
    await expect
      .element(page.getByText('order_col_001'))
      .not.toBeInTheDocument();
    expect(rows()).toHaveLength(25);
  });

  test('describing the last match on a filtered page steps back a page', async () => {
    const columns = serveUndescribedColumns(26);
    renderSchemaTab('?pageSize=25', EDITOR_PERMISSIONS);

    await expect.element(page.getByText('order_col_001')).toBeVisible();

    await showOnlyColumnsWithNoDescription();
    await userEvent.click(page.getByTestId('next'));

    await expect.element(page.getByText('order_col_026')).toBeVisible();

    await describeColumn('order_col_026');

    await expect.poll(() => columns.updates).toHaveLength(1);
    await expect.element(page.getByText('order_col_001')).toBeVisible();
    await expect
      .element(page.getByTestId('page-indicator'))
      .toHaveTextContent('1');
    expect(columns.searches.at(-1)?.get('offset')).toBe('0');
  });

  test('a description saved elsewhere (table columns sync) also refetches the filtered page', async () => {
    const columns = serveUndescribedColumns(60);
    const tablePage: { setTable?: (table: Table) => void } = {};
    // Stands in for the table page, whose query cache the column detail panel
    // and accepted suggestions write to.
    const TablePage = () => {
      const [table, setTableState] = useState(makeTable());
      tablePage.setTable = setTableState;

      return (
        <GenericProvider<Table>
          data={table}
          permissions={EDITOR_PERMISSIONS}
          type={EntityType.TABLE}
          onUpdate={async () => undefined}>
          <SchemaTable />
        </GenericProvider>
      );
    };
    renderWithApp(<TablePage />, {
      url: `/table/${TABLE_FQN}?pageSize=25`,
      path: '/table/:fqn/*',
    });

    await expect.element(page.getByText('order_col_001')).toBeVisible();

    await showOnlyColumnsWithNoDescription();

    await expect
      .poll(() => columns.searches.at(-1)?.get('hasDescription'))
      .toBe('false');

    const searchesBefore = columns.searches.length;
    columns.current()[0].description = 'Documented from the detail panel';
    tablePage.setTable?.(makeTable({ columns: [...columns.current()] }));

    await expect.element(page.getByText('order_col_026')).toBeVisible();
    await expect
      .element(page.getByText('order_col_001'))
      .not.toBeInTheDocument();
    expect(columns.searches.length).toBeGreaterThan(searchesBefore);
    expect(columns.searches.at(-1)?.get('hasDescription')).toBe('false');
  });

  test('page size change re-requests with the new limit from page 1', async () => {
    const calls = mockColumnsApi();
    renderSchemaTab('?pageSize=25&currentPage=2');

    await expect.element(page.getByText('order_col_026')).toBeVisible();

    await userEvent.click(page.getByTestId('page-size-selection-dropdown'));
    await userEvent.click(
      page
        .getByRole('menuitem', { name: /50/ })
        .or(page.getByText('50 / Page'))
        .first()
    );

    await expect.poll(() => calls.at(-1)?.params.get('limit')).toBe('50');
    expect(calls.at(-1)?.params.get('offset')).toBe('0');
  });

  // The committed baseline is Linux-only (CI); other platforms render fonts
  // differently, so the comparison runs only there.
  test.skipIf(server.platform !== 'linux')(
    'visual: schema table page 1',
    async () => {
      mockColumnsApi();
      // Tall enough that the whole table fits, so the capture never scrolls.
      await page.viewport(1440, 1600);
      renderSchemaTab('?pageSize=15');

      await expect.element(page.getByText('order_col_001')).toBeVisible();

      // Park the pointer so no row is in its hover state.
      await userEvent.hover(page.getByTestId('page-indicator'));

      await expect(page.getByTestId('entity-table')).toMatchScreenshot(
        'schema-table-page-1'
      );
    }
  );
});
