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
import { okJson } from '../../utils/apiResponse';
import {
  createNewPage,
  getApiContext,
  redirectToHomePage,
} from '../../utils/common';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import { waitForSearchIndexed } from '../../utils/polling';
import { waitForResponseWithStatus } from '../../utils/waitHelpers';

// use the admin user to login
test.use({ storageState: 'playwright/.auth/admin.json' });

let table1: TableClass;

test.describe('Explore Assets Discovery', () => {
  test.beforeAll(async ({ browser }) => {
    table1 = new TableClass();

    const { apiContext, afterAction } = await createNewPage(browser);
    try {
      await table1.create(apiContext);
      await waitForSearchIndexed(
        apiContext,
        table1.entityResponseData.fullyQualifiedName,
        'table_search_index'
      );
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
    const tableFqn = table1.entityResponseData.fullyQualifiedName;
    // Each suggestion row is test-id'd `<service>-<name>`. Matching the FQN text
    // would also hit the table's column suggestions, whose FQNs start with it.
    const tableSuggestion = page
      .getByTestId('global-search-popover')
      .getByTestId(
        `${tableFqn.split('.')[0]}-${table1.entityResponseData.name}`
      )
      .getByTestId('data-name');

    const searchSuggestions = async () => {
      await redirectToHomePage(page);
      const suggestionsRes = page.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/search/query') &&
          response.url().includes('exclude_source_fields=dataModel')
      );
      await page.getByTestId('searchBox').click();
      await page.getByTestId('searchBox').fill(table1.entityResponseData.name);
      await suggestionsRes;
      await expect(page.getByTestId('global-search-popover')).toBeVisible();
    };

    await searchSuggestions();
    await expect(tableSuggestion).toBeVisible();

    await table1.visitEntityPage(page);
    await page.getByTestId('manage-button').click();
    await page.getByTestId('delete-button').click();
    await page.getByTestId('delete-modal').waitFor();

    const softDelete = waitForResponseWithStatus(
      page,
      (response) =>
        response.request().method() === 'DELETE' &&
        response.url().includes(`/api/v1/${EntityTypeEndpoint.Table}/`),
      // the table page soft-deletes through /tables/async, which accepts with 202
      202
    );
    await page.getByTestId('confirm-button').click();
    await softDelete;

    await page.reload({ waitUntil: 'domcontentloaded' });
    await waitForAllLoadersToDisappear(page);

    await expect(page.getByTestId('deleted-badge')).toBeVisible();

    // The suggestions read the search index, which applies the soft delete
    // asynchronously; wait until the index drops the live document.
    const { apiContext, afterAction } = await getApiContext(page);
    try {
      await expect
        .poll(
          async () => {
            const res = await apiContext.get(
              `/api/v1/search/query?q=${encodeURIComponent(
                `fullyQualifiedName:${JSON.stringify(tableFqn)}`
              )}&index=table_search_index&deleted=false&from=0&size=10`
            );
            const json = await okJson<{
              hits: {
                hits: Array<{ _source?: { fullyQualifiedName?: string } }>;
              };
            }>(res, `Search for ${tableFqn}`);

            return json.hits.hits.some(
              (hit) => hit._source?.fullyQualifiedName === tableFqn
            );
          },
          { timeout: 60_000 }
        )
        .toBe(false);
    } finally {
      await afterAction();
    }

    await searchSuggestions();
    await expect(tableSuggestion).toHaveCount(0);
  });
});
