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
 * A domain's life on the Domains pages: created from the Add Domain form and
 * listed, deleted from its manage menu after a confirmation, a data product
 * created from its Add menu, and that data product's empty Assets tab offering
 * the asset picker. That the server stores and removes them is
 * DomainResourceIT's and DataProductResourceIT's job.
 */
import { ToastProvider, toastQueue } from '@openmetadata/ui-core-components';
import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { CreateDataProduct } from '../../../generated/api/domains/createDataProduct';
import { DATA_PRODUCTS, DOMAINS } from '../fixtures/domains';
import { serveEntity } from '../fixtures/entityPage';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import {
  fillDomainForm,
  openDomainDrawer,
  serveDomainPages,
  serveEmptySearch,
  waitForDomainHeader,
} from './domainPage';

const [DOMAIN] = DOMAINS;
const [DATA_PRODUCT] = DATA_PRODUCTS;

const withToasts = {
  // The app's toast host (AppContainer) is outside the router renderApp mounts.
  wrap: (app: React.ReactNode) => (
    <>
      <ToastProvider />
      {app}
    </>
  ),
};

describe('Domain lifecycle', suiteTimeout(150_000), () => {
  afterEach(() => {
    toastQueue.visibleToasts.forEach(({ key }) => toastQueue.close(key));
  });

  test('the Add Domain form creates a domain and lists it', async () => {
    serveEmptySearch();
    const { writes } = serveDomainPages([]);
    await renderApp('/domain');
    const add = page.getByTestId('add-domain');

    await expect.element(add, { timeout: scaled(60_000) }).toBeVisible();

    await userEvent.click(add);
    await openDomainDrawer('Add Domain');

    await fillDomainForm('PW_Created');
    await userEvent.click(page.getByRole('button', { name: 'Save' }));

    await expect
      .element(page.getByTestId('add-domain-form'))
      .not.toBeInTheDocument();
    await expect.element(page.getByText('PW_Created').first()).toBeVisible();

    expect(writes).toEqual([
      expect.objectContaining({
        method: 'POST',
        path: '/api/v1/domains',
        body: expect.objectContaining({
          name: 'PW_Created',
          domainType: 'Aggregate',
          description: '<p>Domain PW_Created</p>',
        }),
      }),
    ]);
  });

  test('deleting a domain asks to confirm, sends the delete and reports it', async () => {
    serveEmptySearch();
    const { writes } = serveDomainPages([DOMAIN]);
    await renderApp(
      `/domain/${DOMAIN.fullyQualifiedName}`,
      undefined,
      withToasts
    );
    await waitForDomainHeader(DOMAIN);

    await userEvent.click(page.getByTestId('manage-button'));
    await userEvent.click(page.getByTestId('delete-button-title'));
    const confirm = page
      .getByTestId('delete-modal')
      .getByTestId('confirm-button');

    await expect.element(confirm).toBeEnabled();

    await userEvent.click(confirm);

    await expect
      .element(page.getByText(`"${DOMAIN.displayName}" deleted`))
      .toBeVisible();

    expect(writes.map((w) => `${w.method} ${w.path}`)).toEqual([
      `DELETE /api/v1/domains/${DOMAIN.id}`,
    ]);
  });

  test('a data product added from a domain’s Add menu is created in it and listed', async () => {
    serveEmptySearch();
    serveDomainPages([DOMAIN]);
    const created: CreateDataProduct[] = [];
    worker.use(
      http.post('/api/v1/dataProducts', async ({ request }) => {
        const body = (await request.json()) as CreateDataProduct;
        created.push(body);

        return HttpResponse.json(
          {
            ...DATA_PRODUCT,
            name: body.name,
            fullyQualifiedName: body.name,
            displayName: body.name,
          },
          { status: 201 }
        );
      })
    );
    await renderApp(`/domain/${DOMAIN.fullyQualifiedName}`);
    await waitForDomainHeader(DOMAIN);

    await userEvent.click(page.getByTestId('domain-details-add-button'));
    await userEvent.click(
      page.getByRole('menuitem', { name: 'Data Products' })
    );
    await openDomainDrawer('Add Data Product');
    const form = page.getByTestId('add-domain-form');
    await userEvent.fill(form.getByCSS('[id="root/name"]'), 'PW_New_DP');
    await userEvent.click(
      form.getByCSS('.om-block-editor[contenteditable="true"]')
    );
    await userEvent.keyboard('Data product PW_New_DP');
    await userEvent.click(page.getByTestId('save-btn'));

    await expect.element(form).not.toBeInTheDocument();

    await networkIdle();

    expect(created).toEqual([
      expect.objectContaining({
        name: 'PW_New_DP',
        domains: [DOMAIN.fullyQualifiedName],
      }),
    ]);
  });

  test('a data product with no assets offers the asset picker, with Save off until one is picked', async () => {
    serveEmptySearch();
    serveEntity('dataProducts', DATA_PRODUCT);
    worker.use(
      http.get('/api/v1/dataProducts/name/:fqn/portsView', () =>
        HttpResponse.json({
          entity: { id: DATA_PRODUCT.id, type: 'dataProduct' },
          inputPorts: { data: [], paging: { total: 0 } },
          outputPorts: { data: [], paging: { total: 0 } },
        })
      ),
      // The Assets tab's output-port warning reads them: none.
      http.get('/api/v1/dataProducts/name/:fqn/outputPorts', () =>
        HttpResponse.json({ data: [], paging: { total: 0 } })
      )
    );
    await renderApp(`/dataProduct/${DATA_PRODUCT.fullyQualifiedName}/assets`);

    await expect
      .element(page.getByTestId('empty-placeholder'), {
        timeout: scaled(60_000),
      })
      .toBeVisible();

    await userEvent.click(page.getByCSS('#data-assets-add-button'));

    const modal = page.getByTestId('asset-selection-modal');

    await expect.element(modal).toBeVisible();
    await expect.element(modal.getByTestId('cancel-btn')).toBeVisible();
    await expect.element(page.getByTestId('save-btn')).toBeDisabled();
  });
});
