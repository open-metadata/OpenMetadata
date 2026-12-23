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
 * The Metrics list's quick filters, from
 * playwright/e2e/Features/MetricListFilters.spec.ts. The list reads the
 * hierarchy until a quick filter is set, then the metric search index with the
 * filter as its query (evaluated here by queryDsl.ts). Tag and glossary
 * buckets come lowercased from the index normalizer, so the option key is the
 * lowercased FQN.
 */
import { escapeRegExp } from 'lodash';
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { PAGE_SIZE_BASE } from '../../../constants/constants';
import { Kind } from '../../../generated/api/data/metricHierarchyItem';
import { filterDocs } from '../domains/queryDsl';
import { named } from '../fixtures/entities';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const TAG = 'PersonalData.PW Metric Filter Tag';
// A dot in the glossary name quotes it in the FQN, which the query filter's
// JSON then escapes.
const TERM = '"PW Metric.Filter Glossary".PW Metric Filter Term';

const label = (tagFQN: string, source: string) => ({
  tagFQN,
  source,
  labelType: 'Manual',
  state: 'Confirmed',
});

/** A metric as the search index holds it. */
type Doc = ReturnType<typeof named> & {
  tags: ReturnType<typeof label>[];
  deleted: boolean;
  classificationTags?: string[];
  glossaryTags?: string[];
};

const TAGGED: Doc = {
  ...named('metric', 1),
  tags: [label(TAG, 'Classification')],
  deleted: false,
  classificationTags: [TAG],
};
const GLOSSARY_TAGGED: Doc = {
  ...named('metric', 2),
  tags: [label(TERM, 'Glossary')],
  deleted: false,
  glossaryTags: [TERM],
};
// Would sit on the list's first page too, but the search scopes it away.
const UNRELATED: Doc = { ...named('other', 3), tags: [], deleted: false };
const METRICS = [TAGGED, GLOSSARY_TAGGED, UNRELATED];

const indexed = (doc: Doc): Doc => ({
  ...doc,
  classificationTags: doc.classificationTags?.map((v) => v.toLowerCase()),
  glossaryTags: doc.glossaryTags?.map((v) => v.toLowerCase()),
});
const containing = (q: string) =>
  METRICS.filter((m) => m.name.includes(q.replaceAll('*', '')));
const select = (queryFilter: string, q: string) => {
  const ids = new Set(
    filterDocs(METRICS.map(indexed), queryFilter).map((d) => d.id)
  );

  return containing(q).filter((d) => ids.has(d.id));
};
const hitOf = (doc: Doc) => ({
  _index: 'metric_search_index',
  _id: doc.id,
  _source: { ...doc, entityType: 'metric' },
});

const serveMetrics = () => {
  const searches: URL[] = [];
  worker.use(
    http.get('/api/v1/metrics/hierarchy', ({ request }) => {
      const url = new URL(request.url);
      const data = containing(url.searchParams.get('q') ?? '').map(
        (metric) => ({ kind: Kind.Metric, metric })
      );

      return HttpResponse.json({
        data,
        paging: { offset: 0, limit: PAGE_SIZE_BASE, total: data.length },
      });
    }),
    // The page loads health for every row in one batched call.
    http.get('/api/v1/metrics/observability/summary', () =>
      HttpResponse.json([])
    ),
    http.get('/api/v1/search/query', ({ request }) => {
      const url = new URL(request.url);
      if (!/metric/i.test(url.searchParams.get('index') ?? '')) {
        return undefined;
      }
      searches.push(url);
      const hits = select(
        url.searchParams.get('query_filter') ?? '',
        url.searchParams.get('q') ?? ''
      );

      return HttpResponse.json({
        hits: { total: { value: hits.length }, hits: hits.map(hitOf) },
        aggregations: {},
      });
    }),
    http.get('/api/v1/search/aggregate', ({ request }) => {
      const params = new URL(request.url).searchParams;
      const field = params.get('field') ?? '';
      // The client wraps the raw text in `.*….*`; the server matches that text
      // literally, so escape it before matching here.
      const text = (params.get('value') ?? '').replace(/^\.\*|\.\*$/g, '');
      const include = new RegExp(`^.*${escapeRegExp(text)}.*$`, 'i');
      const keys = [
        ...new Set(
          METRICS.map(indexed).flatMap(
            (doc) => (doc[field as keyof Doc] as string[] | undefined) ?? []
          )
        ),
      ].filter((key) => include.test(key));

      return HttpResponse.json({
        hits: { total: { value: 0 }, hits: [] },
        aggregations: {
          [`sterms#${field}`]: {
            buckets: keys.map((key) => ({ key, doc_count: 1 })),
          },
        },
      });
    })
  );

  return searches;
};

const listed = (metric: Doc) =>
  page.getByText(metric.displayName, { exact: true });
const menu = () => page.getByTestId('drop-down-menu');
const bulkEdit = () => page.getByTestId('bulk-edit-metric');

// The spec's metrics share a suffix, so searching it scopes the list to them.
const openScopedList = async () => {
  const searches = serveMetrics();
  await renderApp('/metrics');

  await expect
    .element(listed(UNRELATED), { timeout: scaled(60_000) })
    .toBeVisible();

  await userEvent.fill(
    page.getByTestId('metric-search').getByRole('textbox'),
    'pw_metric'
  );

  await expect.element(listed(UNRELATED)).not.toBeInTheDocument();
  await expect.element(listed(TAGGED)).toBeVisible();
  await expect.element(listed(GLOSSARY_TAGGED)).toBeVisible();

  return searches;
};

const applyQuickFilter = async (
  filter: string,
  text: string,
  key: string,
  searches: URL[]
) => {
  await userEvent.click(page.getByTestId(`search-dropdown-${filter}`));
  await userEvent.fill(menu().getByTestId('search-input'), text);
  const option = menu().getByTestId(key);
  await userEvent.click(option);

  await expect.element(option).toHaveAttribute('aria-checked', 'true');

  await userEvent.click(page.getByTestId('update-btn'));

  // Glossary FQNs carry quotes, which the query filter's JSON escapes.
  await expect
    .poll(() =>
      searches.some((url) =>
        (url.searchParams.get('query_filter') ?? '').includes(
          JSON.stringify(key)
        )
      )
    )
    .toBe(true);

  await networkIdle();
};

describe('Metric list quick filters', suiteTimeout(150_000), () => {
  test('the Tags filter narrows the list, and clearing it restores the list', async () => {
    const searches = await openScopedList();

    await expect.element(bulkEdit()).toBeVisible();

    await applyQuickFilter(
      'Tags',
      'PW Metric Filter Tag',
      TAG.toLowerCase(),
      searches
    );

    await expect.element(listed(TAGGED)).toBeVisible();
    await expect.element(listed(GLOSSARY_TAGGED)).not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('filter-chip-classificationTags'))
      .toBeVisible();
    // Bulk edit's filtered scope cannot honour quick filters.
    await expect.element(bulkEdit()).not.toBeInTheDocument();

    await userEvent.click(page.getByTestId('clear-all-filters'));

    await expect.element(listed(GLOSSARY_TAGGED)).toBeVisible();
    await expect.element(listed(TAGGED)).toBeVisible();
    await expect
      .element(page.getByTestId('filter-chip-classificationTags'))
      .not.toBeInTheDocument();
    await expect.element(bulkEdit()).toBeVisible();
  });

  test('the Glossary Terms filter narrows the list', async () => {
    const searches = await openScopedList();

    await applyQuickFilter(
      'Glossary Terms',
      'PW Metric Filter Term',
      TERM.toLowerCase(),
      searches
    );

    await expect.element(listed(GLOSSARY_TAGGED)).toBeVisible();
    await expect.element(listed(TAGGED)).not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('filter-chip-glossaryTags'))
      .toBeVisible();
  });
});
