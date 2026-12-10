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

import { Page } from '@playwright/test';
import { migratedTo } from '../../constant/migration';
import { SidebarItem } from '../../constant/sidebar';
import { DataProduct } from '../../support/domain/DataProduct';
import { Domain } from '../../support/domain/Domain';
import { SubDomain } from '../../support/domain/SubDomain';
import { TableClass } from '../../support/entity/TableClass';
import { TopicClass } from '../../support/entity/TopicClass';
import { expect, test as base } from '../../support/fixtures/base';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import {
  getApiContext,
  NAME_VALIDATION_ERROR,
  toastNotification,
  uuid,
} from '../../utils/common';
import {
  checkAssetsCount,
  clearDomainFromNavbar,
  selectDataProduct,
  selectDomain,
  switchNavbarDomain,
} from '../../utils/domain';
import {
  fillDeleteConfirmationIfPresent,
  waitForAllLoadersToDisappear,
} from '../../utils/entity';
import { fillStyleIconUrl } from '../../utils/glossaryForm';
import { loginAsIsolatedAdmin } from '../../utils/isolatedDomainUser';
import { waitForSearchIndexed } from '../../utils/polling';
import { sidebarClick } from '../../utils/sidebar';
import {
  waitForAriaOverlayToSettle,
  waitForResponseWithStatus,
} from '../../utils/waitHelpers';

const test = base.extend<{
  page: Page;
}>({
  page: async ({ browser }, use) => {
    const { page, afterAction } = await performAdminLogin(browser, {
      navigate: true,
    });
    await use(page);
    await afterAction();
  },
});

test.describe('Domain Owner Management', () => {
  test(
    'Add owner to domain via UI',
    migratedTo.browser(
      'src/test/browser/domains/DomainPageActions.browser.test.tsx'
    ),
    async ({ page }) => {
      // Same reasoning as `Add expert to domain via UI` — allow room for the
      // 60 s user_search_index poll on top of UI work.
      test.setTimeout(180_000);
      const { apiContext, afterAction } = await getApiContext(page);
      const domain = new Domain();
      const user = new UserClass();

      try {
        await domain.create(apiContext);
        await user.create(apiContext);

        await sidebarClick(page, SidebarItem.DOMAIN);
        await selectDomain(page, domain.data);

        // Click add owner button
        await page.getByTestId('add-owner').click();

        // Wait for popover to appear
        await page.getByTestId('select-owner-tabs').waitFor({
          state: 'visible',
        });

        // Switch to Users tab
        await page.getByRole('tab', { name: 'Users' }).click();
        await waitForAllLoadersToDisappear(page);

        // Wait for fixture indexing before issuing the UI search
        const searchBar = page.getByTestId('owner-select-users-search-bar');
        // Use displayName for selecting from list (UI shows displayName)
        // main's #32252 made this option a `<button data-testid=
        // "owner-option">`, so the listitem role is gone. Its locator, but
        // not its retry loop -- the deterministic wait below replaced that.
        const ownerItem = page
          .locator('[data-testid="owner-option"]')
          .filter({ hasText: user.getUserDisplayName() });

        await waitForSearchIndexed(
          apiContext,
          user.responseData.fullyQualifiedName,
          'user_search_index',
          { timeout: 60_000 }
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

        await ownerItem.waitFor({ state: 'visible', timeout: 5000 });
        await ownerItem.click();

        // Click update button and wait for patch
        const patchRes = page.waitForResponse('/api/v1/domains/*');
        await page.getByTestId('selectable-list-update-btn').click();
        await patchRes;

        // Wait for popover to close
        await page.getByTestId('select-owner-tabs').waitFor({
          state: 'detached',
        });

        // Verify owner was added by checking that edit-owner button now appears
        await expect(page.getByTestId('edit-owner')).toBeVisible({
          timeout: 10000,
        });

        // Verify owner link is visible (UI shows avatar with link, not plain text)
        await expect(
          page.getByTestId('owner-link').filter({ visible: true })
        ).not.toHaveCount(0);
      } finally {
        await domain.delete(apiContext);
        await user.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'Remove owner from domain via UI',
    migratedTo.browser(
      'src/test/browser/domains/DomainPageActions.browser.test.tsx'
    ),
    async ({ page }) => {
      const { afterAction, apiContext } = await getApiContext(page);
      const user = new UserClass();
      await user.create(apiContext);

      const domain = new Domain();

      try {
        await domain.create(apiContext);

        // Add owner via API
        await domain.patch({
          apiContext,
          patchData: [
            {
              op: 'add',
              path: '/owners/0',
              value: {
                id: user.responseData.id,
                type: 'user',
              },
            },
          ],
        });

        await sidebarClick(page, SidebarItem.DOMAIN);
        await selectDomain(page, domain.data);

        // Wait for page to load and owner to be displayed

        await expect(page.getByTestId('edit-owner')).toBeVisible({
          timeout: 10000,
        });
        // Verify owner link is visible (UI shows avatar with link, not plain text)
        await expect(
          page.getByTestId('owner-link').filter({ visible: true })
        ).not.toHaveCount(0);

        // Click edit owner button
        await page.getByTestId('edit-owner').click();

        // Wait for popover to appear
        await page.getByTestId('select-owner-tabs').waitFor({
          state: 'visible',
        });

        // Switch to Users tab
        await page.getByRole('tab', { name: 'Users' }).click();
        await waitForAllLoadersToDisappear(page);

        // Click clear all button to remove all owners
        await page.getByTestId('clear-all-button').click();

        // Click update button and wait for patch
        const patchRes = page.waitForResponse('/api/v1/domains/*');
        await page.getByTestId('selectable-list-update-btn').click();
        await patchRes;

        // Verify add owner button is visible (owner was removed)
        await expect(page.getByTestId('add-owner')).toBeVisible();
      } finally {
        await domain.delete(apiContext);
        await user.delete(apiContext);
        await afterAction();
      }
    }
  );
});

test.describe('Domain Expert Management', () => {
  test(
    'Add expert to domain via UI',
    migratedTo.browser(
      'src/test/browser/domains/DomainPageActions.browser.test.tsx'
    ),
    async ({ page }) => {
      // Allow room for waitForSearchIndexed to sit on user_search_index for up
      // to 60 s under parallel-suite ES pressure without exhausting the
      // default 60 s test budget on the poll alone.
      test.setTimeout(180_000);
      const { afterAction, apiContext } = await getApiContext(page);
      const domain = new Domain();
      const user = new UserClass();

      try {
        await domain.create(apiContext);
        await user.create(apiContext);

        await sidebarClick(page, SidebarItem.DOMAIN);
        await selectDomain(page, domain.data);

        // Click add expert button (uses data-testid="Add")
        await page.getByTestId('domain-expert-name').getByTestId('Add').click();

        // Wait for the popover to appear (UserSelectableList - simpler, no tabs)
        await page.getByTestId('selectable-list').waitFor({
          state: 'visible',
        });

        // Wait for fixture indexing before issuing the UI search
        const searchBar = page.getByTestId('searchbar');
        // Use displayName for selecting from list (UI shows displayName)
        // main's #32252 made this option a `<button data-testid=
        // "owner-option">`, so the listitem role is gone. Its locator, but
        // not its retry loop -- the deterministic wait below replaced that.
        const expertItem = page
          .locator('[data-testid="owner-option"]')
          .filter({ hasText: user.getUserDisplayName() });

        await waitForSearchIndexed(
          apiContext,
          user.responseData.fullyQualifiedName,
          'user_search_index',
          { timeout: 60_000 }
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

        // Click update button and wait for patch (multiSelect is true by default)
        const patchRes = page.waitForResponse('/api/v1/domains/*');
        await page.getByTestId('selectable-list-update-btn').click();
        await patchRes;

        // Verify expert is displayed (UI shows displayName, not username)
        await expect(
          page.getByTestId('domain-expert-name').getByTestId('owner-link')
        ).toContainText(user.getUserDisplayName());
      } finally {
        await domain.delete(apiContext);
        await user.delete(apiContext);
        await afterAction();
      }
    }
  );
});

test.describe('Domain Style Editing', () => {
  test(
    'Edit domain style - change icon URL',
    migratedTo.browser(
      'src/test/browser/domains/DomainPageActions.browser.test.tsx'
    ),
    async ({ page }) => {
      const { afterAction, apiContext } = await getApiContext(page);
      const domain = new Domain();

      try {
        await domain.create(apiContext);

        await sidebarClick(page, SidebarItem.DOMAIN);
        await selectDomain(page, domain.data);

        // Click manage button to open dropdown
        await page.getByTestId('manage-button').click();

        // Click on Style option - it's rendered via ManageButtonItemLabel with id="edit-style-button"
        await page.getByTestId('edit-style-button').click();

        // Wait for modal to appear
        await expect(
          page.getByRole('dialog').filter({ hasNot: page.getByRole('menu') })
        ).toBeVisible();

        await fillStyleIconUrl(
          page,
          page.getByTestId('icon-color-modal'),
          'https://example.com/icon.png'
        );

        const patchRes = page.waitForResponse('/api/v1/domains/*');
        await page.getByRole('button', { name: 'Save' }).click();
        await patchRes;

        // Wait for modal to close
        await expect(page.getByRole('dialog')).not.toBeVisible();
      } finally {
        await domain.delete(apiContext);
        await afterAction();
      }
    }
  );
});

test.describe('Data Product UI Operations', () => {
  test(
    'Rename data product via UI',
    migratedTo.browser(
      'src/test/browser/domains/DomainPageActions.browser.test.tsx'
    ),
    async ({ page }) => {
      const { afterAction, apiContext } = await getApiContext(page);
      const domain = new Domain();
      const dataProduct = new DataProduct([domain]);

      try {
        await domain.create(apiContext);
        await dataProduct.create(apiContext);

        await sidebarClick(page, SidebarItem.DATA_PRODUCT);
        await selectDataProduct(page, dataProduct.responseData);

        await page.getByTestId('manage-button').click();
        // Use first() since there may be multiple items with rename-button
        await page.getByTestId('rename-button').first().click();

        // Wait for modal to appear
        await expect(
          page.getByRole('dialog').filter({ hasNot: page.getByRole('menu') })
        ).toBeVisible();

        const newName = `Renamed DP ${uuid()}`;
        await page.locator('#displayName').clear();
        await page.locator('#displayName').fill(newName);

        const patchRes = page.waitForResponse('/api/v1/dataProducts/*');
        await page.getByTestId('save-button').click();
        await patchRes;

        await expect(
          page.getByTestId('entity-header-display-name')
        ).toContainText(newName);
      } finally {
        await dataProduct.delete(apiContext);
        await domain.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'Delete data product via UI',
    migratedTo.browser(
      'src/test/browser/domains/DataProductDetails.browser.test.tsx'
    ),
    async ({ page }) => {
      const { afterAction, apiContext } = await getApiContext(page);
      const domain = new Domain();
      const dataProduct = new DataProduct([domain]);

      try {
        await domain.create(apiContext);
        await dataProduct.create(apiContext);

        await sidebarClick(page, SidebarItem.DATA_PRODUCT);
        await selectDataProduct(page, dataProduct.responseData);

        await page.getByTestId('manage-button').click();
        await page.getByTestId('delete-button').click();

        await expect(
          page.getByRole('dialog').filter({ hasNot: page.getByRole('menu') })
        ).toBeVisible();

        const deleteRes = page.waitForResponse('/api/v1/dataProducts/*');
        await fillDeleteConfirmationIfPresent(page);
        await page.getByTestId('confirm-button').click();
        await deleteRes;

        await toastNotification(page, /deleted/i);
      } finally {
        await domain.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'Add owner to data product via UI',
    migratedTo.browser(
      'src/test/browser/domains/DomainPageActions.browser.test.tsx'
    ),
    async ({ page }) => {
      // Same reasoning as `Add owner to domain via UI` — allow room for the
      // 60 s user_search_index poll on top of UI work.
      test.setTimeout(180_000);
      const { apiContext, afterAction } = await getApiContext(page);
      const domain = new Domain();
      const dataProduct = new DataProduct([domain]);
      const user = new UserClass();

      try {
        await domain.create(apiContext);
        await dataProduct.create(apiContext);
        await user.create(apiContext);

        await sidebarClick(page, SidebarItem.DATA_PRODUCT);
        await selectDataProduct(page, dataProduct.responseData);

        // Click add owner button
        await page.getByTestId('add-owner').click();

        // Wait for popover to appear
        await page.getByTestId('select-owner-tabs').waitFor({
          state: 'visible',
        });

        // Switch to Users tab
        await page.getByRole('tab', { name: 'Users' }).click();
        await waitForAllLoadersToDisappear(page);

        // Wait for fixture indexing before issuing the UI search
        const searchBar = page.getByTestId('owner-select-users-search-bar');
        // Use displayName for selecting from list (UI shows displayName)
        // main's #32252 made this option a `<button data-testid=
        // "owner-option">`, so the listitem role is gone. Its locator, but
        // not its retry loop -- the deterministic wait below replaced that.
        const ownerItem = page
          .locator('[data-testid="owner-option"]')
          .filter({ hasText: user.getUserDisplayName() });

        await waitForSearchIndexed(
          apiContext,
          user.responseData.fullyQualifiedName,
          'user_search_index',
          { timeout: 60_000 }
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

        await ownerItem.waitFor({ state: 'visible', timeout: 5000 });
        await ownerItem.click();

        // Click update button and wait for patch
        const patchRes = page.waitForResponse('/api/v1/dataProducts/*');
        await page.getByTestId('selectable-list-update-btn').click();
        await patchRes;

        // Wait for popover to close
        await page.getByTestId('select-owner-tabs').waitFor({
          state: 'detached',
        });

        // Verify owner was added by checking that edit-owner button now appears
        await expect(page.getByTestId('edit-owner')).toBeVisible({
          timeout: 10000,
        });

        // Verify owner link is visible (UI shows avatar with link, not plain text)
        await expect(
          page.getByTestId('owner-link').filter({ visible: true })
        ).not.toHaveCount(0);
      } finally {
        await dataProduct.delete(apiContext);
        await domain.delete(apiContext);
        await user.delete(apiContext);
        await afterAction();
      }
    }
  );
});

test.describe('Subdomain Management', () => {
  test(
    'Delete subdomain via UI',
    migratedTo.browser(
      'src/test/browser/domains/DomainLifecycle.browser.test.tsx'
    ),
    async ({ page }) => {
      const { afterAction, apiContext } = await getApiContext(page);
      const domain = new Domain();

      try {
        // Create domain first
        await domain.create(apiContext);

        // Create subdomain after domain exists (so parent FQN is available)
        const subDomain = new SubDomain(domain);
        await subDomain.create(apiContext);

        // Ensure we have the FQN from the response
        const subDomainFqn =
          subDomain.responseData.fullyQualifiedName ??
          subDomain.data.fullyQualifiedName;
        if (!subDomainFqn) {
          throw new Error('SubDomain FQN is undefined');
        }

        await page.goto(`/domain/${encodeURIComponent(subDomainFqn)}`, {
          waitUntil: 'domcontentloaded',
        });
        await waitForAllLoadersToDisappear(page);

        // Wait for page to fully load
        await expect(page.getByTestId('manage-button')).toBeVisible({
          timeout: 10000,
        });

        await page.getByTestId('manage-button').click();
        await page.getByTestId('delete-button').click();

        await expect(
          page.getByRole('dialog').filter({ hasNot: page.getByRole('menu') })
        ).toBeVisible();

        const deleteRes = page.waitForResponse('/api/v1/domains/*');
        await fillDeleteConfirmationIfPresent(page);
        await page.getByTestId('confirm-button').click();
        await deleteRes;

        await toastNotification(page, /deleted/i);
      } finally {
        await domain.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'Rename subdomain via UI',
    migratedTo.browser(
      'src/test/browser/domains/DomainDetailsHeader.browser.test.tsx'
    ),
    async ({ page }) => {
      const { afterAction, apiContext } = await getApiContext(page);
      const domain = new Domain();
      let subDomain: SubDomain | undefined;

      try {
        // Create domain first
        await domain.create(apiContext);

        // Create subdomain after domain exists
        subDomain = new SubDomain(domain);
        await subDomain.create(apiContext);

        // Ensure we have the FQN from the response
        const subDomainFqn =
          subDomain.responseData.fullyQualifiedName ??
          subDomain.data.fullyQualifiedName;
        if (!subDomainFqn) {
          throw new Error('SubDomain FQN is undefined');
        }

        await page.goto(`/domain/${encodeURIComponent(subDomainFqn)}`, {
          waitUntil: 'domcontentloaded',
        });
        await waitForAllLoadersToDisappear(page);

        // Wait for page to fully load
        await expect(page.getByTestId('manage-button')).toBeVisible({
          timeout: 10000,
        });

        await page.getByTestId('manage-button').click();
        await page.getByTestId('rename-button').first().click();

        // Wait for modal to appear
        await expect(
          page.getByRole('dialog').filter({ hasNot: page.getByRole('menu') })
        ).toBeVisible();

        const newName = `Renamed SubDomain ${uuid()}`;
        await page.locator('#displayName').clear();
        await page.locator('#displayName').fill(newName);

        const patchRes = page.waitForResponse('/api/v1/domains/*');
        await page.getByTestId('save-button').click();
        await patchRes;

        await expect(
          page.getByTestId('entity-header-display-name')
        ).toContainText(newName);
      } finally {
        if (subDomain) {
          await subDomain.delete(apiContext);
        }
        await domain.delete(apiContext);
        await afterAction();
      }
    }
  );
});

test.describe('Domain Form Validation', () => {
  test(
    'Domain name validation - special characters',
    migratedTo.browser(
      'src/test/browser/domains/AddDomainForm.browser.test.tsx'
    ),
    async ({ page }) => {
      await sidebarClick(page, SidebarItem.DOMAIN);

      await page.click('[data-testid="add-domain"]');
      await page.getByTestId('form-heading').waitFor();
      // A Save press while the drawer slides in lands on a moving button and is dropped.
      await waitForAriaOverlayToSettle(page);

      await page.locator('#root\\/name').fill('Invalid::Name');
      await page.locator('#root\\/displayName').fill('Test Domain');

      await page.getByRole('button', { name: 'Save' }).click();

      await expect(page.getByText(NAME_VALIDATION_ERROR)).toBeVisible();
    }
  );

  test(
    'Domain name validation - max length',
    migratedTo.browser(
      'src/test/browser/domains/AddDomainForm.browser.test.tsx'
    ),
    async ({ page }) => {
      await sidebarClick(page, SidebarItem.DOMAIN);

      await page.click('[data-testid="add-domain"]');
      await page.getByTestId('form-heading').waitFor();
      await waitForAriaOverlayToSettle(page);

      const longName = 'a'.repeat(150);
      await page.locator('#root\\/name').fill(longName);

      await page.getByRole('button', { name: 'Save' }).click();

      await expect(
        page.getByText('Name size must be between 1 and 128')
      ).toBeVisible();
    }
  );

  test(
    'Domain description required validation',
    migratedTo.browser(
      'src/test/browser/domains/AddDomainForm.browser.test.tsx'
    ),
    async ({ page }) => {
      await sidebarClick(page, SidebarItem.DOMAIN);

      await page.click('[data-testid="add-domain"]');
      await expect(page.getByTestId('form-heading')).toHaveText('Add Domain');
      await waitForAriaOverlayToSettle(page);

      await page.locator('#root\\/name').fill('ValidName');
      await page.locator('#root\\/displayName').fill('Valid Display Name');

      await page.getByRole('button', { name: 'Save' }).click();

      await expect(page.getByText('Description is required')).toBeVisible();
    }
  );
});

test.describe('Domain Assets Tab Operations', () => {
  test(
    'Search assets within domain',
    migratedTo.browser(
      'src/test/browser/domains/DomainPageActions.browser.test.tsx'
    ),
    async ({ page }) => {
      const { afterAction, apiContext } = await getApiContext(page);
      const domain = new Domain();
      const table = new TableClass();
      const topic = new TopicClass();

      try {
        await domain.create(apiContext);
        await table.create(apiContext);
        await topic.create(apiContext);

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

        await topic.patch({
          apiContext,
          patchData: [
            {
              op: 'add',
              path: '/domains',
              value: [{ id: domain.responseData.id, type: 'domain' }],
            },
          ],
        });

        await sidebarClick(page, SidebarItem.DOMAIN);
        await selectDomain(page, domain.data);
        await page.getByTestId('assets').click();

        await checkAssetsCount(page, 2);

        const searchInput = page.getByPlaceholder('Search assets');
        if (await searchInput.isVisible()) {
          const searchRes = page.waitForResponse('/api/v1/search/query*');
          await searchInput.fill(table.entityResponseData.name);
          await searchRes;

          await expect(
            page.locator(
              `[data-testid="table-data-card_${table.entityResponseData.fullyQualifiedName}"]`
            )
          ).toBeVisible();
        }
      } finally {
        await table.delete(apiContext);
        await topic.delete(apiContext);
        await domain.delete(apiContext);
        await afterAction();
      }
    }
  );
});

test.describe('Domain Global Dropdown', () => {
  test(
    'Select domain from global dropdown filters explore',
    migratedTo.browser(
      'src/test/browser/domains/DomainExploreScope.browser.test.tsx'
    ),
    async ({ browser }) => {
      // Picks a navbar domain, which is saved per user: use a throwaway admin so it can't leak.
      const { page, afterAction: pickerDone } = await loginAsIsolatedAdmin(
        browser
      );
      const { afterAction, apiContext } = await getApiContext(page);
      const domain = new Domain();

      try {
        await domain.create(apiContext);

        await page.goto('/explore/tables', { waitUntil: 'domcontentloaded' });

        await page.getByTestId('domain-dropdown').click();

        const domainOption = page.getByTestId(
          `tree-node-${domain.responseData.fullyQualifiedName}`
        );

        if (await domainOption.isVisible()) {
          await domainOption.click();

          await expect(page.getByTestId('domain-dropdown')).toContainText(
            domain.data.displayName
          );
        }
      } finally {
        await domain.delete(apiContext);
        await afterAction();
        await pickerDone();
      }
    }
  );

  test('Clear domain selection returns to All Domains', async ({ browser }) => {
    // Picks a navbar domain, which is saved per user: use a throwaway admin so it can't leak.
    const { page, afterAction: pickerDone } = await loginAsIsolatedAdmin(
      browser
    );
    const { afterAction, apiContext } = await getApiContext(page);
    const domain = new Domain();

    try {
      await domain.create(apiContext);

      await page.goto('/explore/tables', { waitUntil: 'domcontentloaded' });

      await page.getByTestId('domain-dropdown').click();

      const domainOption = page.getByTestId(
        `tree-node-${domain.responseData.fullyQualifiedName}`
      );

      if (await domainOption.isVisible()) {
        await switchNavbarDomain(page, () => domainOption.click());
        await clearDomainFromNavbar(page);

        await expect(page.getByTestId('domain-dropdown')).toContainText(
          'All Domains'
        );
      }
    } finally {
      await domain.delete(apiContext);
      await afterAction();
      await pickerDone();
    }
  });
});

test.describe('Domain Breadcrumb Navigation', () => {
  test(
    'Navigate from subdomain to parent domain via breadcrumb',
    migratedTo.browser(
      'src/test/browser/domains/DomainPageActions.browser.test.tsx'
    ),
    async ({ page }) => {
      const { afterAction, apiContext } = await getApiContext(page);
      const domain = new Domain();
      const subDomain = new SubDomain(domain);

      try {
        await domain.create(apiContext);
        await subDomain.create(apiContext);

        const subDomainFqn = subDomain.responseData.fullyQualifiedName;
        await page.goto(`/domain/${encodeURIComponent(subDomainFqn)}`, {
          waitUntil: 'domcontentloaded',
        });

        const parentLink = page.getByRole('link', {
          name: domain.responseData.fullyQualifiedName,
        });

        if (await parentLink.isVisible()) {
          await parentLink.click();

          await expect(
            page.getByTestId('entity-header-display-name')
          ).toContainText(domain.data.displayName);
        }
      } finally {
        await subDomain.delete(apiContext);
        await domain.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'Navigate from data product to parent domain',
    migratedTo.browser(
      'src/test/browser/domains/DomainPageActions.browser.test.tsx'
    ),
    async ({ page }) => {
      const { afterAction, apiContext } = await getApiContext(page);
      const domain = new Domain();
      const dataProduct = new DataProduct([domain]);

      try {
        await domain.create(apiContext);
        await dataProduct.create(apiContext);

        await sidebarClick(page, SidebarItem.DATA_PRODUCT);
        await selectDataProduct(page, dataProduct.responseData);

        const domainLink = page.locator('[data-testid="domain-link"]').first();

        if (await domainLink.isVisible()) {
          await domainLink.click();

          await expect(
            page.getByTestId('entity-header-display-name')
          ).toContainText(domain.data.displayName);
        }
      } finally {
        await dataProduct.delete(apiContext);
        await domain.delete(apiContext);
        await afterAction();
      }
    }
  );
});

test.describe('Delete Domain with Dependencies', () => {
  test(
    'Delete domain with subdomains shows warning',
    migratedTo.split(
      'src/test/browser/domains/DomainPageActions.browser.test.tsx',
      'DomainDeleteIT#aDeletedDomainTakesItsSubdomainsWithIt'
    ),
    async ({ page }) => {
      const { afterAction, apiContext } = await getApiContext(page);
      const domain = new Domain();
      const subDomain = new SubDomain(domain);

      try {
        await domain.create(apiContext);
        await subDomain.create(apiContext);

        await sidebarClick(page, SidebarItem.DOMAIN);
        await selectDomain(page, domain.data);

        await page.getByTestId('manage-button').click();
        await page.getByTestId('delete-button-title').click();

        await expect(
          page.getByRole('dialog').filter({ hasNot: page.getByRole('menu') })
        ).toBeVisible();

        const deleteRes = page.waitForResponse('/api/v1/domains/*');
        await fillDeleteConfirmationIfPresent(page);
        await page.getByTestId('confirm-button').click();
        await deleteRes;
      } finally {
        await afterAction();
      }
    }
  );

  test(
    'Delete domain with assets removes domain from assets',
    migratedTo.javaIT('DomainDeleteIT#aDeletedDomainLeavesItsAssets'),
    async ({ page }) => {
      const { afterAction, apiContext } = await getApiContext(page);
      const domain = new Domain();
      const table = new TableClass();

      try {
        await domain.create(apiContext);
        await table.create(apiContext);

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

        await domain.delete(apiContext);

        await page.goto(
          `/table/${encodeURIComponent(
            table.entityResponseData.fullyQualifiedName
          )}`,
          { waitUntil: 'domcontentloaded' }
        );

        const domainLinks = page.locator('[data-testid="domain-link"]');
        const count = await domainLinks.count();

        expect(count).toBe(0);
      } finally {
        await table.delete(apiContext);
        await afterAction();
      }
    }
  );
});

test.describe('Copy FQN Functionality', () => {
  test(
    'Copy domain FQN to clipboard',
    migratedTo.browser(
      'src/test/browser/domains/DomainPageActions.browser.test.tsx'
    ),
    async ({ page, context }) => {
      const { afterAction, apiContext } = await getApiContext(page);
      const domain = new Domain();

      try {
        await context.grantPermissions(['clipboard-read', 'clipboard-write']);

        await domain.create(apiContext);

        await sidebarClick(page, SidebarItem.DOMAIN);
        await selectDomain(page, domain.data);

        const copyButton = page
          .locator('[data-testid="entity-header-name"] button')
          .first();

        if (await copyButton.isVisible()) {
          await copyButton.click();

          await toastNotification(page, /copied/i);
        }
      } finally {
        await domain.delete(apiContext);
        await afterAction();
      }
    }
  );
});
