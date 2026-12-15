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
 * playwright/e2e/Flow/ExploreAggregationCountsMatching.spec.ts: a search from
 * Explore without a tab shows every entity type's count on its tab, opens the
 * tab with the most matches, and each tab asks for its own first page. Real
 * page; only the network is mocked. That the counts and each tab's results
 * agree on the real index is the search server's concern
 * (SearchCountConsistencyIT).
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { openExplore, serveExplore } from '../advanced-search/queryBuilder';
import { uid } from '../fixtures/entities';
import { makeTable } from '../fixtures/table';
import { worker } from '../msw';
import { scaled, suiteTimeout } from '../timeouts';

const docs = (prefix: string, entityType: string, count: number) =>
  Array.from({ length: count }, (_, i) => {
    const name = `customers_${entityType}_${i + 1}`;

    return {
      id: uid(prefix, i + 1),
      name,
      displayName: name,
      fullyQualifiedName: `svc.db.${name}`,
      entityType,
    };
  });

/**
 * Entity type → its Explore tab and results. Database Schemas has the most
 * matches, so it opens rather than Tables, the first tab.
 */
const TABS: {
  entityType: string;
  tab: string;
  docs: { name: string; fullyQualifiedName?: string }[];
}[] = [
  {
    entityType: 'databaseSchema',
    tab: 'database schemas-tab',
    docs: docs('7c1d2e30', 'databaseSchema', 2),
  },
  {
    entityType: 'table',
    tab: 'tables-tab',
    docs: [
      makeTable({
        id: uid('7c1d2e3f', 1),
        name: 'customers_table_1',
        displayName: 'customers_table_1',
        fullyQualifiedName: 'svc.db.schema.customers_table_1',
      }),
    ],
  },
  {
    entityType: 'topic',
    tab: 'topics-tab',
    docs: docs('7c1d2e31', 'topic', 1),
  },
];

const shown = () =>
  page
    .getByTestId('entity-header-display-name')
    .elements()
    .map((name) => name.textContent);

/** A tab's first page of results, as Explore asks for it. */
const isFirstPage = (q: URLSearchParams, index: string) =>
  q.get('index') === index &&
  q.get('q') === 'customers' &&
  q.get('track_total_hits') === 'true' &&
  q.get('size') === '15' &&
  q.get('from') === '0';

describe('Explore tab counts', suiteTimeout(90_000), () => {
  test('every tab shows its count, the busiest opens and each tab searches its own index', async () => {
    const explore = serveExplore({
      corpus: Object.fromEntries(TABS.map((t) => [t.entityType, t.docs])),
      counts: Object.fromEntries(
        TABS.map((t) => [t.entityType, t.docs.length])
      ),
    });
    // The summary panel opens each tab's first result.
    const all = TABS.flatMap((t) => t.docs);
    worker.use(
      http.get('/api/v1/:endpoint/name/:fqn', ({ params }) => {
        const doc = all.find((d) => d.fullyQualifiedName === params.fqn);

        return doc
          ? HttpResponse.json(doc)
          : HttpResponse.json({ code: 404 }, { status: 404 });
      })
    );
    await openExplore('/explore?search=customers');

    const [busiest, ...others] = TABS;

    await expect
      .poll(() => shown(), { timeout: scaled(30_000) })
      .toEqual(busiest.docs.map((d) => d.name));
    await expect
      .element(page.getByTestId(busiest.tab))
      .toHaveAttribute('aria-selected', 'true');

    for (const { tab, docs: tabDocs } of TABS) {
      await expect
        .element(page.getByTestId(tab).getByTestId('filter-count'))
        .toHaveTextContent(String(tabDocs.length));
    }

    expect(explore.counts.map((q) => q.get('q'))).toEqual(['customers']);
    expect(
      explore.searches.filter((q) => q.get('track_total_hits') === 'true')
    ).toEqual([
      expect.toSatisfy((q: URLSearchParams) =>
        isFirstPage(q, busiest.entityType)
      ),
    ]);

    for (const { entityType, tab, docs: tabDocs } of others) {
      const from = explore.searches.length;
      await userEvent.click(page.getByTestId(tab));

      await expect
        .element(page.getByTestId(tab))
        .toHaveAttribute('aria-selected', 'true');
      await expect
        .poll(() =>
          explore.searches.slice(from).some((q) => isFirstPage(q, entityType))
        )
        .toBe(true);
      await expect.poll(() => shown()).toEqual(tabDocs.map((d) => d.name));
    }
  });
});
