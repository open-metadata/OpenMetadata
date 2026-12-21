/*
 *  Copyright 2025 Collate.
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

import base, { expect, Page } from '@playwright/test';
import { SidebarItem } from '../../constant/sidebar';
import { DataProduct } from '../../support/domain/DataProduct';
import { Domain } from '../../support/domain/Domain';
import { TableClass } from '../../support/entity/TableClass';
import { performAdminLogin } from '../../utils/admin';
import { redirectToHomePage } from '../../utils/common';
import {
  addAssetsToDataProduct,
  createDataProductFromListPage,
  removeAssetsFromDataProduct,
  selectDataProduct,
} from '../../utils/domain';
import {
  fillDeleteConfirmationIfPresent,
  waitForAllLoadersToDisappear,
} from '../../utils/entity';
import { sidebarClick } from '../../utils/sidebar';
import { waitForAriaOverlayToSettle } from '../../utils/waitHelpers';

const domain = new Domain();

const test = base.extend<{ page: Page }>({
  page: async ({ browser }, setPage) => {
    const { page, afterAction } = await performAdminLogin(browser, {
      navigate: true,
    });
    await setPage(page);
    await afterAction();
  },
});

test.describe('Data Products', () => {
  test.describe.configure({ mode: 'serial' });

  test.beforeAll('Setup pre-requests', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    await domain.create(apiContext);
    await afterAction();
  });

  test.beforeEach('Visit home page', async ({ page }) => {
    await redirectToHomePage(page);
  });

  test('Create Data Product and Manage Assets', async ({ page }) => {
    // Add assets flow waits on the search API which can take >30s under CI load
    test.slow();
    const dataProduct = new DataProduct([domain]);
    const table = new TableClass();

    await test.step('Setup test assets', async () => {
      const { apiContext, afterAction } = await performAdminLogin(
        page.context().browser()!
      );
      await table.create(apiContext);
      // Assign table to domain so it appears in data product asset selection
      await table.patch({
        apiContext,
        patchData: [
          {
            op: 'add',
            path: '/domains',
            value: [
              {
                id: domain.responseData.id,
                type: 'domain',
              },
            ],
          },
        ],
      });
      await afterAction();
    });

    await test.step('Navigate to Data Products page', async () => {
      await sidebarClick(page, SidebarItem.DATA_PRODUCT);
      await waitForAllLoadersToDisappear(page);
    });

    await test.step('Create new data product', async () => {
      await createDataProductFromListPage(page, dataProduct.data, domain.data);
    });

    await test.step('Open data product details', async () => {
      await selectDataProduct(page, dataProduct.data);

      // Verify we're on the data product details page
      await expect(page.getByTestId('entity-header-display-name')).toHaveText(
        dataProduct.data.displayName
      );
    });

    await test.step('Add assets to data product', async () => {
      await page.getByTestId('assets').click();
      await addAssetsToDataProduct(
        page,
        dataProduct.data.fullyQualifiedName ?? dataProduct.data.name,
        [table]
      );
    });

    await test.step('Verify asset count', async () => {
      await waitForAllLoadersToDisappear(page);
      await expect(page.getByTestId('assets').getByTestId('count')).toHaveText(
        '1'
      );
    });

    await test.step('Remove assets from data product', async () => {
      await removeAssetsFromDataProduct(page, dataProduct.data, [table]);
    });

    await test.step('Delete data product', async () => {
      await page.getByTestId('manage-button').click();
      await expect(page.getByTestId('delete-button-title')).toBeVisible();
      await waitForAriaOverlayToSettle(page);
      await page.getByTestId('delete-button-title').click();

      await expect(page.getByTestId('modal-header')).toContainText(
        dataProduct.data.name
      );

      const deleteRes = page.waitForResponse('/api/v1/dataProducts/*');
      await fillDeleteConfirmationIfPresent(page);
      await page.getByTestId('confirm-button').click();
      await deleteRes;
    });

    await test.step('Cleanup test assets', async () => {
      const { afterAction } = await performAdminLogin(
        page.context().browser()!
      );
      await afterAction();
    });
  });
});
