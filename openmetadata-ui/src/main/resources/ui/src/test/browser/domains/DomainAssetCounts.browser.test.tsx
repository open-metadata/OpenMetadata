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
 * A domain's Assets and Data Products counts and cards: a domain counts its
 * subdomains' assets and data products with its own, a subdomain only its
 * own. The fake evaluates the query filter each tab sends (queryDsl.ts), so
 * the counts follow from the filter the page builds. That search applies the
 * filter to the real index is DomainSearchAssetsIT's job.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Domain } from '../../../generated/entity/domains/domain';
import { DOMAINS } from '../fixtures/domains';
import { uid } from '../fixtures/entities';
import { EMPTY_LIST, worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import {
  refOf,
  serveDomainPages,
  serveEmptySearch,
  waitForDomainHeader,
} from './domainPage';
import { filterDocs } from './queryDsl';

const [PARENT] = DOMAINS;
const SUB: Domain = {
  ...DOMAINS[1],
  name: 'PW_Counted_Sub',
  displayName: 'PW Counted Sub',
  fullyQualifiedName: `${PARENT.fullyQualifiedName}.PW_Counted_Sub`,
  parent: refOf(PARENT),
};

const doc = (n: number, entityType: string, domain: Domain) => ({
  id: uid('4b3c2d00', n),
  name: `pw_counted_${n}`,
  displayName: `pw_counted_${n}`,
  fullyQualifiedName:
    entityType === 'table'
      ? `pw_svc.pw_db.pw_schema.pw_counted_${n}`
      : `pw_counted_${n}`,
  entityType,
  domains: [refOf(domain)],
});

const COUNTED = [
  doc(1, 'table', PARENT),
  doc(2, 'table', PARENT),
  doc(3, 'table', SUB),
];
/** The assets the Assets tab's search answers from; each test sets them. */
let TABLES = COUNTED;
// A glossary assigned to the domain, and its term, which inherits it.
const GLOSSARY = {
  ...doc(21, 'glossary', PARENT),
  fullyQualifiedName: 'PW_Domain_Glossary',
};
const INHERITED_TERM = {
  ...doc(22, 'glossaryTerm', PARENT),
  fullyQualifiedName: 'PW_Domain_Glossary.PW_Inherited_Term',
  domains: [{ ...refOf(PARENT), inherited: true }],
};
const DATA_PRODUCTS = [
  doc(11, 'dataProduct', PARENT),
  doc(12, 'dataProduct', SUB),
];

/** Answers the Assets and Data Products tabs by evaluating their filters. */
const serveCountedSearch = () =>
  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const params = new URL(request.url).searchParams;
      const index = params.get('index');
      const corpus =
        index === 'all'
          ? TABLES
          : index === 'data_product_search_index' || index === 'dataProduct'
          ? DATA_PRODUCTS
          : undefined;
      if (!corpus) {
        return undefined;
      }
      const hits = filterDocs(corpus, params.get('query_filter') ?? '');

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
    }),
    http.get('/api/v1/:endpoint/name/:fqn', ({ params }) =>
      ['tables', 'glossaries', 'glossaryTerms'].includes(
        String(params.endpoint)
      )
        ? HttpResponse.json(
            TABLES.find((t) => t.fullyQualifiedName === params.fqn)
          )
        : undefined
    ),
    http.get('/api/v1/dataProducts/name/:fqn', ({ params }) =>
      HttpResponse.json(
        DATA_PRODUCTS.find((d) => d.fullyQualifiedName === params.fqn)
      )
    ),
    http.get('/api/v1/lineage/getPaginationInfo', () =>
      HttpResponse.json({ upstreamDepthInfo: [], downstreamDepthInfo: [] })
    ),
    http.get('/api/v1/dataQuality/testCases/testCaseIncidentStatus', () =>
      HttpResponse.json(EMPTY_LIST)
    )
  );

const count = (tab: string) => page.getByTestId(tab).getByTestId('count');

const openTab = async (domain: Domain, tab: string) => {
  serveEmptySearch();
  serveCountedSearch();
  serveDomainPages([PARENT, SUB]);
  await renderApp(`/domain/${domain.fullyQualifiedName}`);
  await waitForDomainHeader(domain);
  await userEvent.click(page.getByTestId(tab));
};

const cards = (prefix: string) =>
  page.getByCSS(`[data-testid^="${prefix}"]`).elements().length;

describe('Domain asset and data product counts', suiteTimeout(150_000), () => {
  beforeEach(() => {
    TABLES = COUNTED;
  });

  test.each([
    ['a domain counts its subdomain’s assets with its own', PARENT, 3],
    ['a subdomain counts only its own assets', SUB, 1],
  ])('%s', async (_, domain, expected) => {
    await openTab(domain, 'assets');

    await expect
      .element(count('assets'), { timeout: scaled(30_000) })
      .toHaveTextContent(String(expected));
    await expect.poll(() => cards('table-data-card_')).toBe(expected);
  });

  test.each([
    ['a domain counts its subdomain’s data products with its own', PARENT, 2],
    ['a subdomain counts only its own data products', SUB, 1],
  ])('%s', async (_, domain, expected) => {
    await openTab(domain, 'data_products');

    await expect
      .element(count('data_products'), { timeout: scaled(30_000) })
      .toHaveTextContent(String(expected));
    await expect
      .poll(() => cards('table-data-card_pw_counted_1'))
      .toBe(expected);
  });

  test('a glossary assigned to the domain is listed with the term that inherits it', async () => {
    TABLES = [GLOSSARY, INHERITED_TERM];
    await openTab(PARENT, 'assets');

    for (const asset of TABLES) {
      await expect
        .element(
          page.getByTestId(`table-data-card_${asset.fullyQualifiedName}`)
        )
        .toBeVisible();
    }
  });
});
