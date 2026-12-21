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

import { SidebarItem } from '../../constant/sidebar';
import { DataProduct } from '../../support/domain/DataProduct';
import { Domain } from '../../support/domain/Domain';
import { SubDomain } from '../../support/domain/SubDomain';
import { expect, test } from '../../support/fixtures/base';
import {
  getApiContext,
  redirectToHomePage,
  resolveDescriptionBox,
  toastNotification,
} from '../../utils/common';
import { selectDataProduct } from '../../utils/domain';
import { fillDeleteConfirmationIfPresent } from '../../utils/entity';
import { sidebarClick } from '../../utils/sidebar';

test.use({ storageState: 'playwright/.auth/admin.json' });

test.describe('Data Product Comprehensive Tests', () => {
  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
  });

  test('Edit data product description via UI', async ({ page }) => {
    const { afterAction, apiContext } = await getApiContext(page);
    const domain = new Domain();
    const dataProduct = new DataProduct([domain]);

    try {
      await domain.create(apiContext);
      await dataProduct.create(apiContext);

      await sidebarClick(page, SidebarItem.DATA_PRODUCT);
      await selectDataProduct(page, dataProduct.data);

      // Click edit description
      await page.getByTestId('edit-description').click();

      // Wait for editor modal to appear (contenteditable div in dialog)
      const editor = await resolveDescriptionBox(page);
      await editor.waitFor({ state: 'visible', timeout: 10000 });

      // Clear and add new description
      await editor.click();
      await page.keyboard.press('Meta+A');
      await page.keyboard.type('Updated data product description');

      // Save using the modal's Save button
      const patchRes = page.waitForResponse('/api/v1/dataProducts/*');
      await page.getByRole('button', { name: 'Save' }).click();
      await patchRes;

      // Verify description was updated
      await expect(
        page
          .getByTestId('markdown-parser')
          .getByText('Updated data product description')
      ).toBeVisible({ timeout: 10000 });
    } finally {
      await dataProduct.delete(apiContext);
      await domain.delete(apiContext);
      await afterAction();
    }
  });
});

test.describe('Multiple Subdomains Tests', () => {
  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
  });

  test('Delete subdomain with data products shows proper cleanup', async ({
    page,
  }) => {
    const { afterAction, apiContext } = await getApiContext(page);
    const domain = new Domain();

    try {
      await domain.create(apiContext);

      const subDomain = new SubDomain(domain);
      await subDomain.create(apiContext);

      // Create data product under subdomain
      const dp = new DataProduct([], undefined, [subDomain]);
      await dp.create(apiContext);

      // Navigate to subdomain
      const subDomainFqn = subDomain.responseData.fullyQualifiedName;
      await page.goto(`/domain/${encodeURIComponent(subDomainFqn!)}`, {
        waitUntil: 'domcontentloaded',
      });

      // Delete the subdomain (recursive delete)
      await page.getByTestId('manage-button').click();
      // The manage menu is an Ant dropdown, and pressing an item while it is
      // still scaling puts mousedown and mouseup in different places, so no
      // click is synthesised -- the item just takes focus. The snapshot for
      // this failure is exactly that: the menu still open with "Delete"
      // [active] and no dialog behind it.
      const deleteMenuItem = page.getByTestId('delete-button');
      await expect(deleteMenuItem).toBeVisible();
      await deleteMenuItem.click();

      await expect(
        page.getByRole('dialog').filter({ hasNot: page.getByRole('menu') })
      ).toBeVisible();

      const deleteRes = page.waitForResponse('/api/v1/domains/*');
      await fillDeleteConfirmationIfPresent(page);
      await page.getByTestId('confirm-button').click();
      await deleteRes;

      await toastNotification(page, /deleted/i);

      // The UI delete must take the subdomain's data product with it.
      for (const path of [
        `/api/v1/domains/${subDomain.responseData.id}`,
        `/api/v1/dataProducts/${dp.responseData.id}`,
      ]) {
        expect((await apiContext.get(path)).status()).toBe(404);
      }
    } finally {
      await domain.delete(apiContext);
      await afterAction();
    }
  });
});
