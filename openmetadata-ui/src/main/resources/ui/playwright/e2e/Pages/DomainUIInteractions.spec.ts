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
import { performAdminLogin } from '../../utils/admin';
import { getApiContext, NAME_VALIDATION_ERROR } from '../../utils/common';
import { clearDomainFromNavbar, switchNavbarDomain } from '../../utils/domain';
import { loginAsIsolatedAdmin } from '../../utils/isolatedDomainUser';
import { sidebarClick } from '../../utils/sidebar';
import { waitForAriaOverlayToSettle } from '../../utils/waitHelpers';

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
