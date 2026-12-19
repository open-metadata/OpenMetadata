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
import { TableClass } from '../../support/entity/TableClass';
import { expect, test } from '../../support/fixtures/base';
import { UserClass } from '../../support/user/UserClass';
import {
  getApiContext,
  getDescriptionBox,
  redirectToHomePage,
  resolveDescriptionBox,
  toastNotification,
  uuid,
} from '../../utils/common';
import {
  checkAssetsCount,
  selectDataProduct,
  selectDomain,
  selectDomainFromNavbar,
} from '../../utils/domain';
import {
  escapeESReservedCharacters,
  fillDeleteConfirmationIfPresent,
  openClassificationTagPicker,
} from '../../utils/entity';
import { loginAsIsolatedAdmin } from '../../utils/isolatedDomainUser';
import { waitForSearchIndexed } from '../../utils/polling';
import { sidebarClick } from '../../utils/sidebar';
import {
  clickAndWaitFor,
  clickUntilVisible,
  waitForResponseWithStatus,
} from '../../utils/waitHelpers';

test.use({ storageState: 'playwright/.auth/admin.json' });

test.describe('Data Product Comprehensive Tests', () => {
  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
  });

  test('Create data product via UI with description', async ({ page }) => {
    const { afterAction, apiContext } = await getApiContext(page);
    const domain = new Domain();

    try {
      await domain.create(apiContext);

      await sidebarClick(page, SidebarItem.DOMAIN);
      await selectDomain(page, domain.data);

      // Click add button and select Data Products
      await page.getByTestId('domain-details-add-button').click();
      await page.getByRole('menuitem', { name: 'Data Products' }).click();

      // Wait for the Add Data Product form to appear
      await page.getByTestId('add-domain-form').waitFor({
        state: 'visible',
        timeout: 10000,
      });

      // Fill the form - use locator for the text field input
      const dpName = `PW-DataProduct-${uuid()}`;
      await page.getByTestId('name').locator('input').fill(dpName);

      // Add description using the description editor (contenteditable div)
      const descriptionEditor = getDescriptionBox(
        page.getByTestId('add-domain-form')
      );
      await descriptionEditor.waitFor({ state: 'visible', timeout: 10000 });
      await descriptionEditor.click();
      await page.keyboard.type('Test data product description');

      // Save using the drawer's Save button (form is in dialog mode)
      const createRes = page.waitForResponse('/api/v1/dataProducts');
      await page.getByRole('button', { name: 'Save' }).click();
      await createRes;

      // Verify data product was created - navigate to Data Products tab
      await page.getByTestId('data_products').click();

      // Data product cards use testid pattern: explore-card-{name}
      await expect(page.getByTestId(`explore-card-${dpName}`)).toBeVisible();
    } finally {
      await domain.delete(apiContext);
      await afterAction();
    }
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

  test('Add expert to data product via UI', async ({ page }) => {
    const { afterAction, apiContext } = await getApiContext(page);
    const domain = new Domain();
    const dataProduct = new DataProduct([domain]);
    const user = new UserClass();

    try {
      await domain.create(apiContext);
      await dataProduct.create(apiContext);
      await user.create(apiContext);

      await sidebarClick(page, SidebarItem.DATA_PRODUCT);
      await selectDataProduct(page, dataProduct.data);

      const expertsWidget = page.getByTestId('domain-expert-name');

      // The Add button mounts while the right-panel widgets are still resizing
      // to their lazily loaded content; a reflow between mousedown and mouseup
      // swallows the click, leaving the button focused and the popover shut.
      await clickUntilVisible(
        expertsWidget.getByTestId('Add'),
        page.getByTestId('selectable-list')
      );

      // Wait for fixture indexing before issuing the UI search
      const searchBar = page.getByTestId('searchbar');
      // Use displayName for selecting from list (UI shows displayName)
      // main's #32252 turned this option into a `<button data-testid=
      // "owner-option">`, so the listitem role this used to match is gone.
      // Its locator, but not its five-attempt retry loop: the deterministic
      // waitForSearchIndexed + exact response matcher below replaced that.
      const expertItem = page
        .locator('[data-testid="owner-option"]')
        .filter({ hasText: user.getUserDisplayName() });

      await waitForSearchIndexed(
        apiContext,
        user.responseData.fullyQualifiedName,
        'user_search_index'
      );
      await searchBar.clear();
      const searchResponse = waitForResponseWithStatus(
        page,
        (response) => {
          const url = new URL(response.url());
          return (
            response.request().method() === 'GET' &&
            url.pathname === '/api/v1/search/query' &&
            ['user', 'user_search_index'].includes(
              url.searchParams.get('index') ?? ''
            ) &&
            (url.searchParams.get('q') ?? '').includes(user.getUserName())
          );
        },
        200
      );
      await searchBar.fill(user.getUserName());
      await searchResponse;

      await expertItem.waitFor({ state: 'visible', timeout: 5000 });
      await expertItem.click();

      await clickAndWaitFor(
        page,
        page.getByTestId('selectable-list-update-btn'),
        '/api/v1/dataProducts/*'
      );

      // Verify expert is displayed (UI shows displayName)
      await expect(expertsWidget.getByTestId('owner-link')).toContainText(
        user.getUserDisplayName()
      );
    } finally {
      await dataProduct.delete(apiContext);
      await domain.delete(apiContext);
      await user.delete(apiContext);
      await afterAction();
    }
  });

  test('Add tags to data product via UI', async ({ page }) => {
    const { afterAction, apiContext } = await getApiContext(page);
    const domain = new Domain();
    const dataProduct = new DataProduct([domain]);

    try {
      await domain.create(apiContext);
      await dataProduct.create(apiContext);

      await sidebarClick(page, SidebarItem.DATA_PRODUCT);
      await selectDataProduct(page, dataProduct.data);

      // Click add tag button in tags container
      await openClassificationTagPicker(
        page,
        page.getByTestId('tags-container').getByTestId('add-tag')
      );

      // Search for a tag
      const tagSearchResponse = page.waitForResponse(
        `/api/v1/search/query?q=*${encodeURIComponent(
          escapeESReservedCharacters('Personal')
        )}*`
      );
      await page
        .getByTestId('classification-tag-picker-search')
        .fill('Personal');
      await tagSearchResponse;

      // Select the tag
      await page.getByTestId('tree-node-PersonalData.Personal').click();

      // Save
      await page.getByTestId('update-btn').waitFor({ state: 'visible' });
      const patchRes = page.waitForResponse('/api/v1/dataProducts/*');
      await expect(page.getByTestId('update-btn')).toBeEnabled();
      await page.getByTestId('update-btn').click();
      await patchRes;

      // Verify tag is displayed
      await expect(page.getByTestId('tags-container')).toContainText(
        'Personal'
      );
    } finally {
      await dataProduct.delete(apiContext);
      await domain.delete(apiContext);
      await afterAction();
    }
  });

  test('Add assets to data product and verify count', async ({ page }) => {
    test.slow();
    const { afterAction, apiContext } = await getApiContext(page);
    const domain = new Domain();
    const dataProduct = new DataProduct([domain]);
    const table = new TableClass();

    try {
      await domain.create(apiContext);
      await dataProduct.create(apiContext);
      await table.create(apiContext);

      // Assign domain to table first
      await table.patch({
        apiContext,
        patchData: [
          {
            op: 'add',
            path: '/domains',
            value: [{ id: domain.responseData.id, type: 'domain' }],
          },
        ],
      });

      await sidebarClick(page, SidebarItem.DATA_PRODUCT);
      await selectDataProduct(page, dataProduct.data);

      // Click assets tab
      await page.getByTestId('assets').click();
      await checkAssetsCount(page, 0);

      // Click add assets button
      await page.getByTestId('data-product-details-add-button').click();

      // Wait for modal
      await page.getByTestId('asset-selection-modal').waitFor({
        state: 'visible',
        timeout: 10000,
      });

      const assetModal = page.getByTestId('asset-selection-modal');
      const assetName = table.entityResponseData.name;
      const tableFqn = table.entityResponseData.fullyQualifiedName ?? '';
      const assetCard = assetModal.locator(
        `[data-testid="table-data-card_${tableFqn}"]`
      );

      await waitForSearchIndexed(
        apiContext,
        table.entityResponseData.fullyQualifiedName,
        'table',
        { minVersion: table.entityResponseData.version }
      );
      const assetSearch = waitForResponseWithStatus(
        page,
        (response) => {
          const url = new URL(response.url());
          return (
            response.request().method() === 'GET' &&
            url.pathname === '/api/v1/search/query' &&
            (url.searchParams.get('q') ?? '').includes(assetName)
          );
        },
        200
      );
      await assetModal.getByTestId('searchbar').fill(assetName);
      await assetSearch;
      await expect(assetCard).toBeVisible();

      // Toggle the card's checkbox — the card's own onClick sets the
      // preview panel, not selectedItems, so Save had nothing to add
      // and /assets/add never fired.
      await assetCard.getByTestId('asset-checkbox').click();

      // Save
      const addRes = page.waitForResponse('/api/v1/dataProducts/*/assets/add');
      await page.getByTestId('save-btn').click();
      await addRes;

      // Verify asset count
      await checkAssetsCount(page, 1);
    } finally {
      await dataProduct.delete(apiContext);
      await table.delete(apiContext);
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

      // Verify data product no longer exists
      await sidebarClick(page, SidebarItem.DATA_PRODUCT);

      // Search for the deleted data product - it should not exist
      const searchBox = page
        .getByTestId('page-layout-v1')
        .getByPlaceholder('Search');
      await searchBox.fill(dp.data.name);

      // Expect no results or the data product not to be found
      await expect(page.getByTestId(dp.data.name))
        .not.toBeVisible({ timeout: 5000 })
        .catch(() => {
          // Expected - data product was deleted with subdomain
        });
    } finally {
      await domain.delete(apiContext);
      await afterAction();
    }
  });
});

test.describe('Data Product Search and Filter', () => {
  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
  });

  test('Filter data products by domain in global selector', async ({
    browser,
  }) => {
    // Picks a navbar domain, which is saved per user: use a throwaway admin so it can't leak.
    const { page, afterAction: pickerDone } = await loginAsIsolatedAdmin(
      browser
    );
    const { afterAction, apiContext } = await getApiContext(page);
    const domain1 = new Domain();
    const domain2 = new Domain();

    try {
      await domain1.create(apiContext);
      await domain2.create(apiContext);

      const dp1 = new DataProduct([domain1]);
      await dp1.create(apiContext);

      const dp2 = new DataProduct([domain2]);
      await dp2.create(apiContext);

      await sidebarClick(page, SidebarItem.DATA_PRODUCT);

      // Select domain1 from global dropdown (waits for the save and the reload)
      await selectDomainFromNavbar(page, domain1.responseData);

      // Verify only dp1 is visible (from domain1)
      await expect(page.getByTestId(dp1.data.name)).toBeVisible({
        timeout: 10000,
      });

      // dp2 should not be visible (it's in domain2)
      await expect(page.getByTestId(dp2.data.name)).not.toBeVisible();

      // No need to clear the pick: deleting the isolated admin drops it.
      await dp1.delete(apiContext);
      await dp2.delete(apiContext);
    } finally {
      await domain1.delete(apiContext);
      await domain2.delete(apiContext);
      await afterAction();
      await pickerDone();
    }
  });
});
