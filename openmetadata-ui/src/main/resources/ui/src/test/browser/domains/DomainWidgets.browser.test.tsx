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
 * The landing page's Domains and Data Products cards:
 * playwright/e2e/Features/LandingPageWidgets/DomainDataProductsWidgets.spec.ts
 * and DomainWidgetFilter.spec.ts. The cards read domains and data products
 * from search (evaluated against the query they send, queryDsl.ts) and their
 * asset counts from the counts endpoints; that those counts follow assets
 * being added and removed is DomainSearchAssetsIT's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { DEFAULT_DOMAIN_VALUE } from '../../../constants/constants';
import { withDomainFilter } from '../../../hoc/withDomainFilter';
import { useDomainStore } from '../../../hooks/useDomainStore';
import axiosClient from '../../../rest';
// Registers the `getByCSS` locator.
import '../entity-matrix/entityMatrix';
import { uid } from '../fixtures/entities';
import { searchPage } from '../fixtures/paging';
import { ADMIN_USER } from '../fixtures/user';
import {
  openLandingPage,
  serveLandingPage,
  widgetCell,
} from '../landing-page/landingPage';
import { worker } from '../msw';
import { suiteTimeout } from '../timeouts';
import { filterDocs } from './queryDsl';

const owner = (n: number) => ({
  id: uid('0a8f0d00', n),
  type: 'user',
  name: `pw_owner_${n}`,
  displayName: `PW Owner ${n}`,
});
const domain = (name: string, i: number, parent?: string) => ({
  id: uid('d0b1e000', i),
  name,
  displayName: name,
  fullyQualifiedName: parent ? `${parent}.${name}` : name,
  entityType: 'domain',
  ...(parent && {
    parent: {
      id: uid('d0b1e000', 1),
      type: 'domain',
      fullyQualifiedName: parent,
    },
  }),
  owners: [owner(1), owner(2)],
});
const FINANCE = domain('Finance', 1);
const MARKETING = domain('Marketing', 2);
const PAYMENTS = domain('Payments', 3, 'Finance');
const DOMAINS = [FINANCE, MARKETING, PAYMENTS];
const PRODUCT = {
  id: uid('da7a9100', 1),
  name: 'Revenue',
  displayName: 'Revenue',
  fullyQualifiedName: 'Revenue',
  entityType: 'dataProduct',
  domains: [{ id: FINANCE.id, type: 'domain', fullyQualifiedName: 'Finance' }],
  owners: [owner(1), owner(2), owner(3)],
};

const NO_ASSETS = {
  Finance: 0,
  Marketing: 0,
  'Finance.Payments': 0,
  Revenue: 0,
};

const serveCards = (counts: Record<string, number> = NO_ASSETS) =>
  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const url = new URL(request.url);
      const index = url.searchParams.get('index') ?? '';
      const docs = { domain: DOMAINS, dataProduct: [PRODUCT] }[index];

      return docs
        ? HttpResponse.json(
            searchPage(
              filterDocs(docs, url.searchParams.get('query_filter') ?? ''),
              url
            )
          )
        : undefined;
    }),
    http.get('/api/v1/domains/assets/counts', () => HttpResponse.json(counts)),
    http.get('/api/v1/dataProducts/assets/counts', () =>
      HttpResponse.json(counts)
    )
  );

const open = async (counts?: Record<string, number>) => {
  serveLandingPage(ADMIN_USER);
  serveCards(counts);
  await openLandingPage(ADMIN_USER);
};

const domainsCard = () => widgetCell('KnowledgePanel.Domains');
const productsCard = () => widgetCell('KnowledgePanel.DataProducts');
const domainRows = () =>
  domainsCard()
    .getByCSS('[data-testid^="domain-card-"]')
    .elements()
    .map((el) => el.dataset.testid);

describe(
  'Landing page Domains and Data Products cards',
  suiteTimeout(150_000),
  () => {
    test('Domains lists top-level domains only, each with every owner', async () => {
      await open();

      await expect
        .poll(domainRows)
        .toEqual([`domain-card-${FINANCE.id}`, `domain-card-${MARKETING.id}`]);
      await expect
        .poll(
          () =>
            domainsCard()
              .getByTestId(`domain-card-${FINANCE.id}`)
              .getByTestId('domain-owners')
              .getByTestId('avatar-group-item')
              .elements().length
        )
        .toBe(FINANCE.owners.length);
    });

    test('Data Products shows every owner of a product', async () => {
      await open();

      await expect
        .poll(
          () =>
            productsCard()
              .getByTestId('data-product-owner')
              .getByTestId('avatar-group-item')
              .elements().length
        )
        .toBe(PRODUCT.owners.length);
    });

    test.each([
      ['no assets', 0],
      ['assets', 4],
    ])('each card shows the asset count it reads, with %s', async (_, n) => {
      await open({ Finance: n, Marketing: n, Revenue: n });

      const assets = `${n} assets`;

      await expect
        .element(
          domainsCard()
            .getByTestId(`domain-card-${FINANCE.id}`)
            .getByTestId('domain-asset-count')
        )
        .toHaveTextContent(new RegExp(`^${assets}$`));
      await expect
        .element(
          productsCard()
            .getByTestId(`data-product-card-${PRODUCT.id}`)
            .getByTestId('data-product-asset-count')
        )
        .toHaveTextContent(new RegExp(`^${assets}$`));
    });

    test('Domains shows only the navbar-picked domain', async () => {
      // The pick reaches every request through the interceptor AuthProvider installs.
      const interceptor =
        axiosClient.interceptors.request.use(withDomainFilter);
      useDomainStore.setState({
        activeDomain: MARKETING.fullyQualifiedName,
        activeDomainEntityRef: { id: MARKETING.id, type: 'domain' },
      });
      try {
        await open();

        await expect.poll(domainRows).toEqual([`domain-card-${MARKETING.id}`]);
      } finally {
        axiosClient.interceptors.request.eject(interceptor);
        useDomainStore.setState({
          activeDomain: DEFAULT_DOMAIN_VALUE,
          activeDomainEntityRef: undefined,
        });
      }
    });
  }
);
