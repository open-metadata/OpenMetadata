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
 * The Data Products list's quick filters:
 * playwright/e2e/Pages/DataProductCertificationFilter.spec.ts. The listing
 * search evaluates the query it receives (queryDsl.ts); a filter's options
 * are the aggregation buckets of the products the facet's query matches.
 * `glossaryTags` and `classificationTags` are indexed through a lowercasing
 * normalizer, so their buckets (and the filter value) are lowercased while
 * `_source`, which the option label is read from, keeps the original casing.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { page, userEvent } from 'vitest/browser';
import { DataProduct } from '../../../generated/entity/domains/dataProduct';
import { DATA_PRODUCTS } from '../fixtures/domains';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl, renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { filterDocs } from './queryDsl';

const GOLD = 'Certification.PW_Gold';
const SILVER = 'Certification.PW_Silver';
const TERM =
  'PW Enterprise Business Glossary.PW Advanced Shipment Notification';
const TAG = 'PersonalData.PW Data Protection Classification';

const label = (tagFQN: string, source: string) => ({
  tagFQN,
  source,
  labelType: 'Manual',
  state: 'Confirmed',
});

type Doc = DataProduct & {
  glossaryTags?: string[];
  classificationTags?: string[];
};

const certified = (product: DataProduct, tagFQN: string): DataProduct => ({
  ...product,
  certification: {
    tagLabel: label(tagFQN, 'Classification'),
  } as DataProduct['certification'],
});

const GOLD_PRODUCT: Doc = {
  ...certified(DATA_PRODUCTS[0], GOLD),
  tags: [label(TERM, 'Glossary'), label(TAG, 'Classification')],
  glossaryTags: [TERM],
  classificationTags: [TAG],
} as Doc;
const SILVER_PRODUCT: Doc = certified(DATA_PRODUCTS[1], SILVER);
// Indexed documents carry `deleted`, which the facets' query matches on.
const PRODUCTS = [GOLD_PRODUCT, SILVER_PRODUCT].map((p) => ({
  ...p,
  deleted: false,
}));

/** A document as the index matches and aggregates it: normalized fields lowercased. */
const indexed = (doc: Doc): Doc => ({
  ...doc,
  glossaryTags: doc.glossaryTags?.map((v) => v.toLowerCase()),
  classificationTags: doc.classificationTags?.map((v) => v.toLowerCase()),
});

/** The documents `queryFilter` selects, as their original `_source`. */
const select = (queryFilter: string) => {
  const ids = new Set(
    filterDocs(PRODUCTS.map(indexed), queryFilter).map((d) => d.id)
  );

  return PRODUCTS.filter((d) => ids.has(d.id));
};

const valuesAt = (doc: unknown, path: string[]): string[] => {
  if (Array.isArray(doc)) {
    return doc.flatMap((item) => valuesAt(item, path));
  }
  if (!path.length || !doc || typeof doc !== 'object') {
    return doc === undefined || doc === null || path.length ? [] : [`${doc}`];
  }

  return valuesAt((doc as Record<string, unknown>)[path[0]], path.slice(1));
};

const hitOf = (doc: Doc) => ({
  _index: 'data_product_search_index',
  _id: doc.id,
  _source: { ...doc, entityType: 'dataProduct' },
});

const serveProducts = () => {
  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const params = new URL(request.url).searchParams;
      if (!/data_?product/i.test(params.get('index') ?? '')) {
        return undefined;
      }
      const hits = select(params.get('query_filter') ?? '');

      return HttpResponse.json({
        hits: { total: { value: hits.length }, hits: hits.map(hitOf) },
        aggregations: {},
      });
    }),
    http.get('/api/v1/search/aggregate', ({ request }) => {
      const params = new URL(request.url).searchParams;
      const field = params.get('field') ?? '';
      const include = new RegExp(`^${params.get('value') || '.*'}$`, 'i');
      const q = params.get('q') ?? '';
      const docs = q.startsWith('{') ? select(q) : PRODUCTS;
      const keysOf = (d: Doc) => valuesAt(indexed(d), field.split('.'));
      const keys = [...new Set(docs.flatMap(keysOf))].filter((key) =>
        include.test(key)
      );

      return HttpResponse.json({
        hits: { total: { value: 0 }, hits: [] },
        aggregations: {
          [`sterms#${field}`]: {
            buckets: keys.map((key) => {
              const owners = docs.filter((d) => keysOf(d).includes(key));

              return {
                key,
                doc_count: owners.length,
                ...(params.get('sourceFields') && {
                  'top_hits#top': { hits: { hits: owners.map(hitOf) } },
                }),
              };
            }),
          },
        },
      });
    })
  );
};

const open = async (url = '/dataProduct') => {
  serveProducts();
  await renderApp(url);

  await expect
    .element(page.getByTestId('add-entity-button'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  await networkIdle();
};

const menu = () => page.getByTestId('drop-down-menu');

/** Opens the `filter` dropdown and searches it for `text`. */
const searchOption = async (filter: string, text: string) => {
  if (!menu().query()) {
    await userEvent.click(page.getByTestId(`search-dropdown-${filter}`));
  }
  await userEvent.fill(menu().getByTestId('search-input'), text);
};

const apply = async (key: string) => {
  await userEvent.click(menu().getByTestId(key));
  const update = page.getByTestId('update-btn');
  if (update.query()) {
    await userEvent.click(update);
  }
  await networkIdle();
};

const listed = (product: DataProduct) =>
  page.getByText(product.displayName ?? '', { exact: true });

describe('Data Products quick filters', suiteTimeout(150_000), () => {
  test('the Certification filter offers the certifications on data products', async () => {
    await open();

    await expect
      .element(page.getByTestId('search-dropdown-Certification'))
      .toBeVisible();

    for (const certification of [GOLD, SILVER]) {
      await searchOption('Certification', certification.split('.')[1]);

      await expect.element(menu().getByTestId(certification)).toBeVisible();
    }
  });

  test('filtering by a certification narrows the listing', async () => {
    await open();
    await searchOption('Certification', 'PW_Gold');
    await apply(GOLD);

    await expect.element(listed(GOLD_PRODUCT)).toBeVisible();
    await expect.element(listed(SILVER_PRODUCT)).not.toBeInTheDocument();
  });

  test('a glossary term option keeps its original casing while the filter value stays lowercased', async () => {
    const key = TERM.toLowerCase();
    await open();
    await searchOption('Glossary Terms', 'PW Advanced Shipment Notification');

    await expect.element(menu().getByTestId(key)).toHaveTextContent(TERM);

    await apply(key);

    await expect
      .element(page.getByTestId('filter-chip-glossaryTags'))
      .toHaveTextContent(TERM);
    await expect.element(listed(GOLD_PRODUCT)).toBeVisible();
    await expect.element(listed(SILVER_PRODUCT)).not.toBeInTheDocument();
    expect(
      new URLSearchParams(currentUrl().split('?')[1]).get('glossaryTags')
    ).toBe(key);

    const url = currentUrl();
    await cleanup();
    await open(url);

    await expect
      .element(page.getByTestId('filter-chip-glossaryTags'))
      .toHaveTextContent(TERM);
  });

  test('a tag option keeps its original casing', async () => {
    const key = TAG.toLowerCase();
    await open();
    await searchOption('Tags', 'PW Data Protection Classification');

    await expect.element(menu().getByTestId(key)).toHaveTextContent(TAG);

    await apply(key);

    await expect
      .element(page.getByTestId('filter-chip-classificationTags'))
      .toHaveTextContent(TAG);
  });
});
