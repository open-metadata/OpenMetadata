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
 * A domain's Assets tab lists the assets of its whole subtree and nothing
 * else, alone and combined with a quick filter: the "Multi-nested domain
 * hierarchy" matrix of playwright/e2e/Features/DomainFilterQueryFilter.spec.ts.
 * The search answers by evaluating the query the tab sends (queryDsl.ts)
 * against tables indexed with their domain, tier and tags; that Elasticsearch
 * answers the same subtree query the same way is DomainSearchAssetsIT's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Domain } from '../../../generated/entity/domains/domain';
import { DOMAINS } from '../fixtures/domains';
import { uid } from '../fixtures/entities';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import {
  refOf,
  serveDomainPages,
  serveEmptySearch,
  waitForDomainHeader,
} from './domainPage';
import { filterDocs } from './queryDsl';

const ROOT: Domain = DOMAINS[0];
const child = (parent: Domain, name: string, i: number): Domain => ({
  id: uid('5c4d3e00', i),
  name,
  displayName: name,
  fullyQualifiedName: `${parent.fullyQualifiedName}.${name}`,
  description: name,
  domainType: ROOT.domainType,
  parent: refOf(parent),
});
const SUB1 = child(ROOT, 'PW_Sub1', 1);
const SUB_SUB = child(SUB1, 'PW_SubSub', 2);
const SUB2 = child(ROOT, 'PW_Sub2', 3);

// Keyword fields are lowercase-normalized in the index, as are their buckets.
const TIER1 = 'tier.tier1';
const TIER5 = 'tier.tier5';
const PERSONAL = 'personaldata.personal';
const PII = 'pii.sensitive';

const table = (
  key: string,
  i: number,
  domain: Domain,
  tier?: string,
  tags: string[] = []
) => ({
  id: uid('5c4d3e10', i),
  name: key,
  displayName: key,
  fullyQualifiedName: `pw_svc.pw_db.pw_schema.${key}`,
  entityType: 'table',
  domains: [refOf(domain)],
  tier: tier ? { tagFQN: tier } : undefined,
  tags: tags.map((tagFQN) => ({ tagFQN })),
});

const TABLES = [
  table('rootTable', 1, ROOT, TIER1),
  table('subDomain1Table1', 2, SUB1, TIER5),
  table('subDomain1Table2', 3, SUB1, undefined, [PERSONAL]),
  table('subSubDomainTable1', 4, SUB_SUB, TIER5, [PII]),
  table('subSubDomainTable2', 5, SUB_SUB, undefined, [PERSONAL]),
  table('subDomain2Table', 6, SUB2, TIER5),
];

interface Filter {
  name: string;
  menu: RegExp;
  dropdown: string;
  field: string;
  option: string;
}

const filter = (
  name: string,
  menu: RegExp,
  dropdown: string,
  field: string,
  option: string
): Filter => ({ name, menu, dropdown, field, option });

const TIER1_FILTER = filter(
  'Tier1',
  /Tier/i,
  'search-dropdown-Tier',
  'tier.tagFQN',
  TIER1
);
const TIER5_FILTER = filter(
  'Tier5',
  /Tier/i,
  'search-dropdown-Tier',
  'tier.tagFQN',
  TIER5
);
const PERSONAL_FILTER = filter(
  'PersonalData.Personal',
  /^Tag$/i,
  'search-dropdown-Tag',
  'tags.tagFQN',
  PERSONAL
);
const PII_FILTER = filter(
  'PII.Sensitive',
  /^Tag$/i,
  'search-dropdown-Tag',
  'tags.tagFQN',
  PII
);
const TYPE_FILTER = filter(
  'Entity Type table',
  /Entity Type/i,
  'search-dropdown-entityType',
  'entityType',
  'table'
);

/** The buckets a terms aggregation returns for `field` over every table. */
const bucketsOf = (field: string) => {
  const values = TABLES.flatMap((t) => {
    if (field === 'tier.tagFQN') {
      return t.tier ? [t.tier.tagFQN] : [];
    }

    return field === 'tags.tagFQN'
      ? t.tags.map((tag) => tag.tagFQN)
      : [t.entityType];
  });

  return [...new Set(values)].map((key) => ({
    key,
    doc_count: values.filter((v) => v === key).length,
  }));
};

const serveAssets = () =>
  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const params = new URL(request.url).searchParams;
      if (params.get('index') !== 'all') {
        return undefined;
      }
      const hits = filterDocs(TABLES, params.get('query_filter') ?? '');

      return HttpResponse.json({
        hits: {
          total: { value: hits.length },
          hits: hits.map((h) => ({
            _index: 'table_search_index',
            _id: h.id,
            _source: h,
          })),
        },
        aggregations: {},
      });
    }),
    http.get('/api/v1/search/aggregate', ({ request }) => {
      const field = new URL(request.url).searchParams.get('field') ?? '';

      return HttpResponse.json({
        hits: { total: { value: 0 }, hits: [] },
        aggregations: { [`sterms#${field}`]: { buckets: bucketsOf(field) } },
      });
    }),
    http.get('/api/v1/tables/name/:fqn', ({ params }) =>
      HttpResponse.json(TABLES.find((t) => t.fullyQualifiedName === params.fqn))
    ),
    http.get('/api/v1/lineage/getPaginationInfo', () =>
      HttpResponse.json({ upstreamDepthInfo: [], downstreamDepthInfo: [] })
    ),
    http.get('/api/v1/dataQuality/testCases/testCaseIncidentStatus', () =>
      HttpResponse.json(EMPTY_LIST)
    )
  );

const shown = () =>
  page
    .getByCSS('[data-testid^="table-data-card_"]')
    .elements()
    .map((card) => card.dataset.testid?.split('.').pop() ?? '')
    .sort();

const applyFilter = async ({ menu, dropdown, option }: Filter) => {
  await userEvent.click(page.getByTestId('asset-filter-button'));
  const item = page.getByRole('menuitemcheckbox', { name: menu });
  await userEvent.click(item);

  // The menu animates out over the filter bar; press the dropdown once it is gone.
  await expect.element(item).not.toBeInTheDocument();

  await userEvent.click(page.getByTestId(dropdown));
  const menuList = page.getByTestId('drop-down-menu');
  await userEvent.click(menuList.getByTestId(option));
  await userEvent.click(page.getByTestId('update-btn'));

  await expect.element(menuList).not.toBeInTheDocument();

  await networkIdle();
};

const SCENARIOS: [Domain, Filter | undefined, string[]][] = [
  [
    SUB1,
    undefined,
    [
      'subDomain1Table1',
      'subDomain1Table2',
      'subSubDomainTable1',
      'subSubDomainTable2',
    ],
  ],
  [SUB1, TIER5_FILTER, ['subDomain1Table1', 'subSubDomainTable1']],
  [SUB1, PERSONAL_FILTER, ['subDomain1Table2', 'subSubDomainTable2']],
  [SUB1, PII_FILTER, ['subSubDomainTable1']],
  [
    SUB1,
    TYPE_FILTER,
    [
      'subDomain1Table1',
      'subDomain1Table2',
      'subSubDomainTable1',
      'subSubDomainTable2',
    ],
  ],
  [SUB_SUB, undefined, ['subSubDomainTable1', 'subSubDomainTable2']],
  [SUB_SUB, TIER5_FILTER, ['subSubDomainTable1']],
  [SUB_SUB, PERSONAL_FILTER, ['subSubDomainTable2']],
  [SUB_SUB, PII_FILTER, ['subSubDomainTable1']],
  [SUB_SUB, TYPE_FILTER, ['subSubDomainTable1', 'subSubDomainTable2']],
  [SUB2, undefined, ['subDomain2Table']],
  [SUB2, TIER5_FILTER, ['subDomain2Table']],
  [SUB2, TYPE_FILTER, ['subDomain2Table']],
  [ROOT, undefined, TABLES.map((t) => t.name)],
  [ROOT, TIER1_FILTER, ['rootTable']],
  [
    ROOT,
    TIER5_FILTER,
    ['subDomain1Table1', 'subSubDomainTable1', 'subDomain2Table'],
  ],
];

describe(
  'A domain’s Assets tab scopes to its subtree',
  suiteTimeout(150_000),
  () => {
    test.each(
      SCENARIOS.map(([domain, f, visible]) => ({
        title: `${domain.name}${f ? ` with ${f.name}` : ''}`,
        domain,
        f,
        visible,
      }))
    )('$title', async ({ domain, f, visible }) => {
      serveEmptySearch();
      serveAssets();
      serveDomainPages([ROOT, SUB1, SUB_SUB, SUB2]);
      await renderApp(`/domain/${domain.fullyQualifiedName}`);
      await waitForDomainHeader(domain);
      await userEvent.click(page.getByTestId('assets'));

      await expect
        .element(page.getByCSS('[data-testid^="table-data-card_"]').first(), {
          timeout: scaled(30_000),
        })
        .toBeVisible();

      if (f) {
        await applyFilter(f);
      }

      await expect.poll(shown).toEqual([...visible].sort());
    });
  }
);
