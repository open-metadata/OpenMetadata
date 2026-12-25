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
 * The AI-mode global search modal shows each section as its search lands:
 * data assets do not wait for the entity-type counts, and an open type tab
 * keeps its rows until that type's new results arrive. Real modal and panel;
 * only the network is mocked, and chosen responses are held open to order
 * them.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ADMIN_USER } from '../../../../test/browser/fixtures/user';
import { EMPTY_LIST, worker } from '../../../../test/browser/msw';
import { renderApp } from '../../../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../../../test/browser/timeouts';
import GlobalSearchModal from './GlobalSearchModal';
import { resetAssetEntityTypes } from './useGlobalSearchResults';
import { useGlobalSearchStore } from './useGlobalSearchStore';

interface Hit {
  id: string;
  name: string;
  entityType: string;
}

const TABLE: Hit = {
  id: '6f1c0a52-0000-4000-8000-000000000001',
  name: 'customer',
  entityType: 'table',
};
const ORDERS_TABLE: Hit = {
  id: '6f1c0a52-0000-4000-8000-000000000002',
  name: 'orders',
  entityType: 'table',
};
const ORDERS_ARCHIVE_TABLE: Hit = {
  id: '6f1c0a52-0000-4000-8000-000000000005',
  name: 'orders_archive',
  entityType: 'table',
};
const TERM: Hit = {
  id: '6f1c0a52-0000-4000-8000-000000000003',
  name: 'customerTerm',
  entityType: 'glossaryTerm',
};
const ORDERS_TERM: Hit = {
  id: '6f1c0a52-0000-4000-8000-000000000004',
  name: 'ordersTerm',
  entityType: 'glossaryTerm',
};
const HITS_BY_INDEX: Record<string, Hit[]> = {
  dataAsset: [TABLE, ORDERS_TABLE, ORDERS_ARCHIVE_TABLE],
  glossaryTerm: [TERM, ORDERS_TERM],
};

const toHit = ({ id, name, entityType }: Hit) => ({
  _source: {
    id,
    name,
    displayName: name,
    entityType,
    fullyQualifiedName:
      entityType === 'table' ? `svc.db.schema.${name}` : `g.${name}`,
  },
});

const buckets = (counts: Record<string, number>) => ({
  hits: { total: { value: 0 }, hits: [] },
  aggregations: {
    entityType: {
      buckets: Object.entries(counts).map(([key, doc_count]) => ({
        key,
        doc_count,
      })),
    },
  },
});

/** A response the test releases, to land one search after another. */
const hold = () => {
  let release = () => undefined as void;
  const released = new Promise<void>((resolve) => {
    release = resolve;
  });

  return { release, released };
};

/**
 * Answers the searches the modal sends. `gate` returns a promise a search
 * waits on before answering, so a test can hold one open. Every request's
 * query string is recorded.
 */
const serveGlobalSearch = (
  gate: (path: string, params: URLSearchParams) => Promise<void> | undefined
) => {
  const requests: { path: string; params: URLSearchParams }[] = [];
  const answered: string[] = [];
  const record = async (path: string, request: Request) => {
    const params = new URL(request.url).searchParams;
    requests.push({ path, params });
    await gate(path, params);
    answered.push(`${path} ${params.get('index')} ${params.get('q')}`);

    return params;
  };

  worker.use(
    http.get('/api/v1/search/entityTypeCounts', async ({ request }) => {
      const params = await record('counts', request);

      return HttpResponse.json(
        params.get('index') === 'dataAsset'
          ? buckets({ table: 2 })
          : buckets({ table: 1, glossaryTerm: 1 })
      );
    }),
    http.get('/api/v1/search/query', async ({ request }) => {
      const params = await record('query', request);
      const q = (params.get('q') ?? '').toLowerCase();
      const docs = (HITS_BY_INDEX[params.get('index') ?? ''] ?? []).filter(
        ({ name }) => name.toLowerCase().includes(q)
      );

      return HttpResponse.json({
        hits: { total: { value: docs.length }, hits: docs.map(toHit) },
        aggregations: {},
      });
    }),
    http.get('/api/v1/tasks', () => HttpResponse.json(EMPTY_LIST)),
    // A type tab's filter bar: no custom properties, no facet values.
    http.get('/api/v1/metadata/types/customProperties', () =>
      HttpResponse.json({})
    ),
    http.get('/api/v1/search/aggregate', () =>
      HttpResponse.json({ aggregations: {} })
    )
  );

  return { requests, answered };
};

const openAndType = async (query: string) => {
  useGlobalSearchStore.getState().openSearch('all');
  const input = page.getByTestId('global-search-input');

  await expect.element(input, { timeout: scaled(60_000) }).toBeVisible();

  await userEvent.fill(input, query);
};

describe('AI-mode global search', suiteTimeout(90_000), () => {
  beforeEach(() => {
    resetAssetEntityTypes();
    useGlobalSearchStore.getState().close();
  });

  test('shows data assets while the type counts are still loading', async () => {
    const counts = hold();
    serveGlobalSearch((path, params) =>
      path === 'counts' && params.get('index') === 'all'
        ? counts.released
        : undefined
    );
    await renderApp('/', ADMIN_USER, { router: <GlobalSearchModal /> });
    await openAndType('customer');

    await expect
      .element(page.getByTestId(`global-search-row-${TABLE.id}`))
      .toBeVisible();
    await expect
      .element(page.getByTestId('global-search-tab-glossaryTerm'))
      .not.toBeInTheDocument();

    counts.release();

    await expect
      .element(page.getByTestId('global-search-tab-glossaryTerm'))
      .toBeVisible();
    await expect
      .element(page.getByTestId(`global-search-row-${TERM.id}`))
      .toBeVisible();
  });

  test('keeps an open type tab and its rows until that type’s new results land', async () => {
    const ordersTerm = hold();
    const { requests, answered } = serveGlobalSearch((path, params) =>
      path === 'query' &&
      params.get('index') === 'glossaryTerm' &&
      params.get('q') === 'orders'
        ? ordersTerm.released
        : undefined
    );
    await renderApp('/', ADMIN_USER, { router: <GlobalSearchModal /> });
    await openAndType('customer');
    const termTab = page.getByTestId('global-search-tab-glossaryTerm');
    await userEvent.click(termTab);

    await expect.element(termTab).toHaveAttribute('aria-selected', 'true');
    await expect
      .element(page.getByTestId(`global-search-row-${TERM.id}`))
      .toBeVisible();

    await userEvent.fill(page.getByTestId('global-search-input'), 'orders');

    // The new query's data assets are answered, and the counts have resolved
    // (the held type search is only sent after them)…
    await expect.poll(() => answered).toContain('query dataAsset orders');
    await expect
      .poll(() =>
        requests.some(
          ({ path, params }) =>
            path === 'query' &&
            params.get('index') === 'glossaryTerm' &&
            params.get('q') === 'orders'
        )
      )
      .toBe(true);
    // …and the open tab still shows its rows while its own search is held.
    await expect.element(termTab).toHaveAttribute('aria-selected', 'true');
    await expect
      .element(page.getByTestId(`global-search-row-${TERM.id}`))
      .toBeVisible();

    ordersTerm.release();

    await expect
      .element(page.getByTestId(`global-search-row-${ORDERS_TERM.id}`))
      .toBeVisible();
    await expect.element(termTab).toHaveAttribute('aria-selected', 'true');
  });

  test('asks which types are data assets once, and searches each other type on its own index', async () => {
    const { requests } = serveGlobalSearch(() => undefined);
    await renderApp('/', ADMIN_USER, { router: <GlobalSearchModal /> });
    await openAndType('customer');

    await expect
      .element(page.getByTestId(`global-search-row-${TERM.id}`))
      .toBeVisible();

    await userEvent.fill(page.getByTestId('global-search-input'), 'orders');

    await expect
      .element(page.getByTestId(`global-search-row-${ORDERS_TERM.id}`))
      .toBeVisible();

    const counts = requests
      .filter(({ path }) => path === 'counts')
      .map(({ params }) => `${params.get('q')}@${params.get('index')}`);

    expect(counts).toEqual(['*@dataAsset', 'customer@all', 'orders@all']);

    const termQueries = requests.filter(
      ({ path, params }) =>
        path === 'query' && params.get('index') === 'glossaryTerm'
    );

    expect(termQueries).toHaveLength(2);

    termQueries.forEach(({ params }) => {
      expect(params.get('query_filter')).toBeNull();
      expect(params.get('include_aggregations')).toBe('false');
      expect(params.getAll('exclude_source_fields')).toContain('embedding');
    });
  });
});
