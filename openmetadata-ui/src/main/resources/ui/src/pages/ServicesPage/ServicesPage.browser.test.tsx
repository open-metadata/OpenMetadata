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
 * The database services list in settings: sorting by name and searching by
 * name or display name. Replaces the Services page tests of
 * Features/TableSorting.spec.ts and Features/TableSearch.spec.ts.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { many, named } from '../../test/browser/fixtures/entities';
import {
  isListPage,
  queryFilterWildcards,
  serveList,
} from '../../test/browser/fixtures/paging';
import { worker } from '../../test/browser/msw';
import { networkIdle } from '../../test/browser/network';
import { renderApp } from '../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../test/browser/timeouts';

const ROUTE = '/settings/services/databases';

const SERVICES = many(20, (i) => ({
  ...named('db_service', i),
  serviceType: 'Mysql',
  connection: { config: {} },
  owners: [],
  tags: [],
  deleted: false,
}));

/**
 * Serves the services search the way the index does: a `*term*` wildcard on
 * the lowercase-normalized `name.keyword` / `displayName.keyword`.
 */
const serveServiceSearch = () => {
  const calls: URL[] = [];
  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const url = new URL(request.url);
      calls.push(url);
      const term = (queryFilterWildcards(url)['name.keyword'] ?? '')
        .replaceAll('*', '')
        .toLowerCase();
      const hits = SERVICES.filter((s) =>
        [s.name, s.displayName].some((v) => v.toLowerCase().includes(term))
      );

      return HttpResponse.json({
        hits: {
          total: { value: hits.length, relation: 'eq' },
          hits: hits.map((source, i) => ({
            _index: url.searchParams.get('index'),
            _id: String(i),
            _source: source,
          })),
        },
        aggregations: {},
      });
    })
  );

  return calls;
};

// Page 1 is served rotated (5..14 then 0..4), so the served, ascending and
// descending orders all differ.
const PAGE_ONE = SERVICES.slice(0, 15);
const ROTATED = [...PAGE_ONE.slice(5), ...PAGE_ONE.slice(0, 5)];
const nameOrder = (services: typeof SERVICES) =>
  services.map((service) => service.displayName);

const openServices = async () => {
  const list = serveList(
    '/api/v1/services/databaseServices',
    [...ROTATED, ...SERVICES.slice(15)],
    isListPage
  );
  const searches = serveServiceSearch();
  await renderApp(ROUTE);

  await expect
    .element(page.getByText(SERVICES[0].displayName), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  await networkIdle();

  return { list, searches };
};

const shown = () =>
  Array.from(document.querySelectorAll('tbody tr[data-row-key]')).map(
    (row) =>
      nameOrder(PAGE_ONE).find((name) => row.textContent?.includes(name)) ?? ''
  );

describe('Database services list', suiteTimeout(120_000), () => {
  test('sorting by Name orders the page ascending, descending, then as served', async () => {
    const { list } = await openServices();
    const header = page.getByRole('columnheader', { name: /^Name/ });
    const served = list.length;

    await expect.poll(shown).toEqual(nameOrder(ROTATED));

    await userEvent.click(header);

    await expect.element(header).toHaveAttribute('aria-sort', 'ascending');
    await expect.poll(shown).toEqual(nameOrder(PAGE_ONE));

    await userEvent.click(header);

    await expect.element(header).toHaveAttribute('aria-sort', 'descending');
    await expect.poll(shown).toEqual(nameOrder(PAGE_ONE).reverse());

    await userEvent.click(header);

    await expect.element(header).not.toHaveAttribute('aria-sort', /cending/);
    await expect.poll(shown).toEqual(nameOrder(ROTATED));
    expect(list.length).toBe(served);
  });

  test('a search matches name and display name and lists only the matching services', async () => {
    const { searches } = await openServices();
    const [match, other] = [SERVICES[6], SERVICES[0]];

    await userEvent.fill(page.getByTestId('searchbar'), 'db_service_07');

    await expect
      .poll(() => {
        const sent = searches.at(-1);

        return sent && queryFilterWildcards(sent);
      })
      .toEqual({
        'name.keyword': '*db_service_07*',
        'displayName.keyword': '*db_service_07*',
      });
    expect(searches.at(-1)?.searchParams.get('index')).toBe('databaseService');
    await expect.element(page.getByText(match.displayName)).toBeVisible();
    await expect
      .element(page.getByText(other.displayName))
      .not.toBeInTheDocument();
  });
});
