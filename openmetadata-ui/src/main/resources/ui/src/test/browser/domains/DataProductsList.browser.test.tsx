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
 * The Data Products list page and a product's Data Observability tab:
 * playwright/e2e/Pages/DataProducts.spec.ts. The list is a data product
 * search; the search here matches the typed text against names.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { DEFAULT_DOMAIN_VALUE } from '../../../constants/constants';
import { DataProduct } from '../../../generated/entity/domains/dataProduct';
import { withDomainFilter } from '../../../hoc/withDomainFilter';
import { useDomainStore } from '../../../hooks/useDomainStore';
import axiosClient from '../../../rest';
import { servePickers } from '../entity-matrix/entityMatrix';
import { DATA_PRODUCTS, DOMAINS } from '../fixtures/domains';
import { serveEntity } from '../fixtures/entityPage';
import { PERSONAL_DATA_PERSONAL } from '../fixtures/tags';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { refOf } from './domainPage';
import { filterDocs } from './queryDsl';

const serveList = (products: DataProduct[]) => {
  const searches: URLSearchParams[] = [];
  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const params = new URL(request.url).searchParams;
      // Other searches (the form's tag and domain pickers) fall through.
      if (!/data_?product/i.test(params.get('index') ?? '')) {
        return undefined;
      }
      searches.push(params);
      const q = (params.get('q') ?? '').replace(/\*/g, '').toLowerCase();
      const hits = filterDocs(
        products,
        params.get('query_filter') ?? ''
      ).filter(
        (p) =>
          !q ||
          p.name.toLowerCase().includes(q) ||
          (p.displayName ?? '').toLowerCase().includes(q)
      );

      return HttpResponse.json({
        hits: {
          total: { value: hits.length },
          hits: hits.map((p) => ({
            _index: 'data_product_search_index',
            _id: p.id,
            _source: { ...p, entityType: 'dataProduct' },
          })),
        },
        aggregations: {},
      });
    }),
    // The Add Data Product form's extras: no intake form, no custom properties.
    http.get(
      '/api/v1/governance/intakeForms/entityType/:type',
      () => new HttpResponse(null, { status: 404 })
    ),
    http.get('/api/v1/metadata/types/name/:type/customProperties', () =>
      HttpResponse.json([])
    )
  );

  return searches;
};

const open = async (products: DataProduct[] = DATA_PRODUCTS) => {
  const searches = serveList(products);
  await renderApp('/dataProduct');

  await expect
    .element(page.getByTestId('add-entity-button'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  await networkIdle();

  return searches;
};

describe('Data Products list', suiteTimeout(150_000), () => {
  test('opens on the table of data products with Add and the view toggles', async () => {
    await open();

    await expect.element(page.getByTestId('table-view-toggle')).toBeVisible();
    await expect.element(page.getByTestId('card-view-toggle')).toBeVisible();

    for (const product of DATA_PRODUCTS) {
      await expect
        .element(
          page
            .getByTestId('table-view-container')
            .getByText(product.displayName ?? '', { exact: true })
        )
        .toBeVisible();
    }
  });

  test('a search lists only the products matching it', async () => {
    const searches = await open();
    const [first, second] = DATA_PRODUCTS;

    await userEvent.fill(
      page.getByPlaceholder('Search', { exact: true }),
      first.name
    );

    await expect
      .poll(() => searches.some((q) => q.get('q')?.includes(first.name)))
      .toBe(true);
    await expect
      .element(page.getByText(first.displayName ?? '', { exact: true }))
      .toBeVisible();
    await expect
      .element(page.getByText(second.displayName ?? '', { exact: true }))
      .not.toBeInTheDocument();
  });

  test('the card view and the table view switch', async () => {
    await open();

    await userEvent.click(page.getByTestId('card-view-toggle'));

    await expect
      .element(page.getByTestId('table-view-container'))
      .not.toBeInTheDocument();
    await expect.element(page.getByTestId('card-view-container')).toBeVisible();
    expect(page.getByTestId('entity-card').elements()).toHaveLength(
      DATA_PRODUCTS.length
    );

    await userEvent.click(page.getByTestId('table-view-toggle'));

    await expect
      .element(page.getByTestId('card-view-container'))
      .not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('table-view-container'))
      .toBeVisible();
  });

  test('with no data products the placeholder offers to add one', async () => {
    await open([]);

    const placeholder = page.getByTestId('no-data-placeholder');

    await expect.element(placeholder).toBeVisible();

    await userEvent.click(placeholder.getByRole('button'));

    await expect
      .element(page.getByTestId('form-heading'))
      .toHaveTextContent('Add Data Product');
  });
});

describe(
  'Data Products list rows and the navbar domain',
  suiteTimeout(150_000),
  () => {
    test('a row shows the display name and the name', async () => {
      await open();
      const [product] = DATA_PRODUCTS;
      const row = page
        .getByTestId('table-view-container')
        .getByRole('row')
        .filter({ hasText: product.displayName ?? '' });

      await expect.element(row).toHaveTextContent(product.name);
    });

    test('a navbar domain pick lists only that domain’s data products', async () => {
      // The pick reaches every request through the interceptor AuthProvider installs.
      const interceptor =
        axiosClient.interceptors.request.use(withDomainFilter);
      useDomainStore.setState({
        activeDomain: DOMAINS[1].fullyQualifiedName,
        activeDomainEntityRef: refOf(DOMAINS[1]),
      });
      try {
        await open();
        const inPick = DATA_PRODUCTS.filter(
          (p) => p.domains?.[0]?.id === DOMAINS[1].id
        );
        const outside = DATA_PRODUCTS.filter((p) => !inPick.includes(p));

        for (const product of inPick) {
          await expect
            .element(page.getByText(product.displayName ?? '', { exact: true }))
            .toBeVisible();
        }
        for (const product of outside) {
          await expect
            .element(page.getByText(product.displayName ?? '', { exact: true }))
            .not.toBeInTheDocument();
        }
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

describe('Adding a data product from the list', suiteTimeout(150_000), () => {
  test('a tag picked in the form’s tag suggestion is sent with the new product', async () => {
    servePickers();
    const creates: unknown[] = [];
    worker.use(
      http.post('/api/v1/dataProducts', async ({ request }) => {
        const body = (await request.json()) as Record<string, unknown>;
        creates.push(body);

        return HttpResponse.json(
          { ...DATA_PRODUCTS[0], ...body, id: DATA_PRODUCTS[0].id },
          { status: 201 }
        );
      })
    );
    await open();
    const tag = PERSONAL_DATA_PERSONAL.fullyQualifiedName ?? '';

    await userEvent.click(page.getByTestId('add-entity-button'));

    await expect
      .element(page.getByTestId('form-heading'))
      .toHaveTextContent('Add Data Product');
    // A press while the drawer slides in lands on a moving button and is dropped.
    await expect
      .poll(() => document.querySelectorAll('[data-entering]').length)
      .toBe(0);

    const form = page.getByTestId('add-domain-form');
    await userEvent.fill(form.getByCSS('[id="root/name"]'), 'PW_Tagged_DP');
    const description = form.getByCSS(
      '.om-block-editor[contenteditable="true"]'
    );
    await userEvent.click(description);
    await userEvent.keyboard('Tagged data product');
    const domainInput = page.getByTestId('domain-select').getByRole('combobox');
    await userEvent.click(domainInput);
    await userEvent.fill(domainInput, DOMAINS[0].displayName ?? '');
    await userEvent.click(
      page.getByRole('option', { name: DOMAINS[0].displayName })
    );
    await userEvent.keyboard('{Escape}');
    await userEvent.click(form.getByTestId('tags-input'));
    await userEvent.fill(page.getByTestId('search-input'), 'Personal');
    await userEvent.click(page.getByTestId(tag));
    await userEvent.keyboard('{Escape}');

    await expect
      .element(form.getByTestId('filter-chip').getByText('Personal'))
      .toBeVisible();

    await userEvent.click(page.getByTestId('save-btn'));

    await expect.poll(() => creates.length).toBe(1);

    expect(creates[0]).toEqual(
      expect.objectContaining({
        name: 'PW_Tagged_DP',
        domains: [DOMAINS[0].fullyQualifiedName],
        tags: [expect.objectContaining({ tagFQN: tag })],
      })
    );
  });
});

describe('Data product Data Observability tab', suiteTimeout(150_000), () => {
  test('shows the product’s data quality dashboard', async () => {
    const [product] = DATA_PRODUCTS;
    serveEntity('dataProducts', product);
    const reports: string[] = [];
    worker.use(
      http.get('/api/v1/search/query', () =>
        HttpResponse.json({ hits: { total: { value: 0 }, hits: [] } })
      ),
      http.get('/api/v1/dataProducts/name/:fqn/portsView', () =>
        HttpResponse.json({
          entity: { id: product.id, type: 'dataProduct' },
          inputPorts: EMPTY_LIST,
          outputPorts: EMPTY_LIST,
        })
      ),
      http.get('/api/v1/glossaries', () => HttpResponse.json(EMPTY_LIST)),
      // The dashboard's widgets batch their data quality reports into one call.
      http.post(
        '/api/v1/dataQuality/testSuites/dataQualityReport/batch',
        async ({ request }) => {
          const batch = (await request.json()) as {
            requests: { key: string; q: string }[];
          };
          reports.push(...batch.requests.map((r) => r.q));

          return HttpResponse.json({
            results: batch.requests.map(({ key }) => ({
              key,
              report: { data: [], metadata: {} },
            })),
          });
        }
      )
    );
    await renderApp(`/dataProduct/${product.fullyQualifiedName}`);

    await expect
      .element(page.getByTestId('entity-header-name'), {
        timeout: scaled(60_000),
      })
      .toHaveTextContent(product.name);

    await userEvent.click(
      page.getByRole('tab', { name: /data observability/i })
    );

    await expect
      .element(page.getByTestId('dq-dashboard-container'), {
        timeout: scaled(30_000),
      })
      .toBeVisible();

    // Every report is scoped to the data product.
    await expect.poll(() => reports.length).toBeGreaterThan(0);

    expect(
      reports.every((q) => q.includes(product.fullyQualifiedName ?? ''))
    ).toBe(true);
  });
});
