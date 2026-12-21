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
 * playwright/e2e/Features/ExploreUrlState.spec.ts, tests 2-6: Explore keeps
 * its state in the URL. Composed quick filters and a browse location survive
 * a remount at the same URL, an asset type grays out the tree categories that
 * cannot hold it, an impossible deep-linked filter shows the empty state and
 * Clear All brings the results back, and a tree click keeps the paging params. Real page;
 * only the network is mocked. Which documents a filter matches is the search
 * server's concern (ExploreQuickFilterIT).
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  isResultsSearch,
  openExplore,
  queryFilterOf,
  serveExplore,
} from '../advanced-search/queryBuilder';
import { many, uid } from '../fixtures/entities';
import { makeTable } from '../fixtures/table';
import { worker } from '../msw';
import { scaled, suiteTimeout } from '../timeouts';

const tables = (count: number) =>
  many(count, (i) =>
    makeTable({
      id: uid('3e4f5a6b', i),
      name: `orders_${i}`,
      displayName: `orders_${i}`,
      fullyQualifiedName: `svc.db.schema.orders_${i}`,
    })
  );

/** What the tree reads: one category per root it must show, one service under Databases. */
const treeAggregations = () => ({
  entityType: [
    { key: 'table', doc_count: 2 },
    { key: 'dashboard', doc_count: 1 },
  ],
  serviceType: [{ key: 'mysql', doc_count: 2 }],
});

const serve = (docs = tables(2)) =>
  serveExplore({
    corpus: { dataAsset: docs },
    buckets: {
      'tier.tagFQN': [{ key: 'tier.tier1', count: 1 }],
      'entityType.keyword': [
        { key: 'table', count: 2 },
        { key: 'dashboard', count: 1 },
      ],
    },
    aggregations: treeAggregations,
  });

/** A results page (not a count); without a filter it carries no `query_filter`. */
const isPageSearch = (q: URLSearchParams) =>
  q.get('track_total_hits') === 'true' && q.get('size') !== '0';
const menu = () => page.getByTestId('drop-down-menu');
const tierChip = () => page.getByTestId('query-chip-tier.tagFQN-tier.tier1');
const typeChip = (type: string) =>
  page.getByTestId(`query-chip-entityType.keyword-${type}`);
const treeRow = (title: string) =>
  page
    .getByTestId('explore-tree')
    .getByRole('row')
    .filter({ has: page.getByTestId(`explore-tree-title-${title}`) });
const selectedRow = () =>
  page.getByTestId('explore-tree').getByRole('row', { selected: true });
const url = () => globalThis.location.pathname + globalThis.location.search;
const urlParam = (key: string) =>
  new URLSearchParams(globalThis.location.search).get(key);

/** Picks `option` in a quick filter (applied on pick) and closes it. */
const pickQuickFilter = async (label: string, option: string) => {
  await userEvent.click(page.getByTestId(`search-dropdown-${label}`));
  await userEvent.click(menu().getByTestId(option));

  await expect
    .element(menu().getByTestId(option))
    .toHaveAttribute('aria-checked', 'true');

  await userEvent.keyboard('{Escape}');

  await expect.element(menu()).not.toBeInTheDocument();
};

const waitForTree = () =>
  expect
    .element(page.getByTestId('explore-tree-title-Databases'), {
      timeout: scaled(30_000),
    })
    .toBeVisible();

describe('Explore URL state', suiteTimeout(90_000), () => {
  test('composed filters survive a remount at the same URL', async () => {
    serve();
    const screen = await openExplore();
    await pickQuickFilter('Tier', 'tier.tier1');
    await pickQuickFilter('Data Assets', 'table');

    await expect.element(tierChip()).toBeVisible();
    await expect.element(typeChip('table')).toBeVisible();

    const filtered = url();

    expect(urlParam('quickFilter')).toContain('tier.tier1');

    await screen.unmount();
    const explore = serve();
    await openExplore(filtered);

    await expect.element(tierChip()).toBeVisible();
    await expect.element(typeChip('table')).toBeVisible();
    await expect
      .poll(() => {
        const filter = JSON.stringify(
          queryFilterOf(
            explore.searches.filter(isResultsSearch).at(-1) ??
              new URLSearchParams()
          )
        );

        return filter.includes('tier.tier1') && filter.includes('"table"');
      })
      .toBe(true);
  });

  test('a browse-location deep link selects the tree row and clears with its chip', async () => {
    serve();
    const screen = await openExplore();
    await waitForTree();
    await userEvent.click(page.getByTestId('explore-tree-title-Databases'));

    await expect.poll(() => urlParam('browsePath')).toBeTruthy();
    await expect
      .element(page.getByTestId('browse-chip-entityType'))
      .toBeVisible();
    await expect.element(selectedRow()).toBeVisible();

    const browsed = url();
    await screen.unmount();
    serve();
    await openExplore(browsed);

    await expect
      .element(selectedRow(), { timeout: scaled(30_000) })
      .toBeVisible();
    await expect
      .element(page.getByTestId('browse-chip-entityType'))
      .toBeVisible();

    await userEvent.click(page.getByTestId('remove-browse-chip-entityType'));

    await expect
      .element(page.getByTestId('browse-chip-entityType'))
      .not.toBeInTheDocument();
    await expect.element(selectedRow()).not.toBeInTheDocument();
    expect(urlParam('browsePath')).toBeNull();
  });

  test('picking Dashboard as the asset type disables and collapses Databases', async () => {
    serve();
    await openExplore();
    await waitForTree();

    await expect
      .element(treeRow('Databases'))
      .toHaveAttribute('aria-expanded', 'true');

    await pickQuickFilter('Data Assets', 'dashboard');

    await expect
      .element(treeRow('Databases'))
      .toHaveAttribute('aria-disabled', 'true');
    await expect
      .element(treeRow('Databases'))
      .not.toHaveAttribute('aria-expanded', 'true');
    await expect
      .element(treeRow('Dashboards'))
      .not.toHaveAttribute('aria-disabled', 'true');
  });

  test('an impossible deep-linked combination shows no results and Clear All recovers', async () => {
    const OWNER = 'pw_url_owner';
    const impossible = {
      query: {
        bool: {
          must: [
            { bool: { should: [{ term: { ownerDisplayName: OWNER } }] } },
            {
              bool: { should: [{ term: { 'entityType.keyword': 'topic' } }] },
            },
          ],
        },
      },
    };
    serve();
    const emptied: URLSearchParams[] = [];
    // The owner has no topics: a search carrying both terms matches nothing.
    worker.use(
      http.get('/api/v1/search/query', ({ request }) => {
        const params = new URL(request.url).searchParams;
        const filter = params.get('query_filter') ?? '';
        const impossibleSearch =
          filter.includes(OWNER) && filter.includes('"topic"');
        if (impossibleSearch) {
          emptied.push(params);
        }

        return impossibleSearch
          ? HttpResponse.json({
              hits: { total: { value: 0 }, hits: [] },
              aggregations: {},
            })
          : undefined;
      })
    );
    await openExplore(
      `/explore?${new URLSearchParams({
        quickFilter: JSON.stringify(impossible),
      })}`
    );

    await expect
      .element(page.getByTestId('no-search-results'), {
        timeout: scaled(30_000),
      })
      .toBeVisible();
    expect(emptied.filter(isResultsSearch).map(queryFilterOf)).toContainEqual(
      impossible
    );

    await userEvent.click(page.getByTestId('clear-all-chips'));

    await expect
      .element(page.getByTestId('no-search-results'))
      .not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('table-data-card_svc.db.schema.orders_1'))
      .toBeVisible();
    await expect
      .element(page.getByTestId('explore-query-filter-chips'))
      .toBeVisible();
    await expect
      .element(page.getByTestId('query-bar-empty-text'))
      .toBeVisible();
    expect(urlParam('currentPage')).toBe('1');
    expect(urlParam('quickFilter')).toBeNull();
  });

  test('a tree click from a deep page keeps the paging params', async () => {
    // Past one page of results, or Explore moves back to the last page there is.
    const explore = serve(tables(30));
    await openExplore('/explore/tables?currentPage=2&pageSize=25');
    await waitForTree();

    await expect
      .poll(() => explore.searches.filter(isPageSearch).at(-1))
      .toSatisfy(
        (q?: URLSearchParams) =>
          q?.get('from') === '25' && q.get('size') === '25'
      );

    const from = explore.searches.length;
    await userEvent.click(page.getByTestId('explore-tree-title-Databases'));

    await expect.poll(() => urlParam('browsePath')).toBeTruthy();

    expect(urlParam('currentPage')).toBe('2');
    expect(urlParam('pageSize')).toBe('25');

    await expect
      .poll(() =>
        explore.searches
          .slice(from)
          .filter(isPageSearch)
          .some(
            (q) =>
              q.get('index') === 'dataAsset' &&
              q.get('from') === '25' &&
              q.get('size') === '25' &&
              JSON.stringify(queryFilterOf(q)).includes('entityType')
          )
      )
      .toBe(true);
  });
});
