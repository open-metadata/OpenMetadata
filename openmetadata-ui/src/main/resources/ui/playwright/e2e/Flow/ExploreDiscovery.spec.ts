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
import { EntityTypeEndpoint } from '../../support/entity/Entity.interface';
import { TableClass } from '../../support/entity/TableClass';
import { createNewPage, redirectToHomePage } from '../../utils/common';
import { waitForAllLoadersToDisappear } from '../../utils/entity';

// use the admin user to login
test.use({ storageState: 'playwright/.auth/admin.json' });

let table1: TableClass;

test.describe('Explore Assets Discovery', () => {
  test.beforeAll(async ({ browser }) => {
    table1 = new TableClass();

    const { apiContext, afterAction } = await createNewPage(browser);
    try {
      await table1.create(apiContext);
    } finally {
      await afterAction();
    }
  });

  test.afterAll(async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);
    try {
      await table1.delete(apiContext);
    } finally {
      await afterAction();
    }
  });

  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
  });

  test('Should not display soft deleted assets in search suggestions', async ({
    page,
  }) => {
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
  });
});
