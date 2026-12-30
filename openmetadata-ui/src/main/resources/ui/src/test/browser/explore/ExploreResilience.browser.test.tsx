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
 * playwright/e2e/Pages/ExploreResilience.spec.ts: Explore survives a broken
 * search and a broken URL. A missing index shows the indexing banner instead
 * of results and recovers once search answers; a request that fails at the
 * network level leaves the page and the browse tree on screen; a malformed
 * `browsePath` or `quickFilter` is dropped rather than sent. Real page; only
 * the network is mocked.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page } from 'vitest/browser';
import {
  openExplore,
  queryFilterOf,
  serveExplore,
} from '../advanced-search/queryBuilder';
import { uid } from '../fixtures/entities';
import { makeTable } from '../fixtures/table';
import { worker } from '../msw';
import { scaled, suiteTimeout } from '../timeouts';

const TABLE = makeTable({
  id: uid('4f5a6b7c', 1),
  name: 'orders',
  displayName: 'orders',
  fullyQualifiedName: 'svc.db.schema.orders',
});

const serve = () =>
  serveExplore({
    corpus: { dataAsset: [TABLE] },
    aggregations: () => ({
      entityType: [{ key: 'table', doc_count: 1 }],
      serviceType: [{ key: 'mysql', doc_count: 1 }],
    }),
  });

/** The results page search (a count or the tree asks for `size=0`). */
const pageSearch = (searches: URLSearchParams[]) =>
  searches
    .filter(
      (q) => q.get('track_total_hits') === 'true' && q.get('size') !== '0'
    )
    .at(-1);

const explorePage = () => page.getByTestId('explore-page');

describe('Explore resilience', suiteTimeout(90_000), () => {
  test('a missing index shows the banner instead of results and recovers once search answers', async () => {
    let indexMissing = true;
    serve();
    worker.use(
      http.get('/api/v1/search/query', () =>
        indexMissing
          ? HttpResponse.json(
              { message: 'Failed to to find index [table_search_index]' },
              { status: 500 }
            )
          : undefined
      )
    );
    const screen = await openExplore();

    await expect
      .element(page.getByTestId('index-not-found-banner'), {
        timeout: scaled(30_000),
      })
      .toBeVisible();
    await expect.element(explorePage()).toBeVisible();
    await expect
      .element(page.getByTestId('search-container'))
      .not.toBeInTheDocument();

    indexMissing = false;
    await screen.unmount();
    await openExplore();

    await expect
      .element(page.getByTestId('search-container'), {
        timeout: scaled(30_000),
      })
      .toBeVisible();
    await expect
      .element(page.getByTestId('index-not-found-banner'))
      .not.toBeInTheDocument();
  });

  test('a search that fails at the network level leaves the page and the tree on screen', async () => {
    let failed = 0;
    serve();
    worker.use(
      http.get('/api/v1/search/query', () => {
        failed++;

        return HttpResponse.error();
      })
    );
    await openExplore();

    // Both the results search and the tree's counts have failed by now.
    await expect.poll(() => failed).toBeGreaterThanOrEqual(2);
    await expect.element(explorePage()).toBeVisible();
    await expect
      .element(page.getByTestId('explore-tree'), { timeout: scaled(30_000) })
      .toBeVisible();
  });

  test('a malformed browsePath is ignored: no browse chip, no browse clause', async () => {
    const explore = serve();
    await openExplore('/explore/tables?browsePath=not-valid-json');

    await expect
      .element(page.getByTestId('search-container'), {
        timeout: scaled(30_000),
      })
      .toBeVisible();
    await expect.element(explorePage()).toBeVisible();
    await expect
      .element(page.getByTestId('browse-chip-serviceType'))
      .not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('browse-chip-entityType'))
      .not.toBeInTheDocument();

    const search = pageSearch(explore.searches);

    expect(search).toBeDefined();
    expect(queryFilterOf(search as URLSearchParams)).toEqual({});
  });

  test('a malformed quickFilter is dropped and the results still load', async () => {
    const explore = serve();
    await openExplore('/explore/tables?quickFilter=%7Bbroken-json');

    await expect
      .element(page.getByTestId('search-container'), {
        timeout: scaled(30_000),
      })
      .toBeVisible();
    await expect.element(explorePage()).toBeVisible();

    const search = pageSearch(explore.searches);

    expect(search).toBeDefined();
    expect(queryFilterOf(search as URLSearchParams)).toEqual({});
  });
});
