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
 * Searching the metric list sends the term to /metrics/hierarchy and shows
 * what the server returns. Replaces playwright/e2e/Flow/MetricListSearch.spec.ts.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  Kind,
  MetricHierarchyItem,
} from '../../../generated/api/data/metricHierarchyItem';
import { Metric } from '../../../generated/entity/data/metric';
import { queryClient } from '../../../queryClient';
import { uid } from '../fixtures/entities';
import { serveSearch } from '../fixtures/search';
import { worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled } from '../timeouts';

const MATCH = 'alphahit_metric';
const OTHER = 'betamiss_metric';
// A metric that appears only after the search is cleared, so the restored
// list can only come from the clear response, never from a cached page.
const ADDED_LATER = 'gammanew_metric';

const metric = (i: number, name: string): Metric => ({
  id: uid('0e7d0000', i),
  name,
  fullyQualifiedName: name,
  displayName: name,
});

const item = (i: number, name: string): MetricHierarchyItem => ({
  kind: Kind.Metric,
  metric: metric(i, name),
});

/**
 * The server filters by `q`; with no term it lists every root. The page also
 * asks the search index which branches lead to a match.
 */
const serveHierarchy = () => {
  const queries: string[] = [];
  let roots = [item(1, MATCH), item(2, OTHER)];
  serveSearch({ metric: [metric(1, MATCH), metric(2, OTHER)] });
  worker.use(
    http.get('/api/v1/metrics/hierarchy', ({ request }) => {
      const q = new URL(request.url).searchParams.get('q') ?? '';
      queries.push(q);
      const data = roots.filter((root) => root.metric?.name.includes(q));

      return HttpResponse.json({
        data,
        paging: { offset: 0, limit: 15, total: data.length },
      });
    }),
    http.get('/api/v1/metrics/observability/summary', () =>
      HttpResponse.json([])
    )
  );

  return {
    queries,
    addRoot: (name: string) => {
      roots = [...roots, item(roots.length + 1, name)];
    },
  };
};

const names = () => page.getByTestId('metric-name');

describe('Metric list search', () => {
  beforeEach(() => {
    queryClient.clear();
  });

  test(
    'typing sends the term to the server and narrows the list; clearing restores it',
    async () => {
      const { queries, addRoot } = serveHierarchy();
      await renderApp('/metrics');

      await expect
        .element(page.getByText(OTHER, { exact: true }), {
          timeout: scaled(60_000),
        })
        .toBeVisible();
      expect(queries).toContain('');

      const input = page.getByTestId('metric-search').getByRole('textbox');
      await userEvent.fill(input, MATCH);

      // #29538: the re-render typing triggers cancelled the debounced search,
      // so this request never went out and the list never narrowed.
      await expect.poll(() => queries).toContain(MATCH);
      await expect.element(names()).toHaveTextContent(MATCH);
      expect(names().elements()).toHaveLength(1);
      await expect
        .element(page.getByText(OTHER, { exact: true }))
        .not.toBeInTheDocument();

      addRoot(ADDED_LATER);
      const sent = queries.length;
      await userEvent.fill(input, '');

      await expect.poll(() => queries.slice(sent)).toContain('');
      await expect
        .element(page.getByText(ADDED_LATER, { exact: true }))
        .toBeVisible();
      expect(
        names()
          .elements()
          .map((el) => el.textContent)
      ).toEqual([MATCH, OTHER, ADDED_LATER]);
    },
    scaled(90_000)
  );
});
