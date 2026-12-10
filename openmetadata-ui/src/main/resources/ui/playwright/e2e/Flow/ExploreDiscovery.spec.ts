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
import test, { expect } from '@playwright/test';
import { migratedTo } from '../../constant/migration';
import { SidebarItem } from '../../constant/sidebar';
import { Domain } from '../../support/domain/Domain';
import { EntityTypeEndpoint } from '../../support/entity/Entity.interface';
import { TableClass } from '../../support/entity/TableClass';
import { UserClass } from '../../support/user/UserClass';
import { createNewPage, redirectToHomePage } from '../../utils/common';
import {
  getEncodedFqn,
  waitForAllLoadersToDisappear,
} from '../../utils/entity';
import { clickUpdateButtonIfVisible } from '../../utils/explore';
import { getJsonTreeObject } from '../../utils/exploreDiscovery';
import { waitForAggregation } from '../../utils/searchAggregation';
import { sidebarClick } from '../../utils/sidebar';

const EXPLORE_DELETED =
  'src/test/browser/explore/ExploreDeleted.browser.test.tsx';
// No deleted clause: the Deleted switch decides through the `deleted` param.
const DELETED_PARAM = migratedTo.split(
  EXPLORE_DELETED,
  'SearchResourceIT#testSearchExcludeDeletedEntities'
);
// A deleted clause in the filter: the page drops the param, and the server
// ANDs whatever param it gets with the clause.
const DELETED_CLAUSE = migratedTo.split(
  EXPLORE_DELETED,
  'SearchResourceIT#deletedClauseInQueryFilterIsAndedWithDeletedParam'
);
const DELETED_AGGREGATE = migratedTo.split(
  EXPLORE_DELETED,
  'SearchResourceIT#aggregateHonorsDeletedFlag'
);

// use the admin user to login
test.use({ storageState: 'playwright/.auth/admin.json' });

let table: TableClass;
let table1: TableClass;
let user: UserClass;
let domain: Domain;

test.describe('Explore Assets Discovery', () => {
  test.beforeAll(async ({ browser }) => {
    table = new TableClass();
    table1 = new TableClass();
    user = new UserClass();
    domain = new Domain();

    const { apiContext, afterAction } = await createNewPage(browser);

    await user.create(apiContext);
    await domain.create(apiContext);
    await table.create(apiContext);
    await table1.create(apiContext);
    await table.patch({
      apiContext,
      patchData: [
        {
          op: 'add',
          value: {
            type: 'user',
            id: user.responseData.id,
          },
          path: '/owners/0',
        },
        {
          op: 'add',
          path: '/domains',
          value: [
            {
              id: domain.responseData.id,
              type: 'domain',
              name: domain.responseData.name,
              displayName: domain.responseData.displayName,
            },
          ],
        },
      ],
    });
    await table.delete(apiContext, false);

    await afterAction();
  });

  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
  });

  test(
    'Should not display deleted assets when showDeleted is not checked and deleted is not present in queryFilter',
    DELETED_PARAM,
    async ({ page }) => {
      const queryFilter = getJsonTreeObject(
        table.entityResponseData.name,
        table.schemaResponseData.name,
        false
      );
      await page.goto(
        `/explore?currentPage=1&pageSize=15&queryFilter=${JSON.stringify(
          queryFilter
        )}`,
        { waitUntil: 'domcontentloaded' }
      );

      await waitForAllLoadersToDisappear(page);

      await expect(
        page.locator(
          `[data-testid="table-data-card_${table.entityResponseData.fullyQualifiedName}"]`
        )
      ).not.toBeAttached();
    }
  );

  test(
    'Should display deleted assets when showDeleted is not checked but deleted is true in queryFilter',
    DELETED_CLAUSE,
    async ({ page }) => {
      const queryFilter = getJsonTreeObject(
        table.entityResponseData.name,
        table.schemaResponseData.name,
        true,
        true
      );
      await page.goto(
        `/explore?currentPage=1&pageSize=15&queryFilter=${JSON.stringify(
          queryFilter
        )}`,
        { waitUntil: 'domcontentloaded' }
      );

      await waitForAllLoadersToDisappear(page);

      await expect(
        page.locator(
          `[data-testid="table-data-card_${table.entityResponseData.fullyQualifiedName}"]`
        )
      ).toBeAttached();
    }
  );

  test(
    'Should not display deleted assets when showDeleted is not checked but deleted is false in queryFilter',
    DELETED_CLAUSE,
    async ({ page }) => {
      const queryFilter = getJsonTreeObject(
        table.entityResponseData.name,
        table.schemaResponseData.name,
        true,
        false
      );
      await page.goto(
        `/explore?currentPage=1&pageSize=15&queryFilter=${JSON.stringify(
          queryFilter
        )}`,
        { waitUntil: 'domcontentloaded' }
      );

      await waitForAllLoadersToDisappear(page);

      await expect(
        page.locator(
          `[data-testid="table-data-card_${table.entityResponseData.fullyQualifiedName}"]`
        )
      ).not.toBeAttached();
    }
  );

  test(
    'Should display deleted assets when showDeleted is checked and deleted is not present in queryFilter',
    DELETED_PARAM,
    async ({ page }) => {
      const queryFilter = getJsonTreeObject(
        table.entityResponseData.name,
        table.schemaResponseData.name,
        false
      );
      await page.goto(
        `/explore?currentPage=1&pageSize=15&showDeleted=true&queryFilter=${JSON.stringify(
          queryFilter
        )}`,
        { waitUntil: 'domcontentloaded' }
      );

      await waitForAllLoadersToDisappear(page);

      await expect(
        page.locator(
          `[data-testid="table-data-card_${table.entityResponseData.fullyQualifiedName}"]`
        )
      ).toBeAttached();
    }
  );

  test(
    'Should display deleted assets when showDeleted is checked and deleted is true in queryFilter',
    DELETED_CLAUSE,
    async ({ page }) => {
      const queryFilter = getJsonTreeObject(
        table.entityResponseData.name,
        table.schemaResponseData.name,
        true,
        true
      );
      await page.goto(
        `/explore?currentPage=1&pageSize=15&showDeleted=true&queryFilter=${JSON.stringify(
          queryFilter
        )}`,
        { waitUntil: 'domcontentloaded' }
      );

      await waitForAllLoadersToDisappear(page);

      await expect(
        page.locator(
          `[data-testid="table-data-card_${table.entityResponseData.fullyQualifiedName}"]`
        )
      ).toBeAttached();
    }
  );

  test(
    'Should not display deleted assets when showDeleted is checked but deleted is false in queryFilter',
    DELETED_CLAUSE,
    async ({ page }) => {
      const queryFilter = getJsonTreeObject(
        table.entityResponseData.name,
        table.schemaResponseData.name,
        true,
        false
      );
      await page.goto(
        `/explore?currentPage=1&pageSize=15&showDeleted=true&queryFilter=${JSON.stringify(
          queryFilter
        )}`,
        { waitUntil: 'domcontentloaded' }
      );

      await waitForAllLoadersToDisappear(page);

      await expect(
        page.locator(
          `[data-testid="table-data-card_${table.entityResponseData.fullyQualifiedName}"]`
        )
      ).not.toBeAttached();
    }
  );

  test(
    'Should not display soft deleted assets in search suggestions',
    migratedTo.split(
      'src/test/browser/navbar/GlobalSearchSuggestions.browser.test.tsx',
      'SearchResourceIT#testSearchExcludeDeletedEntities'
    ),
    async ({ page }) => {
      await table1.visitEntityPage(page);

      await page.getByTestId('manage-button').click();
      await page.getByTestId('delete-button').click();

      await page.getByTestId('delete-modal').waitFor();

      // Wait for the soft delete to land before reloading. Reloading straight
      // after the click races the request: if the server has not applied the
      // delete yet, the reloaded page renders the table as live, no deleted-badge
      // is ever mounted, and the assertion below burns its full timeout. Passes
      // locally where the delete returns in milliseconds; loses the race under
      // merge-queue load.
      const softDelete = page.waitForResponse(
        (response) =>
          response.request().method() === 'DELETE' &&
          response.url().includes(`/api/v1/${EntityTypeEndpoint.Table}/`)
      );

      await page.getByTestId('confirm-button').click();
      await softDelete;

      await page.reload({ waitUntil: 'domcontentloaded' });

      await waitForAllLoadersToDisappear(page);

      await expect(page.getByTestId('deleted-badge')).toBeVisible();

      await redirectToHomePage(page);

      const suggestionsRes = page.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/search/query') &&
          response.url().includes('exclude_source_fields=dataModel')
      );

      await page.getByTestId('searchBox').click();
      await page.getByTestId('searchBox').fill(table1.entityResponseData.name);
      await suggestionsRes;

      // The navbar search is the only search box on the home page now; its
      // popover is there even with no suggestions, which is the case here.
      const suggestionsPopover = page.getByTestId('global-search-popover');

      await expect(suggestionsPopover).toBeVisible();
      // Each suggestion is a `data-name` link labelled with the entity's FQN;
      // the popover's "Press Enter to find …" hint also echoes the typed name,
      // so assert on the suggestion links, not the popover text.
      await expect(
        suggestionsPopover
          .getByTestId('data-name')
          .filter({ hasText: table1.entityResponseData.fullyQualifiedName })
      ).toHaveCount(0);
    }
  );

  test(
    'Should not display domain and owner of deleted asset in suggestions when showDeleted is off',
    DELETED_AGGREGATE,
    async ({ page }) => {
      await sidebarClick(page, SidebarItem.EXPLORE);
      await waitForAllLoadersToDisappear(page);

      // The user should not be visible in the owners filter when the deleted switch is off
      await page.click('[data-testid="search-dropdown-Owners"]');
      const searchResOwner = waitForAggregation(page, {
        deleted: false,
        field: 'ownerDisplayName',
        value: user.responseData.displayName,
      });

      await page.fill(
        '[data-testid="search-input"]',
        user.responseData.displayName
      );
      await searchResOwner;

      await waitForAllLoadersToDisappear(page);

      await expect(
        page
          .getByTestId('drop-down-menu')
          .getByTestId(user.responseData.displayName)
      ).not.toBeAttached();

      await page.keyboard.press('Escape');

      // The domain should not be visible in the domains filter when the deleted switch is off
      await page.click('[data-testid="search-dropdown-Domains"]');

      const searchResDomain = waitForAggregation(page, {
        deleted: false,
        field: 'domains.displayName.keyword',
        value: domain.responseData.displayName,
      });

      await page.fill(
        '[data-testid="search-input"]',
        domain.responseData.displayName
      );
      await searchResDomain;

      await waitForAllLoadersToDisappear(page);

      await expect(
        page
          .getByTestId('drop-down-menu')
          .getByTestId(domain.responseData.displayName)
      ).not.toBeAttached();

      await page.keyboard.press('Escape');
    }
  );

  test(
    'Should display domain and owner of deleted asset in suggestions when showDeleted is on',
    DELETED_AGGREGATE,
    async ({ page }) => {
      await sidebarClick(page, SidebarItem.EXPLORE);
      await waitForAllLoadersToDisappear(page);

      // Click on the show deleted toggle button
      await page.getByRole('button', { name: 'Tools' }).click();
      await page.getByRole('menuitemradio', { name: 'Deleted' }).click();

      await waitForAllLoadersToDisappear(page);

      // The user should be visible in the owners filter when the deleted switch is on
      const ownerSearchText = user.responseData.displayName.toLowerCase();
      await page.click('[data-testid="search-dropdown-Owners"]');

      const searchResOwner = waitForAggregation(page, {
        deleted: true,
        field: 'ownerDisplayName',
        value: ownerSearchText,
      });

      await page.fill('[data-testid="search-input"]', ownerSearchText);
      await searchResOwner;

      await waitForAllLoadersToDisappear(page);

      await expect(
        page.getByTestId('drop-down-menu').getByTestId(ownerSearchText)
      ).toBeAttached();

      // Arm before the option click: immediate-apply fires the query on the click
      const fetchWithOwner = page.waitForResponse(
        `/api/v1/search/query?*deleted=true*ownerDisplayName*${ownerSearchText}*`
      );
      await page
        .getByTestId('drop-down-menu')
        .getByTestId(ownerSearchText)
        .click();
      await clickUpdateButtonIfVisible(page);
      await fetchWithOwner;

      await waitForAllLoadersToDisappear(page);

      // Close the Owners dropdown before opening the next — immediate-apply keeps
      // it open after selection, and a stale open menu has its own search-input
      await page.keyboard.press('Escape');
      await page
        .getByTestId('drop-down-menu')
        .getByTestId(ownerSearchText)
        .waitFor({ state: 'detached' });

      // The domain should be visible in the domains filter when the deleted switch is on
      const domainSearchText = domain.responseData.displayName.toLowerCase();
      await page.click('[data-testid="search-dropdown-Domains"]');

      const searchResDomain = waitForAggregation(page, {
        deleted: true,
        field: 'domains.displayName.keyword',
        value: domainSearchText,
      });

      await page.fill('[data-testid="search-input"]', domainSearchText);
      await searchResDomain;

      await waitForAllLoadersToDisappear(page);

      await expect(
        page.getByTestId('drop-down-menu').getByTestId(domainSearchText)
      ).toBeAttached();

      // Arm before the option click: immediate-apply fires the query on the click
      const fetchWithDomain = page.waitForResponse(
        `/api/v1/search/query?*deleted=true*domains.displayName.keyword*${getEncodedFqn(
          domainSearchText,
          true
        )}*`
      );
      await page
        .getByTestId('drop-down-menu')
        .getByTestId(domainSearchText)
        .click();
      await clickUpdateButtonIfVisible(page);
      await fetchWithDomain;

      await waitForAllLoadersToDisappear(page);

      // Close the Domains dropdown before opening the Data Assets one
      await page.keyboard.press('Escape');

      await page
        .getByTestId('drop-down-menu')
        .getByTestId(domainSearchText)
        .waitFor({ state: 'detached' });

      // Only the table option should be visible for the data assets filter when the deleted switch is on
      // with the owner and domain filter applied
      await page.click('[data-testid="search-dropdown-Data Assets"]');
      await waitForAllLoadersToDisappear(page.getByTestId('drop-down-menu'));

      await expect(
        page.getByTestId('drop-down-menu').getByTestId('table')
      ).toBeAttached();
    }
  );
});
