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
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { DataProduct } from '../../../generated/entity/domains/dataProduct';
import { Domain } from '../../../generated/entity/domains/domain';
import { DOMAINS } from '../fixtures/domains';
import { many, uid } from '../fixtures/entities';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl, renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const [SOURCE, DESTINATION] = DOMAINS;

const product = (i: number, domain: Domain): DataProduct => ({
  id: uid('5a7b8c9d', i),
  name: `pw_product_${String(i).padStart(2, '0')}`,
  displayName: `pw_product_${String(i).padStart(2, '0')}`,
  fullyQualifiedName: `pw_product_${String(i).padStart(2, '0')}`,
  description: `Data product ${i}`,
  domains: [
    {
      id: domain.id,
      type: 'domain',
      name: domain.name,
      fullyQualifiedName: domain.fullyQualifiedName,
    },
  ],
});

// Three pages of 25 in the source, one product in the destination.
const PRODUCTS = [
  ...many(51, (i) => product(i, SOURCE)),
  product(52, DESTINATION),
];

const hits = <T extends { id: string }>(
  docs: T[],
  total: number,
  index: string
) =>
  HttpResponse.json({
    hits: {
      total: { value: total },
      hits: docs.map((doc) => ({ _index: index, _id: doc.id, _source: doc })),
    },
    aggregations: {},
  });

/**
 * The Domains page and a domain's data products: each domain by name, the
 * domain list and tree, and `index=dataProduct` searches paged by from/size
 * and scoped by the domain in their query_filter, with each product by name.
 * Returns each data product page request, as `{ domain, from, size }`.
 */
const serveDomainsWithProducts = () => {
  const pages: { domain: string; from: number; size: number }[] = [];
  const byFqn = (fqn: unknown) =>
    DOMAINS.find((d) => d.fullyQualifiedName === fqn);

  worker.use(
    http.get('/api/v1/domains/name/:fqn', ({ params }) =>
      HttpResponse.json(byFqn(params.fqn))
    ),
    // The summary panel each page opens on its first data product.
    http.get('/api/v1/dataProducts/name/:fqn', ({ params }) =>
      HttpResponse.json(
        PRODUCTS.find((p) => p.fullyQualifiedName === params.fqn)
      )
    ),
    http.get('/api/v1/search/aggregate', () =>
      HttpResponse.json({ aggregations: {} })
    ),
    http.get('/api/v1/search/query', ({ request }) => {
      const params = new URL(request.url).searchParams;
      const index = params.get('index');
      const filter = params.get('query_filter') ?? '';
      const from = Number(params.get('from') ?? 0);
      const size = Number(params.get('size') ?? 10);
      if (index === 'domain' && params.get('getHierarchy') === 'true') {
        return HttpResponse.json(DOMAINS);
      }
      if (index === 'domain' && filter.includes('"must_not":[{"exists"')) {
        const docs = DOMAINS.map((d) => ({ ...d, entityType: 'domain' }));

        return hits(docs, docs.length, 'domain_search_index');
      }
      const domain = DOMAINS.find((d) =>
        filter.includes(`"${d.fullyQualifiedName}"`)
      );
      if (index === 'dataProduct' && domain && size > 0) {
        pages.push({ domain: domain.name, from, size });
      }
      const docs =
        index === 'dataProduct' && domain
          ? PRODUCTS.filter((p) => p.domains?.[0].id === domain.id).map(
              (p) => ({ ...p, entityType: 'dataProduct' })
            )
          : [];

      return hits(
        docs.slice(from, from + size),
        docs.length,
        'data_product_search_index'
      );
    })
  );

  return pages;
};

const indicator = () => page.getByTestId('page-indicator');
const pageSize = () => page.getByTestId('page-size-selection-dropdown');
const searchParam = (name: string) =>
  new URL(currentUrl(), globalThis.location.origin).searchParams.get(name);

/** Opens `domain` from the tree, then its Data Products tab. */
const openFromTree = async (domain: Domain) => {
  await userEvent.click(
    page.getByRole('row', { name: domain.displayName, exact: true })
  );

  await expect
    .element(page.getByTestId('entity-header-display-name'))
    .toHaveTextContent(domain.displayName ?? '');

  await userEvent.click(page.getByTestId('data_products'));
};

describe('A domain’s data products page', suiteTimeout(150_000), () => {
  test('switching domains from page three opens the next on its first page, keeping the page size', async () => {
    const pages = serveDomainsWithProducts();
    await renderApp(
      '/domain?q=PW&domainType.keyword=Aggregate&pageSize=25&paginationTest=retained'
    );
    await userEvent.click(
      page.getByRole('radio', { name: 'tree', exact: true })
    );
    await openFromTree(SOURCE);

    await expect
      .element(indicator(), { timeout: scaled(30_000) })
      .toHaveTextContent('Page 1 of 3');

    for (const n of [2, 3]) {
      await userEvent.click(page.getByTestId('next'));

      await expect.element(indicator()).toHaveTextContent(`Page ${n} of 3`);
    }

    // The indicator moves before the page arrives; its last product marks it.
    await expect
      .element(page.getByTestId('explore-card-pw_product_51'))
      .toBeVisible();
    await expect.poll(() => searchParam('currentPage')).toBe('3');
    await expect.poll(() => pages.map((p) => p.from)).toEqual([0, 25, 50]);

    pages.length = 0;
    await openFromTree(DESTINATION);

    await expect
      .element(page.getByTestId('explore-card-pw_product_52'))
      .toBeVisible();
    await expect.element(indicator()).toHaveTextContent('Page 1 of 1');
    await expect.element(page.getByTestId('previous')).toBeDisabled();
    await expect.element(pageSize()).toHaveTextContent('25 / Page');

    // Never asked for the destination's page three, even late.
    await networkIdle();

    expect(pages.length).toBeGreaterThan(0);
    expect(pages).toEqual(
      pages.map(() => ({ domain: DESTINATION.name, from: 0, size: 25 }))
    );
    expect(searchParam('currentPage')).toBeNull();
    expect(searchParam('pageSize')).toBe('25');
    expect(searchParam('q')).toBe('PW');
    expect(searchParam('domainType.keyword')).toBe('Aggregate');
    expect(searchParam('paginationTest')).toBe('retained');
  });

  test('a link to a domain’s third page opens on it', async () => {
    const pages = serveDomainsWithProducts();
    await renderApp(
      `/domain/${SOURCE.fullyQualifiedName}/data_products?currentPage=3&pageSize=25`
    );

    await expect
      .element(indicator(), { timeout: scaled(60_000) })
      .toHaveTextContent('Page 3 of 3');
    await expect
      .element(page.getByTestId('explore-card-pw_product_51'))
      .toBeVisible();
    await expect.element(pageSize()).toHaveTextContent('25 / Page');

    expect(pages.map((p) => p.from)).toContain(50);
    expect(searchParam('currentPage')).toBe('3');
  });
});
