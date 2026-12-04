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
 * A term's Add Assets dialog: its quick filters show without opening a
 * filter panel, and a filter picked is sent in the asset search's
 * `query_filter`, then cleared.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { glossaryOf, serveGlossaryPage } from './glossaryPage';

const GLOSSARY = glossaryOf('PW_Assets_Glossary', 71);
const TERM_FQN = `${GLOSSARY.fullyQualifiedName}.PW_Assets_Term`;

const FILTER_KEYS = [
  'entityType',
  'domains.displayName.keyword',
  'ownerDisplayName',
  'tags.tagFQN',
  'tier.tagFQN',
  'service.displayName.keyword',
  'serviceType',
];

/** No assets anywhere; every search's `query_filter` is recorded. */
const serveNoAssets = () => {
  const filters: string[] = [];
  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const params = new URL(request.url).searchParams;
      if (params.get('getHierarchy') === 'true') {
        return undefined;
      }
      filters.push(params.get('query_filter') ?? '');

      return HttpResponse.json({
        hits: { total: { value: 0 }, hits: [] },
        aggregations: {
          'sterms#entityType': {
            buckets: [{ key: 'table', doc_count: 3 }],
          },
        },
      });
    })
  );

  return filters;
};

describe('A term’s Add Assets dialog', suiteTimeout(150_000), () => {
  test('shows its quick filters at once and sends the filter picked', async () => {
    serveGlossaryPage([
      { glossary: GLOSSARY, terms: [{ name: 'PW_Assets_Term' }] },
    ]);
    const filters = serveNoAssets();
    await renderApp(`/glossary/${TERM_FQN}/assets`);

    await expect
      .element(page.getByTestId('empty-placeholder'), {
        timeout: scaled(60_000),
      })
      .toBeVisible();

    await networkIdle();

    await userEvent.click(page.getByTestId('glossary-term-add-button-menu'));
    await userEvent.click(page.getByRole('menuitem', { name: 'Assets' }));
    const modal = page.getByTestId('asset-selection-modal');

    await expect.element(modal).toHaveTextContent('Add Assets');

    const bar = page.getByTestId('asset-filters');

    await expect
      .element(bar.getByCSS('.explore-quick-filters-container'))
      .toBeVisible();
    await expect
      .element(modal.getByCSS('.feed-filter-icon'))
      .not.toBeInTheDocument();

    for (const key of FILTER_KEYS) {
      await expect
        .element(page.getByTestId(`search-dropdown-${key}`))
        .toBeVisible();
    }

    await userEvent.click(bar.getByTestId('search-dropdown-entityType'));
    const menu = page.getByTestId('drop-down-menu');
    await userEvent.click(menu.getByTestId('table'));
    const from = filters.length;
    await userEvent.click(page.getByTestId('update-btn'));

    await expect
      .poll(() => filters.slice(from).some((f) => f.includes('"table"')))
      .toBe(true);

    await userEvent.click(bar.getByTestId('clear-filters'));

    await expect
      .element(bar.getByTestId('clear-filters'))
      .not.toBeInTheDocument();
  });
});
