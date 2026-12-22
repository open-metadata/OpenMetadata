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
 * The Explore page's result cards.
 *
 * playwright/e2e/Pages/ExploreBrowse.spec.ts, "every result-card breadcrumb
 * links to its hierarchy destination": a table card's service, schema and
 * collapsed database crumbs link to their pages.
 *
 * playwright/e2e/Features/ExploreQuickFilters.spec.ts, "Metric search result
 * highlight": a metric card's header renders the server's highlight and its
 * breadcrumb never carries the highlight markup.
 *
 * Real page; only the network is mocked. That the server highlights a name
 * match is ExploreQuickFilterIT#metricNameMatchIsHighlighted.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { openExplore, serveExplore } from '../advanced-search/queryBuilder';
import { uid } from '../fixtures/entities';
import { makeTable } from '../fixtures/table';
import { EMPTY_LIST, worker } from '../msw';
import { currentUrl } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

// Long enough that the trail overflows the card and the middle crumb collapses.
const SERVICE_NAME = 'pw_database_service_with_a_name_long_enough_to_wrap';
const DATABASE_NAME = 'pw_database_with_a_name_long_enough_to_overflow';
const SCHEMA_NAME = 'pw_schema_with_a_name_long_enough_to_overflow';
const SERVICE = SERVICE_NAME;
const DATABASE = `${SERVICE}.${DATABASE_NAME}`;
const SCHEMA = `${DATABASE}.${SCHEMA_NAME}`;
const ref = (n: number, type: string, fqn: string) => ({
  id: uid('3c4d5e6f', n),
  type,
  name: fqn.split('.').pop(),
  fullyQualifiedName: fqn,
});
const TABLE = makeTable({
  id: uid('3c4d5e6f', 10),
  name: 'pw_orders',
  fullyQualifiedName: `${SCHEMA}.pw_orders`,
  service: ref(1, 'databaseService', SERVICE),
  database: ref(2, 'database', DATABASE),
  databaseSchema: ref(3, 'databaseSchema', SCHEMA),
});

// The index carries entityType, which the card's breadcrumb is built from.
const TABLE_DOC = { ...TABLE, entityType: 'table' };

const METRIC = {
  id: uid('3c4d5e6f', 20),
  name: 'pw_revenue_metric',
  fullyQualifiedName: 'pw_revenue_metric',
  entityType: 'metric',
};
// The search server's highlighter wraps each match in this span.
const HIGHLIGHTED = '<span class="text-highlighter">pw_revenue</span>_metric';

describe('Explore result cards', suiteTimeout(120_000), () => {
  test('a table card breadcrumb links the service, schema and collapsed database', async () => {
    serveExplore({
      corpus: { table: [TABLE_DOC] },
      counts: { table: 1 },
    });
    // The schema page the schema crumb opens.
    worker.use(
      http.get('/api/v1/databaseSchemas/name/:fqn', () =>
        HttpResponse.json({
          ...ref(3, 'databaseSchema', SCHEMA),
          service: TABLE.service,
          database: TABLE.database,
        })
      ),
      http.get('/api/v1/storedProcedures', () => HttpResponse.json(EMPTY_LIST)),
      http.get('/api/v1/tables', () => HttpResponse.json(EMPTY_LIST))
    );
    await openExplore('/explore/tables?search=pw_orders');
    const card = page.getByTestId(
      `table-data-card_${TABLE.fullyQualifiedName}`
    );
    const breadcrumb = card.getByRole('list', { name: 'Breadcrumb' });

    await expect.element(breadcrumb, { timeout: scaled(30_000) }).toBeVisible();
    await expect
      .element(breadcrumb.getByRole('link', { name: SERVICE_NAME }))
      .toHaveAttribute('href', `/service/databaseServices/${SERVICE}`);

    const schemaLink = breadcrumb.getByRole('link', { name: SCHEMA_NAME });

    await expect
      .element(schemaLink)
      .toHaveAttribute('href', `/databaseSchema/${SCHEMA}`);

    await userEvent.click(
      breadcrumb.getByRole('button', { name: 'Show hidden breadcrumbs' })
    );

    await expect
      .element(
        page
          .getByRole('menu', { name: 'Hidden breadcrumbs' })
          .getByRole('menuitemradio', { name: DATABASE_NAME })
      )
      .toHaveAttribute('href', `/database/${DATABASE}`);

    await userEvent.keyboard('{Escape}');
    await userEvent.click(schemaLink);

    await expect.poll(currentUrl).toBe(`/databaseSchema/${SCHEMA}`);
    await expect
      .element(page.getByTestId('entity-header-name'), {
        timeout: scaled(30_000),
      })
      .toHaveTextContent(SCHEMA_NAME);
  });

  test('a metric card header shows the highlighted name and its breadcrumb no markup', async () => {
    serveExplore({ counts: { metric: 1 } });
    const searches: URLSearchParams[] = [];
    worker.use(
      http.get('/api/v1/search/query', ({ request }) => {
        const params = new URL(request.url).searchParams;
        if (params.get('index') !== 'metric') {
          return undefined;
        }
        searches.push(params);

        return HttpResponse.json({
          hits: {
            total: { value: 1 },
            hits: [
              {
                _index: 'metric_search_index',
                _id: METRIC.id,
                _source: METRIC,
                highlight: { name: [HIGHLIGHTED], displayName: [HIGHLIGHTED] },
              },
            ],
          },
          aggregations: {},
        });
      }),
      // The summary panel opens the first result.
      http.get('/api/v1/metrics/name/:fqn', () => HttpResponse.json(METRIC))
    );
    await openExplore('/explore/metrics?search=pw_revenue');
    const card = page.getByTestId(
      `table-data-card_${METRIC.fullyQualifiedName}`
    );
    const header = card.getByTestId('entity-header-display-name');

    await expect.element(header, { timeout: scaled(30_000) }).toBeVisible();
    await expect
      .element(header.getByCSS('span.text-highlighter'))
      .toHaveTextContent('pw_revenue');
    await expect.element(header).toHaveTextContent(METRIC.name);

    const breadcrumb = card.getByRole('list', { name: 'Breadcrumb' });

    await expect.element(breadcrumb).toHaveTextContent('Metrics');
    await expect.element(breadcrumb).not.toHaveTextContent('<span');
    await expect.element(breadcrumb).not.toHaveTextContent('text-highlighter');
    expect(breadcrumb.getByCSS('span.text-highlighter').query()).toBeNull();
    expect(searches.at(-1)?.get('q')).toBe('pw_revenue');
  });
});
