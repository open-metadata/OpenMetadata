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
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Table } from '../../generated/entity/data/table';
import { many, named } from '../../test/browser/fixtures/entities';
import {
  DATABASE,
  DB_SERVICE,
  SCHEMA,
  serveEmptyLists,
  serveEntities,
} from '../../test/browser/fixtures/hierarchy';
import { isListPage, serveList } from '../../test/browser/fixtures/paging';
import { networkIdle } from '../../test/browser/network';
import { describePaginatedList } from '../../test/browser/paginationContract';
import { renderApp } from '../../test/browser/renderWithApp';
import { scaled } from '../../test/browser/timeouts';

const tables: Table[] = many(40, (i) => ({
  ...named('table', i, SCHEMA.fullyQualifiedName),
  columns: [],
  databaseSchema: SCHEMA,
}));

const ROUTE = `/databaseSchema/${SCHEMA.fullyQualifiedName}`;

const serveSchema = () => {
  serveEntities([
    ['/api/v1/databaseSchemas', SCHEMA],
    ['/api/v1/databases', DATABASE],
    ['/api/v1/services/databaseServices', DB_SERVICE],
  ]);
  serveEmptyLists(['/api/v1/storedProcedures']);
};

describePaginatedList({
  name: 'Database schema › Tables',
  route: ROUTE,
  query: { showDeletedTables: 'false' },
  listPath: '/api/v1/tables',
  // The page also asks for limit=0 just to read the total.
  isPageRequest: isListPage,
  items: tables,
  itemLabel: (t) => t.displayName ?? t.name,
  search: { index: 'table', urlParam: 'schema', term: 'pw' },
  deletedToggleTestId: 'show-deleted',
  sortColumn: 'Name',
  sortsOnServer: true,
  setup: serveSchema,
});

describe('Database schema › Tables page size', () => {
  test(
    'a page size picked on the list is used the next time the schema is opened',
    async () => {
      serveSchema();
      const list = serveList('/api/v1/tables', tables, isListPage);
      const dropdown = page.getByTestId('page-size-selection-dropdown');
      const screen = await renderApp(ROUTE);

      await expect
        .element(page.getByText(tables[0].displayName ?? ''), {
          timeout: scaled(60_000),
        })
        .toBeVisible();
      await expect.element(dropdown).toHaveTextContent('15 / Page');

      await userEvent.click(dropdown);
      await userEvent.click(page.getByRole('menuitem', { name: '25 / Page' }));

      await expect
        .poll(() => list.at(-1)?.searchParams.get('limit'))
        .toBe('25');

      // Opening the schema again from a link, with no page size in its
      // URL, uses the saved size.
      await networkIdle();
      const before = list.length;
      await screen.unmount();
      await renderApp(ROUTE);

      await expect.element(dropdown).toHaveTextContent('25 / Page');
      await expect.poll(() => list.length).toBeGreaterThan(before);
      expect(list.at(-1)?.searchParams.get('limit')).toBe('25');
      await expect
        .element(page.getByText(tables[24].displayName ?? ''))
        .toBeVisible();
    },
    scaled(120_000)
  );
});
