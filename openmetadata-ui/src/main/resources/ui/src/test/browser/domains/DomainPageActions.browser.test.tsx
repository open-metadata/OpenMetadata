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
 * The domain and data product page actions of
 * playwright/e2e/Pages/DomainUIInteractions.spec.ts: owners and experts, the
 * style modal, renaming a data product, the breadcrumbs, deleting a domain
 * with subdomains, copying the FQN and searching the Assets tab. Each write is
 * checked against what the page sent and what it shows after the round trip.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, onTestFinished, test, vi } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { DataProduct } from '../../../generated/entity/domains/dataProduct';
import { Domain } from '../../../generated/entity/domains/domain';
import {
  EntityLike,
  servePickers,
  setUserOwners,
  USERS,
} from '../entity-matrix/entityMatrix';
import { DATA_PRODUCTS, DOMAINS } from '../fixtures/domains';
import { uid } from '../fixtures/entities';
import { EntityServer, serveEntity } from '../fixtures/entityPage';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl, renderApp } from '../renderWithApp';
import { closeToastsAfterEach, renderWithToasts } from '../session';
import { scaled, suiteTimeout } from '../timeouts';
import {
  refOf,
  serveDomainPages,
  serveEmptySearch,
  waitForDomainHeader,
} from './domainPage';
import { filterDocs } from './queryDsl';

const [DOMAIN] = DOMAINS;
const PRODUCT: DataProduct = {
  ...DATA_PRODUCTS[0],
  domains: [refOf(DOMAIN)],
};
const SUB: Domain = {
  ...DOMAINS[1],
  id: uid('7e6f5a00', 1),
  name: 'PW_Actions_Sub',
  displayName: 'PW Actions Sub',
  fullyQualifiedName: `${DOMAIN.fullyQualifiedName}.PW_Actions_Sub`,
  parent: refOf(DOMAIN),
};

const servePorts = () =>
  worker.use(
    http.get('/api/v1/dataProducts/name/:fqn/portsView', () =>
      HttpResponse.json({
        entity: { id: PRODUCT.id, type: 'dataProduct' },
        inputPorts: EMPTY_LIST,
        outputPorts: EMPTY_LIST,
      })
    )
  );

const openEntity = async (
  endpoint: 'domains' | 'dataProducts',
  entity: EntityLike,
  url: string
) => {
  serveEmptySearch();
  servePickers();
  servePorts();
  const server = serveEntity(endpoint, entity) as EntityServer<EntityLike>;
  await renderWithToasts(url);

  await expect
    .element(page.getByTestId('entity-header-name'), {
      timeout: scaled(60_000),
    })
    .toHaveTextContent(entity.name);

  await networkIdle();

  return server;
};

const openDomain = () =>
  openEntity(
    'domains',
    DOMAIN as EntityLike,
    `/domain/${DOMAIN.fullyQualifiedName}`
  );
const openProduct = () =>
  openEntity(
    'dataProducts',
    PRODUCT as EntityLike,
    `/dataProduct/${PRODUCT.fullyQualifiedName}`
  );

const ownerIds = (server: EntityServer<EntityLike>) => () =>
  (server.current().owners ?? []).map((o) => o.id);

describe('Domain and data product page actions', suiteTimeout(150_000), () => {
  closeToastsAfterEach();

  test.each([
    ['a domain', openDomain],
    ['a data product', openProduct],
  ])('an owner is added to %s', async (_, open) => {
    const server = await open();

    await setUserOwners([USERS[0]], false, 'add-owner');

    await expect.poll(ownerIds(server)).toEqual([USERS[0].id]);
    await expect.element(page.getByTestId('edit-owner')).toBeVisible();
  });

  test('a domain’s owner is removed', async () => {
    const server = await openEntity(
      'domains',
      {
        ...DOMAIN,
        owners: [{ id: USERS[0].id, type: 'user', name: USERS[0].name }],
      } as EntityLike,
      `/domain/${DOMAIN.fullyQualifiedName}`
    );

    await setUserOwners([], true);

    await expect.poll(ownerIds(server)).toEqual([]);
    await expect.element(page.getByTestId('add-owner')).toBeVisible();
  });

  test('an expert is added to a domain', async () => {
    // The expert picker opens on the first page of users.
    worker.use(
      http.get('/api/v1/users', () =>
        HttpResponse.json({ data: USERS, paging: { total: USERS.length } })
      )
    );
    const server = await openDomain();

    await userEvent.click(
      page.getByTestId('domain-expert-name').getByTestId('Add')
    );
    await userEvent.click(
      page.getByTestId('owner-option').filter({ hasText: USERS[1].displayName })
    );
    await userEvent.click(page.getByTestId('selectable-list-update-btn'));

    await expect
      .poll(() => ((server.current() as Domain).experts ?? []).map((e) => e.id))
      .toEqual([USERS[1].id]);
  });

  test('the style modal saves a domain’s icon URL', async () => {
    const server = await openDomain();
    const url = 'https://example.com/icon.png';

    await userEvent.click(page.getByTestId('manage-button'));
    await userEvent.click(page.getByTestId('edit-style-button'));
    const modal = page.getByTestId('icon-color-modal');
    await userEvent.click(modal.getByTestId('icon-picker-btn'));
    await userEvent.click(page.getByRole('tab', { name: 'URL' }));
    const input = page.getByRole('textbox', { name: 'Icon URL' });
    await userEvent.fill(input, url);
    // The popover's underlay covers the trigger, so dismiss with Escape.
    await userEvent.keyboard('{Escape}');

    await expect.element(input).not.toBeInTheDocument();

    await userEvent.click(page.getByRole('button', { name: 'Save' }));

    await expect
      .poll(() => (server.current() as Domain).style?.iconURL)
      .toBe(url);
    await expect.element(modal).not.toBeInTheDocument();
  });

  test('a data product is renamed from its manage menu', async () => {
    const server = await openProduct();

    await userEvent.click(page.getByTestId('manage-button'));
    // The Style item reuses the `rename-button` test id, so pick Rename by name.
    await userEvent.click(page.getByRole('menuitem', { name: /^Rename/ }));
    const dialog = page.getByRole('dialog');
    await userEvent.fill(
      dialog.getByCSS('#displayName'),
      'PW Renamed Data Product'
    );
    await userEvent.click(dialog.getByTestId('save-button'));

    await expect
      .element(page.getByTestId('entity-header-display-name'))
      .toHaveTextContent('PW Renamed Data Product');

    expect(server.current().displayName).toBe('PW Renamed Data Product');
  });

  test('the copy button copies the domain page’s address', async () => {
    const write = vi
      .spyOn(navigator.clipboard, 'writeText')
      .mockResolvedValue(undefined);
    // Browser tests share one page (isolate: false); a failure must not leave it mocked.
    onTestFinished(() => write.mockRestore());
    await openDomain();

    await userEvent.click(page.getByTestId('entity-header-copy-button'));

    await expect
      .poll(() => write.mock.calls.map(([text]) => text))
      .toEqual([
        expect.stringContaining(`/domain/${DOMAIN.fullyQualifiedName}`),
      ]);
  });
});

describe('Domain breadcrumbs and deletes', suiteTimeout(150_000), () => {
  test('a subdomain’s breadcrumb leads to its parent', async () => {
    serveEmptySearch();
    serveDomainPages([DOMAIN, SUB]);
    await renderApp(`/domain/${SUB.fullyQualifiedName}`);
    await waitForDomainHeader(SUB);

    await userEvent.click(
      page.getByRole('link', { name: DOMAIN.fullyQualifiedName })
    );

    await waitForDomainHeader(DOMAIN);

    expect(currentUrl()).toBe(`/domain/${DOMAIN.fullyQualifiedName}`);
  });

  test('a data product’s domain link leads to the domain', async () => {
    await openProduct();
    serveDomainPages([DOMAIN]);

    await userEvent.click(
      page.getByTestId('domain-link').getByText(DOMAIN.displayName ?? '')
    );

    await waitForDomainHeader(DOMAIN);
  });

  test('deleting a domain with subdomains deletes it recursively', async () => {
    serveEmptySearch();
    const { writes } = serveDomainPages([DOMAIN, SUB]);
    await renderApp(`/domain/${DOMAIN.fullyQualifiedName}`);
    await waitForDomainHeader(DOMAIN);

    await userEvent.click(page.getByTestId('manage-button'));
    await userEvent.click(page.getByTestId('delete-button-title'));
    const modal = page.getByTestId('delete-modal');

    await expect.element(modal).toBeVisible();

    await userEvent.click(modal.getByTestId('confirm-button'));

    // DomainResource always deletes hard and recursive whatever the query
    // says, so the page only has to target the right domain; the subdomain
    // cascade is DomainDeleteIT#aDeletedDomainTakesItsSubdomainsWithIt.
    await expect
      .poll(() =>
        writes.filter((w) => w.method === 'DELETE').map((w) => w.path)
      )
      .toEqual([`/api/v1/domains/${DOMAIN.id}`]);
    await expect.element(modal).not.toBeInTheDocument();
  });
});

describe('Searching a domain’s Assets tab', suiteTimeout(150_000), () => {
  test('the search narrows the listed assets', async () => {
    const asset = (name: string, i: number, entityType: string) => ({
      id: uid('7e6f5a10', i),
      name,
      displayName: name,
      fullyQualifiedName: `pw_svc.${name}`,
      entityType,
      domains: [refOf(DOMAIN)],
    });
    const assets = [
      asset('pw_orders_table', 1, 'table'),
      asset('pw_events_topic', 2, 'topic'),
    ];
    const searches: URLSearchParams[] = [];
    serveEmptySearch();
    serveDomainPages([DOMAIN]);
    worker.use(
      http.get('/api/v1/search/query', ({ request }) => {
        const params = new URL(request.url).searchParams;
        if (params.get('index') !== 'all') {
          return undefined;
        }
        searches.push(params);
        const q = (params.get('q') ?? '').replace(/\*/g, '');
        const hits = filterDocs(
          assets,
          params.get('query_filter') ?? ''
        ).filter((a) => !q || a.name.includes(q));

        return HttpResponse.json({
          hits: {
            total: { value: hits.length },
            hits: hits.map((h) => ({
              _index: `${h.entityType}_search_index`,
              _id: h.id,
              _source: h,
            })),
          },
          aggregations: {},
        });
      }),
      http.get('/api/v1/:endpoint/name/:fqn', ({ params }) =>
        ['tables', 'topics'].includes(String(params.endpoint))
          ? HttpResponse.json(
              assets.find((a) => a.fullyQualifiedName === params.fqn)
            )
          : undefined
      ),
      http.get('/api/v1/lineage/getPaginationInfo', () =>
        HttpResponse.json({ upstreamDepthInfo: [], downstreamDepthInfo: [] })
      ),
      http.get('/api/v1/dataQuality/testCases/testCaseIncidentStatus', () =>
        HttpResponse.json(EMPTY_LIST)
      )
    );
    await renderApp(`/domain/${DOMAIN.fullyQualifiedName}`);
    await waitForDomainHeader(DOMAIN);
    await userEvent.click(page.getByTestId('assets'));
    const cards = () =>
      page
        .getByCSS('[data-testid*="-data-card_pw_svc."]')
        .elements()
        .map((c) => c.dataset.testid?.split('pw_svc.').pop());

    await expect
      .poll(cards)
      .toEqual(expect.arrayContaining(['pw_orders_table', 'pw_events_topic']));

    await userEvent.fill(page.getByPlaceholder('Search assets'), 'orders');

    await expect.poll(cards).toEqual(['pw_orders_table']);

    expect(searches.some((q) => q.get('q')?.includes('orders'))).toBe(true);
  });
});
