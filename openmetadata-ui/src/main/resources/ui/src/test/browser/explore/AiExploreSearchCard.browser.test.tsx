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
 * AskCollateExplore.spec.ts (Collate): the AI-mode Explore header's search
 * card. Its suggestions, a submitted search, each quick filter and an NLP
 * query land on Explore with the right URL and the right search request,
 * inside the AI shell. What the index finds is the search server's concern.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { DefaultAppMode } from '../../../generated/api/configuration/appConfiguration';
import { serveExplore } from '../advanced-search/queryBuilder';
import { mountApp, serveShellChrome } from '../app-mode/appMode';
import { uid } from '../fixtures/entities';
import { makeTable } from '../fixtures/table';
import { ADMIN_USER } from '../fixtures/user';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { scaled, suiteTimeout } from '../timeouts';

const TABLE = {
  ...makeTable({
    id: uid('a1e7c0de', 1),
    name: 'pw_ai_explore_orders',
    displayName: 'pw_ai_explore_orders',
    fullyQualifiedName: 'pw_ai_service.db.schema.pw_ai_explore_orders',
  }),
  entityType: 'table',
};
const NLP_QUERY = 'Tables owned by marketing';
// Only the NLQ search returns this table, so its card proves the NLQ response rendered.
const NLQ_TABLE = {
  ...makeTable({
    id: uid('a1e7c0de', 2),
    name: 'pw_ai_explore_marketing_leads',
    displayName: 'pw_ai_explore_marketing_leads',
    fullyQualifiedName: 'pw_ai_service.db.schema.pw_ai_explore_marketing_leads',
  }),
  entityType: 'table',
};
const NLQ_RESULT = {
  hits: {
    total: { value: 1 },
    hits: [
      { _index: 'table_search_index', _id: NLQ_TABLE.id, _source: NLQ_TABLE },
    ],
  },
  aggregations: {
    'sterms#entityType': { buckets: [{ key: 'table', doc_count: 1 }] },
  },
};

const searchCard = () => page.getByTestId('explore-search-card');
const searchInput = () =>
  page.getByTestId('explore-search-input').getByRole('textbox');
const urlParams = () => new URLSearchParams(location.search);

const serve = () => {
  const explore = serveExplore({
    corpus: { dataAsset: [TABLE], table: [TABLE] },
    counts: { table: 1 },
  });
  // Explore opens its first result in the summary panel.
  worker.use(
    http.get(`/api/v1/tables/name/${TABLE.fullyQualifiedName}`, () =>
      HttpResponse.json(TABLE)
    )
  );

  return explore;
};

const openExplore = async () => {
  await mountApp('/explore', DefaultAppMode.AI);

  await expect.element(searchCard(), { timeout: scaled(60_000) }).toBeVisible();
  await expect.element(page.getByTestId('ask-sidebar')).toBeVisible();

  await networkIdle();
};

describe('AI mode Explore search card', suiteTimeout(120_000), () => {
  beforeEach(() => {
    serveShellChrome();
  });

  test('shows its header and suggests data assets as the user types', async () => {
    const { searches } = serve();

    await openExplore();

    await expect
      .element(page.getByTestId('explore-search-card-icon'))
      .toBeVisible();
    await expect
      .element(page.getByTestId('explore-search-card-title'))
      .toHaveTextContent('Explore Assets');
    await expect
      .element(searchInput())
      .toHaveAttribute('placeholder', 'Search across your Context Platform');

    await userEvent.fill(searchInput(), TABLE.name);

    const suggestions = page.getByTestId('global-search-suggestion-box');

    await expect.element(suggestions).toHaveTextContent(TABLE.name);
    expect(
      searches.some(
        (params) =>
          params.get('index') === 'dataAsset' &&
          params.get('q')?.includes(TABLE.name)
      )
    ).toBe(true);
  });

  test('submitting a search opens Explore results sorted by relevance', async () => {
    const { searches, counts } = serve();

    await openExplore();
    await userEvent.fill(searchInput(), TABLE.name);
    await userEvent.keyboard('{Enter}');

    await expect
      .poll(() => Object.fromEntries(urlParams()))
      .toEqual(expect.objectContaining({ search: TABLE.name, sort: '_score' }));
    await expect
      .element(
        page.getByTestId(`table-data-card_${TABLE.fullyQualifiedName}`),
        { timeout: scaled(30_000) }
      )
      .toBeVisible();
    await expect.element(page.getByTestId('ask-sidebar')).toBeVisible();
    await expect
      .poll(() =>
        searches.some(
          (params) =>
            params.get('q')?.includes(TABLE.name) &&
            params.get('sort_field') === '_score'
        )
      )
      .toBe(true);
    await expect
      .poll(() =>
        counts.some((params) => params.get('q')?.includes(TABLE.name))
      )
      .toBe(true);
  });

  test.each([
    { testId: 'tables', field: 'entityType.keyword', value: 'table' },
    { testId: 'dashboards', field: 'entityType.keyword', value: 'dashboard' },
    { testId: 'tier-1', field: 'tier.tagFQN', value: 'tier.tier1' },
    {
      testId: 'my-assets',
      field: 'ownerDisplayName',
      value: ADMIN_USER.displayName ?? ADMIN_USER.name,
    },
  ])(
    'the $testId quick filter filters Explore by $field',
    async ({ testId, field, value }) => {
      const { searches } = serve();
      const term = { term: { [field]: value } };

      await openExplore();
      const from = searches.length;
      await userEvent.click(page.getByTestId(`explore-quick-filter-${testId}`));

      await expect
        .poll(() => JSON.parse(urlParams().get('quickFilter') ?? 'null'))
        .toEqual(
          expect.objectContaining({
            query: expect.objectContaining({
              bool: expect.objectContaining({
                must: [{ bool: { should: [term] } }],
              }),
            }),
          })
        );
      expect(urlParams().get('sort')).toBe('_score');
      await expect
        .poll(() =>
          searches
            .slice(from)
            .some((params) =>
              params.get('query_filter')?.includes(JSON.stringify(term))
            )
        )
        .toBe(true);
      await expect.element(page.getByTestId('ask-sidebar')).toBeVisible();
    }
  );

  test('the recently-updated quick filter sorts Explore by update time', async () => {
    const { searches } = serve();

    await openExplore();
    const from = searches.length;
    await userEvent.click(
      page.getByTestId('explore-quick-filter-recently-updated')
    );

    await expect.poll(() => urlParams().get('sort')).toBe('updatedAt');
    expect(urlParams().has('quickFilter')).toBe(false);
    await expect
      .poll(() =>
        searches
          .slice(from)
          .some((params) => params.get('sort_field') === 'updatedAt')
      )
      .toBe(true);
  });

  test('an NLP suggestion searches through the hybrid NLQ endpoint', async () => {
    serve();
    const nlqSearches: URLSearchParams[] = [];
    worker.use(
      http.get('/api/v1/system/search/nlq', () => HttpResponse.json(true)),
      http.get(`/api/v1/tables/name/${NLQ_TABLE.fullyQualifiedName}`, () =>
        HttpResponse.json(NLQ_TABLE)
      ),
      http.get('/api/v1/hybrid/nlq/search', ({ request }) => {
        nlqSearches.push(new URL(request.url).searchParams);

        // Explore reads its tab counts from the `entityType` aggregation.
        return HttpResponse.json(NLQ_RESULT);
      })
    );

    await openExplore();
    await userEvent.click(page.getByTestId('explore-nlp-toggle'));
    await userEvent.click(searchInput());
    await userEvent.click(page.getByRole('button', { name: NLP_QUERY }));

    await expect.poll(() => urlParams().get('search')).toBe(NLP_QUERY);
    // The result card renders only when the NLQ response was read successfully.
    await expect
      .element(
        page.getByTestId(`table-data-card_${NLQ_TABLE.fullyQualifiedName}`),
        { timeout: scaled(30_000) }
      )
      .toBeVisible();
    await expect
      .poll(() =>
        nlqSearches.some(
          (params) =>
            params.get('q') === NLP_QUERY && params.get('index') === 'dataAsset'
        )
      )
      .toBe(true);
    await expect.element(page.getByTestId('ask-sidebar')).toBeVisible();
  });
});
