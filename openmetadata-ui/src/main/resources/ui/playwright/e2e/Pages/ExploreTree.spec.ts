/*
 *  Copyright 2024 Collate.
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
import { get } from 'lodash';
import { PLAYWRIGHT_BASIC_TEST_TAG_OBJ } from '../../constant/config';
import { SidebarItem } from '../../constant/sidebar';
import { ApiEndpointClass } from '../../support/entity/ApiEndpointClass';
import { DashboardClass } from '../../support/entity/DashboardClass';
import { EntityTypeEndpoint } from '../../support/entity/Entity.interface';
import { SearchIndexClass } from '../../support/entity/SearchIndexClass';
import { ApiServiceClass } from '../../support/entity/service/ApiServiceClass';
import { DashboardServiceClass } from '../../support/entity/service/DashboardServiceClass';
import { DatabaseServiceClass } from '../../support/entity/service/DatabaseServiceClass';
import { SearchIndexServiceClass } from '../../support/entity/service/SearchIndexServiceClass';
import { TableClass } from '../../support/entity/TableClass';
import { createNewPage, redirectToHomePage, uuid } from '../../utils/common';
import {
  updateDisplayNameForEntity,
  waitForAllLoadersToDisappear,
} from '../../utils/entity';
import { verifyDatabaseAndSchemaInExploreTree } from '../../utils/explore';
import { clickBreadcrumbAncestor } from '../../utils/headerBreadcrumbUtils';
import { sidebarClick } from '../../utils/sidebar';

// use the admin user to login
test.use({
  storageState: 'playwright/.auth/admin.json',
  contextOptions: {
    permissions: ['clipboard-read', 'clipboard-write'],
  },
});

test.beforeEach(async ({ page }) => {
  await redirectToHomePage(page);
  await sidebarClick(page, SidebarItem.EXPLORE);
});

test.describe('Explore Tree scenarios', PLAYWRIGHT_BASIC_TEST_TAG_OBJ, () => {
  let table1: TableClass;
  let table2: TableClass;

  test.beforeAll(async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);

    // Explore tree's service bucket is capped and sorted alphabetically
    // (ElasticSearchAggregationManager orders by _key ASC), so a name starting
    // with a digit guarantees these services land within that bucket
    // regardless of how many other `pw-*` services have accumulated.
    table1 = new TableClass({
      service: new DatabaseServiceClass(`0-pw-database-service-${uuid()}`),
    });
    table2 = new TableClass({
      service: new DatabaseServiceClass(`0-pw-database-service-${uuid()}`),
    });

    await table1.create(apiContext);
    await table2.create(apiContext);

    await afterAction();
  });

  test.afterAll(async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);

    await table1.delete(apiContext);
    await table2.delete(apiContext);

    await afterAction();
  });

  test('Verify Tags navigation via Governance tree and breadcrumb renders page correctly', async ({
    page,
  }) => {
    await test.step('Expand Governance node in explore tree', async () => {
      await waitForAllLoadersToDisappear(page);

      await expect(
        page.getByTestId('explore-tree-title-Governance')
      ).toBeVisible();

      await page
        .getByTestId('explore-tree')
        .getByRole('row')
        .filter({
          has: page.getByTestId('explore-tree-title-Governance'),
        })
        .getByTestId('tree-expand-btn')
        .click();
    });

    await test.step('Click on Tags under Governance', async () => {
      await expect(page.getByTestId('explore-tree-title-Tags')).toBeVisible();

      const tagsSearchRes = page.waitForResponse(
        '/api/v1/search/query?q=&index=dataAsset*'
      );
      await page.getByTestId('explore-tree-title-Tags').click();
      const tagsSearchResponse = await tagsSearchRes;

      expect(tagsSearchResponse.status()).toBe(200);
    });

    await test.step('Click parent classification breadcrumb from a tag result', async () => {
      await waitForAllLoadersToDisappear(page);
      // The result-card breadcrumb migrated to the core Breadcrumbs component,
      // which renders plain anchors (no breadcrumb-link testid). The parent
      // classification link is the plural /tags/ path (a tag entity is /tag/).
      const classificationBreadcrumb = page
        .getByTestId('search-container')
        .locator('a[href*="/tags/"]')
        .first();

      await expect(classificationBreadcrumb).toBeVisible();
      await expect(classificationBreadcrumb).toBeEnabled();

      const classificationsRes = page.waitForResponse(
        '/api/v1/classifications*'
      );
      const tagsTableRes = page.waitForResponse('/api/v1/tags*');

      await classificationBreadcrumb.click();

      const classificationResponse = await classificationsRes;
      const tagsTableResponse = await tagsTableRes;

      expect(classificationResponse.status()).toBe(200);
      expect(tagsTableResponse.status()).toBe(200);
    });

    await test.step('Verify full Tags page renders with left panel, table and headers', async () => {
      await waitForAllLoadersToDisappear(page);

      await expect(
        page.getByTestId('side-panel-classification')
      ).not.toHaveCount(0);

      await expect(page.getByTestId('tags-container')).toBeVisible();

      await expect(page.getByTestId('table')).toBeVisible();

      // Verify all table column headers are correct
      await expect(page.locator('thead > tr > th')).toHaveText([
        'Enabled',
        'Tag',
        'Display Name',
        'Usage',
        'Description',
        'Actions',
      ]);
    });
  });

  test('Verify Database and Database schema after rename', async ({ page }) => {
    await table1.visitEntityPage(page);
    const schemaName = get(table1.schemaResponseData, 'name', '');
    const dbName = get(table1.databaseResponseData, 'name', '');
    const serviceName = get(table1.serviceResponseData, 'name', '');
    const updatedSchemaName = `Test ${schemaName} updated`;
    const updatedDbName = `Test ${dbName} updated`;

    // Step 1: Visit explore page and check existing values before rename
    await test.step('Visit explore page and verify existing values', async () => {
      await sidebarClick(page, SidebarItem.EXPLORE);

      // Verify original database and schema names using utility function
      await verifyDatabaseAndSchemaInExploreTree(
        page,
        serviceName,
        dbName,
        schemaName
      );
    });

    // Step 2: Perform rename operations
    await test.step('Rename schema and database', async () => {
      // Navigate back to the table page for renaming
      await table1.visitEntityPage(page);

      const schemaRes = page.waitForResponse('/api/v1/databaseSchemas/name/*');
      // The schema crumb may auto-collapse into the breadcrumb overflow menu on
      // narrow viewports, so navigate through the overflow-aware helper.
      await clickBreadcrumbAncestor(page, schemaName);
      // Rename Schema Page
      await schemaRes;
      await waitForAllLoadersToDisappear(page);
      await updateDisplayNameForEntity(
        page,
        updatedSchemaName,
        EntityTypeEndpoint.DatabaseSchema
      );

      const dbRes = page.waitForResponse('/api/v1/databases/name/*');
      await page.getByRole('link', { name: dbName }).click();
      // Rename Database Page
      await dbRes;
      await waitForAllLoadersToDisappear(page);
      await updateDisplayNameForEntity(
        page,
        updatedDbName,
        EntityTypeEndpoint.Database
      );
    });

    // Step 3: Verify the changes are reflected in explore page
    await test.step('Verify renamed values in explore page', async () => {
      await sidebarClick(page, SidebarItem.EXPLORE);
      await waitForAllLoadersToDisappear(page);

      // Verify updated database and schema names using utility function
      await verifyDatabaseAndSchemaInExploreTree(
        page,
        serviceName,
        updatedDbName,
        updatedSchemaName
      );
    });
  });
});

test.describe('Explore page', () => {
  let table: TableClass;
  let dashboard: DashboardClass;
  let apiEndpoint: ApiEndpointClass;
  let searchIndex: SearchIndexClass;

  test.beforeAll(async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);

    // Explore tree's service bucket is capped and sorted alphabetically
    // (ElasticSearchAggregationManager orders by _key ASC), so a name starting
    // with a digit guarantees these services land within that bucket
    // regardless of how many other `pw-*` services have accumulated.
    table = new TableClass({
      service: new DatabaseServiceClass(`0-pw-database-service-${uuid()}`),
    });
    dashboard = new DashboardClass({
      service: new DashboardServiceClass(`0-pw-dashboard-service-${uuid()}`),
    });
    apiEndpoint = new ApiEndpointClass({
      service: new ApiServiceClass(`0-pw-api-endpoint-service-${uuid()}`),
    });
    searchIndex = new SearchIndexClass({
      service: new SearchIndexServiceClass(
        `0-pw-search-index-service-${uuid()}`
      ),
    });

    await table.create(apiContext);
    await dashboard.create(apiContext);
    await apiEndpoint.create(apiContext);
    await searchIndex.create(apiContext);

    await afterAction();
  });

  test.afterAll(async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);
    await table.delete(apiContext);
    await dashboard.delete(apiContext);
    await apiEndpoint.delete(apiContext);
    await searchIndex.delete(apiContext);

    await afterAction();
  });
});
