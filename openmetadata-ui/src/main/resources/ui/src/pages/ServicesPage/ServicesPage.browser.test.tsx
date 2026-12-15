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
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { many, named } from '../../test/browser/fixtures/entities';
import { isListPage, serveList } from '../../test/browser/fixtures/paging';
import {
  queryFilterWildcards,
  serveWildcardSearch,
} from '../../test/browser/fixtures/search';
import { networkIdle } from '../../test/browser/network';
import { describePaginatedList } from '../../test/browser/paginationContract';
import { renderApp } from '../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../test/browser/timeouts';

const ROUTE = '/settings/services/databases';

const SERVICES = many(40, (i) => ({
  ...named('db_service', i),
  serviceType: 'Mysql',
  connection: { config: {} },
  owners: [],
  tags: [],
  deleted: false,
}));

describePaginatedList({
  name: 'Database services list',
  route: ROUTE,
  listPath: '/api/v1/services/databaseServices',
  isPageRequest: isListPage,
  items: SERVICES,
  itemLabel: (service) => service.displayName,
  sortColumn: 'Name',
});

describe('Database services list search', suiteTimeout(120_000), () => {
  test('a search sends name and display name wildcards to the services index and shows the hits', async () => {
    serveList('/api/v1/services/databaseServices', SERVICES, isListPage);
    const searches = serveWildcardSearch(SERVICES);
    await renderApp(ROUTE);
    const [match, other] = [SERVICES[6], SERVICES[0]];

    await expect
      .element(page.getByText(other.displayName), {
        timeout: scaled(60_000),
      })
      .toBeVisible();

    await networkIdle();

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
