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
import { Domain } from '../../support/domain/Domain';
import { expect, test as base } from '../../support/fixtures/base';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import { getApiContext, NAME_VALIDATION_ERROR } from '../../utils/common';
import {
  clearDomainFromNavbar,
  selectDomain,
  switchNavbarDomain,
} from '../../utils/domain';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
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
  test('Add owner to domain via UI', async ({ page }) => {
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
  });

  test('Remove owner from domain via UI', async ({ page }) => {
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
  });
});

test.describe('Domain Expert Management', () => {
  test('Add expert to domain via UI', async ({ page }) => {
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
  });
});

test.describe('Domain Style Editing', () => {
  test('Edit domain style - change icon URL', async ({ page }) => {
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

      const patchRes = page.waitForResponse(
        (response) =>
          response
            .url()
            .includes(`/api/v1/domains/${domain.responseData.id}`) &&
          response.request().method() === 'PATCH'
      );
      await page.getByRole('button', { name: 'Save' }).click();
      const patched = await patchRes;

      expect(patched.status()).toBe(200);
      expect((await patched.json()).style?.iconURL).toBe(
        'https://example.com/icon.png'
      );
      await expect(page.getByRole('dialog')).not.toBeVisible();

      const saved = await apiContext.get(
        `/api/v1/domains/${domain.responseData.id}`
      );
      expect((await saved.json()).style?.iconURL).toBe(
        'https://example.com/icon.png'
      );
    } finally {
      await domain.delete(apiContext);
      await afterAction();
    }
  });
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

test.describe('Domain Global Dropdown', () => {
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
