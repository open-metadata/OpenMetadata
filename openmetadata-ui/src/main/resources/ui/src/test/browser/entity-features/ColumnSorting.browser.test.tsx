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
 * The table Schema tab's column sorting, ported from
 * playwright/e2e/Features/ColumnSorting.spec.ts: the Sort menu and the Name
 * and Type headers choose `sortBy` / `sortOrder`, the page asks the server for that
 * order (the list and the search alike) and shows the rows as it answers.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { GenericProvider } from '../../../components/Customization/GenericProvider/GenericProvider';
import SchemaTable from '../../../components/Database/SchemaTable/SchemaTable.component';
import { EntityType } from '../../../enums/entity.enum';
import { Column, DataType, Table } from '../../../generated/entity/data/table';
import { DEFAULT_ENTITY_PERMISSION } from '../../../utils/PermissionsUtils';
import { makeColumn, makeTable, pageOf, TABLE_FQN } from '../fixtures/table';
import { worker } from '../msw';
import { renderWithApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

/** In source (ordinal) order; alphabetically they come out otherwise. */
const COLUMNS: Column[] = (
  [
    ['zeta', DataType.Varchar],
    ['alpha', DataType.Timestamp],
    ['mike', DataType.Bigint],
    ['api_key', DataType.String],
    ['bravo', DataType.Int],
  ] as const
).map(([name, dataType], i) =>
  makeColumn(i + 1, {
    name,
    dataType,
    dataTypeDisplay: dataType.toLowerCase(),
    fullyQualifiedName: `${TABLE_FQN}.${name}`,
  })
);
const ALPHABETICAL = ['alpha', 'api_key', 'bravo', 'mike', 'zeta'];
const BY_DATA_TYPE = ['mike', 'bravo', 'api_key', 'alpha', 'zeta'];
const ORIGINAL = COLUMNS.map((c) => c.name);
const SERVER_SORT_KEYS: Record<string, 'name' | 'dataType'> = {
  displayName: 'name',
  dataType: 'dataType',
};

interface ColumnsRequest {
  path: string;
  params: URLSearchParams;
}

let requests: ColumnsRequest[] = [];

/** ColumnResource's list and search: sorted by `sortBy` in `sortOrder`. */
const serveSortedColumns = () => {
  requests = [];
  const respond = (request: Request) => {
    const url = new URL(request.url);
    const params = url.searchParams;
    requests.push({ path: url.pathname, params });
    // These columns carry no displayName, so the displayName sort is the name sort.
    const key =
      SERVER_SORT_KEYS[params.get('sortBy') ?? ''] ?? 'ordinalPosition';
    const q = params.get('q') ?? '';
    const sorted = COLUMNS.filter((c) => c.name.includes(q)).sort((a, b) =>
      String(a[key]).localeCompare(String(b[key]), undefined, {
        numeric: true,
      })
    );
    if (params.get('sortOrder') === 'desc') {
      sorted.reverse();
    }

    return HttpResponse.json(
      pageOf(sorted, {
        offset: Number(params.get('offset') ?? 0),
        limit: Number(params.get('limit') ?? 50),
      })
    );
  };

  worker.use(
    http.get('/api/v1/tables/name/:fqn/columns', ({ request }) =>
      respond(request)
    ),
    http.get('/api/v1/tables/name/:fqn/columns/search', ({ request }) =>
      respond(request)
    )
  );
};

const shownNames = () =>
  page
    .getByTestId('entity-table')
    .getByRole('row')
    .elements()
    .slice(1)
    .map((row) => row.getAttribute('data-row-key')?.split('.').pop());

const last = () => requests.at(-1)?.params;

const nameHeader = () =>
  page.getByRole('columnheader', { name: 'Name', exact: true });

const typeHeader = () => page.getByRole('columnheader', { name: /^Type/ });

const pickSort = async (
  option: 'sort-alphabetical' | 'sort-original-order'
) => {
  await userEvent.click(page.getByTestId('sort-dropdown'));
  await userEvent.click(page.getByTestId(option));
};

describe('Table Schema tab column sorting', suiteTimeout(120_000), () => {
  beforeEach(async () => {
    serveSortedColumns();
    renderWithApp(
      <GenericProvider<Table>
        data={makeTable({ columns: COLUMNS })}
        permissions={{ ...DEFAULT_ENTITY_PERMISSION, ViewAll: true }}
        type={EntityType.TABLE}
        onUpdate={async () => undefined}>
        <SchemaTable />
      </GenericProvider>,
      { url: `/table/${TABLE_FQN}`, path: '/table/:fqn/*' }
    );

    await expect
      .poll(shownNames, { timeout: scaled(60_000) })
      .toEqual(ALPHABETICAL);
  }, scaled(90_000));

  test('the Sort menu is on the schema tab and opens alphabetical first', async () => {
    await expect.element(page.getByTestId('sort-dropdown')).toBeVisible();
    expect(requests[0].params.get('sortBy')).toBe('displayName');
    expect(requests[0].params.get('sortOrder')).toBe('asc');
  });

  test('the Sort menu offers Alphabetical and Original Order', async () => {
    await userEvent.click(page.getByTestId('sort-dropdown'));

    await expect.element(page.getByTestId('sort-alphabetical')).toBeVisible();
    await expect.element(page.getByTestId('sort-original-order')).toBeVisible();

    await userEvent.keyboard('{Escape}');
  });

  test('Alphabetical asks for sortBy=displayName and lists the columns by name', async () => {
    await pickSort('sort-original-order');

    await expect.poll(shownNames).toEqual(ORIGINAL);

    await pickSort('sort-alphabetical');

    await expect.poll(shownNames).toEqual(ALPHABETICAL);
    expect(last()?.get('sortBy')).toBe('displayName');
    expect(last()?.get('sortOrder')).toBe('asc');
  });

  test('Original Order asks for sortBy=ordinalPosition and lists the source order', async () => {
    await pickSort('sort-original-order');

    await expect.poll(shownNames).toEqual(ORIGINAL);
    expect(last()?.get('sortBy')).toBe('ordinalPosition');
  });

  test('the Name header toggles descending and back to ascending', async () => {
    await expect
      .element(nameHeader())
      .toHaveAttribute('aria-sort', 'ascending');

    await userEvent.click(nameHeader());

    await expect.poll(shownNames).toEqual([...ALPHABETICAL].reverse());
    expect(last()?.get('sortOrder')).toBe('desc');

    await userEvent.click(nameHeader());

    await expect.poll(shownNames).toEqual(ALPHABETICAL);
    expect(last()?.get('sortOrder')).toBe('asc');
  });

  test('under Original Order the Name header shows no sort and switches to alphabetical', async () => {
    await pickSort('sort-original-order');

    await expect.poll(shownNames).toEqual(ORIGINAL);
    await expect.element(nameHeader()).toHaveAttribute('aria-sort', 'none');

    await userEvent.click(nameHeader());

    await expect.poll(shownNames).toEqual(ALPHABETICAL);
    expect(last()?.get('sortBy')).toBe('displayName');
    expect(last()?.get('sortOrder')).toBe('asc');
    await expect
      .element(nameHeader())
      .toHaveAttribute('aria-sort', 'ascending');
  });

  test('the Type header sorts by data type, toggles descending, and the Name header switches back', async () => {
    await userEvent.click(typeHeader());

    await expect.poll(shownNames).toEqual(BY_DATA_TYPE);
    expect(last()?.get('sortBy')).toBe('dataType');
    expect(last()?.get('sortOrder')).toBe('asc');

    await userEvent.click(typeHeader());

    await expect.poll(shownNames).toEqual([...BY_DATA_TYPE].reverse());
    expect(last()?.get('sortOrder')).toBe('desc');

    await userEvent.click(nameHeader());

    await expect.poll(shownNames).toEqual(ALPHABETICAL);
    expect(last()?.get('sortBy')).toBe('displayName');
    expect(last()?.get('sortOrder')).toBe('asc');
  });

  test('switching the sort field resets the order to ascending', async () => {
    await userEvent.click(nameHeader());

    await expect.poll(shownNames).toEqual([...ALPHABETICAL].reverse());

    await pickSort('sort-original-order');

    await expect.poll(shownNames).toEqual(ORIGINAL);
    expect(last()?.get('sortBy')).toBe('ordinalPosition');
    expect(last()?.get('sortOrder')).toBe('asc');
  });

  test('a column search keeps the chosen sort', async () => {
    await pickSort('sort-original-order');

    await expect.poll(shownNames).toEqual(ORIGINAL);

    await userEvent.fill(page.getByPlaceholder(/find in table/i), 'a');
    await userEvent.keyboard('{Enter}');

    await expect
      .poll(shownNames)
      .toEqual(['zeta', 'alpha', 'api_key', 'bravo']);
    expect(requests.at(-1)?.path).toMatch(/\/columns\/search$/);
    expect(last()?.get('q')).toBe('a');
    expect(last()?.get('sortBy')).toBe('ordinalPosition');
  });
});
