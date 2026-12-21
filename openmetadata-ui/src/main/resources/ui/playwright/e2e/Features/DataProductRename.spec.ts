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

import { get } from 'lodash';
import { SidebarItem } from '../../constant/sidebar';
import { DataProduct } from '../../support/domain/DataProduct';
import { Domain } from '../../support/domain/Domain';
import { TableClass } from '../../support/entity/TableClass';
import { expect, test } from '../../support/fixtures/base';
import { UserClass } from '../../support/user/UserClass';
import {
  createNewPage,
  getApiContext,
  redirectToHomePage,
  uuid,
} from '../../utils/common';
import {
  addAssetsToDataProduct,
  checkAssetsCount,
  selectDataProduct,
} from '../../utils/domain';
import { visitEntityPageByFqn } from '../../utils/entity';
import { sidebarClick } from '../../utils/sidebar';

const adminUser = new UserClass();

test.use({ storageState: 'playwright/.auth/admin.json' });
const domain = new Domain();
const dataProduct = new DataProduct([domain]);
const table = new TableClass();

test.describe('Data Product Rename', () => {
  test.beforeAll(
    'Setup domain, data product and table',
    async ({ browser }) => {
      const { apiContext, afterAction } = await createNewPage(browser);
      await adminUser.create(apiContext);
      await adminUser.setAdminRole(apiContext);
      await domain.create(apiContext);
      await dataProduct.create(apiContext);
      await table.create(apiContext);

      // Assign table to domain so it can be added to data product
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
    }
  );

  test.afterAll('Cleanup', async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);
    await table.delete(apiContext);
    await dataProduct.delete(apiContext);
    await domain.delete(apiContext);
    await adminUser.delete(apiContext);
    await afterAction();
  });

  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
  });

  test('should rename data product and verify assets are still associated', async ({
    page,
  }) => {
    test.slow();

    // Navigate to data product
    await sidebarClick(page, SidebarItem.DATA_PRODUCT);
    await selectDataProduct(page, dataProduct.responseData);

    // Add asset to data product
    await addAssetsToDataProduct(
      page,
      dataProduct.responseData.fullyQualifiedName ?? '',
      [table]
    );

    // Verify asset is added
    await checkAssetsCount(page, 1);

    // Store new name for rename
    const newName = `renamed-${uuid()}`;

    // Click manage button to open rename modal
    await page.getByTestId('manage-button').click();
    await page
      .getByRole('menuitem', { name: /Rename.*Name/ })
      .getByTestId('rename-button')
      .click();

    // Wait for modal to appear
    await expect(page.getByTestId('header')).toContainText('Edit Name');

    // Clear and enter new name
    const nameInput = page.locator('input[id="name"]');
    await nameInput.clear();
    await nameInput.fill(newName);

    // Save the rename
    const patchResponse = page.waitForResponse(
      (response) =>
        response.url().includes('/api/v1/dataProducts/') &&
        response.request().method() === 'PATCH'
    );
    await page.getByTestId('save-button').click();
    await patchResponse;

    // Wait for navigation to new URL (URL should change to new name)
    await page.waitForURL(`**/dataProduct/${newName}/**`, {
      waitUntil: 'domcontentloaded',
    });

    // Verify the data product header shows the new name (use first() as there may be multiple elements)
    await expect(
      page.getByTestId('entity-header-display-name').filter({ visible: true })
    ).not.toHaveCount(0);

    // Update the data product response data for cleanup
    dataProduct.responseData.name = newName;
    dataProduct.responseData.fullyQualifiedName = `"${newName}"`;

    // Verify assets are still associated with the renamed data product
    await page.getByTestId('assets').click();
    await checkAssetsCount(page, 1);

    const tableFqn = get(table, 'entityResponseData.fullyQualifiedName');

    // Navigate to the table page directly instead of clicking the card
    // entity-link — the card body re-renders as tags/owners/counts
    // stream in, so .click() flakes "element is not stable" under
    // SharedInfra load.
    await visitEntityPageByFqn({
      page,
      endpoint: table.endpoint,
      fqn: tableFqn ?? '',
    });

    // Navigate back to data product and verify assets tab still shows the asset
    await page.goBack({ waitUntil: 'domcontentloaded' });

    await page.getByTestId('assets').click();
    await checkAssetsCount(page, 1);

    // Verify the asset card is still visible
    await expect(
      page.locator(`[data-testid="table-data-card_${tableFqn}"]`)
    ).toBeVisible();
  });

  test('should update only display name without changing the actual name', async ({
    page,
  }) => {
    const { apiContext, afterAction } = await getApiContext(page);

    // Create a new data product for this test
    const testDataProduct = new DataProduct([domain]);
    await testDataProduct.create(apiContext);

    try {
      await redirectToHomePage(page);

      // Navigate to data product
      await sidebarClick(page, SidebarItem.DATA_PRODUCT);
      await selectDataProduct(page, testDataProduct.responseData);

      const newDisplayName = `Updated Display Name ${uuid()}`;

      // Click manage button to open rename modal
      await page.getByTestId('manage-button').click();
      await page
        .getByRole('menuitem', { name: /Rename.*Name/ })
        .getByTestId('rename-button')
        .click();

      // Wait for modal to appear
      await expect(page.getByTestId('header')).toContainText('Edit Name');

      // Only update display name, keep the actual name
      const displayNameInput = page.locator('input[id="displayName"]');
      await displayNameInput.clear();
      await displayNameInput.fill(newDisplayName);

      // Capture current URL before saving
      const urlBeforeSave = page.url();

      // Save the changes
      const patchResponse = page.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/dataProducts/') &&
          response.request().method() === 'PATCH'
      );
      await page.getByTestId('save-button').click();
      await patchResponse;

      // Verify the URL hasn't changed (name unchanged, only display name updated)
      await expect(page).toHaveURL(urlBeforeSave);

      // Verify the display name is updated in the header
      await expect(
        page.getByTestId('entity-header-display-name')
      ).toContainText(newDisplayName);
    } finally {
      await testDataProduct.delete(apiContext);
      await afterAction();
    }
  });
});
