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
 * playwright/e2e/Features/ExploreQueryBar.spec.ts: the Explore query bar.
 * It is always on screen and shows the browse placeholder when empty; a Data
 * Assets quick filter survives a tree click, both stack as removable chips,
 * removing the browse chip keeps the filter chip and Clear empties the query
 * (chips, `browsePath` and `quickFilter`); a picked asset type grays out the
 * tree categories that cannot hold it. Real page; only the network is mocked.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { useSearchStore } from '../../../hooks/useSearchStore';
import {
  Explore,
  isResultsSearch,
  openExplore,
  queryFilterOf,
  serveExplore,
} from '../advanced-search/queryBuilder';
import { many, uid } from '../fixtures/entities';
import { makeTable } from '../fixtures/table';
import { worker } from '../msw';
import { currentUrl } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const serve = () =>
  serveExplore({
    corpus: {
      dataAsset: many(2, (i) =>
        makeTable({
          id: uid('5c6d7e8f', i),
          name: `qb_orders_${i}`,
          displayName: `qb_orders_${i}`,
          fullyQualifiedName: `svc.db.schema.qb_orders_${i}`,
        })
      ),
    },
    buckets: {
      'entityType.keyword': [
        { key: 'table', count: 2 },
        { key: 'dashboard', count: 1 },
      ],
    },
    aggregations: () => ({
      entityType: [
        { key: 'table', doc_count: 2 },
        { key: 'dashboard', doc_count: 1 },
      ],
      serviceType: [{ key: 'mysql', doc_count: 2 }],
    }),
  });

const term = (type: string) => ({ term: { 'entityType.keyword': type } });
const TABLE_CLAUSE = { bool: { should: [term('table')] } };
const TABLE_ONLY = JSON.stringify({
  query: { bool: { must: [TABLE_CLAUSE] } },
});
/** The Databases category's browse clause: every type it holds. */
const DATABASES_CLAUSE = {
  bool: {
    should: [
      'database',
      'databaseschema',
      'storedprocedure',
      'table',
      'tablecolumn',
    ].map(term),
  },
};
const BOTH_FILTERS = JSON.stringify({
  query: { bool: { must: [TABLE_CLAUSE, DATABASES_CLAUSE] } },
});

const menu = () => page.getByTestId('drop-down-menu');
const tableChip = () => page.getByTestId('query-chip-entityType.keyword-table');
const browseChip = () => page.getByTestId('browse-chip-entityType');
const treeRow = (title: string) =>
  page
    .getByTestId('explore-tree')
    .getByRole('row')
    .filter({ has: page.getByTestId(`explore-tree-title-${title}`) });
const urlParam = (key: string) =>
  new URLSearchParams(currentUrl().split('?')[1] ?? '').get(key);

/** The `query_filter` of the last results search sent since `from`, as text. */
const lastFilterSince = (explore: Explore, from: number) =>
  JSON.stringify(
    queryFilterOf(
      explore.searches.slice(from).filter(isResultsSearch).at(-1) ??
        new URLSearchParams()
    )
  );

const open = async () => {
  const explore = serve();
  await openExplore();

  await expect
    .element(page.getByTestId('explore-tree-title-Databases'), {
      timeout: scaled(30_000),
    })
    .toBeVisible();

  return explore;
};

/** Picks Table in the Data Assets quick filter (applied on pick) and closes it. */
const pickTable = async (explore: Explore) => {
  const from = explore.searches.length;
  await userEvent.click(page.getByTestId('search-dropdown-Data Assets'));
  await userEvent.click(menu().getByTestId('table'));

  await expect
    .element(menu().getByTestId('table'))
    .toHaveAttribute('aria-checked', 'true');

  await userEvent.keyboard('{Escape}');

  await expect.element(menu()).not.toBeInTheDocument();
  await expect.element(tableChip()).toBeVisible();
  await expect.poll(() => lastFilterSince(explore, from)).toBe(TABLE_ONLY);
};

describe('Explore query bar', suiteTimeout(90_000), () => {
  test('is on screen and shows the browse placeholder when empty', async () => {
    await open();

    await expect
      .element(page.getByTestId('explore-query-filter-chips'))
      .toBeVisible();
    await expect
      .element(page.getByTestId('query-bar-empty-text'))
      .toBeVisible();
    expect(urlParam('browsePath')).toBeNull();
    expect(urlParam('quickFilter')).toBeNull();
  });

  test('a filter survives a tree click, both stack as removable chips and Clear empties the query', async () => {
    const explore = await open();
    await pickTable(explore);

    const browsed = explore.searches.length;
    await userEvent.click(page.getByTestId('explore-tree-title-Databases'));

    await expect.element(browseChip()).toBeVisible();
    await expect.element(tableChip()).toBeVisible();
    await expect
      .element(page.getByTestId('clear-filters'))
      .not.toBeInTheDocument();
    await expect.poll(() => urlParam('browsePath')).toBeTruthy();
    expect(urlParam('quickFilter')).toContain('table');
    // The search after the tree click ANDs the type chip with the Databases browse clause.
    await expect
      .poll(() => lastFilterSince(explore, browsed))
      .toBe(BOTH_FILTERS);

    const removed = explore.searches.length;
    await userEvent.click(page.getByTestId('remove-browse-chip-entityType'));

    await expect.element(browseChip()).not.toBeInTheDocument();
    await expect.element(tableChip()).toBeVisible();
    await expect.poll(() => urlParam('browsePath')).toBeNull();
    expect(urlParam('quickFilter')).toContain('table');
    await expect.poll(() => lastFilterSince(explore, removed)).toBe(TABLE_ONLY);

    await userEvent.click(page.getByTestId('clear-all-chips'));

    await expect.element(tableChip()).not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('query-bar-empty-text'))
      .toBeVisible();
    await expect
      .element(page.getByTestId('explore-query-filter-chips'))
      .toBeVisible();
    await expect.poll(() => urlParam('quickFilter')).toBeNull();
    expect(urlParam('browsePath')).toBeNull();
  });

  test('picking Table as the asset type disables Dashboards but not Databases', async () => {
    const explore = await open();
    await pickTable(explore);

    await expect
      .element(treeRow('Dashboards'))
      .toHaveAttribute('aria-disabled', 'true');
    await expect
      .element(treeRow('Databases'))
      .not.toHaveAttribute('aria-disabled', 'true');
  });

  // Enter in the search modal with NLQ on opens the same Explore URL, so only
  // the search mode changes; Explore must still run the query as NLQ.
  test('turning NLQ on runs the same query as natural-language search', async () => {
    const nlqQueries: string[] = [];
    worker.use(
      http.get('/api/v1/hybrid/nlq/search', ({ request }) => {
        nlqQueries.push(new URL(request.url).searchParams.get('q') ?? '');

        return HttpResponse.json({
          hits: { hits: [], total: { value: 0 } },
          aggregations: {},
        });
      })
    );
    const explore = serve();
    await openExplore('/explore?search=qb_orders');

    await expect
      .poll(() => explore.searches.some((q) => q.get('q') === 'qb_orders'))
      .toBe(true);

    useSearchStore.setState({ isNLPEnabled: true, isNLPActive: true });

    await expect.poll(() => nlqQueries).toContain('qb_orders');
  });
});
