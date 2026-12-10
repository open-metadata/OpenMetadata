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
 * Subdomains and data products of playwright/e2e/Pages/DataProductAndSubdomains.spec.ts:
 * a domain's Sub Domains tab lists every child and opens each from its card
 * or its table row, a data product in a subdomain links to it, and a data
 * product's description and experts are edited from its page.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { DataProduct } from '../../../generated/entity/domains/dataProduct';
import { Domain } from '../../../generated/entity/domains/domain';
import {
  EntityLike,
  servePickers,
  updateDescription,
  USERS,
} from '../entity-matrix/entityMatrix';
import { DATA_PRODUCTS, DOMAINS } from '../fixtures/domains';
import { uid } from '../fixtures/entities';
import { EntityServer, serveEntity } from '../fixtures/entityPage';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl, renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import {
  refOf,
  serveDomainPages,
  serveEmptySearch,
  waitForDomainHeader,
} from './domainPage';

const [DOMAIN] = DOMAINS;
const sub = (name: string, i: number): Domain => ({
  ...DOMAINS[1],
  id: uid('8f7a6b00', i),
  name,
  displayName: name.replace(/_/g, ' '),
  fullyQualifiedName: `${DOMAIN.fullyQualifiedName}.${name}`,
  parent: refOf(DOMAIN),
});
const SUB_A = sub('PW_Sibling_A', 1);
const SUB_B = sub('PW_Sibling_B', 2);
const PRODUCT: DataProduct = {
  ...DATA_PRODUCTS[0],
  domains: [refOf(SUB_A)],
};

const openSubdomains = async () => {
  serveEmptySearch();
  serveDomainPages([DOMAIN, SUB_A, SUB_B]);
  await renderApp(`/domain/${DOMAIN.fullyQualifiedName}`);
  await waitForDomainHeader(DOMAIN);
  await userEvent.click(page.getByTestId('subdomains'));
};

const openProduct = async (product: DataProduct = PRODUCT) => {
  serveEmptySearch();
  servePickers();
  const server = serveEntity(
    'dataProducts',
    product
  ) as EntityServer<EntityLike>;
  worker.use(
    http.get('/api/v1/dataProducts/name/:fqn/portsView', () =>
      HttpResponse.json({
        entity: { id: PRODUCT.id, type: 'dataProduct' },
        inputPorts: EMPTY_LIST,
        outputPorts: EMPTY_LIST,
      })
    ),
    // The experts picker opens on the first page of users.
    http.get('/api/v1/users', () =>
      HttpResponse.json({ data: USERS, paging: { total: USERS.length } })
    )
  );
  await renderApp(`/dataProduct/${PRODUCT.fullyQualifiedName}`);

  await expect
    .element(page.getByTestId('entity-header-name'), {
      timeout: scaled(60_000),
    })
    .toHaveTextContent(PRODUCT.name);

  await networkIdle();

  return server;
};

describe('Sub Domains tab', suiteTimeout(150_000), () => {
  test('lists every sibling subdomain, and each card opens its subdomain', async () => {
    await openSubdomains();

    await expect.element(page.getByTestId(SUB_A.name)).toBeVisible();
    await expect.element(page.getByTestId(SUB_B.name)).toBeVisible();

    await userEvent.click(page.getByTestId(SUB_B.name));

    await waitForDomainHeader(SUB_B);

    expect(decodeURIComponent(currentUrl())).toBe(
      `/domain/${SUB_B.fullyQualifiedName}`
    );
  });

  test('the table view’s subdomain name opens the subdomain', async () => {
    await openSubdomains();
    await userEvent.click(page.getByTestId('table-view-toggle'));

    await userEvent.click(
      page
        .getByTestId('table-view-container')
        .getByTestId(SUB_A.name)
        .getByText(SUB_A.displayName ?? '')
    );

    await waitForDomainHeader(SUB_A);
  });
});

describe('A data product’s page', suiteTimeout(150_000), () => {
  test('links to the subdomain it is in', async () => {
    await openProduct();

    await expect
      .element(page.getByTestId('domain-link'))
      .toHaveTextContent(SUB_A.displayName ?? '');
  });

  test('its description is edited', async () => {
    const { description: _description, ...undescribed } = PRODUCT;
    const server = await openProduct(undescribed as DataProduct);

    await updateDescription(server);
  });

  test('an expert is added', async () => {
    const server = await openProduct();

    await userEvent.click(
      page.getByTestId('domain-expert-name').getByTestId('Add')
    );
    await userEvent.click(
      page.getByTestId('owner-option').filter({ hasText: USERS[0].displayName })
    );
    await userEvent.click(page.getByTestId('selectable-list-update-btn'));

    await expect
      .poll(() =>
        ((server.current() as DataProduct).experts ?? []).map((e) => e.id)
      )
      .toEqual([USERS[0].id]);
    await expect
      .element(page.getByTestId('domain-expert-name').getByTestId('owner-link'))
      .toHaveTextContent(USERS[0].displayName);
  });
});
