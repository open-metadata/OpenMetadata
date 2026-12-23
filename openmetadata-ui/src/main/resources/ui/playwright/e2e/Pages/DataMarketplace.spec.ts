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
import { expect } from '@playwright/test';
import { PLAYWRIGHT_BASIC_TEST_TAG_OBJ } from '../../constant/config';
import { migratedTo } from '../../constant/migration';
import { DataProduct } from '../../support/domain/DataProduct';
import { Domain } from '../../support/domain/Domain';
import { performAdminLogin } from '../../utils/admin';
import { uuid } from '../../utils/common';
import {
  closeSearchPopover,
  navigateToMarketplace,
  searchMarketplace,
} from '../../utils/dataMarketplace';
import {
  clickDrawerSave,
  fillCommonFormItems,
  fillDomainForm,
} from '../../utils/domain';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import { test } from '../fixtures/pages';

const BROWSER_TEST = migratedTo.browser(
  'src/pages/DataMarketplacePage/DataMarketplacePage.browser.test.tsx'
);

const domain1 = new Domain();
const domain2 = new Domain();
const domain3 = new Domain();
const domain4 = new Domain();

const dp1 = new DataProduct([domain1]);
const dp2 = new DataProduct([domain1]);
const dp3 = new DataProduct([domain1]);
const dp4 = new DataProduct([domain1]);

const uiCreatedDpName = `PW-mp-dp-${uuid()}`;
const uiCreatedDomainName = `PW-mp-domain-${uuid()}`;

test.describe(
  'Data Marketplace - Core',
  { tag: ['@Pages', '@Discovery', PLAYWRIGHT_BASIC_TEST_TAG_OBJ.tag] },
  () => {
    test.beforeAll('Setup entities', async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);

      await domain1.create(apiContext);
      await domain2.create(apiContext);
      await domain3.create(apiContext);
      await domain4.create(apiContext);

      await dp1.create(apiContext);
      await dp2.create(apiContext);
      await dp3.create(apiContext);
      await dp4.create(apiContext);

      await afterAction();
    });

    test.afterAll('Cleanup entities', async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);

      // Clean up UI-created entities (may not exist if creation tests didn't run)
      await apiContext
        .delete(
          `/api/v1/dataProducts/name/${encodeURIComponent(
            uiCreatedDpName
          )}?hardDelete=true`
        )
        .catch(() => {});
      await apiContext
        .delete(
          `/api/v1/domains/name/${encodeURIComponent(
            uiCreatedDomainName
          )}?hardDelete=true`
        )
        .catch(() => {});

      await dp4.delete(apiContext);
      await dp3.delete(apiContext);
      await dp2.delete(apiContext);
      await dp1.delete(apiContext);

      await domain4.delete(apiContext);
      await domain3.delete(apiContext);
      await domain2.delete(apiContext);
      await domain1.delete(apiContext);

      await afterAction();
    });

    test(
      'Page renders with greeting, search, and default widgets',
      BROWSER_TEST,
      async ({ page }) => {
        test.slow();

        await test.step('Navigate to marketplace via sidebar', async () => {
          await navigateToMarketplace(page);
          await expect(page).toHaveURL(/.*data-marketplace/);
        });

        await test.step('Verify greeting banner', async () => {
          await expect(page.getByTestId('marketplace-greeting')).toBeVisible();
          await expect(page.getByTestId('greeting-text')).toBeVisible();
        });

        await test.step('Verify search bar is present', async () => {
          const searchInput = page.getByTestId('marketplace-search-input');
          await expect(searchInput).toBeVisible();
          await expect(searchInput).toBeEnabled();
        });

        await test.step('Verify data products widget', async () => {
          await expect(page.getByTestId('marketplace-dp-widget')).toBeVisible();
          await expect(
            page.getByTestId('view-all-data-products')
          ).toBeVisible();
        });

        await test.step('Verify domains widget', async () => {
          await expect(
            page.getByTestId('marketplace-domains-widget')
          ).toBeVisible();
          await expect(page.getByTestId('view-all-domains')).toBeVisible();
        });

        await test.step('Verify admin action buttons', async () => {
          await expect(page.getByTestId('add-data-product-btn')).toBeVisible();
          await expect(page.getByTestId('add-domain-btn')).toBeVisible();
        });
      }
    );

    test('Admin can create a data product via marketplace drawer', async ({
      page,
    }) => {
      test.slow();
      let createdId = '';

      await test.step('Navigate to marketplace', async () => {
        await navigateToMarketplace(page);
      });

      await test.step('Open add data product drawer', async () => {
        await page.getByTestId('add-data-product-btn').click();
        await expect(page.getByTestId('add-domain-form')).toBeVisible();
      });

      await test.step('Fill data product form and select domain', async () => {
        await fillCommonFormItems(page, {
          name: uiCreatedDpName,
          displayName: uiCreatedDpName,
          description: 'Playwright marketplace data product',
          domains: [],
        } as DataProduct['data']);

        const domainContainer = page.getByTestId('domain-select');
        await domainContainer.scrollIntoViewIfNeeded();
        const domainInput = domainContainer.getByRole('combobox');
        await domainInput.click();

        const searchDomain = page.waitForResponse((response) =>
          response.url().includes('/api/v1/search/query?q=')
        );
        await domainInput.fill(domain1.responseData.displayName);
        await searchDomain;

        const domainOption = page.getByText(domain1.responseData.displayName);
        await expect(domainOption).toBeVisible();
        await domainOption.click();
      });

      await test.step('Submit form and verify creation', async () => {
        const createResponse = page.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/dataProducts') &&
            response.request().method() === 'POST'
        );
        const saveBtn = page.getByTestId('save-btn');
        await expect(saveBtn).toBeVisible();
        await saveBtn.focus();
        await page.keyboard.press('Enter');
        const response = await createResponse;
        expect(response.status()).toBe(201);
        createdId = (await response.json()).id;
      });

      await test.step('Verify drawer closes and the new data product is found', async () => {
        await expect(page.getByTestId('add-domain-form')).not.toBeVisible();
        await waitForAllLoadersToDisappear(page);
        // The widget only lists the 3 most recently updated products, which other workers
        // keep changing, so look the new one up through the marketplace search instead.
        await expect(async () => {
          await searchMarketplace(page, uiCreatedDpName);
          await expect(
            page.getByTestId(`search-result-dp-${createdId}`)
          ).toBeVisible({ timeout: 5_000 });
        }).toPass({ timeout: 60_000 });
      });
    });

    test('Admin can create a domain via marketplace drawer', async ({
      page,
    }) => {
      test.slow();
      let createdId = '';

      await test.step('Navigate to marketplace', async () => {
        await navigateToMarketplace(page);
      });

      await test.step('Open add domain drawer', async () => {
        await page.getByTestId('add-domain-btn').click();
        await expect(page.getByTestId('add-domain-form')).toBeVisible();
      });

      await test.step('Fill domain form and select type', async () => {
        await fillDomainForm(page, {
          name: uiCreatedDomainName,
          displayName: uiCreatedDomainName,
          description: 'Playwright marketplace domain',
          domainType: 'Aggregate',
        });
      });

      await test.step('Submit form and verify creation', async () => {
        const createResponse = page.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/domains') &&
            response.request().method() === 'POST'
        );
        await clickDrawerSave(page);
        const response = await createResponse;
        expect(response.status()).toBe(201);
        createdId = (await response.json()).id;
      });

      await test.step('Verify drawer closes and the new domain is found', async () => {
        await expect(page.getByTestId('add-domain-form')).not.toBeVisible();
        await waitForAllLoadersToDisappear(page);
        await expect(async () => {
          await searchMarketplace(page, uiCreatedDomainName);
          await expect(
            page.getByTestId(`search-result-domain-${createdId}`)
          ).toBeVisible({ timeout: 5_000 });
        }).toPass({ timeout: 60_000 });
      });
    });

    test(
      'Search with no results shows empty state',
      BROWSER_TEST,
      async ({ page }) => {
        test.slow();

        await test.step('Navigate to marketplace', async () => {
          await navigateToMarketplace(page);
        });

        await test.step('Search for non-existent term', async () => {
          await searchMarketplace(page, 'xyznonexistent99999');
        });

        await test.step('Verify empty state message', async () => {
          await expect(
            page.locator('.marketplace-search-results')
          ).toBeVisible();
          await expect(
            page.locator('.marketplace-search-results')
          ).toContainText('No data found');
        });
      }
    );

    test(
      'Search popover dismisses when input is cleared',
      BROWSER_TEST,
      async ({ page }) => {
        test.slow();

        await test.step('Navigate to marketplace', async () => {
          await navigateToMarketplace(page);
        });

        await test.step('Search for an existing entity', async () => {
          await searchMarketplace(page, dp4.data.displayName);
          await expect(
            page.getByTestId(`search-result-dp-${dp4.responseData.id}`)
          ).toBeVisible();
        });

        await test.step('Clear input and verify popover closes', async () => {
          await closeSearchPopover(page);
        });
      }
    );
  }
);
