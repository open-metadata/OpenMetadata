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
 * Opening a table from its card on a domain's Assets tab: the table page shows
 * the whole service › database › schema › table trail, as a direct visit does.
 * Navigating from the card used to pass a truncated breadcrumb in the route
 * state, so the schema and the table dropped out.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Table } from '../../../generated/entity/data/table';
import {
  entityConfig,
  EntityLike,
  servePickers,
} from '../entity-matrix/entityMatrix';
import { UNTOUCHED } from '../fixtures/dataAssets';
import { DOMAINS } from '../fixtures/domains';
import { uid } from '../fixtures/entities';
import { EntityServer, serveEntity } from '../fixtures/entityPage';
import { ADMIN, servePersona } from '../fixtures/personas';
import { makeTable, TABLE_FQN } from '../fixtures/table';
import { EMPTY_LIST, worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const [DOMAIN] = DOMAINS;
const [SERVICE, DATABASE, SCHEMA] = TABLE_FQN.split('.');
const ref = (n: number, type: string, fqn: string) => ({
  id: uid('7e2f1a00', n),
  type,
  name: fqn.split('.').pop(),
  fullyQualifiedName: fqn,
});
const TABLE: Table = makeTable({
  ...UNTOUCHED,
  service: ref(1, 'databaseService', SERVICE),
  database: ref(2, 'database', `${SERVICE}.${DATABASE}`),
  databaseSchema: ref(3, 'databaseSchema', `${SERVICE}.${DATABASE}.${SCHEMA}`),
  domains: [
    {
      id: DOMAIN.id,
      type: 'domain',
      fullyQualifiedName: DOMAIN.fullyQualifiedName,
    },
  ],
});

describe('A domain asset card', suiteTimeout(150_000), () => {
  test('opening a table from its card shows the full breadcrumb', async () => {
    const config = entityConfig('Table');
    servePickers();
    const table = serveEntity(config.endpoint, TABLE);
    servePersona(ADMIN, () => table.current());
    config.serveExtras(table as unknown as EntityServer<EntityLike>);
    serveEntity('domains', DOMAIN);
    // The domain's Assets tab lists the table; its summary panel's lineage
    // depth and incidents: none.
    worker.use(
      http.get('/api/v1/lineage/getPaginationInfo', () =>
        HttpResponse.json({ upstreamDepthInfo: [], downstreamDepthInfo: [] })
      ),
      http.get('/api/v1/dataQuality/testCases/testCaseIncidentStatus', () =>
        HttpResponse.json(EMPTY_LIST)
      ),
      http.get('/api/v1/search/query', ({ request }) =>
        new URL(request.url).searchParams.get('index') === 'all'
          ? HttpResponse.json({
              hits: {
                total: { value: 1 },
                hits: [
                  {
                    _index: 'table_search_index',
                    _id: TABLE.id,
                    _source: { ...TABLE, entityType: 'table' },
                  },
                ],
              },
              aggregations: {},
            })
          : undefined
      )
    );
    await renderApp(`/domain/${DOMAIN.fullyQualifiedName}/assets`);
    const card = page.getByTestId(`table-data-card_${TABLE_FQN}`);

    await expect.element(card, { timeout: scaled(60_000) }).toBeVisible();

    await userEvent.click(card.getByTestId('entity-link'));

    const breadcrumb = page.getByTestId('breadcrumb');

    await expect
      .element(breadcrumb.getByCSS('[aria-current="page"]'), {
        timeout: scaled(60_000),
      })
      .toHaveTextContent(TABLE.name);

    // Every ancestor is in the trail, the schema included. The table page
    // fills the trail once the table loads, after the current crumb shows.
    await expect
      .poll(() =>
        breadcrumb
          .getByRole('listitem')
          .elements()
          .map((crumb) => crumb.textContent)
      )
      .toEqual([SERVICE, DATABASE, SCHEMA, TABLE.name]);
  });
});
