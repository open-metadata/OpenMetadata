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
import { ToastProvider, toastQueue } from '@openmetadata/ui-core-components';
import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { CreateDataProduct } from '../../generated/api/domains/createDataProduct';
import { CreateDomain } from '../../generated/api/domains/createDomain';
import { DataProduct } from '../../generated/entity/domains/dataProduct';
import { Domain } from '../../generated/entity/domains/domain';
// Registers the `getByCSS` locator.
import '../../test/browser/entity-matrix/entityMatrix';
import { DATA_PRODUCTS, DOMAINS } from '../../test/browser/fixtures/domains';
import { searchPage } from '../../test/browser/fixtures/paging';
import {
  ADMIN,
  DATA_CONSUMER,
  Persona,
  servePersona,
} from '../../test/browser/fixtures/personas';
import { worker } from '../../test/browser/msw';
import { renderApp } from '../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../test/browser/timeouts';

// One more of each than the widgets show, so each offers "View all".
const MARKET_DOMAINS: Domain[] = [
  ...DOMAINS,
  ...[3, 4].map((n) => ({
    ...DOMAINS[0],
    id: `8e3f4a5b-0000-4000-8000-00000000000${n}`,
    name: `PW_Domain_${n}`,
    displayName: `PW Domain ${n}`,
    fullyQualifiedName: `PW_Domain_${n}`,
  })),
];
const MARKET_DATA_PRODUCTS: DataProduct[] = [
  ...DATA_PRODUCTS,
  {
    ...DATA_PRODUCTS[0],
    id: '8e3f4a5b-0000-4000-8000-000000000104',
    name: 'PW_DataProduct_4',
    displayName: 'PW Data Product 4',
    fullyQualifiedName: 'PW_DataProduct_4',
  },
];

/**
 * The marketplace's reads and writes as the server answers them: the data
 * product and domain search indexes (the widgets and the search bar), the
 * domain picker's hierarchy search, and the two creates, which add to what
 * later searches return.
 */
const serveMarketplace = () => {
  const dataProducts: DataProduct[] = structuredClone(MARKET_DATA_PRODUCTS);
  const domains: Domain[] = structuredClone(MARKET_DOMAINS);
  const searches: URL[] = [];
  const created = {
    dataProducts: [] as CreateDataProduct[],
    domains: [] as CreateDomain[],
  };

  worker.use(
    // Natural-language search is not configured.
    http.get('/api/v1/system/search/nlq', () => HttpResponse.json(false)),
    // No intake form or custom properties configured for the drawers' forms.
    http.get('/api/v1/governance/intakeForms/entityType/:entityType', () =>
      HttpResponse.json(
        { code: 404, message: 'Intake form not found' },
        { status: 404 }
      )
    ),
    http.get('/api/v1/metadata/types/name/:entityType/customProperties', () =>
      HttpResponse.json([])
    ),
    http.get('/api/v1/search/query', ({ request }) => {
      const url = new URL(request.url);
      searches.push(url);
      const index = url.searchParams.get('index') ?? '';
      if (
        index === 'domain' &&
        url.searchParams.get('getHierarchy') === 'true'
      ) {
        const term = (url.searchParams.get('q') ?? '')
          .replace(/\*/g, '')
          .toLowerCase();

        return HttpResponse.json(
          domains.filter((d) =>
            [d.name, d.displayName ?? ''].some((v) =>
              v.toLowerCase().includes(term)
            )
          )
        );
      }

      return HttpResponse.json(
        searchPage(index.includes('dataProduct') ? dataProducts : domains, url)
      );
    }),
    http.post('/api/v1/dataProducts', async ({ request }) => {
      const body = (await request.json()) as CreateDataProduct;
      created.dataProducts.push(body);
      // The server resolves the domain FQNs the create names into references.
      const product: DataProduct = {
        name: body.name,
        displayName: body.displayName,
        description: body.description,
        id: '8e3f4a5b-0000-4000-8000-0000000009d1',
        fullyQualifiedName: body.name,
        domains: domains
          .filter((d) => body.domains.includes(d.fullyQualifiedName ?? ''))
          .map((d) => ({
            id: d.id,
            type: 'domain',
            name: d.name,
            fullyQualifiedName: d.fullyQualifiedName,
          })),
      };
      dataProducts.unshift(product);

      return HttpResponse.json(product, { status: 201 });
    }),
    http.post('/api/v1/domains', async ({ request }) => {
      const body = (await request.json()) as CreateDomain;
      created.domains.push(body);
      const domain = {
        ...body,
        id: '8e3f4a5b-0000-4000-8000-0000000009d2',
        fullyQualifiedName: body.name,
      } as Domain;
      domains.unshift(domain);

      return HttpResponse.json(domain, { status: 201 });
    })
  );

  return { searches, created };
};

const mountMarketplace = async (persona: Persona = ADMIN) => {
  const server = serveMarketplace();
  servePersona(persona);
  await renderApp('/data-marketplace', persona.user, {
    wrap: (app) => (
      <>
        <ToastProvider />
        {app}
      </>
    ),
  });

  await expect
    .element(page.getByTestId('marketplace-greeting'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  return server;
};

const field = (name: string) => page.getByCSS(`[id="root/${name}"]`);

const openDrawer = async (trigger: string) => {
  await userEvent.click(page.getByTestId(trigger));

  await expect.element(page.getByTestId('add-domain-form')).toBeVisible();
  // A press while the drawer slides in lands on a moving button and is dropped.
  await expect
    .poll(() => document.querySelectorAll('[data-entering]').length)
    .toBe(0);
};

const fillCommon = async (name: string, description: string) => {
  const form = page.getByTestId('add-domain-form');
  await userEvent.fill(field('name'), name);
  await userEvent.fill(field('displayName'), name);
  await userEvent.click(
    form.getByCSS('.om-block-editor[contenteditable="true"]')
  );
  await userEvent.keyboard(description);
};

const searchInput = () =>
  page.getByTestId('marketplace-search-input').getByRole('textbox');

describe('Data Marketplace', suiteTimeout(150_000), () => {
  afterEach(() => {
    toastQueue.visibleToasts.forEach(({ key }) => toastQueue.close(key));
  });

  test('renders the greeting, search, both widgets and the admin actions', async () => {
    await mountMarketplace();

    await expect
      .element(page.getByTestId('greeting-text'))
      .toHaveTextContent('Admin');
    await expect.element(searchInput()).toBeEnabled();
    await expect
      .element(page.getByTestId('marketplace-dp-widget'))
      .toBeVisible();
    await expect
      .element(page.getByTestId(`marketplace-dp-card-${DATA_PRODUCTS[0].id}`))
      .toBeVisible();
    await expect
      .element(page.getByTestId('view-all-data-products'))
      .toBeVisible();
    await expect
      .element(page.getByTestId('marketplace-domains-widget'))
      .toBeVisible();
    await expect.element(page.getByTestId('view-all-domains')).toBeVisible();
    await expect
      .element(page.getByTestId('add-data-product-btn'))
      .toBeVisible();
    await expect.element(page.getByTestId('add-domain-btn')).toBeVisible();
  });

  test('a data consumer sees the widgets and greeting but no add buttons', async () => {
    await mountMarketplace(DATA_CONSUMER);

    await expect
      .element(page.getByTestId('greeting-text'))
      .toHaveTextContent('PW Data Consumer');
    await expect.element(searchInput()).toBeEnabled();
    await expect
      .element(page.getByTestId(`marketplace-dp-card-${DATA_PRODUCTS[0].id}`))
      .toBeVisible();
    await expect
      .element(page.getByTestId('marketplace-domains-widget'))
      .toBeVisible();
    await expect
      .element(page.getByTestId('add-data-product-btn'))
      .not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('add-domain-btn'))
      .not.toBeInTheDocument();
  });

  test('an admin creates a data product from the drawer and the widget refreshes', async () => {
    const { created, searches } = await mountMarketplace();
    const name = 'PW_mp_data_product';
    await openDrawer('add-data-product-btn');
    await fillCommon(name, 'Marketplace data product');

    const domainInput = page.getByTestId('domain-select').getByRole('combobox');
    await userEvent.click(domainInput);
    await userEvent.fill(domainInput, DOMAINS[0].displayName ?? '');
    await userEvent.click(
      page.getByRole('option', { name: DOMAINS[0].displayName })
    );

    const listed = searches.filter((u) =>
      u.searchParams.get('index')?.includes('dataProduct')
    ).length;
    await userEvent.click(page.getByTestId('save-btn'));

    await expect
      .element(page.getByTestId('add-domain-form'))
      .not.toBeInTheDocument();
    // DataProductResourceIT#post_dataProductWithTheMarketplaceDrawerPayload_201
    // posts this exact body to the real server.
    expect(created.dataProducts).toEqual([
      {
        name,
        displayName: name,
        description: '<p>Marketplace data product</p>',
        extension: {},
        experts: [],
        owners: [],
        style: {},
        tags: [],
        domains: [DOMAINS[0].fullyQualifiedName],
      },
    ]);
    await expect
      .poll(
        () =>
          searches.filter((u) =>
            u.searchParams.get('index')?.includes('dataProduct')
          ).length
      )
      .toBeGreaterThan(listed);
    await expect
      .element(page.getByTestId('marketplace-dp-widget').getByText(name))
      .toBeVisible();
  });

  test('an admin creates a domain from the drawer and the widget refreshes', async () => {
    const { created } = await mountMarketplace();
    const name = 'PW_mp_domain';
    await openDrawer('add-domain-btn');
    await fillCommon(name, 'Marketplace domain');
    await userEvent.click(
      page
        .getByTestId('add-domain-form')
        .getByTestId('domainType')
        .getByRole('button')
    );
    await userEvent.click(
      page.getByRole('option', { name: 'Aggregate', exact: true })
    );

    await userEvent.click(page.getByTestId('save-btn'));

    await expect
      .element(page.getByTestId('add-domain-form'))
      .not.toBeInTheDocument();
    // DomainResourceIT#test_createDomain_acceptsTheMarketplaceDrawerPayload
    // posts this exact body to the real server.
    expect(created.domains).toEqual([
      {
        name,
        displayName: name,
        description: '<p>Marketplace domain</p>',
        extension: {},
        domainType: 'Aggregate',
        experts: [],
        owners: [],
        style: {},
        tags: [],
      },
    ]);
    await expect
      .element(page.getByTestId('marketplace-domains-widget').getByText(name))
      .toBeVisible();
  });

  test('a search with no match shows the empty state', async () => {
    const { searches } = await mountMarketplace();
    const term = 'xyznonexistent99999';
    await userEvent.fill(searchInput(), term);
    await userEvent.keyboard('{Enter}');

    const results = page.getByCSS('.marketplace-search-results');

    await expect.element(results).toHaveTextContent('No data found');
    expect(searches.some((u) => u.searchParams.get('q')?.includes(term))).toBe(
      true
    );
  });

  test('clearing the search closes the results popover', async () => {
    await mountMarketplace();
    const target = MARKET_DATA_PRODUCTS[3];
    await userEvent.fill(searchInput(), target.displayName ?? '');
    await userEvent.keyboard('{Enter}');

    await expect
      .element(page.getByTestId(`search-result-dp-${target.id}`))
      .toBeVisible();

    await userEvent.clear(searchInput());

    await expect
      .element(page.getByCSS('.marketplace-search-results'))
      .not.toBeInTheDocument();
  });
});
