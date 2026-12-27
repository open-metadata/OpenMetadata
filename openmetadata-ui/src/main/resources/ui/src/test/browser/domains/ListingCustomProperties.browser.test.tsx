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
 * Custom properties on the Domains and Data Products list pages: a column per property behind the Customize menu, and
 * Explore's Custom Properties filter limited to the page's entity type. Real page and query builder; the fake search
 * server evaluates the `query_filter` the page sends (searchDsl.ts), so a row shows only when that filter matches it.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { EntityFields } from '../../../enums/AdvancedSearch.enum';
import { usePersistentStorage } from '../../../hooks/currentUserStore/useCurrentUserStore';
import { pickOption, queryFilterOf } from '../advanced-search/queryBuilder';
import { matchesQuery } from '../custom-properties/searchDsl';
import { customProperty, serveEntityType } from '../fixtures/customProperties';
import { DATA_PRODUCTS, DOMAINS } from '../fixtures/domains';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl, renderApp } from '../renderWithApp';
import { closeToastsAfterEach, renderWithToasts } from '../session';
import { scaled, suiteTimeout } from '../timeouts';

const PROPERTIES = [
  customProperty('string', 'region'),
  customProperty('integer', 'retentionDays'),
  customProperty('hyperlink-cp', 'runbook'),
];

const LISTINGS = [
  { title: 'Domains', path: '/domain', entityType: 'domain', docs: DOMAINS },
  {
    title: 'Data Products',
    path: '/dataProduct',
    entityType: 'dataProduct',
    docs: DATA_PRODUCTS,
  },
];

/** The first entity has both properties, the others none, as the search index holds them. */
const serve = (
  { entityType, docs }: (typeof LISTINGS)[number],
  properties = PROPERTIES
) => {
  const searches: URLSearchParams[] = [];
  serveEntityType(entityType, properties);
  const indexed = docs.map((doc, i) => ({
    ...doc,
    entityType,
    ...(i === 0 && {
      extension: {
        region: 'emea-west',
        retentionDays: 120,
        runbook: { url: 'https://example.com', displayText: 'Runbook' },
      },
      customPropertiesTyped: [
        { name: 'region', stringValue: 'emea-west', textValue: 'emea-west' },
        { name: 'retentionDays', longValue: 120 },
      ],
    }),
  }));
  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const params = new URL(request.url).searchParams;
      if (params.get('index') !== entityType) {
        return undefined;
      }
      searches.push(params);
      const q = (params.get('q') ?? '').replace(/\*/g, '').toLowerCase();
      const hits = indexed.filter(
        (doc) =>
          (!q || doc.name.toLowerCase().includes(q)) &&
          (!params.has('query_filter') ||
            matchesQuery(queryFilterOf(params), doc))
      );
      // The domain tree reads the matching domains as a plain array.
      if (params.get('getHierarchy') === 'true') {
        return HttpResponse.json(hits);
      }

      return HttpResponse.json({
        hits: {
          total: { value: hits.length },
          hits: hits.map((doc) => ({
            _index: entityType,
            _id: doc.id,
            _source: doc,
          })),
        },
        aggregations: {},
      });
    }),
    // The display casing of a quick filter value that came from the URL.
    http.get('/api/v1/search/aggregate', () =>
      HttpResponse.json({ aggregations: {} })
    )
  );

  return searches;
};

const open = async (url: string) => {
  const app = await renderApp(url);

  await expect
    .element(page.getByTestId('table-view-container'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  await networkIdle();

  return app;
};

const header = (name: string) =>
  page.getByRole('columnheader', { name, exact: true });
const row = (doc: { name: string }) =>
  page.getByTestId('table-view-container').getByTestId(doc.name);
const trigger = () => page.getByTestId('search-dropdown-extension');
const panel = () => page.getByTestId('custom-property-quick-filter');
const appliedText = () => page.getByTestId('custom-property-filter-text');
const urlParam = (name: string) =>
  new URL(currentUrl(), 'http://localhost').searchParams.get(name);

const toggleColumn = async (key: string) => {
  await userEvent.click(page.getByTestId('column-dropdown'));
  await userEvent.click(
    page.getByTestId(`column-menu-item-${key}`).getByRole('button')
  );
  await userEvent.keyboard('{Escape}');
};

const applyRegionContains = async (value: string) => {
  const leave = () => panel().getByText('All conditions must match');
  const rule = panel().getByTestId('query-builder-rule-0');
  await userEvent.click(trigger());

  await expect.element(rule).toBeVisible();

  // The entity type is the page's: the first control already offers its properties.
  await pickOption(rule.getByTestId('advanced-search-field-select'), 'region', {
    leave,
  });
  await pickOption(
    rule.getByTestId('advanced-search-operator-select'),
    'Contains',
    { filter: false, leave }
  );
  await userEvent.fill(rule.getByTestId('advanced-search-value-text'), value);
  await userEvent.click(page.getByTestId('update-btn'));

  await expect.element(panel()).not.toBeInTheDocument();
};

closeToastsAfterEach();

beforeEach(() => usePersistentStorage.setState({ preferences: {} }));

describe.each(LISTINGS)(
  'Custom properties on the $title list',
  suiteTimeout(150_000),
  (listing) => {
    const [withValues, withoutValues] = listing.docs;

    test('a property column is hidden until picked, then remembered', async () => {
      serve(listing);
      const app = await open(listing.path);

      await expect.element(header('Tags')).toBeVisible();
      await expect.element(header('region')).not.toBeInTheDocument();

      await toggleColumn('columnCustomProperty.region');

      await expect.element(header('region')).toBeVisible();
      await expect
        .element(row(withValues).getByTestId('region'))
        .toHaveTextContent('emea-west');
      await expect
        .element(row(withoutValues).getByTestId('region'))
        .toHaveTextContent('--');

      await toggleColumn('tags');

      await expect.element(header('Tags')).not.toBeInTheDocument();

      await app.unmount();
      await open(listing.path);

      await expect.element(header('region')).toBeVisible();
      await expect.element(header('Tags')).not.toBeInTheDocument();
      expect(
        Object.values(usePersistentStorage.getState().preferences)[0]
          .selectedEntityTableColumns
      ).toHaveProperty(`${listing.entityType}List`);
    });

    test('a link in a property cell does not also open the row', async () => {
      serve(listing);
      await open(listing.path);
      await toggleColumn('columnCustomProperty.runbook');
      const link = row(withValues).getByRole('link', { name: 'Runbook' });

      await expect.element(link).toBeVisible();

      // Keeps the browser from opening the link's own tab; the row still sees the click.
      document.addEventListener('click', (event) => event.preventDefault(), {
        capture: true,
        once: true,
      });
      await userEvent.click(link);
      await networkIdle();

      expect(currentUrl().split('?')[0]).toBe(listing.path);
      await expect.element(link).toBeVisible();
    });

    test('the filter narrows the rows, goes to page 1 and clears', async () => {
      serve(listing);
      await open(`${listing.path}?page=2`);
      await applyRegionContains('emea');

      await expect.element(row(withValues)).toBeVisible();
      await expect.element(row(withoutValues)).not.toBeInTheDocument();
      await expect.element(appliedText()).toHaveTextContent(/region.*emea/i);
      expect(urlParam('customPropertyFilter')).toContain('region');
      expect(urlParam('page')).toBe('1');

      await userEvent.click(page.getByTestId('card-view-toggle'));

      await expect
        .poll(() => page.getByTestId('entity-card').elements().length)
        .toBe(1);

      await userEvent.click(page.getByTestId('custom-property-clear-btn'));

      await expect
        .poll(() => page.getByTestId('entity-card').elements().length)
        .toBe(listing.docs.length);
      expect(urlParam('customPropertyFilter')).toBeNull();
    });

    test('a link restores the filter beside the search and quick filters, and Clear all empties it', async () => {
      const searches = serve(listing);
      const app = await open(listing.path);
      await applyRegionContains('emea');
      const url = new URL(currentUrl(), 'http://localhost');
      url.searchParams.set('q', withValues.name);
      url.searchParams.set(EntityFields.OWNERS, 'nobody');
      await app.unmount();
      const start = searches.length;
      await renderApp(`${url.pathname}${url.search}`);

      await expect
        .element(page.getByText('No matching results'), {
          timeout: scaled(60_000),
        })
        .toBeVisible();

      // The owner filter empties every response, so the empty state can come
      // from a search sent before q is read from the URL: wait for one search
      // that carries all three.
      await expect
        .poll(() =>
          searches.slice(start).some((sent) => {
            const filter = sent.get('query_filter') ?? '';

            return (
              (sent.get('q') ?? '').includes(withValues.name) &&
              filter.includes(EntityFields.OWNERS) &&
              filter.includes('customPropertiesTyped')
            );
          })
        )
        .toBe(true);

      await userEvent.click(page.getByTestId('custom-property-filter-btn'));

      await expect
        .element(panel().getByTestId('advanced-search-value-text'))
        .toHaveValue('emea');

      await userEvent.click(page.getByTestId('close-btn'));
      await userEvent.click(page.getByTestId('clear-all-filters'));

      await expect.element(row(withValues)).toBeVisible();
      expect(urlParam('customPropertyFilter')).toBeNull();
      expect(urlParam('q')).toBe(withValues.name);
    });

    test('without custom properties there is no filter and no extra column', async () => {
      serve(listing, []);
      await open(listing.path);
      await userEvent.click(page.getByTestId('column-dropdown'));

      await expect
        .element(page.getByTestId('column-menu-item-tags'))
        .toBeVisible();
      expect(
        document.querySelectorAll(
          '[data-testid^="column-menu-item-columnCustomProperty"]'
        )
      ).toHaveLength(0);
      await expect.element(trigger()).not.toBeInTheDocument();
    });

    test('a user who may not view custom properties gets the plain list and no error', async () => {
      serve(listing);
      let refused = 0;
      worker.use(
        http.get(`/api/v1/metadata/types/name/${listing.entityType}`, () => {
          refused += 1;

          return HttpResponse.json(
            { code: 403, message: 'ViewCustomFields is not allowed' },
            { status: 403 }
          );
        })
      );
      await renderWithToasts(listing.path);

      await expect
        .element(row(withValues), { timeout: scaled(60_000) })
        .toBeVisible();
      await expect.poll(() => refused).toBeGreaterThan(0);

      await networkIdle();

      await expect.element(trigger()).not.toBeInTheDocument();
      await expect
        .element(page.getByText('ViewCustomFields is not allowed'))
        .not.toBeInTheDocument();
    });
  }
);

test(
  'the filter narrows the Domains tree view',
  suiteTimeout(150_000),
  async () => {
    const [listing] = LISTINGS;
    serve(listing);
    await open(listing.path);
    await applyRegionContains('emea');

    await expect.element(row(DOMAINS[1])).not.toBeInTheDocument();

    worker.use(
      http.get('/api/v1/domains/name/:fqn', () => HttpResponse.json(DOMAINS[0]))
    );
    await userEvent.click(page.getByRole('radio', { name: 'tree' }));

    await expect
      .element(page.getByRole('row', { name: DOMAINS[0].displayName }))
      .toBeVisible();
    await expect
      .element(page.getByRole('row', { name: DOMAINS[1].displayName }))
      .not.toBeInTheDocument();
  }
);
