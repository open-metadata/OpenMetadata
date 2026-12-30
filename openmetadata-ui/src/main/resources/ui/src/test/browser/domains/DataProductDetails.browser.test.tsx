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
 * A data product's details page: one without a description opens, owners
 * and experts inherited from its domain are shown as such, and deleting it
 * lands on the data products list, and a domain change that would move its
 * assets waits for confirmation. That the server inherits them is
 * DataProductResourceIT's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { DataProduct } from '../../../generated/entity/domains/dataProduct';
import { DATA_PRODUCTS, DOMAINS, serveDomains } from '../fixtures/domains';
import { serveEntity } from '../fixtures/entityPage';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl } from '../renderWithApp';
import { closeToastsAfterEach, renderWithToasts } from '../session';
import { scaled, suiteTimeout } from '../timeouts';

const [DATA_PRODUCT] = DATA_PRODUCTS;

const openDataProduct = async (
  dataProduct: DataProduct = DATA_PRODUCT,
  assetCount = 0
) => {
  const server = serveEntity('dataProducts', dataProduct);
  const none = { data: [], paging: { total: 0 } };
  // Asset counts (`assetCount`), the data products list and the ports: none.
  worker.use(
    http.get('/api/v1/search/query', () =>
      HttpResponse.json({ hits: { total: { value: assetCount }, hits: [] } })
    ),
    http.get('/api/v1/dataProducts/name/:fqn/portsView', () =>
      HttpResponse.json({
        entity: { id: dataProduct.id, type: 'dataProduct' },
        inputPorts: none,
        outputPorts: none,
      })
    )
  );
  await renderWithToasts(`/dataProduct/${dataProduct.fullyQualifiedName}`);

  await expect
    .element(page.getByTestId('entity-header-display-name'), {
      timeout: scaled(60_000),
    })
    .toHaveTextContent(dataProduct.displayName ?? '');

  await networkIdle();

  return server;
};

describe('Data product details page', suiteTimeout(150_000), () => {
  closeToastsAfterEach();

  test('a data product without a description opens', async () => {
    const { description: _description, ...dataProduct } = DATA_PRODUCT;
    await openDataProduct(dataProduct as DataProduct);

    await expect
      .element(page.getByTestId('entity-header-name'))
      .toHaveTextContent(DATA_PRODUCT.name);
  });

  test('deleting it lands on the data products list', async () => {
    await openDataProduct();
    const deletes: string[] = [];
    worker.use(
      http.delete('/api/v1/dataProducts/:id', ({ request }) => {
        deletes.push(new URL(request.url).pathname);

        return HttpResponse.json(DATA_PRODUCT);
      })
    );

    await userEvent.click(page.getByTestId('manage-button'));
    await userEvent.click(page.getByTestId('delete-button-title'));
    const confirm = page.getByTestId('confirm-button');

    await expect.element(confirm).toBeEnabled();

    await userEvent.click(confirm);

    await expect
      .element(page.getByText('"Data Product" deleted successfully!'))
      .toBeVisible();
    await expect.element(page.getByTestId('add-entity-button')).toBeVisible();

    expect(deletes).toEqual([`/api/v1/dataProducts/${DATA_PRODUCT.id}`]);
    expect(currentUrl()).toBe('/dataProduct');
  });

  test('owners and experts inherited from its domain are shown, the owner marked inherited', async () => {
    const person = (n: number, name: string) => ({
      id: `0a8f0c1e-0000-4000-8000-0000000000a${n}`,
      type: 'user',
      name,
      displayName: name,
      fullyQualifiedName: name,
      inherited: true,
    });
    await openDataProduct({
      ...DATA_PRODUCT,
      owners: [person(1, 'pw_inherited_owner')],
      experts: [person(2, 'pw_inherited_expert')],
    });

    await expect.element(page.getByTestId('pw_inherited_owner')).toBeVisible();
    await expect
      .element(
        page
          .getByTestId('glossary-right-panel-owner-link')
          .getByTestId('inherited-owner-icon')
      )
      .toBeVisible();
    await expect.element(page.getByTestId('pw_inherited_expert')).toBeVisible();
  });

  describe('changing the domain of a data product with assets', () => {
    const [SOURCE, TARGET] = DOMAINS;
    const domainChip = (domain: (typeof DOMAINS)[number]) =>
      page.getByTestId(`domain-tag-${domain.fullyQualifiedName}`);

    const pickTarget = async () => {
      serveDomains();
      const search = page.getByTestId('domain-selectable-tree-search');
      await userEvent.click(page.getByTestId('edit-domain'));
      await userEvent.fill(search, TARGET.name);

      // The search replaces the tree 300 ms after typing; wait for the
      // source to leave so the click lands on the final node.
      await expect
        .element(page.getByTestId(`tree-node-${SOURCE.fullyQualifiedName}`))
        .not.toBeInTheDocument();

      await userEvent.click(
        page.getByTestId(`tree-node-${TARGET.fullyQualifiedName}`)
      );

      await expect
        .element(page.getByTestId('domain-change-confirmation-modal'))
        .toBeVisible();
    };

    test('cancel keeps the current domain shown and sends nothing', async () => {
      const server = await openDataProduct(DATA_PRODUCT, 3);

      await expect.element(domainChip(SOURCE)).toBeVisible();

      await pickTarget();
      await userEvent.click(page.getByRole('button', { name: 'Cancel' }));

      await expect
        .element(page.getByTestId('domain-change-confirmation-modal'))
        .not.toBeInTheDocument();
      await expect.element(domainChip(SOURCE)).toBeVisible();
      await expect.element(domainChip(TARGET)).not.toBeInTheDocument();

      expect(server.patches).toEqual([]);
    });

    test('confirm moves it to the picked domain', async () => {
      const server = await openDataProduct(DATA_PRODUCT, 3);

      await pickTarget();
      await userEvent.click(page.getByRole('button', { name: 'Confirm' }));

      await expect
        .element(page.getByTestId('domain-change-confirmation-modal'))
        .not.toBeInTheDocument();
      await expect
        .poll(() => server.current().domains?.map((d) => d.id))
        .toEqual([TARGET.id]);
      await expect.element(domainChip(TARGET)).toBeVisible();
      await expect.element(domainChip(SOURCE)).not.toBeInTheDocument();
    });

    test('a failed confirm keeps the current domain shown', async () => {
      const server = await openDataProduct(DATA_PRODUCT, 3);
      worker.use(
        http.patch('/api/v1/dataProducts/:id', () =>
          HttpResponse.json(
            { code: 500, message: 'domain change failed' },
            { status: 500 }
          )
        )
      );

      await pickTarget();
      await userEvent.click(page.getByRole('button', { name: 'Confirm' }));

      await expect
        .element(page.getByText('domain change failed'))
        .toBeVisible();
      await expect.element(domainChip(SOURCE)).toBeVisible();
      await expect.element(domainChip(TARGET)).not.toBeInTheDocument();

      expect(server.current().domains?.map((d) => d.id)).toEqual([SOURCE.id]);
    });
  });
});
