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
 * playwright/e2e/Features/ExploreQuickFilters.spec.ts, tests 1-16: the
 * Explore quick filter dropdowns. Picking an option applies at once (no
 * Update button) and sends its term in the results search's `query_filter`;
 * the null option writes the exact `quickFilter` URL; option counts and
 * labels come from the served aggregate buckets (labels keep the casing of
 * the bucket's `top_hits` `_source`); a quick filter survives the global
 * search, a tree selection survives a quick filter, and the sort order
 * survives a tree click. Real page; only the network is mocked: results are
 * narrowed by the `query_filter` each search sends (`matchesQueryFilter`),
 * so a card only goes when the page sent a filter that drops it. How the real
 * index matches documents, and which values the aggregation buckets, is the
 * search server's concern (ExploreQuickFilterIT).
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import AuthenticatedAppRouter from '../../../components/AppRouter/AuthenticatedAppRouter';
import { GlobalSearchBar } from '../../../components/GlobalSearchBar/GlobalSearchBar';
import {
  Explore,
  FieldBucket,
  isResultsSearch,
  openExplore,
  openQuickFilter,
  queryFilterOf,
  serveExplore,
} from '../advanced-search/queryBuilder';
import { uid } from '../fixtures/entities';
import { worker } from '../msw';
import { currentUrl, RenderAppOptions } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const DOMAIN = 'PW QF Domain';
const DATA_PRODUCT = 'PW QF Data Product';
const DOMAIN_REF = {
  id: uid('d0c0a1e5', 2),
  type: 'domain',
  name: DOMAIN,
  fullyQualifiedName: DOMAIN,
  displayName: DOMAIN,
};
const DATA_PRODUCT_REF = {
  id: uid('d0c0a1e5', 3),
  type: 'dataProduct',
  name: DATA_PRODUCT,
  fullyQualifiedName: DATA_PRODUCT,
  displayName: DATA_PRODUCT,
};
const TAG = 'PersonalData.Personal';
const TIER = 'Tier.PwQfTier';
const TIER_WITHOUT_ASSET = 'Tier.PwQfTierNoAsset';
const OWNER = 'Aaron QF Johnson';
const SERVICE = 'PW QF Mixed Service';

const TABLE_FQN = 'pw_qf_service.pw_db.pw_schema.pw_qf_table';
/** In the data product and the tier the tests pick. */
const TABLE = {
  id: uid('3e4f5a6b', 1),
  name: 'pw_qf_table',
  displayName: 'pw_qf_table',
  fullyQualifiedName: TABLE_FQN,
  entityType: 'table',
  tier: { tagFQN: TIER },
  dataProducts: [DATA_PRODUCT_REF],
};
const OTHER_FQN = 'pw_qf_service.pw_db.pw_schema.pw_qf_other_table';
/** In neither: each of those filters must drop it. */
const OTHER_TABLE = {
  id: uid('3e4f5a6b', 2),
  name: 'pw_qf_other_table',
  displayName: 'pw_qf_other_table',
  fullyQualifiedName: OTHER_FQN,
  entityType: 'table',
  tier: { tagFQN: 'Tier.Tier1' },
};

/** Aggregation buckets are lowercase keys; `_source` keeps the original casing. */
const BUCKETS: Record<string, FieldBucket[]> = {
  'domains.displayName.keyword': [
    {
      key: DOMAIN.toLowerCase(),
      source: { domains: [DOMAIN_REF] },
    },
  ],
  'dataProducts.displayName.keyword': [
    {
      key: DATA_PRODUCT.toLowerCase(),
      source: { dataProducts: [DATA_PRODUCT_REF] },
    },
  ],
  'tags.tagFQN': [
    { key: TAG.toLowerCase(), source: { tags: [{ tagFQN: TAG }] } },
  ],
  'tier.tagFQN': [
    {
      key: TIER.toLowerCase(),
      count: 1234,
      source: { tier: { tagFQN: TIER } },
    },
    {
      key: 'tier.tier1',
      count: 7,
      source: { tier: { tagFQN: 'Tier.Tier1' } },
    },
  ],
  ownerDisplayName: [
    { key: OWNER.toLowerCase(), source: { ownerDisplayName: [OWNER] } },
  ],
  'service.displayName.keyword': [
    {
      key: SERVICE.toLowerCase(),
      source: { service: { displayName: SERVICE } },
    },
  ],
  'entityType.keyword': [
    { key: 'table', source: { entityType: 'table' } },
    { key: 'tablecolumn', source: { entityType: 'tableColumn' } },
  ],
};

const serve = () =>
  serveExplore({
    corpus: { dataAsset: [TABLE, OTHER_TABLE] },
    applyQueryFilter: true,
    buckets: BUCKETS,
    // The tree shows a category only when the estate holds its types.
    aggregations: () => ({ entityType: [{ key: 'table', doc_count: 1 }] }),
  });

const menu = () => page.getByTestId('drop-down-menu');
const card = () => page.getByTestId(`table-data-card_${TABLE_FQN}`);
const otherCard = () => page.getByTestId(`table-data-card_${OTHER_FQN}`);
// The bar's filters come before "More filters", whose trigger has its own count.
const badge = () => page.getByTestId('filter-count-badge').first();

const open = async (options?: RenderAppOptions) => {
  const explore = serve();
  await openExplore('/explore', undefined, options);

  await expect.element(card(), { timeout: scaled(30_000) }).toBeVisible();
  await expect.element(otherCard()).toBeVisible();

  return explore;
};

const openDropdown = async (label: string) => {
  await openQuickFilter(label);

  await expect.element(menu()).toBeVisible();
};

const closeDropdown = async () => {
  await userEvent.keyboard('{Escape}');

  await expect.element(menu()).not.toBeInTheDocument();
};

/**
 * Types `search` into the open dropdown and waits for option `key` among the
 * typed search's answer (the unfiltered list may already show it).
 */
const searchOption = async (explore: Explore, search: string, key: string) => {
  await userEvent.fill(menu().getByTestId('search-input'), search);

  await expect
    .poll(() =>
      explore.aggregates.some((q) => q.get('value') === `.*${search}.*`)
    )
    .toBe(true);
  await expect.element(menu().getByTestId(key)).toBeVisible();
};

/** The `query_filter` of the newest results search sent since `from`. */
const lastResultsFilter = (explore: Explore, from: number) => {
  const search = explore.searches.slice(from).filter(isResultsSearch).at(-1);

  return search && queryFilterOf(search);
};

/** Opens `label`, searches for `value` and picks it; returns its results filter. */
const pick = async (
  explore: Explore,
  label: string,
  value: string,
  key = value.toLowerCase()
) => {
  await openDropdown(label);
  await searchOption(explore, value, key);
  const from = explore.searches.length;
  await userEvent.click(menu().getByTestId(key));

  await expect
    .element(menu().getByTestId(key))
    .toHaveAttribute('aria-checked', 'true');
  await expect
    .poll(() => JSON.stringify(lastResultsFilter(explore, from) ?? {}))
    .toContain(`"${key}"`);

  return lastResultsFilter(explore, from);
};

const shouldFilter = (...clauses: unknown[]) => ({
  query: { bool: { must: [{ bool: { should: clauses } }] } },
});
const term = (field: string, value: string) => ({ term: { [field]: value } });
const missing = (field: string) => ({
  bool: { must_not: { exists: { field } } },
});

const quickFilterParam = () =>
  new URLSearchParams(currentUrl().split('?')[1] ?? '').get('quickFilter');

const clearAll = async () => {
  await userEvent.click(page.getByTestId('clear-all-chips'));

  await expect
    .element(page.getByTestId('clear-all-chips'))
    .not.toBeInTheDocument();
};

describe('Explore quick filters', suiteTimeout(120_000), () => {
  test('Domains and Tag options apply at once and send their term', async () => {
    const explore = await open();

    for (const { label, field, value } of [
      { label: 'Domains', field: 'domains.displayName.keyword', value: DOMAIN },
      { label: 'Tag', field: 'tags.tagFQN', value: TAG },
    ]) {
      const filter = await pick(explore, label, value);

      expect(filter).toEqual(shouldFilter(term(field, value.toLowerCase())));
      expect(page.getByTestId('update-btn').query()).toBeNull();

      await closeDropdown();
      await clearAll();
    }
  });

  test.each([
    { label: 'Owners', key: 'ownerDisplayName' },
    { label: 'Tag', key: 'tags.tagFQN' },
    { label: 'Domains', key: 'domains.displayName.keyword' },
    { label: 'Data Products', key: 'dataProducts.displayName.keyword' },
    { label: 'Tier', key: 'tier.tagFQN' },
  ])(
    'the $label null option writes a must_not exists quickFilter',
    async ({ label, key }) => {
      const explore = await open();
      await openDropdown(label);
      const from = explore.searches.length;
      await userEvent.click(menu().getByTestId('OM_NULL_FIELD'));

      await expect
        .element(menu().getByTestId('OM_NULL_FIELD'))
        .toHaveAttribute('aria-checked', 'true');
      await expect
        .poll(quickFilterParam)
        .toBe(JSON.stringify(shouldFilter(missing(key))));
      await expect
        .poll(() => lastResultsFilter(explore, from))
        .toEqual(shouldFilter(missing(key)));
    }
  );

  test('tier options show their bucket doc counts', async () => {
    await open();
    await openDropdown('Tier');

    for (const { key, count = 1 } of BUCKETS['tier.tagFQN']) {
      await expect
        .element(menu().getByTestId(key).getByTestId('filter-count'))
        .toHaveTextContent(count.toLocaleString());
    }
  });

  test.each([
    { label: 'Tag', key: 'tags.tagFQN', value: TAG },
    { label: 'Domains', key: 'domains.displayName.keyword', value: DOMAIN },
    { label: 'Tier', key: 'tier.tagFQN', value: TIER },
  ])(
    'the $label null option and a value OR together',
    async ({ label, key, value }) => {
      const explore = await open();
      await openDropdown(label);
      await userEvent.click(menu().getByTestId('OM_NULL_FIELD'));

      await expect
        .element(menu().getByTestId('OM_NULL_FIELD'))
        .toHaveAttribute('aria-checked', 'true');

      await searchOption(explore, value, value.toLowerCase());
      const from = explore.searches.length;
      await userEvent.click(menu().getByTestId(value.toLowerCase()));
      const expected = shouldFilter(
        missing(key),
        term(key, value.toLowerCase())
      );

      await expect.poll(quickFilterParam).toBe(JSON.stringify(expected));
      await expect
        .poll(() => lastResultsFilter(explore, from))
        .toEqual(expected);
    }
  );

  test('the data product filter narrows to its assets', async () => {
    const explore = await open();
    const filter = await pick(explore, 'Data Products', DATA_PRODUCT);
    await closeDropdown();

    expect(filter).toEqual(
      shouldFilter(
        term('dataProducts.displayName.keyword', DATA_PRODUCT.toLowerCase())
      )
    );

    await expect.element(badge()).toHaveTextContent('1');
    await expect.element(card()).toBeVisible();
    await expect.element(otherCard()).not.toBeInTheDocument();
  });

  test('a quick filter persists through the global search', async () => {
    // Natural-language search is off, as on a server without it configured.
    worker.use(
      http.get('/api/v1/system/search/nlq', () => HttpResponse.json(false))
    );
    const explore = await open({
      router: (
        <>
          <GlobalSearchBar />
          <AuthenticatedAppRouter />
        </>
      ),
    });
    await openDropdown('Owners');
    await userEvent.click(menu().getByTestId('OM_NULL_FIELD'));

    await expect
      .poll(quickFilterParam)
      .toBe(JSON.stringify(shouldFilter(missing('ownerDisplayName'))));

    await closeDropdown();
    const from = explore.searches.length;
    await userEvent.fill(page.getByTestId('searchBox'), TABLE_FQN);

    // Typing alone must not drop the quick filter; only the search applies.
    await expect.element(badge()).toHaveTextContent('1');

    await userEvent.keyboard('{Enter}');

    await expect
      .poll(() =>
        explore.searches
          .slice(from)
          .filter(isResultsSearch)
          .some(
            (q) =>
              q.get('q') === TABLE_FQN &&
              JSON.stringify(queryFilterOf(q)) ===
                JSON.stringify(shouldFilter(missing('ownerDisplayName')))
          )
      )
      .toBe(true);
    await expect
      .element(page.getByTestId('search-dropdown-Owners'))
      .toBeVisible();
    await expect.element(badge()).toHaveTextContent('1');
    expect(quickFilterParam()).toBe(
      JSON.stringify(shouldFilter(missing('ownerDisplayName')))
    );
  });

  test('the Data Assets filter picks the tableColumn type', async () => {
    const explore = await open();
    const filter = await pick(
      explore,
      'Data Assets',
      'tableColumn',
      'tablecolumn'
    );

    expect(filter).toEqual(
      shouldFilter(term('entityType.keyword', 'tablecolumn'))
    );
    await expect.element(badge()).toHaveTextContent('1');
  });

  test('only a tier with assets has an option', async () => {
    const explore = await open();
    await openDropdown('Tier');
    await searchOption(explore, TIER, TIER.toLowerCase());

    await userEvent.fill(
      menu().getByTestId('search-input'),
      TIER_WITHOUT_ASSET
    );

    await expect.element(menu().getByText('No data available.')).toBeVisible();
    await expect
      .element(menu().getByTestId(TIER_WITHOUT_ASSET.toLowerCase()))
      .not.toBeInTheDocument();
  });

  test('selecting a tier filters the results by it', async () => {
    const explore = await open();
    const filter = await pick(explore, 'Tier', TIER);

    expect(filter).toEqual(
      shouldFilter(term('tier.tagFQN', TIER.toLowerCase()))
    );

    await closeDropdown();

    await expect.element(card()).toBeVisible();
    await expect.element(otherCard()).not.toBeInTheDocument();
  });

  const selectedTreeRow = () =>
    page.getByTestId('explore-tree').getByRole('row', { selected: true });

  const clickDatabases = async (explore: Explore) => {
    const from = explore.searches.length;
    await userEvent.click(page.getByTestId('explore-tree-title-Databases'));

    await expect.element(selectedTreeRow()).toBeVisible();
    await expect
      .poll(() => explore.searches.slice(from).some(isResultsSearch))
      .toBe(true);

    return from;
  };

  test('a tree selection survives a quick filter', async () => {
    const explore = await open();
    await clickDatabases(explore);
    const filter = await pick(explore, 'Tag', TAG);
    await closeDropdown();

    expect(JSON.stringify(filter)).toContain('"entityType.keyword"');
    await expect.element(selectedTreeRow()).toHaveTextContent('Databases');
  });

  test('the sort order survives a tree click after a quick filter', async () => {
    const explore = await open();
    await userEvent.click(page.getByTestId('sorting-dropdown-label'));
    const sorted = explore.searches.length;
    await userEvent.click(
      page.getByRole('menuitemradio', { name: 'Fewest votes first' })
    );

    await expect
      .poll(() =>
        explore.searches
          .slice(sorted)
          .some(
            (q) =>
              q.get('sort_field') === 'totalVotes' &&
              q.get('sort_order') === 'asc'
          )
      )
      .toBe(true);

    await pick(explore, 'Tag', TAG);
    await closeDropdown();
    const from = await clickDatabases(explore);

    await expect.poll(currentUrl).toMatch(/sortOrder=asc/);

    const results = explore.searches.slice(from).filter(isResultsSearch);

    expect(results.map((q) => q.get('sort_order'))).not.toContain('desc');
    expect(results.at(-1)?.get('sort_order')).toBe('asc');
  });

  test.each([
    {
      label: 'Domains',
      field: 'domains.displayName.keyword',
      value: DOMAIN,
      shown: DOMAIN,
    },
    { label: 'Tier', field: 'tier.tagFQN', value: TIER, shown: 'PwQfTier' },
    { label: 'Tag', field: 'tags.tagFQN', value: TAG, shown: TAG },
    { label: 'Owners', field: 'ownerDisplayName', value: OWNER, shown: OWNER },
    {
      label: 'Service',
      field: 'service.displayName.keyword',
      value: SERVICE,
      shown: SERVICE,
    },
  ])(
    'the $label option label keeps the casing of top_hits _source',
    async ({ label, field, value, shown }) => {
      const explore = await open();
      await openDropdown(label);

      await expect
        .poll(() =>
          explore.aggregates.some(
            (q) => q.get('field') === field && q.get('value') === '.*'
          )
        )
        .toBe(true);

      await searchOption(explore, value, value.toLowerCase());

      expect(
        explore.aggregates
          .filter((q) => q.get('field') === field)
          .map((q) => q.get('sourceFields'))
      ).not.toContain(null);
      await expect
        .element(menu().getByTestId(value.toLowerCase()))
        .toHaveTextContent(shown);
    }
  );
});
