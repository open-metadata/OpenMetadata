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
 * Renaming a data product from its manage menu:
 * playwright/e2e/Features/DataProductRename.spec.ts. A new name moves the page
 * to the new address, a display name alone leaves it, renames can follow one
 * another, and a name the server refuses is reported. That a rename keeps the
 * product's assets, and that a taken name is refused, is DataProductResourceIT's
 * and DataProductRenameIT's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { DataProduct } from '../../../generated/entity/domains/dataProduct';
// Registers the `getByCSS` locator.
import '../entity-matrix/entityMatrix';
import { DATA_PRODUCTS } from '../fixtures/domains';
import { serveEntity } from '../fixtures/entityPage';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl } from '../renderWithApp';
import { closeToastsAfterEach, renderWithToasts } from '../session';
import { scaled, suiteTimeout } from '../timeouts';

const PRODUCT: DataProduct = DATA_PRODUCTS[0];

const open = async () => {
  const server = serveEntity('dataProducts', PRODUCT);
  worker.use(
    http.get('/api/v1/search/query', () =>
      HttpResponse.json({ hits: { total: { value: 0 }, hits: [] } })
    ),
    http.get('/api/v1/dataProducts/name/:fqn/portsView', () =>
      HttpResponse.json({
        entity: { id: PRODUCT.id, type: 'dataProduct' },
        inputPorts: EMPTY_LIST,
        outputPorts: EMPTY_LIST,
      })
    )
  );
  await renderWithToasts(`/dataProduct/${PRODUCT.fullyQualifiedName}`);

  await expect
    .element(page.getByTestId('entity-header-name'), {
      timeout: scaled(60_000),
    })
    .toHaveTextContent(PRODUCT.name);

  await networkIdle();

  return server;
};

/** Renames from the manage menu; `name` and `displayName` replace the fields given. */
const rename = async ({
  name,
  displayName,
}: {
  name?: string;
  displayName?: string;
}) => {
  await userEvent.click(page.getByTestId('manage-button'));
  // The Style item reuses the `rename-button` test id, so pick Rename by name.
  await userEvent.click(page.getByRole('menuitem', { name: /^Rename/ }));
  const dialog = page.getByRole('dialog');

  await expect
    .element(dialog.getByTestId('header'))
    .toHaveTextContent('Edit Name');

  if (name) {
    await userEvent.fill(dialog.getByCSS('#name'), name);
  }
  if (displayName) {
    await userEvent.fill(dialog.getByCSS('#displayName'), displayName);
  }
  await userEvent.click(dialog.getByTestId('save-button'));

  return dialog;
};

describe('Renaming a data product', suiteTimeout(150_000), () => {
  closeToastsAfterEach();

  test('a new name, twice in a row, moves the page to each new address', async () => {
    const server = await open();

    for (const name of ['PW_Renamed_Once', 'PW_Renamed_Twice']) {
      await rename({ name });

      await expect
        .element(page.getByTestId('entity-header-name'))
        .toHaveTextContent(name);
      await expect
        .poll(() => decodeURIComponent(currentUrl()))
        .toContain(`/dataProduct/${name}`);
    }

    expect(server.patches.flat()).toEqual(
      expect.arrayContaining([
        expect.objectContaining({ path: '/name', value: 'PW_Renamed_Once' }),
        expect.objectContaining({ path: '/name', value: 'PW_Renamed_Twice' }),
      ])
    );
  });

  test('a display name alone leaves the name and the address', async () => {
    const server = await open();
    const before = currentUrl();

    await rename({ displayName: 'PW Relabelled Product' });

    await expect
      .element(page.getByTestId('entity-header-display-name'))
      .toHaveTextContent('PW Relabelled Product');

    expect(currentUrl()).toBe(before);
    expect(server.current().name).toBe(PRODUCT.name);
  });

  test('a name the server refuses is reported and kept', async () => {
    await open();
    worker.use(
      http.patch('/api/v1/dataProducts/:id', () =>
        HttpResponse.json(
          {
            code: 400,
            message: `Entity with name ${DATA_PRODUCTS[1].name} already exists.`,
          },
          { status: 400 }
        )
      )
    );

    await rename({ name: DATA_PRODUCTS[1].name });

    await expect.element(page.getByText(/already exists/i)).toBeVisible();
    await expect
      .element(page.getByTestId('entity-header-name'))
      .toHaveTextContent(PRODUCT.name);
  });
});
