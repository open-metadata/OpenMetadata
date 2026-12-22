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
 * The Domains page's tree view: searching for a domain and opening it shows
 * its details beside the tree, with its subdomain listed.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Domain } from '../../../generated/entity/domains/domain';
// Registers the `getByCSS` locator.
import '../entity-matrix/entityMatrix';
import { DOMAINS } from '../fixtures/domains';
import { serveEntity } from '../fixtures/entityPage';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const DOMAIN: Domain = { ...DOMAINS[0], childrenCount: 1 };
const SUBDOMAIN: Domain = {
  ...DOMAINS[1],
  name: 'PW_SubDomain',
  displayName: 'PW SubDomain',
  fullyQualifiedName: `${DOMAIN.fullyQualifiedName}.PW_SubDomain`,
  parent: {
    id: DOMAIN.id,
    type: 'domain',
    name: DOMAIN.name,
    fullyQualifiedName: DOMAIN.fullyQualifiedName,
  },
};

const hits = (domains: Domain[]) =>
  HttpResponse.json({
    hits: {
      total: { value: domains.length },
      hits: domains.map((d) => ({
        _id: d.id,
        _index: 'domain_search_index',
        _source: { ...d, entityType: 'domain' },
      })),
    },
  });

describe('Domains tree view', suiteTimeout(150_000), () => {
  test('a searched domain opens with its details and subdomain', async () => {
    serveEntity('domains', DOMAIN);
    worker.use(
      http.get('/api/v1/search/query', ({ request }) => {
        const params = new URL(request.url).searchParams;
        const filter = params.get('query_filter') ?? '';
        // The tree's search: the server answers with the matching domains as
        // a plain array, not ES hits.
        if (params.get('getHierarchy') === 'true') {
          return HttpResponse.json([DOMAIN]);
        }

        return filter.includes(`"${DOMAIN.fullyQualifiedName}"`) &&
          params.get('index') === 'domain'
          ? hits([SUBDOMAIN])
          : hits(params.get('index') === 'domain' ? [DOMAIN] : []);
      }),
      // Root level only; like the server, paging echoes offset and limit.
      http.get('/api/v1/domains/hierarchy', ({ request }) => {
        const params = new URL(request.url).searchParams;
        const data = params.get('directChildrenOf') ? [SUBDOMAIN] : [DOMAIN];

        return HttpResponse.json({
          data,
          paging: {
            offset: Number(params.get('offset') ?? 0),
            limit: Number(params.get('limit') ?? 10),
            total: data.length,
          },
        });
      })
    );
    await renderApp('/domain');

    const tree = page.getByRole('radio', { name: 'tree' });

    await expect.element(tree, { timeout: scaled(60_000) }).toBeVisible();

    await userEvent.click(tree);
    await networkIdle();

    await userEvent.fill(
      page
        .getByTestId('page-layout-v1')
        .getByRole('textbox', { name: 'Search' }),
      DOMAIN.displayName ?? ''
    );
    const row = page.getByRole('row', { name: DOMAIN.displayName });

    await expect.element(row).toBeVisible();

    await userEvent.click(row);

    await expect
      .element(page.getByTestId('entity-header-display-name'))
      .toHaveTextContent(DOMAIN.displayName ?? '');
    await expect
      .element(page.getByTestId('entity-header-name'))
      .toHaveTextContent(DOMAIN.name);

    for (const tab of [
      'documentation',
      'subdomains',
      'data_products',
      'activity_feed',
      'assets',
      'custom_properties',
    ]) {
      await expect.element(page.getByTestId(tab)).toBeVisible();
    }

    await expect
      .element(page.getByTestId('asset-description-container'))
      .toHaveTextContent(DOMAIN.description);
    await expect
      .element(page.getByTestId('subdomains').getByTestId('count'))
      .toHaveTextContent('1');

    await userEvent.click(page.getByTestId('subdomains'));

    await expect
      .element(page.getByTestId(SUBDOMAIN.name))
      .toHaveTextContent(SUBDOMAIN.displayName ?? '');
  });
});
