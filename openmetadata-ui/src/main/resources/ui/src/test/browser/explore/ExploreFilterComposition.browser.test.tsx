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
 * mocked. The documents carry the filtered fields and every results search is
 * answered through the `query_filter` it sent (`matchesQueryFilter`), so a
 * card only goes when the page sent a filter that drops it. How the real
 * index matches documents is the search server's concern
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
const ASSET_DOMAIN_REF = {
  id: uid('d0c0a1e5', 1),
  type: 'domain',
  name: ASSET_DOMAIN,
  fullyQualifiedName: ASSET_DOMAIN,
  displayName: ASSET_DOMAIN,
};
const OWNER_NAME = 'PW Composition Owner';

const PERSONAL = 'PersonalData.Personal';

interface Fields {
  tier?: string;
  tags?: string[];
  certification?: string;
  domain?: boolean;
  owner?: boolean;
}

interface Doc {
  id: string;
  name: string;
  displayName: string;
  fullyQualifiedName: string;
  entityType: string;
  tier?: { tagFQN: string };
  tags?: { tagFQN: string }[];
  certification?: { tagLabel: { tagFQN: string } };
  domains?: { displayName: string }[];
  ownerDisplayName?: string[];
}

/** A document carrying the indexed fields the quick filters match on. */
const doc = (
  i: number,
  name: string,
  entityType: string,
  { tier, tags, certification, domain, owner }: Fields = {}
): Doc => ({
  id: uid('4f5a6b7c', i),
  name,
  displayName: name,
  fullyQualifiedName: `pw_svc.${name}`,
  entityType,
  ...(tier && { tier: { tagFQN: tier } }),
  ...(tags && { tags: tags.map((tagFQN) => ({ tagFQN })) }),
  ...(certification && {
    certification: { tagLabel: { tagFQN: certification } },
  }),
  ...(domain && { domains: [ASSET_DOMAIN_REF] }),
  ...(owner && { ownerDisplayName: [OWNER_NAME] }),
});

const TIER_ONE_TABLE = doc(1, 'pw_tier_one_table', 'table', {
  tier: 'Tier.Tier1',
  tags: [PERSONAL],
  certification: GOLD,
  domain: true,
  owner: true,
});
const TIER_TWO_TABLE = doc(2, 'pw_tier_two_table', 'table', {
  tier: 'Tier.Tier2',
  tags: [TERM],
});
const TIER_ONE_DASHBOARD = doc(3, 'pw_tier_one_dashboard', 'dashboard', {
  tier: 'Tier.Tier1',
  tags: [TERM],
  certification: SILVER,
});
// PersonalData without Tier1, and an owner on another type: the tier AND tag
// and owner AND type tests each need a document only the second filter drops.
const TIER_TWO_TOPIC = doc(4, 'pw_tier_two_topic', 'topic', {
  tier: 'Tier.Tier2',
  tags: [PERSONAL],
  certification: GOLD,
  domain: true,
  owner: true,
});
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
  [TAG]: [PERSONAL, TERM].map((tagFQN) => ({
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
      source: { domains: [ASSET_DOMAIN_REF] },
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

/** Serves Explore over `ALL`, each results search narrowed by its `query_filter`. */
const serve = () => {
  const explore = serveExplore({
    corpus: { dataAsset: ALL },
    buckets: BUCKETS,
    applyQueryFilter: true,
  });
  worker.use(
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

const open = async (url = '/explore') => {
  const explore = serve();
  await openExplore(url);

  return explore;
};

const lastResultsSearch = (explore: Explore, from = 0) =>
  explore.searches.slice(from).filter(isResultsSearch).at(-1);

/**
 * Opens the `label` dropdown, picks option `key` (typing `search` first, if
 * given), closes the dropdown and returns the `query_filter` of the results
 * search the pick applied.
 */
const pick = async (
  explore: Explore,
  label: string,
  key: string,
  search?: string
) => {
  await userEvent.click(page.getByTestId(`search-dropdown-${label}`));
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

  await userEvent.keyboard('{Escape}');

  await expect.element(menu()).not.toBeInTheDocument();

  return queryFilterOf(lastResultsSearch(explore, from) as URLSearchParams);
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

  return pick(explore, 'Tier', 'tier.tier2');
};

describe('Explore filter composition', suiteTimeout(120_000), () => {
  test('Tier1 OR Tier2 is one should holding both terms', async () => {
    const explore = await open();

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
    const explore = await open();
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
    const explore = await open();
    await pick(explore, 'Tier', 'tier.tier1');

    await expectShown([TIER_ONE_TABLE, TIER_ONE_DASHBOARD]);

    const filter = await pick(
      explore,
      'Tag',
      'personaldata.personal',
      'PersonalData'
    );

    expect(shouldsFor(filter, TIER)).toEqual([[term(TIER, 'tier.tier1')]]);
    expect(shouldsFor(filter, TAG)).toEqual([
      [term(TAG, 'personaldata.personal')],
    ]);

    await expect.element(chip(TIER, 'tier.tier1')).toBeVisible();
    await expect.element(chip(TAG, 'personaldata.personal')).toBeVisible();

    // The tag drops the dashboard; the tier keeps out the PersonalData topic.
    await expectShown([TIER_ONE_TABLE]);
  });

  test('an asset-type union ANDs with a tier union', async () => {
    const explore = await open();
    await pick(explore, 'Data Assets', 'table');
    await pick(explore, 'Data Assets', 'topic');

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
    const explore = await open();
    await pick(explore, 'Tag', termKey, 'PwCompositionTerm');

    await expect.element(chip(TAG, termKey)).toBeVisible();

    await expectShown([TIER_TWO_TABLE, TIER_ONE_DASHBOARD]);

    const filter = await pick(explore, 'Tier', 'tier.tier2');

    expect(shouldsFor(filter, TAG)).toEqual([[term(TAG, termKey)]]);
    expect(shouldsFor(filter, TIER)).toEqual([[term(TIER, 'tier.tier2')]]);

    await expectShown([TIER_TWO_TABLE]);
  });

  test('a domain ANDs with an asset type', async () => {
    const domainKey = lower(ASSET_DOMAIN);
    const explore = await open();
    await pick(explore, 'Domains', domainKey, ASSET_DOMAIN);

    await expect.element(chip(DOMAIN, domainKey)).toBeVisible();

    await expectShown([TIER_ONE_TABLE, TIER_TWO_TOPIC]);

    const filter = await pick(explore, 'Data Assets', 'table');

    expect(shouldsFor(filter, DOMAIN)).toEqual([[term(DOMAIN, domainKey)]]);
    expect(shouldsFor(filter, ENTITY_TYPE)).toEqual([
      [term(ENTITY_TYPE, 'table')],
    ]);

    await expect.element(chip(ENTITY_TYPE, 'table')).toBeVisible();

    await expectShown([TIER_ONE_TABLE]);
  });

  test('a certification union is one should, and a table card shows its certification', async () => {
    const goldKey = lower(GOLD);
    const silverKey = lower(SILVER);
    const explore = await open();
    await pick(explore, 'Certification', goldKey, 'PwGold');

    await expectShown([TIER_ONE_TABLE, TIER_TWO_TOPIC]);

    await expect
      .element(cardOf(TIER_ONE_TABLE).getByTestId(`certification-${GOLD}`))
      .toBeVisible();

    const filter = await pick(explore, 'Certification', silverKey, 'PwSilver');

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
      ...doc(6, 'user_id', 'tableColumn', { certification: GOLD }),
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
    // The card's header rendered, so the missing badge is not an empty card.
    await expect
      .element(cardOf(column).getByTestId('entity-header-display-name'))
      .toHaveTextContent('user_id');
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
    let explore = serve();
    const screen = await openExplore();
    const filter = await pick(explore, 'Tier', 'tier.tier1');

    await expect.element(chip(TIER, 'tier.tier1')).toBeVisible();

    const url = currentUrl();

    expect(url).toContain('quickFilter');

    await screen.unmount();
    explore = await open(url);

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

  // https://github.com/open-metadata/OpenMetadata/issues/39376
  test('a deep-linked clause no chip shows survives a chip edit and goes with Clear All', async () => {
    const uncertified = { must_not: [{ exists: { field: CERTIFICATION } }] };
    const quickFilter = {
      query: {
        bool: {
          must: [{ bool: { should: [term(TIER, 'tier.tier2')] } }],
          ...uncertified,
        },
      },
    };
    const explore = await open(
      `/explore?quickFilter=${encodeURIComponent(JSON.stringify(quickFilter))}`
    );
    const otherFilters = page.getByTestId('query-chip-non-chip-filter');

    await expect
      .element(chip(TIER, 'tier.tier2'), { timeout: scaled(30_000) })
      .toBeVisible();
    await expect.element(otherFilters).toBeVisible();

    await expectShown([TIER_TWO_TABLE]);

    const from = explore.searches.length;
    await userEvent.click(page.getByTestId(`remove-chip-${TIER}-tier.tier2`));

    await expect
      .poll(() => {
        const search = lastResultsSearch(explore, from);

        return search && queryFilterOf(search);
      })
      .toEqual({ query: { bool: uncertified } });
    await expect.element(otherFilters).toBeVisible();

    await expectShown([TIER_TWO_TABLE, UNTIERED_TABLE]);

    await userEvent.click(page.getByTestId('clear-all-chips'));

    await expect.element(otherFilters).not.toBeInTheDocument();

    await expectShown(ALL);
  });

  test('an owner ANDs with an asset type', async () => {
    const ownerKey = lower(OWNER_NAME);
    const explore = await open();
    await pick(explore, 'Owners', ownerKey, ownerKey);

    await expectShown([TIER_ONE_TABLE, TIER_TWO_TOPIC]);

    const filter = await pick(explore, 'Data Assets', 'table');

    expect(shouldsFor(filter, OWNER)).toEqual([[term(OWNER, ownerKey)]]);
    expect(shouldsFor(filter, ENTITY_TYPE)).toEqual([
      [term(ENTITY_TYPE, 'table')],
    ]);

    await expect.element(chip(ENTITY_TYPE, 'table')).toBeVisible();

    // The asset type drops the owner's topic.
    await expectShown([TIER_ONE_TABLE]);
  });
});
