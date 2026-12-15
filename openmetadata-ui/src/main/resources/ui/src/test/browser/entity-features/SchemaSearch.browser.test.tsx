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
 * playwright/e2e/Features/SchemaSearch.spec.ts: from the database services
 * list an admin searches a service, opens it, opens one of its databases and
 * searches that database's schemas. The schema search goes to the
 * databaseSchema index, scoped to the database, and lists the matching schema.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { DatabaseSchema } from '../../../generated/entity/data/databaseSchema';
import { serveEntity } from '../fixtures/entityPage';
import { serveEmptyLists } from '../fixtures/hierarchy';
import { ADMIN, servePersona } from '../fixtures/personas';
import { queryFilterWildcards } from '../fixtures/search';
import {
  makeDatabase,
  makeDatabaseSchema,
  makeDatabaseService,
} from '../fixtures/services';
import { worker } from '../msw';
import { currentUrl, renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const SERVICE = makeDatabaseService();
const OTHER_SERVICE = {
  ...makeDatabaseService(),
  id: '3d4b5c6e-0000-4000-8000-000000000099',
  name: 'pw_other_service',
  fullyQualifiedName: 'pw_other_service',
};
const DATABASE = makeDatabase();
// The spec's schema carries a display name, which the row links as well.
const SCHEMA: DatabaseSchema = {
  ...makeDatabaseSchema(),
  displayName: 'PW Schema',
};
const OTHER_SCHEMA: DatabaseSchema = {
  ...makeDatabaseSchema(),
  id: '3d4b5c6e-0000-4000-8000-000000000098',
  name: 'pw_unrelated',
  displayName: 'PW Unrelated',
  fullyQualifiedName: `${DATABASE.fullyQualifiedName}.pw_unrelated`,
};

type Named = { name: string; displayName?: string };

/** The search index answers each index's documents that match the name wildcards. */
const serveIndexSearch = (corpus: Record<string, Named[]>) => {
  const searches: URL[] = [];
  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const url = new URL(request.url);
      searches.push(url);
      const terms = Object.values(queryFilterWildcards(url)).map((value) =>
        value.replaceAll('*', '').toLowerCase()
      );
      const hits = (corpus[url.searchParams.get('index') ?? ''] ?? []).filter(
        (doc) =>
          terms.length === 0 ||
          terms.some((term) =>
            [doc.name, doc.displayName ?? ''].some((value) =>
              value.toLowerCase().includes(term)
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

  return searches;
};

const list = (data: unknown[]) =>
  HttpResponse.json({ data, paging: { total: data.length } });

describe('Schema search', suiteTimeout(90_000), () => {
  test('a schema search on the database page lists the matching schema', async () => {
    servePersona(ADMIN);
    const searches = serveIndexSearch({
      databaseService: [SERVICE, OTHER_SERVICE],
      databaseSchema: [SCHEMA, OTHER_SCHEMA],
    });
    serveEntity('services/databaseServices', SERVICE);
    serveEntity('databases', DATABASE);
    serveEmptyLists([
      '/api/v1/services/ingestionPipelines',
      '/api/v1/analytics/dataInsights/system/charts/listChartData',
    ]);
    worker.use(
      http.get('/api/v1/services/databaseServices', () =>
        list([SERVICE, OTHER_SERVICE])
      ),
      http.get('/api/v1/databases', () => list([DATABASE])),
      http.get('/api/v1/databaseSchemas', () => list([SCHEMA, OTHER_SCHEMA]))
    );

    await renderApp('/settings/services/databases', ADMIN.user);

    const serviceSearch = page.getByPlaceholder('Search Services');

    await expect
      .element(serviceSearch, { timeout: scaled(60_000) })
      .toBeVisible();
    // The other service must be listed first, or its absence below would pass
    // before the list has loaded.
    await expect
      .element(page.getByTestId(`service-name-${OTHER_SERVICE.name}`))
      .toBeVisible();

    await userEvent.fill(serviceSearch, SERVICE.name);

    await expect
      .element(page.getByTestId(`service-name-${OTHER_SERVICE.name}`))
      .not.toBeInTheDocument();

    await userEvent.click(page.getByTestId(`service-name-${SERVICE.name}`));

    await expect
      .element(page.getByTestId('entity-header-name'), {
        timeout: scaled(30_000),
      })
      .toHaveTextContent(SERVICE.name);

    await userEvent.click(page.getByTestId('databases'));
    await userEvent.click(
      page
        .getByTestId('table-container')
        .getByRole('link', { name: DATABASE.name, exact: true })
    );

    await expect
      .poll(currentUrl)
      .toBe(`/database/${DATABASE.fullyQualifiedName}`);

    const schemas = page.getByTestId('database-databaseSchemas');
    const schemaLink = (name: string) =>
      schemas
        .getByTestId('column-display-name')
        .getByRole('link', { name, exact: true });

    await expect
      .element(schemaLink(OTHER_SCHEMA.displayName ?? ''), {
        timeout: scaled(30_000),
      })
      .toBeVisible();

    const sent = searches.length;
    await userEvent.fill(page.getByTestId('searchbar'), SCHEMA.name);

    await expect
      .poll(() =>
        searches
          .slice(sent)
          .find((url) => url.searchParams.get('index') === 'databaseSchema')
      )
      .toBeDefined();

    const search = searches
      .slice(sent)
      .find((url) => url.searchParams.get('index') === 'databaseSchema');

    expect(queryFilterWildcards(search as URL)).toEqual({
      'displayName.keyword': `*${SCHEMA.name}*`,
      'name.keyword': `*${SCHEMA.name}*`,
    });
    expect(search?.searchParams.get('query_filter')).toContain(
      DATABASE.fullyQualifiedName
    );

    await expect.element(schemaLink(SCHEMA.displayName ?? '')).toBeVisible();
    await expect
      .element(schemaLink(OTHER_SCHEMA.displayName ?? ''))
      .not.toBeInTheDocument();
  });
});
