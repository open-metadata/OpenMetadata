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
 * playwright/e2e/Features/ExploreSortOrderFilter.spec.ts: for every Data
 * Assets type, filtering by it and sorting Name "A to Z" sends the sort with
 * the type's filter, labels the sort "Name" and shows the cards in the order
 * the server returned them; the documents are served out of A-to-Z order, so
 * a page that re-sorted them itself would fail. playwright/e2e/Features/ExploreColumnsSortLabel.spec.ts: the Columns
 * tab replaces the default sort it cannot offer with its own, and keeps a
 * valid one from the URL, in the request and in the label alike. Real page;
 * only the network is mocked. That the server sorts by `displayName.keyword`
 * is the search server's concern (ExploreQuickFilterIT
 * nameSortOrdersEachDataAssetTypeByDisplayName and
 * nameSortOrdersColumnsByDisplayName).
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { openExplore, serveExplore } from '../advanced-search/queryBuilder';
import { uid } from '../fixtures/entities';
import { worker } from '../msw';
import { scaled, suiteTimeout } from '../timeouts';

/** playwright/constant/explore.ts DATA_ASSETS_SORT. */
const DATA_ASSETS_SORT = [
  { name: 'Table', filter: 'table' },
  { name: 'Column', filter: 'tableColumn' },
  { name: 'Database', filter: 'database' },
  { name: 'Database Schema', filter: 'databaseSchema' },
  { name: 'Dashboard', filter: 'dashboard' },
  { name: 'Dashboard Data Model', filter: 'dashboardDataModel' },
  { name: 'Pipeline', filter: 'pipeline' },
  { name: 'Topic', filter: 'topic' },
  { name: 'ML Model', filter: 'mlmodel' },
  { name: 'Container', filter: 'container' },
  { name: 'Search Index', filter: 'searchIndex' },
  { name: 'API Endpoint', filter: 'apiEndpoint' },
  { name: 'API Collection', filter: 'apiCollection' },
  { name: 'Stored Procedure', filter: 'storedProcedure' },
  { name: 'Glossary Term', filter: 'glossaryTerm' },
  { name: 'Tags', filter: 'tag' },
  { name: 'Metrics', filter: 'metric' },
];

/** Documents of one type, in the order given. */
const docsOf = (entityType: string, prefix: string, names: string[]) =>
  names.map((name, i) => ({
    id: uid(prefix, i + 1),
    name,
    displayName: name,
    fullyQualifiedName: `svc.db.schema.${name}`,
    entityType,
    // A tag always belongs to a classification; its card links to it.
    ...(entityType === 'tag' && {
      classification: { name: 'svc', fullyQualifiedName: 'svc' },
    }),
  }));

/** The summary panel opens the first result by its FQN. */
const serveDocs = (docs: { fullyQualifiedName: string }[]) =>
  worker.use(
    // `*` spans nested endpoints such as dashboard/datamodels.
    http.get('/api/v1/*/name/:fqn', ({ params }) => {
      const doc = docs.find((d) => d.fullyQualifiedName === params.fqn);

      return doc
        ? HttpResponse.json(doc)
        : HttpResponse.json({ code: 404 }, { status: 404 });
    })
  );

const menu = () => page.getByTestId('drop-down-menu');
const sortLabel = () => page.getByTestId('sorting-dropdown-label');
const shown = () =>
  page
    .getByTestId('entity-header-display-name')
    .elements()
    .map((name) => name.textContent);

describe('Explore sort', suiteTimeout(90_000), () => {
  test.each(DATA_ASSETS_SORT)(
    '$name: Name A to Z sends the sort with the type filter and shows the served order',
    async ({ filter }) => {
      // The search index lower-cases entityType.keyword terms.
      const key = filter.toLowerCase();
      // Out of A-to-Z order on purpose: the cards must follow the server's
      // order, not one the page computes.
      const docs = docsOf(filter, '8d9e0f1a', [
        `gamma_${key}`,
        `alpha_${key}`,
        `Beta_${key}`,
      ]);
      serveDocs(docs);
      const explore = serveExplore({
        corpus: { dataAsset: docs },
        buckets: {
          'entityType.keyword': DATA_ASSETS_SORT.map((type) => ({
            key: type.filter.toLowerCase(),
          })),
        },
      });
      await openExplore();

      await userEvent.click(page.getByTestId('search-dropdown-Data Assets'));
      await userEvent.click(menu().getByTestId(key));

      await expect
        .element(menu().getByTestId(key))
        .toHaveAttribute('aria-checked', 'true');

      await userEvent.keyboard('{Escape}');

      await expect
        .element(page.getByTestId(`query-chip-entityType.keyword-${key}`))
        .toBeVisible();

      const from = explore.searches.length;
      await userEvent.click(sortLabel());
      await userEvent.click(
        page
          .getByRole('group', { name: 'Name' })
          .getByRole('menuitemradio', { name: 'A to Z' })
      );

      await expect
        .poll(() =>
          explore.searches
            .slice(from)
            .some(
              (q) =>
                q.get('index') === 'dataAsset' &&
                q.get('sort_field') === 'displayName.keyword' &&
                q.get('sort_order') === 'asc' &&
                (q.get('query_filter') ?? '').includes(
                  JSON.stringify({ term: { 'entityType.keyword': key } })
                )
            )
        )
        .toBe(true);
      await expect.element(sortLabel()).toHaveTextContent('Name');
      await expect.poll(() => shown()).toEqual(docs.map((d) => d.displayName));

      await userEvent.click(page.getByTestId('clear-all-chips'));

      await expect
        .element(page.getByTestId(`query-chip-entityType.keyword-${key}`))
        .not.toBeInTheDocument();
    }
  );

  test.each([
    { sort: undefined, field: 'displayName.keyword', label: 'Name' },
    { sort: 'updatedAt', field: 'updatedAt', label: 'Last Updated' },
  ])(
    'the Columns tab with sort=$sort sorts by $field and labels it $label',
    async ({ sort, field, label }) => {
      const columns = docsOf('tableColumn', '9e0f1a2b', ['id', 'order_id']);
      serveDocs(columns);
      const explore = serveExplore({
        corpus: { tableColumn: columns },
        counts: { tableColumn: columns.length },
      });
      await openExplore(
        `/explore/columns?${new URLSearchParams({
          search: 'id',
          ...(sort ? { sort } : {}),
        })}`
      );

      await expect
        .poll(
          () =>
            explore.searches.some(
              (q) =>
                q.get('index') === 'tableColumn' &&
                q.get('track_total_hits') === 'true'
            ),
          { timeout: scaled(30_000) }
        )
        .toBe(true);

      expect(
        explore.searches
          .filter((q) => q.get('index') === 'tableColumn')
          .map((q) => q.get('sort_field'))
      ).toEqual([field]);

      await expect.element(sortLabel()).toHaveTextContent(label);
    }
  );
});
