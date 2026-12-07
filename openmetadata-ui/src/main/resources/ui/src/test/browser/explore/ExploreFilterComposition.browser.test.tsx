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
 * playwright/e2e/Features/ExploreFilterComposition.spec.ts (all 7 tests) and
 * playwright/e2e/Features/ExploreUrlState.spec.ts tests 1 and 7: how Explore
 * composes its quick filters. Values of one field OR inside one `should`,
 * fields AND as separate `should`s, each value shows a chip, removing a chip
 * drops its term, a deep-linked `quickFilter` restores its chips, and the
 * page renders what the server returns for the filter it sent (a column card
 * never shows its table's certification). Real page; only the network is
 * mocked, and each test serves results keyed on the terms its filter sends.
 * Which documents a filter matches is the search server's concern
 * (ExploreQuickFilterIT).
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  Explore,
  FieldBucket,
  isResultsSearch,
  openExplore,
  queryFilterOf,
  serveExplore,
} from '../advanced-search/queryBuilder';
import { uid } from '../fixtures/entities';
import { worker } from '../msw';
import { currentUrl } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const TIER = 'tier.tagFQN';
const TAG = 'tags.tagFQN';
const CERTIFICATION = 'certification.tagLabel.tagFQN';
const DOMAIN = 'domains.displayName.keyword';
const OWNER = 'ownerDisplayName';
const ENTITY_TYPE = 'entityType.keyword';

const GOLD = 'Certification.PwGold';
const SILVER = 'Certification.PwSilver';
const TERM = 'PwCompositionGlossary.PwCompositionTerm';
const ASSET_DOMAIN = 'PW Composition Domain';
const OWNER_NAME = 'PW Composition Owner';

interface Doc {
  id: string;
  name: string;
  displayName: string;
  fullyQualifiedName: string;
  entityType: string;
  certification?: { tagLabel: { tagFQN: string } };
}

const doc = (
  i: number,
  name: string,
  entityType: string,
  certification?: string
): Doc => ({
  id: uid('4f5a6b7c', i),
  name,
  displayName: name,
  fullyQualifiedName: `pw_svc.${name}`,
  entityType,
  ...(certification && {
    certification: { tagLabel: { tagFQN: certification } },
  }),
});

// Tier1 + PersonalData + domain + gold + owner.
const TIER_ONE_TABLE = doc(1, 'pw_tier_one_table', 'table', GOLD);
// Tier2 + glossary term.
const TIER_TWO_TABLE = doc(2, 'pw_tier_two_table', 'table');
// Tier1 + glossary term + silver.
const TIER_ONE_DASHBOARD = doc(3, 'pw_tier_one_dashboard', 'dashboard', SILVER);
// Tier2 + gold + domain.
const TIER_TWO_TOPIC = doc(4, 'pw_tier_two_topic', 'topic', GOLD);
const UNTIERED_TABLE = doc(5, 'pw_untiered_table', 'table');
const ALL = [
  TIER_ONE_TABLE,
  TIER_TWO_TABLE,
  TIER_ONE_DASHBOARD,
  TIER_TWO_TOPIC,
  UNTIERED_TABLE,
];

const lower = (value: string) => value.toLowerCase();

const BUCKETS: Record<string, FieldBucket[]> = {
  [TIER]: ['Tier.Tier1', 'Tier.Tier2'].map((tagFQN) => ({
    key: lower(tagFQN),
    source: { tier: { tagFQN } },
  })),
  [TAG]: ['PersonalData.Personal', TERM].map((tagFQN) => ({
    key: lower(tagFQN),
    source: { tags: [{ tagFQN }] },
  })),
  [CERTIFICATION]: [GOLD, SILVER].map((tagFQN) => ({
    key: lower(tagFQN),
    source: { certification: { tagLabel: { tagFQN } } },
  })),
  [DOMAIN]: [
    {
      key: lower(ASSET_DOMAIN),
      source: { domains: [{ displayName: ASSET_DOMAIN }] },
    },
  ],
  [OWNER]: [
    { key: lower(OWNER_NAME), source: { ownerDisplayName: [OWNER_NAME] } },
  ],
  [ENTITY_TYPE]: ['table', 'topic', 'dashboard'].map((entityType) => ({
    key: entityType,
    source: { entityType },
  })),
};

const has = (filter: string, value: string) => filter.includes(`"${value}"`);

/**
 * Serves Explore with the results of each results search chosen by `results`
 * from the raw `query_filter` it sent; every other search falls through to
 * `serveExplore`, which records it too.
 */
const serve = (results: (filter: string) => Doc[]) => {
  const explore = serveExplore({
    corpus: { dataAsset: ALL },
    buckets: BUCKETS,
  });
  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const params = new URL(request.url).searchParams;
      if (!isResultsSearch(params) || params.get('index') !== 'dataAsset') {
        return undefined;
      }
      explore.searches.push(params);
      const docs = results(params.get('query_filter') ?? '');

      return HttpResponse.json({
        hits: {
          total: { value: docs.length },
          hits: docs.map((d) => ({
            _index: 'dataAsset',
            _id: d.id,
            _source: d,
          })),
        },
        aggregations: {},
      });
    }),
    // The summary panel opens the first result by its type's endpoint.
    http.get('/api/v1/:endpoint/name/:fqn', ({ params }) => {
      const found = ALL.find((d) => d.fullyQualifiedName === params.fqn);

      return found
        ? HttpResponse.json(found)
        : HttpResponse.json({ code: 404 }, { status: 404 });
    })
  );

  return explore;
};

const menu = () => page.getByTestId('drop-down-menu');
const chip = (field: string, key: string) =>
  page.getByTestId(`query-chip-${field}-${key}`);
const cardOf = (d: { fullyQualifiedName: string }) =>
  page.getByTestId(`table-data-card_${d.fullyQualifiedName}`);
const shown = () =>
  page
    .getByTestId(/^table-data-card_/)
    .elements()
    .map((card) => card.dataset.testid?.replace('table-data-card_', ''));

const expectShown = (docs: Doc[]) =>
  expect
    .poll(shown, { timeout: scaled(30_000) })
    .toEqual(docs.map((d) => d.fullyQualifiedName));

const open = async (results: (filter: string) => Doc[], url = '/explore') => {
  const explore = serve(results);
  await openExplore(url);

  return explore;
};

const lastResultsSearch = (explore: Explore, from = 0) =>
  explore.searches.slice(from).filter(isResultsSearch).at(-1);

/**
 * Picks option `key` of the `label` dropdown (typing `search` first, if
 * given) and returns the `query_filter` of the results search it applied.
 */
const pick = async (
  explore: Explore,
  label: string,
  key: string,
  search?: string
) => {
  if (!menu().query()) {
    await userEvent.click(page.getByTestId(`search-dropdown-${label}`));
  }
  if (search) {
    await userEvent.fill(menu().getByTestId('search-input'), search);

    await expect
      .poll(() =>
        explore.aggregates.some((q) => q.get('value') === `.*${search}.*`)
      )
      .toBe(true);
  }

  await expect.element(menu().getByTestId(key)).toBeVisible();

  const from = explore.searches.length;
  // Explore's quick filters apply on pick (immediateApply): no Update button.
  await userEvent.click(menu().getByTestId(key));

  await expect
    .element(menu().getByTestId(key))
    .toHaveAttribute('aria-checked', 'true');
  await expect
    .poll(() =>
      has(lastResultsSearch(explore, from)?.get('query_filter') ?? '', key)
    )
    .toBe(true);

  return queryFilterOf(lastResultsSearch(explore, from) as URLSearchParams);
};

const close = async () => {
  await userEvent.keyboard('{Escape}');

  await expect.element(menu()).not.toBeInTheDocument();
};

/** Every `should` array anywhere in a query, as Playwright's getShouldClausesForField collects them. */
const shouldArrays = (node: unknown): unknown[][] => {
  if (Array.isArray(node)) {
    return node.flatMap(shouldArrays);
  }
  if (node && typeof node === 'object') {
    const record = node as Record<string, unknown>;

    return [
      ...(Array.isArray(record.should) ? [record.should] : []),
      ...Object.values(record).flatMap(shouldArrays),
    ];
  }

  return [];
};

/** The `should` arrays that mention `field`: one per field when fields AND. */
const shouldsFor = (filter: unknown, field: string) =>
  shouldArrays(filter).filter((should) =>
    should.some((clause) => JSON.stringify(clause).includes(`"${field}"`))
  );

const term = (field: string, value: string) => ({ term: { [field]: value } });

const applyTierUnion = async (explore: Explore) => {
  await pick(explore, 'Tier', 'tier.tier1');
  const filter = await pick(explore, 'Tier', 'tier.tier2');
  await close();

  return filter;
};

describe('Explore filter composition', suiteTimeout(120_000), () => {
  const byTier = (filter: string) =>
    ALL.filter(
      (d) =>
        (has(filter, 'tier.tier1') &&
          [TIER_ONE_TABLE, TIER_ONE_DASHBOARD].includes(d)) ||
        (has(filter, 'tier.tier2') &&
          [TIER_TWO_TABLE, TIER_TWO_TOPIC].includes(d))
    );

  test('Tier1 OR Tier2 is one should holding both terms', async () => {
    const explore = await open((filter) =>
      has(filter, TIER) ? byTier(filter) : ALL
    );

    await expectShown(ALL);

    const filter = await applyTierUnion(explore);

    expect(filter).toEqual({
      query: {
        bool: {
          must: [
            {
              bool: {
                should: [term(TIER, 'tier.tier1'), term(TIER, 'tier.tier2')],
              },
            },
          ],
        },
      },
    });
    expect(shouldsFor(filter, TIER)).toHaveLength(1);

    await expect.element(chip(TIER, 'tier.tier1')).toBeVisible();
    await expect.element(chip(TIER, 'tier.tier2')).toBeVisible();

    await expectShown([
      TIER_ONE_TABLE,
      TIER_TWO_TABLE,
      TIER_ONE_DASHBOARD,
      TIER_TWO_TOPIC,
    ]);
  });

  test('removing the Tier1 chip narrows the union to Tier2', async () => {
    const explore = await open((filter) =>
      has(filter, TIER) ? byTier(filter) : ALL
    );
    await applyTierUnion(explore);
    const from = explore.searches.length;
    await userEvent.click(page.getByTestId(`remove-chip-${TIER}-tier.tier1`));

    await expect.element(chip(TIER, 'tier.tier1')).not.toBeInTheDocument();
    await expect.element(chip(TIER, 'tier.tier2')).toBeVisible();
    await expect
      .poll(() => {
        const search = lastResultsSearch(explore, from);

        return search && shouldsFor(queryFilterOf(search), TIER);
      })
      .toEqual([[term(TIER, 'tier.tier2')]]);

    await expectShown([TIER_TWO_TABLE, TIER_TWO_TOPIC]);
  });

  test('tier AND tag is one should per field', async () => {
    const explore = await open((filter) =>
      has(filter, 'personaldata.personal')
        ? [TIER_ONE_TABLE]
        : has(filter, TIER)
        ? byTier(filter)
        : ALL
    );
    await pick(explore, 'Tier', 'tier.tier1');
    await close();
    const filter = await pick(
      explore,
      'Tag',
      'personaldata.personal',
      'PersonalData'
    );
    await close();

    expect(shouldsFor(filter, TIER)).toEqual([[term(TIER, 'tier.tier1')]]);
    expect(shouldsFor(filter, TAG)).toEqual([
      [term(TAG, 'personaldata.personal')],
    ]);

    await expect.element(chip(TIER, 'tier.tier1')).toBeVisible();
    await expect.element(chip(TAG, 'personaldata.personal')).toBeVisible();

    await expectShown([TIER_ONE_TABLE]);
  });

  test('an asset-type union ANDs with a tier union', async () => {
    const explore = await open((filter) => {
      const typed = ALL.filter(
        (d) => !has(filter, ENTITY_TYPE) || has(filter, d.entityType)
      );

      return has(filter, TIER)
        ? typed.filter((d) => byTier(filter).includes(d))
        : typed;
    });
    await pick(explore, 'Data Assets', 'table');
    await pick(explore, 'Data Assets', 'topic');
    await close();

    await expect.element(chip(ENTITY_TYPE, 'table')).toBeVisible();
    await expect.element(chip(ENTITY_TYPE, 'topic')).toBeVisible();

    const filter = await applyTierUnion(explore);

    expect(shouldsFor(filter, ENTITY_TYPE)).toEqual([
      [term(ENTITY_TYPE, 'table'), term(ENTITY_TYPE, 'topic')],
    ]);
    expect(shouldsFor(filter, TIER)).toEqual([
      [term(TIER, 'tier.tier1'), term(TIER, 'tier.tier2')],
    ]);

    await expectShown([TIER_ONE_TABLE, TIER_TWO_TABLE, TIER_TWO_TOPIC]);
  });

  test('a glossary term from the Tag dropdown ANDs with a tier', async () => {
    const termKey = lower(TERM);
    const explore = await open((filter) => {
      if (!has(filter, termKey)) {
        return ALL;
      }

      return has(filter, 'tier.tier2')
        ? [TIER_TWO_TABLE]
        : [TIER_TWO_TABLE, TIER_ONE_DASHBOARD];
    });
    await pick(explore, 'Tag', termKey, 'PwCompositionTerm');
    await close();

    await expect.element(chip(TAG, termKey)).toBeVisible();

    await expectShown([TIER_TWO_TABLE, TIER_ONE_DASHBOARD]);

    const filter = await pick(explore, 'Tier', 'tier.tier2');
    await close();

    expect(shouldsFor(filter, TAG)).toEqual([[term(TAG, termKey)]]);
    expect(shouldsFor(filter, TIER)).toEqual([[term(TIER, 'tier.tier2')]]);

    await expectShown([TIER_TWO_TABLE]);
  });

  test('a domain ANDs with an asset type', async () => {
    const domainKey = lower(ASSET_DOMAIN);
    const explore = await open((filter) => {
      if (!has(filter, domainKey)) {
        return ALL;
      }

      return has(filter, ENTITY_TYPE)
        ? [TIER_ONE_TABLE]
        : [TIER_ONE_TABLE, TIER_TWO_TOPIC];
    });
    await pick(explore, 'Domains', domainKey, ASSET_DOMAIN);
    await close();

    await expect.element(chip(DOMAIN, domainKey)).toBeVisible();

    await expectShown([TIER_ONE_TABLE, TIER_TWO_TOPIC]);

    const filter = await pick(explore, 'Data Assets', 'table');
    await close();

    expect(shouldsFor(filter, DOMAIN)).toEqual([[term(DOMAIN, domainKey)]]);
    expect(shouldsFor(filter, ENTITY_TYPE)).toEqual([
      [term(ENTITY_TYPE, 'table')],
    ]);

    await expect.element(chip(ENTITY_TYPE, 'table')).toBeVisible();

    await expectShown([TIER_ONE_TABLE]);
  });

  test('a certification union is one should, and a column card omits its table certification', async () => {
    const goldKey = lower(GOLD);
    const silverKey = lower(SILVER);
    const explore = await open((filter) =>
      ALL.filter(
        (d) =>
          (has(filter, goldKey) && d.certification?.tagLabel.tagFQN === GOLD) ||
          (has(filter, silverKey) &&
            d.certification?.tagLabel.tagFQN === SILVER) ||
          !has(filter, CERTIFICATION)
      )
    );
    await pick(explore, 'Certification', goldKey, 'PwGold');
    await close();

    await expectShown([TIER_ONE_TABLE, TIER_TWO_TOPIC]);

    await expect
      .element(cardOf(TIER_ONE_TABLE).getByTestId(`certification-${GOLD}`))
      .toBeVisible();

    const filter = await pick(explore, 'Certification', silverKey, 'PwSilver');
    await close();

    expect(shouldsFor(filter, CERTIFICATION)).toEqual([
      [term(CERTIFICATION, goldKey), term(CERTIFICATION, silverKey)],
    ]);

    await expect.element(chip(CERTIFICATION, goldKey)).toBeVisible();
    await expect.element(chip(CERTIFICATION, silverKey)).toBeVisible();

    await expectShown([TIER_ONE_TABLE, TIER_ONE_DASHBOARD, TIER_TWO_TOPIC]);
  });

  test('a column card does not show the certification its doc carries from the table', async () => {
    const columnFqn = `${TIER_ONE_TABLE.fullyQualifiedName}.user_id`;
    // Column docs are indexed with their table's certification.
    const column = {
      ...doc(6, 'user_id', 'tableColumn', GOLD),
      fullyQualifiedName: columnFqn,
    };
    const explore = serveExplore({ corpus: { tableColumn: [column] } });
    worker.use(
      http.get('/api/v1/columns/name/:fqn', () => HttpResponse.json(column))
    );
    const quickFilter = JSON.stringify({
      query: { bool: { must: [{ term: { fullyQualifiedName: columnFqn } }] } },
    });
    await openExplore(
      `/explore/columns?${new URLSearchParams({
        search: 'user_id',
        quickFilter,
      })}`
    );

    await expect
      .element(cardOf(column), { timeout: scaled(30_000) })
      .toBeVisible();
    await expect
      .element(cardOf(column).getByTestId(`certification-${GOLD}`))
      .not.toBeInTheDocument();

    const search = explore.searches.find(
      (q) => q.get('index') === 'tableColumn' && isResultsSearch(q)
    );

    expect(search && JSON.stringify(queryFilterOf(search))).toContain(
      JSON.stringify({ term: { fullyQualifiedName: columnFqn } })
    );
  });

  test('a deep-linked filter URL restores its chip and searches with it', async () => {
    const results = (filter: string) =>
      has(filter, 'tier.tier1') ? [TIER_ONE_TABLE, TIER_ONE_DASHBOARD] : ALL;
    let explore = serve(results);
    const screen = await openExplore();
    const filter = await pick(explore, 'Tier', 'tier.tier1');
    await close();

    await expect.element(chip(TIER, 'tier.tier1')).toBeVisible();

    const url = currentUrl();

    expect(url).toContain('quickFilter');

    await screen.unmount();
    explore = await open(results, url);

    await expect
      .element(chip(TIER, 'tier.tier1'), { timeout: scaled(30_000) })
      .toBeVisible();
    await expect
      .poll(() => {
        const search = lastResultsSearch(explore);

        return search && queryFilterOf(search);
      })
      .toEqual(filter);

    await expectShown([TIER_ONE_TABLE, TIER_ONE_DASHBOARD]);
  });

  test('an owner ANDs with an asset type', async () => {
    const ownerKey = lower(OWNER_NAME);
    const explore = await open((filter) =>
      has(filter, ownerKey) ? [TIER_ONE_TABLE] : ALL
    );
    await pick(explore, 'Owners', ownerKey, ownerKey);
    await close();

    await expectShown([TIER_ONE_TABLE]);

    const filter = await pick(explore, 'Data Assets', 'table');
    await close();

    expect(shouldsFor(filter, OWNER)).toEqual([[term(OWNER, ownerKey)]]);
    expect(shouldsFor(filter, ENTITY_TYPE)).toEqual([
      [term(ENTITY_TYPE, 'table')],
    ]);

    await expect.element(chip(ENTITY_TYPE, 'table')).toBeVisible();

    await expectShown([TIER_ONE_TABLE]);
  });
});
