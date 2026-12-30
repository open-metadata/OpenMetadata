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
 * Explore under a navbar domain pick lists that domain's subtree and nothing
 * else: playwright/e2e/Features/DomainFilterQueryFilter.spec.ts's Explore
 * checks, Explore's and the navbar search's suggestions. Picking a domain
 * saves it on the user and reloads the app
 * (`navigate(0)`), so each test starts from the state that reload restores:
 * the pick in the persisted domain store, with the request interceptor
 * AuthProvider installs (`withDomainFilter`) adding it to every search. The
 * search evaluates the query it receives (queryDsl.ts).
 */
import { http, HttpResponse } from 'msw';
import { afterAll, beforeAll, describe, expect, test } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { page, userEvent } from 'vitest/browser';
import { GlobalSearchBar } from '../../../components/GlobalSearchBar/GlobalSearchBar';
import { DEFAULT_DOMAIN_VALUE } from '../../../constants/constants';
import { Domain } from '../../../generated/entity/domains/domain';
import { withDomainFilter } from '../../../hoc/withDomainFilter';
import { useDomainStore } from '../../../hooks/useDomainStore';
import axiosClient from '../../../rest';
import { openExplore, serveExplore } from '../advanced-search/queryBuilder';
import { DOMAINS } from '../fixtures/domains';
import { uid } from '../fixtures/entities';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { refOf } from './domainPage';
import { filterDocs } from './queryDsl';

const ENG: Domain = { ...DOMAINS[0], name: 'Eng', fullyQualifiedName: 'Eng' };
// Shares ENG's name as a prefix without the dot: never in ENG's subtree.
const ENG123: Domain = {
  ...DOMAINS[1],
  name: 'Eng123',
  fullyQualifiedName: 'Eng123',
};
const sub = (parent: Domain, name: string, i: number): Domain => ({
  ...DOMAINS[0],
  id: uid('6d5e4f00', i),
  name,
  displayName: name,
  fullyQualifiedName: `${parent.fullyQualifiedName}.${name}`,
  parent: refOf(parent),
});
const ENG_DATA = sub(ENG, 'Data', 1);
const ENG_DATA_RAW = sub(ENG_DATA, 'Raw', 2);

const asset = (
  name: string,
  i: number,
  entityType: string,
  domain?: Domain,
  tier?: string
) => ({
  id: uid('6d5e4f10', i),
  name,
  displayName: name,
  fullyQualifiedName: `pw_svc.${name}`,
  entityType,
  domains: domain ? [refOf(domain)] : [],
  tier: tier ? { tagFQN: tier } : undefined,
  tags: [],
});

const ASSETS = [
  asset('eng_table', 1, 'table', ENG, 'tier.tier1'),
  asset('eng_topic', 2, 'topic', ENG),
  asset('eng_dashboard', 3, 'dashboard', ENG),
  asset('eng_data_table', 4, 'table', ENG_DATA, 'tier.tier1'),
  asset('eng_raw_table', 5, 'table', ENG_DATA_RAW),
  asset('eng123_table', 6, 'table', ENG123),
  asset('domainless_table', 7, 'table', undefined, 'tier.tier1'),
];

const serveScopedSearch = () => {
  const explore = serveExplore({ values: ['tier.tier1'] });
  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const params = new URL(request.url).searchParams;
      explore.searches.push(params);
      const hits = filterDocs(ASSETS, params.get('query_filter') ?? '');

      return HttpResponse.json({
        hits: {
          total: { value: hits.length },
          hits: hits.map((h) => ({
            _index: `${h.entityType}_search_index`,
            _id: h.id,
            _source: h,
          })),
        },
        aggregations: {},
      });
    })
  );

  return explore;
};

const pick = (domain?: Domain) =>
  useDomainStore.setState({
    activeDomain: domain?.fullyQualifiedName ?? DEFAULT_DOMAIN_VALUE,
    activeDomainEntityRef: domain && refOf(domain),
  });

const shown = () =>
  page
    .getByCSS('[data-testid*="-data-card_pw_svc."]')
    .elements()
    .map((card) => card.dataset.testid?.split('pw_svc.').pop() ?? '')
    .sort();

const open = async (url = '/explore') => {
  await openExplore(url);
  await networkIdle();
};

describe('Explore under a navbar domain pick', suiteTimeout(180_000), () => {
  let interceptor: number;

  beforeAll(() => {
    interceptor = axiosClient.interceptors.request.use(withDomainFilter);
  });

  afterAll(() => {
    axiosClient.interceptors.request.eject(interceptor);
  });

  test.each([
    [
      'a domain lists its own assets of every type and its subdomains’ to any depth',
      ENG,
      [
        'eng_dashboard',
        'eng_data_table',
        'eng_raw_table',
        'eng_table',
        'eng_topic',
      ],
    ],
    [
      'a subdomain lists its own and its subdomain’s assets',
      ENG_DATA,
      ['eng_data_table', 'eng_raw_table'],
    ],
    [
      'a name that only shares a prefix without the dot is a different domain',
      ENG123,
      ['eng123_table'],
    ],
  ])('%s', async (_, domain, visible) => {
    serveScopedSearch();
    pick(domain);
    await open();

    await expect.poll(shown).toEqual(visible);
  });

  test('the pick survives a reload and still scopes Explore', async () => {
    serveScopedSearch();
    pick(ENG_DATA);
    await open();

    await expect.poll(shown).toEqual(['eng_data_table', 'eng_raw_table']);

    await cleanup();
    await open();

    expect(useDomainStore.getState().activeDomain).toBe(
      ENG_DATA.fullyQualifiedName
    );

    await expect.poll(shown).toEqual(['eng_data_table', 'eng_raw_table']);
  });

  test('a quick filter is kept when the pick is set and cleared', async () => {
    serveScopedSearch();
    pick();
    await open();
    await userEvent.click(page.getByTestId('search-dropdown-Tier'));
    await userEvent.click(page.getByTestId('tier.tier1'));
    const update = page.getByTestId('update-btn');
    if (update.query()) {
      await userEvent.click(update);
    }
    await networkIdle();

    await expect
      .poll(shown)
      .toEqual(['domainless_table', 'eng_data_table', 'eng_table']);

    // Picking reloads the app on the same URL, which carries the quick filter.
    const url = location.pathname + location.search;
    await cleanup();
    pick(ENG);
    await open(url);

    await expect.poll(shown).toEqual(['eng_data_table', 'eng_table']);

    await cleanup();
    pick();
    await open(url);

    await expect
      .poll(shown)
      .toEqual(['domainless_table', 'eng_data_table', 'eng_table']);
  });

  test('the navbar search suggests only the picked domain’s assets', async () => {
    const answered: string[] = [];
    worker.use(
      http.get('/api/v1/system/search/nlq', () => HttpResponse.json(false)),
      http.get('/api/v1/search/query', ({ request }) => {
        const params = new URL(request.url).searchParams;
        const q = (params.get('q') ?? '').replace(/\*/g, '').toLowerCase();
        const hits = filterDocs(
          ASSETS,
          params.get('query_filter') ?? ''
        ).filter((a) => a.name.toLowerCase().includes(q));
        answered.push(q);

        return HttpResponse.json({
          hits: {
            total: { value: hits.length },
            hits: hits.map((h) => ({
              _index: `${h.entityType}_search_index`,
              _id: h.id,
              _source: h,
            })),
          },
          aggregations: {},
        });
      })
    );
    pick(ENG);
    await renderApp('/explore', undefined, { router: <GlobalSearchBar /> });
    const box = page.getByTestId('searchBox');

    await expect.element(box, { timeout: scaled(60_000) }).toBeVisible();

    await userEvent.fill(box, 'eng_table');

    await expect
      .element(
        page
          .getByTestId('group-table')
          .getByTestId('data-name')
          .filter({ hasText: 'pw_svc.eng_table' })
      )
      .toBeVisible();

    await userEvent.fill(box, 'domainless_table');

    // The bar debounces by 400ms, longer than networkIdle's quiet window.
    await expect.poll(() => answered).toContain('domainless_table');

    await networkIdle();

    await expect
      .element(page.getByText('pw_svc.domainless_table', { exact: true }))
      .not.toBeInTheDocument();
  });
});
