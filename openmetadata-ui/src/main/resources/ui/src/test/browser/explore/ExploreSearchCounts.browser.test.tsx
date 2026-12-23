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
 * playwright/e2e/Search/ExploreSearchCounts.spec.ts: the tab badges a search
 * shows in Explore. The open tab's badge is its results' total, a failed count
 * request keeps the badges on screen, and a search without a tab opens the
 * tab with the most matches. Real page; only the network is mocked. Which
 * documents count as a match is the search server's concern
 * (SearchCountConsistencyIT).
 */
import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, test, vi } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  openExplore,
  queryFilterOf,
  serveExplore,
} from '../advanced-search/queryBuilder';
import { uid } from '../fixtures/entities';
import { makeTable } from '../fixtures/table';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { scaled, suiteTimeout } from '../timeouts';

const named = (prefix: string, kind: string, names: string[]) =>
  names.map((name, i) => ({
    id: uid(prefix, i + 1),
    name,
    displayName: name,
    fullyQualifiedName: `svc.db.${name}`,
    entityType: kind,
  }));

const tables = (names: string[]) =>
  names.map((name, i) =>
    makeTable({
      id: uid('5a6b7c8d', i + 1),
      name,
      displayName: name,
      fullyQualifiedName: `svc.db.schema.${name}`,
    })
  );
// Database Schemas has the most matches, so a search without a tab opens it
// rather than Tables, the first tab.
const SCHEMAS = named('6b7c8d9e', 'databaseSchema', [
  'customer',
  'customer_archive',
]);
const TABLES = tables(['customer_ledger']);

const filter = {
  query: {
    bool: {
      must: [
        {
          bool: {
            should: [{ term: { 'service.displayName.keyword': 'svc' } }],
          },
        },
      ],
    },
  },
};
const params = (extra: Record<string, string> = {}) =>
  new URLSearchParams({
    search: 'customer',
    sort: '_score',
    sortOrder: 'desc',
    ...extra,
  });

const shown = () =>
  page
    .getByTestId('entity-header-display-name')
    .elements()
    .map((name) => name.textContent);
const badge = (tab: string) =>
  page.getByTestId(tab).getByTestId('filter-count');

const expectBadges = async () => {
  await expect.element(badge('database schemas-tab')).toHaveTextContent('2');
  await expect.element(badge('tables-tab')).toHaveTextContent('1');
};

/** A tab's results search: the one that backs its badge. */
const isResults = (q: URLSearchParams, index: string) =>
  q.get('index') === index &&
  q.get('q') === 'customer' &&
  q.get('track_total_hits') === 'true';

/** The summary panel opens a schema or column result by its FQN. */
const serveDocs = (docs: { fullyQualifiedName: string }[]) =>
  worker.use(
    ...['databaseSchemas', 'columns'].map((endpoint) =>
      http.get(`/api/v1/${endpoint}/name/:fqn`, ({ params: { fqn } }) => {
        const doc = docs.find((d) => d.fullyQualifiedName === fqn);

        return doc
          ? HttpResponse.json(doc)
          : HttpResponse.json({ code: 404 }, { status: 404 });
      })
    )
  );

describe('Explore search counts', suiteTimeout(90_000), () => {
  afterEach(() => {
    vi.useRealTimers();
  });

  test('a search without a tab opens the tab with the most matches', async () => {
    serveDocs(SCHEMAS);
    const explore = serveExplore({
      corpus: { table: TABLES, databaseSchema: SCHEMAS },
      counts: { table: 1, databaseSchema: 2 },
    });
    await openExplore(
      `/explore?${params({ quickFilter: JSON.stringify(filter) })}`
    );

    await expect
      .poll(() => shown(), { timeout: scaled(30_000) })
      .toEqual(['customer', 'customer_archive']);
    await expect
      .element(page.getByTestId('database schemas-tab'))
      .toHaveAttribute('aria-selected', 'true');

    await expectBadges();

    // The counts and the results both carry the quick filter.
    expect(explore.counts.map(queryFilterOf)).toEqual([filter]);
    expect(
      explore.searches
        .filter((q) => q.get('track_total_hits') === 'true')
        .map((q) => [q.get('index'), queryFilterOf(q)])
    ).toEqual([['databaseSchema', filter]]);
  });

  test.each([
    { path: 'tables', tab: 'tables-tab', index: 'table' },
    {
      path: 'databaseSchema',
      tab: 'database schemas-tab',
      index: 'databaseSchema',
    },
    { path: 'columns', tab: 'columns-tab', index: 'tableColumn' },
  ])(
    'the $path badge equals its results before the counts answer',
    async ({ path, tab, index }) => {
      let release = () => undefined as void;
      const released = new Promise<void>((resolve) => {
        release = resolve;
      });
      const docs = named('7c8d9e0f', index, ['customer', 'customer_archive']);
      serveDocs(docs);
      const explore = serveExplore({
        corpus: {
          [index]:
            index === 'table' ? tables(['customer', 'customer_archive']) : docs,
        },
        counts: { [index]: 2 },
        beforeCounts: async () => {
          await released;

          return true;
        },
      });
      await openExplore(`/explore/${path}?${params()}`);

      await expect
        .poll(() => shown(), { timeout: scaled(30_000) })
        .toEqual(['customer', 'customer_archive']);
      await expect.element(badge(tab)).toHaveTextContent('2');
      await expect.element(page.getByTestId('next')).toBeDisabled();

      release();

      await expect.poll(() => explore.counts).toHaveLength(1);

      await networkIdle();

      await expect.element(badge(tab)).toHaveTextContent('2');
    }
  );

  test('a failed count keeps the badges across cached tab switches', async () => {
    let failCounts = false;
    let release = () => undefined as void;
    let released = Promise.resolve();
    serveDocs(SCHEMAS);
    const explore = serveExplore({
      corpus: { table: TABLES, databaseSchema: SCHEMAS },
      counts: { table: 1, databaseSchema: 2 },
      beforeCounts: async () => {
        await released;

        return !failCounts;
      },
    });
    await openExplore(`/explore/databaseSchema?${params()}`);

    await expect
      .poll(() => shown(), { timeout: scaled(30_000) })
      .toEqual(['customer', 'customer_archive']);

    await expectBadges();

    // Counts are shared for 2 s and results for 30 s: past the first and
    // inside the second, a tab switch shows cached results and asks for fresh
    // counts, which now fail.
    vi.useFakeTimers({ toFake: ['Date'], shouldAdvanceTime: true });
    vi.setSystemTime(Date.now() + 3_000);
    failCounts = true;

    for (const target of [
      { tab: 'tables-tab', index: 'table', names: ['customer_ledger'] },
      {
        tab: 'database schemas-tab',
        index: 'databaseSchema',
        names: ['customer', 'customer_archive'],
      },
      { tab: 'tables-tab', index: 'table', names: ['customer_ledger'] },
    ]) {
      released = new Promise<void>((resolve) => {
        release = resolve;
      });
      const asked = explore.counts.length;
      const searched = explore.searches.length;
      await userEvent.click(page.getByTestId(target.tab));

      await expect.poll(() => shown()).toEqual(target.names);
      // The cached results show at once and are revalidated with a fresh search.
      await expect
        .poll(() =>
          explore.searches
            .slice(searched)
            .some((q) => isResults(q, target.index))
        )
        .toBe(true);

      await expectBadges();

      release();

      await expect.poll(() => explore.counts.length).toBeGreaterThan(asked);

      await networkIdle();

      await expectBadges();
    }
  });
});
