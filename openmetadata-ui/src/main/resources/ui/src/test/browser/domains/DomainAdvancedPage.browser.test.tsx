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
 * The domain page checks of playwright/e2e/Pages/DomainAdvanced.spec.ts that
 * need no second user: each domain type is labelled, a domain's description
 * is edited, a domain's and a data product's version history opens, and the
 * domains list is searched by name.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { DataProduct } from '../../../generated/entity/domains/dataProduct';
import { Domain, DomainType } from '../../../generated/entity/domains/domain';
import {
  EntityLike,
  servePickers,
  updateDescription,
} from '../entity-matrix/entityMatrix';
import { DATA_PRODUCTS, DOMAINS } from '../fixtures/domains';
import { EntityServer, serveEntity } from '../fixtures/entityPage';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { serveDomainPages, serveEmptySearch } from './domainPage';

const [DOMAIN] = DOMAINS;

const open = async (
  endpoint: 'domains' | 'dataProducts',
  entity: EntityLike,
  url: string
) => {
  serveEmptySearch();
  servePickers();
  const server = serveEntity(endpoint, entity) as EntityServer<EntityLike>;
  worker.use(
    http.get('/api/v1/dataProducts/name/:fqn/portsView', () =>
      HttpResponse.json({
        entity: { id: entity.id, type: 'dataProduct' },
        inputPorts: EMPTY_LIST,
        outputPorts: EMPTY_LIST,
      })
    ),
    // The version history: the stored entity is its only version.
    http.get(`/api/v1/${endpoint}/:id/versions`, () =>
      HttpResponse.json({
        entityType: endpoint === 'domains' ? 'domain' : 'dataProduct',
        versions: [JSON.stringify(server.current())],
      })
    ),
    http.get(`/api/v1/${endpoint}/:id/versions/:version`, () =>
      HttpResponse.json(server.current())
    )
  );
  if (endpoint === 'dataProducts') {
    // A data product's pages also read its parent domain.
    worker.use(
      http.get(`/api/v1/domains/name/${DOMAIN.fullyQualifiedName}`, () =>
        HttpResponse.json(DOMAIN)
      )
    );
  }
  await renderApp(url);

  await expect
    .element(page.getByTestId('entity-header-name'), {
      timeout: scaled(60_000),
    })
    .toHaveTextContent(entity.name);

  await networkIdle();

  return server;
};

describe('Domain page details', suiteTimeout(150_000), () => {
  test.each([DomainType.SourceAligned, DomainType.ConsumerAligned])(
    'a %s domain shows its type',
    async (domainType) => {
      await open(
        'domains',
        { ...DOMAIN, domainType } as EntityLike,
        `/domain/${DOMAIN.fullyQualifiedName}`
      );

      await expect
        .element(page.getByTestId('domain-type-label'))
        .toHaveTextContent(domainType);
    }
  );

  test('a domain’s description is edited', async () => {
    const { description: _description, ...undescribed } = DOMAIN;
    const server = await open(
      'domains',
      undescribed as EntityLike,
      `/domain/${DOMAIN.fullyQualifiedName}`
    );

    await updateDescription(server);
  });

  test.each([
    [
      'domain',
      'domains',
      { ...DOMAIN, version: 0.2 } as Domain,
      `/domain/${DOMAIN.fullyQualifiedName}`,
    ],
    [
      'data product',
      'dataProducts',
      { ...DATA_PRODUCTS[0], version: 0.2 } as DataProduct,
      `/dataProduct/${DATA_PRODUCTS[0].fullyQualifiedName}`,
    ],
  ] as const)(
    'a %s’s version button opens its version history',
    async (_, endpoint, entity, url) => {
      await open(endpoint, entity as EntityLike, url);
      const version = page.getByTestId('version-button');

      await expect.element(version).toHaveTextContent('0.2');

      await userEvent.click(version);

      await expect
        .element(page.getByCSS('.version-data'), { timeout: scaled(30_000) })
        .toBeVisible();
    }
  );
});

describe('Domains list search', suiteTimeout(150_000), () => {
  test('a search by name lists the matching domain only', async () => {
    serveEmptySearch();
    serveDomainPages(DOMAINS);
    const queries: string[] = [];
    worker.use(
      http.get('/api/v1/search/query', ({ request }) => {
        const params = new URL(request.url).searchParams;
        if (params.get('index') !== 'domain' || params.get('getHierarchy')) {
          return undefined;
        }
        const q = (params.get('q') ?? '').replace(/\*/g, '');
        queries.push(q);
        const hits = DOMAINS.filter((d) => !q || d.name.includes(q));

        return HttpResponse.json({
          hits: {
            total: { value: hits.length },
            hits: hits.map((d) => ({
              _index: 'domain_search_index',
              _id: d.id,
              _source: { ...d, entityType: 'domain' },
            })),
          },
          aggregations: {},
        });
      })
    );
    await renderApp('/domain');

    await expect
      .element(page.getByTestId(DOMAINS[1].name), { timeout: scaled(60_000) })
      .toBeVisible();

    await userEvent.fill(
      page.getByTestId('page-layout-v1').getByPlaceholder(/search/i),
      DOMAINS[0].name
    );

    // The search is debounced and the list empties while it loads, so wait for
    // the request before checking which rows came back.
    await expect.poll(() => queries).toContain(DOMAINS[0].name);
    await expect.element(page.getByTestId(DOMAINS[0].name)).toBeVisible();
    await expect
      .element(page.getByTestId(DOMAINS[1].name))
      .not.toBeInTheDocument();
  });
});
