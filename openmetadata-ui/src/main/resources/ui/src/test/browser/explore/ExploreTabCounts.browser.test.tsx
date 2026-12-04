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
 * Explore without a tab shows every entity type's count on its tab, and opens
 * the tab with the most matches. Real page; only the network is mocked. That
 * the counts and each tab's results agree on the real index is the search
 * server's concern (SearchCountConsistencyIT).
 */
import { describe, expect, test } from 'vitest';
import { page } from 'vitest/browser';
import { openExplore, serveExplore } from '../advanced-search/queryBuilder';
import { uid } from '../fixtures/entities';
import { makeTable } from '../fixtures/table';
import { scaled, suiteTimeout } from '../timeouts';

/** Entity type → its Explore tab, with the count the server reports. */
const TABS = [
  { entityType: 'table', tab: 'tables-tab', count: 3 },
  { entityType: 'topic', tab: 'topics-tab', count: 2 },
  { entityType: 'databaseSchema', tab: 'database schemas-tab', count: 1 },
  { entityType: 'glossaryTerm', tab: 'glossary terms-tab', count: 1 },
];

const TABLES = [1, 2, 3].map((i) =>
  makeTable({
    id: uid('7c1d2e3f', i),
    name: `customers_${i}`,
    fullyQualifiedName: `svc.db.schema.customers_${i}`,
  })
);

describe('Explore tab counts', suiteTimeout(90_000), () => {
  test('every tab shows its count and the busiest tab opens', async () => {
    const explore = serveExplore({
      corpus: { table: TABLES },
      counts: Object.fromEntries(
        TABS.map(({ entityType, count }) => [entityType, count])
      ),
    });
    await openExplore('/explore?search=customers');

    // The busiest tab opens with its results; its badge then shows their total.
    await expect
      .element(page.getByTestId('entity-header-display-name'), {
        timeout: scaled(30_000),
      })
      .toHaveLength(TABLES.length);
    await expect
      .element(page.getByTestId('tables-tab'))
      .toHaveAttribute('aria-selected', 'true');

    for (const { tab, count } of TABS) {
      await expect
        .element(page.getByTestId(tab).getByTestId('filter-count'))
        .toHaveTextContent(String(count));
    }

    expect(explore.counts.map((q) => q.get('q'))).toEqual(['customers']);
    expect(
      explore.searches
        .filter((q) => q.get('track_total_hits') === 'true')
        .map((q) => q.get('index'))
    ).toEqual(['table']);
  });
});
