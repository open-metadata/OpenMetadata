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
 * The table page's Queries tab against the Query resource permission, from
 * playwright/e2e/Features/Permissions/TableQueriesTabPermissions.spec.ts. The
 * tab shows only when Query view is allowed or conditionally allowed; a denied
 * ViewBasic hides it even with ViewAll allowed; a denied table ViewQueries
 * keeps the tab with a permission placeholder. The query count is requested
 * only when the tab can list queries. What PolicyEvaluator answers for each
 * rule is the server's; these personas answer it as the spec's roles would.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Query } from '../../../generated/entity/data/query';
import { Operation } from '../../../generated/entity/policies/policy';
import { uid } from '../fixtures/entities';
import { DATA_CONSUMER, Persona } from '../fixtures/personas';
import { makeTable } from '../fixtures/table';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { scaled, suiteTimeout } from '../timeouts';
import { entityConfig, mountEntityPage, PageConfig } from './entityMatrix';

const QUERY: Query = {
  id: uid('a7100001', 1),
  name: 'pw_tab_query',
  fullyQualifiedName: 'pw_tab_query',
  query: 'select id from pw_queries_tab',
  checksum: 'pw_tab_query',
  queryUsedIn: [{ id: makeTable().id, type: 'table' }],
  service: {
    id: uid('a7100002', 1),
    type: 'databaseService',
    name: 'sample_data',
  },
};

const withDenied = (deniedOn: Persona['deniedOn']): Persona => ({
  ...DATA_CONSUMER,
  deniedOn,
});

const PERSONAS = {
  queryDenied: withDenied({
    query: [Operation.ViewAll, Operation.ViewBasic],
  }),
  queryViewBasicDenied: withDenied({ query: [Operation.ViewBasic] }),
  queryViewConditional: {
    user: DATA_CONSUMER.user,
    allowed: [],
    allowedOn: { table: [Operation.ViewAll] },
    ifOwner: [Operation.ViewAll, Operation.ViewBasic],
  } satisfies Persona,
  tableViewQueriesDenied: withDenied({ table: [Operation.ViewQueries] }),
  allowed: DATA_CONSUMER,
};

/**
 * Opens the table as `persona` with one query on it, and records each
 * query-count request (`GET /queries?entityId=<table id>`) the page makes.
 */
const openTable = async (persona: Persona) => {
  const counts: URL[] = [];
  const table = entityConfig('Table');
  const config: PageConfig = {
    ...table,
    serveExtras: (server) => {
      const child = table.serveExtras(server);
      worker.use(
        http.get('/api/v1/queries', ({ request }) => {
          const url = new URL(request.url);
          if (url.searchParams.get('entityId') === makeTable().id) {
            counts.push(url);
          }

          return HttpResponse.json({ data: [QUERY], paging: { total: 1 } });
        }),
        http.get('/api/v1/search/query', ({ request }) =>
          new URL(request.url).searchParams.get('index') === 'query'
            ? HttpResponse.json({
                hits: {
                  total: { value: 1 },
                  hits: [
                    {
                      _index: 'query_search_index',
                      _id: QUERY.id,
                      _source: QUERY,
                    },
                  ],
                },
                aggregations: {},
              })
            : undefined
        )
      );

      return child;
    },
  };
  await mountEntityPage(config, persona);

  await expect.element(page.getByTestId('sample_data')).toBeVisible();

  await networkIdle();

  return counts;
};

const queriesTab = () => page.getByTestId('table_queries');

describe('Table Queries tab permissions', suiteTimeout(90_000), () => {
  test(
    'hides the tab and skips the count when Query view is denied',
    async () => {
      const counts = await openTable(PERSONAS.queryDenied);

      await expect.element(page.getByTestId('schema')).toBeVisible();
      await expect.element(page.getByTestId('lineage')).toBeVisible();
      await expect.element(queriesTab()).not.toBeInTheDocument();
      expect(counts).toEqual([]);
    },
    scaled(90_000)
  );

  test(
    'hides the tab when only Query ViewBasic is denied and ViewAll is allowed',
    async () => {
      const counts = await openTable(PERSONAS.queryViewBasicDenied);

      await expect.element(page.getByTestId('schema')).toBeVisible();
      await expect.element(queriesTab()).not.toBeInTheDocument();
      expect(counts).toEqual([]);
    },
    scaled(90_000)
  );

  test(
    'keeps the tab when Query view is only conditionally allowed',
    async () => {
      await openTable(PERSONAS.queryViewConditional);

      await expect.element(queriesTab()).toBeVisible();
    },
    scaled(90_000)
  );

  test(
    'keeps the tab with a permission placeholder and no count when table ViewQueries is denied',
    async () => {
      const counts = await openTable(PERSONAS.tableViewQueriesDenied);
      await userEvent.click(queriesTab());

      await expect
        .element(page.getByTestId('permission-error-placeholder'))
        .toHaveTextContent(
          "You don't have necessary permissions. Please check with the admin to get the View Queries permission."
        );
      expect(counts).toEqual([]);
    },
    scaled(90_000)
  );

  test(
    'shows the tab with its count and the query when Query view is allowed',
    async () => {
      const counts = await openTable(PERSONAS.allowed);

      await expect
        .element(queriesTab().getByTestId('count'))
        .toHaveTextContent('1');
      expect(counts.length).toBeGreaterThan(0);

      await userEvent.click(queriesTab());

      await expect
        .element(page.getByTestId('query-card'))
        .toHaveTextContent(QUERY.query);
    },
    scaled(90_000)
  );
});
