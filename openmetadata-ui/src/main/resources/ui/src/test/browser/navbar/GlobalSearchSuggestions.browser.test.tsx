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
 * The navbar search's suggestions: they ask for live assets only
 * (playwright/e2e/Flow/ExploreDiscovery.spec.ts), and a column suggestion
 * names the column and its table and opens the column on the table page
 * (playwright/e2e/Features/GlobalSearchSuggestions.spec.ts). Real search bar
 * and page; only the network is mocked. Which documents match is the search
 * server's concern (SearchResourceIT, ColumnSearchIndexIT).
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import AuthenticatedAppRouter from '../../../components/AppRouter/AuthenticatedAppRouter';
import { GlobalSearchBar } from '../../../components/GlobalSearchBar/GlobalSearchBar';
import { Column } from '../../../generated/entity/data/table';
import { openExplore, serveExplore } from '../advanced-search/queryBuilder';
import {
  ChildServer,
  entityConfig,
  servePickers,
} from '../entity-matrix/entityMatrix';
import { serveEntity } from '../fixtures/entityPage';
import { ADMIN, servePersona } from '../fixtures/personas';
import { serveSearch } from '../fixtures/search';
import { makeTable, TABLE_FQN } from '../fixtures/table';
import { EMPTY_LIST, worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

// Natural-language search is off, as on a server without it configured.
const serveNlqOff = () =>
  worker.use(
    http.get('/api/v1/system/search/nlq', () => HttpResponse.json(false))
  );

const box = () => page.getByTestId('global-search-suggestion-box');

describe('Global search suggestions', suiteTimeout(90_000), () => {
  test('ask for live assets only', async () => {
    const table = { ...makeTable(), entityType: 'table' };
    const queries = serveSearch({ dataAsset: [table] });
    serveNlqOff();
    await renderApp('/my-data', undefined, { router: <GlobalSearchBar /> });
    const search = page.getByTestId('searchBox');

    await expect.element(search, { timeout: scaled(60_000) }).toBeVisible();

    await userEvent.fill(search, table.name);

    // The bar searches 400 ms after the last keystroke.
    await expect
      .element(box().getByTestId('data-name'))
      .toHaveTextContent(table.name);

    const sent = queries.filter((q) => q.get('q')?.includes(table.name));

    expect(sent.map((q) => [q.get('index'), q.get('deleted')])).toEqual([
      ['dataAsset', 'false'],
    ]);
  });

  test('a column suggestion opens the column on its table page', async () => {
    serveNlqOff();
    serveExplore();
    // The table page the suggestion leads to, served as the entity matrix does.
    const config = entityConfig('Table');
    servePickers();
    const server = serveEntity(config.endpoint, config.make(), {
      ...ADMIN.user,
      type: 'user',
    });
    servePersona(ADMIN, () => server.current());
    const child = config.serveExtras(server) as ChildServer;
    // Start elsewhere, as a user does: the click is then the table page's first load.
    await openExplore('/explore', ADMIN.user, {
      router: (
        <>
          <GlobalSearchBar />
          <AuthenticatedAppRouter />
        </>
      ),
    });
    const column = child.current() as Column;
    const suggestion = {
      id: '4e5f6a7b-0000-4000-8000-000000000001',
      name: column.name,
      displayName: column.name,
      fullyQualifiedName: column.fullyQualifiedName,
      entityType: 'tableColumn',
      table: { fullyQualifiedName: TABLE_FQN },
    };
    const columnPages: string[] = [];
    worker.use(
      // Only the navbar's search; the page's own pickers keep their handler.
      http.get('/api/v1/search/query', ({ request }) => {
        const params = new URL(request.url).searchParams;
        if (
          params.get('index') !== 'dataAsset' ||
          !params.get('q')?.includes(column.name)
        ) {
          return undefined;
        }

        return HttpResponse.json({
          hits: {
            total: { value: 1 },
            hits: [{ _index: 'column_search_index', _source: suggestion }],
          },
          aggregations: {},
        });
      }),
      // The column panel's data quality tab.
      http.get('/api/v1/dataQuality/testCases', () =>
        HttpResponse.json(EMPTY_LIST)
      ),
      // Recorded on the way to the served handler.
      http.get('/api/v1/tables/name/:fqn/columns', ({ request }) => {
        columnPages.push(request.url);
      })
    );

    await userEvent.fill(page.getByTestId('searchBox'), column.name);
    const item = box()
      .getByTestId('group-tableColumn')
      .getByTestId(`${TABLE_FQN.split('.')[0]}-${column.name}`);

    await expect.element(item).toHaveTextContent(column.name);
    await expect
      .element(item)
      .toHaveTextContent(column.fullyQualifiedName ?? '');

    expect(columnPages).toEqual([]);

    await userEvent.click(item.getByTestId('data-name'));

    // The table page's lazy chunks load cold on this first visit.
    await expect
      .element(
        page
          .getByRole('dialog')
          .getByTestId('entity-link')
          .filter({ hasText: column.name }),
        { timeout: scaled(60_000) }
      )
      .toBeVisible();
    // The page lists the table's columns once it is up.
    await expect.poll(() => columnPages.length).toBeGreaterThan(0);
  });
});
