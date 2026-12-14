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
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { many, named } from '../../test/browser/fixtures/entities';
import {
  DASHBOARD_SERVICE,
  serveEmptyLists,
  serveEntities,
} from '../../test/browser/fixtures/hierarchy';
import {
  isListPage,
  queryFilterWildcards,
  serveList,
} from '../../test/browser/fixtures/paging';
import { worker } from '../../test/browser/msw';
import { networkIdle } from '../../test/browser/network';
import { describePaginatedList } from '../../test/browser/paginationContract';
import { renderApp } from '../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../test/browser/timeouts';

const items = many(40, (i) =>
  named('data_model', i, DASHBOARD_SERVICE.fullyQualifiedName)
);

describePaginatedList({
  name: 'Dashboard service › Data models',
  route: `/service/dashboardServices/${DASHBOARD_SERVICE.name}/data-model`,
  query: {},
  listPath: '/api/v1/dashboard/datamodels',
  isPageRequest: isListPage,
  items,
  itemLabel: (item) => item.displayName,
  search: { index: 'dashboardDataModel', urlParam: 'dataModel', term: 'pw' },
  deletedToggleTestId: 'show-deleted',
  sortColumn: 'Name',
  setup: () => {
    serveEntities([['/api/v1/services/dashboardServices', DASHBOARD_SERVICE]]);
    // Sibling tabs only need their counts here.
    serveEmptyLists(['/api/v1/dashboards']);
  },
});

describe(
  'Dashboard service › Data models search',
  suiteTimeout(120_000),
  () => {
    const plain = named('data_model', 1, DASHBOARD_SERVICE.fullyQualifiedName);
    const displayed = {
      ...named('data_model', 2, DASHBOARD_SERVICE.fullyQualifiedName),
      name: 'pw-dm-name-2',
      displayName: 'PwDMDisplay-2',
    };
    const mixedCase = {
      ...named('data_model', 3, DASHBOARD_SERVICE.fullyQualifiedName),
      name: 'PwDMName-3',
      displayName: 'PwDMName-3',
    };
    const models = [plain, displayed, mixedCase];

    /**
     * Answers the data model search the way the index does: a `*term*`
     * wildcard on the lowercase-normalized `name.keyword` or
     * `displayName.keyword` matches in any case.
     */
    const serveModelSearch = () => {
      const calls: URL[] = [];
      worker.use(
        http.get('/api/v1/search/query', ({ request }) => {
          const url = new URL(request.url);
          calls.push(url);
          const terms = Object.values(queryFilterWildcards(url)).map((v) =>
            v.replaceAll('*', '').toLowerCase()
          );
          const hits = models.filter((m) =>
            terms.some((term) =>
              [m.name, m.displayName].some((v) =>
                v.toLowerCase().includes(term)
              )
            )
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

    test.each([
      ['its display name', displayed.displayName, displayed],
      ['its mixed-case name as typed', mixedCase.name, mixedCase],
      ['its name in upper case', mixedCase.name.toUpperCase(), mixedCase],
      ['its name in lower case', mixedCase.name.toLowerCase(), mixedCase],
    ])('finds a data model by %s', async (_, term, model) => {
      serveEntities([
        ['/api/v1/services/dashboardServices', DASHBOARD_SERVICE],
      ]);
      serveEmptyLists(['/api/v1/dashboards']);
      serveList('/api/v1/dashboard/datamodels', models, isListPage);
      const searches = serveModelSearch();
      await renderApp(
        `/service/dashboardServices/${DASHBOARD_SERVICE.name}/data-model`
      );

      await expect
        .element(page.getByText(plain.displayName), { timeout: scaled(60_000) })
        .toBeVisible();

      await networkIdle();

      await userEvent.fill(page.getByTestId('searchbar'), term);

      // The term goes to the index as typed; the keyword normalizer, not the
      // page, makes the match case-insensitive.
      await expect
        .poll(() => {
          const sent = searches.at(-1);

          return sent && queryFilterWildcards(sent);
        })
        .toMatchObject({
          'displayName.keyword': `*${term}*`,
          'name.keyword': `*${term}*`,
        });
      expect(searches.at(-1)?.searchParams.get('index')).toBe(
        'dashboardDataModel'
      );
      await expect
        .element(page.getByRole('row').filter({ hasText: model.displayName }))
        .toBeVisible();
      await expect
        .element(page.getByRole('row').filter({ hasText: plain.displayName }))
        .not.toBeInTheDocument();
    });
  }
);
