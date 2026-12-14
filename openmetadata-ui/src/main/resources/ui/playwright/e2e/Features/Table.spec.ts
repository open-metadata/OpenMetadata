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
import { expect, Response } from '@playwright/test';
import { ACTION_TIMEOUT, LONG_ACTION_TIMEOUT } from '../../constant/common';
import { migratedTo } from '../../constant/migration';
import { SidebarItem } from '../../constant/sidebar';
import { TableClass } from '../../support/entity/TableClass';
import { TaskClass } from '../../support/entity/TaskClass';
import { Glossary } from '../../support/glossary/Glossary';
import { GlossaryTerm } from '../../support/glossary/GlossaryTerm';
import { ClassificationClass } from '../../support/tag/ClassificationClass';
import { TagClass } from '../../support/tag/TagClass';
import { performAdminLogin } from '../../utils/admin';
import { okJson } from '../../utils/apiResponse';
import {
  clickIgnoringToasts,
  redirectToHomePage,
  uuid,
} from '../../utils/common';
import {
  assignTagToChildren,
  copyAndGetClipboardText,
  escapeESReservedCharacters,
  getFirstRowColumnLink,
  openClassificationTagPicker,
  removeTagsFromChildren,
  waitForAllLoadersToDisappear,
} from '../../utils/entity';
import {
  applyGlossaryPicker,
  openGlossaryPicker,
  toggleGlossaryTermInPicker,
} from '../../utils/glossaryPicker';
import { sidebarClick } from '../../utils/sidebar';
import { waitForResponseWithStatus } from '../../utils/waitHelpers';
import { test } from '../fixtures/pages';

const TEST_CASES_LIST_TEST =
  'src/test/browser/data-quality/test-cases/TestCasesList.browser.test.tsx';
const SCHEMA_TABLES_TEST =
  'src/pages/DatabaseSchemaPage/SchemaTablesTab.browser.test.tsx';
const SCHEMA_TABLE_TEST =
  'src/components/Database/SchemaTable/SchemaTable.browser.test.tsx';
const TABLE_PAGE_TEST =
  'src/pages/TableDetailsPageV1/TableDetailsPage.browser.test.tsx';

const table1 = new TableClass();

test.describe('Table pagination sorting search scenarios ', () => {
  test.beforeAll('Setup pre-requests', async ({ browser }) => {
    test.setTimeout(test.info().timeout * 3);

    const { afterAction, apiContext } = await performAdminLogin(browser);
    await table1.create(apiContext);

    for (let i = 0; i < 30; i++) {
      await table1.createTestCase(apiContext);
    }

    await afterAction();
  });

  test.beforeEach('Visit home page', async ({ dataConsumerPage: page }) => {
    await redirectToHomePage(page);
  });

  test(
    'Table pagination with sorting should works',
    migratedTo.browser(TEST_CASES_LIST_TEST),
    async ({ dataConsumerPage: page }) => {
      await sidebarClick(page, SidebarItem.DATA_QUALITY);

      await page.click('[data-testid="test-cases"]');
      await waitForAllLoadersToDisappear(page);

      // Capture the paginated list responses so we wait for the *new* data
      // before counting rows. Without this, the loader can finish for the
      // current page while the page-2 fetch is still in flight, and the
      // row count assertion runs against an empty table mid-transition.
      const sortedResponse = page.waitForResponse(
        '/api/v1/dataQuality/testCases/search/list?*'
      );
      await page.getByText('Name', { exact: true }).click();
      await sortedResponse;

      const nextPageResponse = page.waitForResponse(
        '/api/v1/dataQuality/testCases/search/list?*'
      );
      await page.getByTestId('next').click();
      await nextPageResponse;

      await waitForAllLoadersToDisappear(page);

      // Use toHaveCount instead of .count() === 15 so Playwright auto-retries
      // the assertion until the table re-renders with the page-2 rows.
      await expect(
        page.locator('[data-testid="test-case-table"] tbody tr[data-key]')
      ).toHaveCount(15);
    }
  );

  test(
    'Table search with sorting should work',
    migratedTo.browser(TEST_CASES_LIST_TEST),
    async ({ dataConsumerPage: page }) => {
      const listTestCasesResponse = page.waitForResponse(
        '/api/v1/dataQuality/testCases/search/list?*'
      );
      await sidebarClick(page, SidebarItem.DATA_QUALITY);

      await page.click('[data-testid="test-cases"]');

      await listTestCasesResponse;
      await waitForAllLoadersToDisappear(
        page.getByTestId('test-case-container')
      );

      await page.getByText('Name', { exact: true }).click();
      await page.locator('[data-testid="searchbar-component"] input').click();

      const searchTerm = 'temp-test-case';
      const testSearchResponse = page.waitForResponse((response) => {
        const responseUrl = new URL(response.url());

        return (
          responseUrl.pathname.includes(
            '/api/v1/dataQuality/testCases/search/list'
          ) && (responseUrl.searchParams.get('q') ?? '') === searchTerm
        );
      });

      await page
        .locator('[data-testid="searchbar-component"] input')
        .fill(searchTerm);

      await testSearchResponse;
      await waitForAllLoadersToDisappear(
        page.getByTestId('test-case-container')
      );

      await expect(page.getByTestId('empty-placeholder')).toBeVisible();
    }
  );

  test(
    'Table filter with sorting should work',
    migratedTo.browser(TEST_CASES_LIST_TEST),
    async ({ dataConsumerPage: page }) => {
      const listTestCasesResponse = page.waitForResponse(
        '/api/v1/dataQuality/testCases/search/list?*'
      );
      await sidebarClick(page, SidebarItem.DATA_QUALITY);

      await page.click('[data-testid="test-cases"]');

      await listTestCasesResponse;
      await waitForAllLoadersToDisappear(
        page.getByTestId('test-case-container')
      );

      await page.getByText('Name', { exact: true }).click();

      await page.getByTestId('status-select-filter').click();

      const filteredResults = page.waitForResponse(
        '/api/v1/dataQuality/testCases/search/list?*testCaseStatus=Queued*'
      );

      await page
        .getByRole('listbox')
        .getByRole('option', { name: 'Queued', exact: true })
        .click();

      await filteredResults;
      await waitForAllLoadersToDisappear(
        page.getByTestId('test-case-container')
      );

      // Migration static data seeds test cases across every status (including
      // Queued), so the status filter alone no longer yields an empty list.
      // Combine it with a search term that matches nothing to deterministically
      // land on the empty-state placeholder.
      const noMatchSearch = `no-match-${uuid()}`;
      const emptySearchResponse = page.waitForResponse((response) => {
        const responseUrl = new URL(response.url());

        return (
          responseUrl.pathname.includes(
            '/api/v1/dataQuality/testCases/search/list'
          ) && (responseUrl.searchParams.get('q') ?? '').includes(noMatchSearch)
        );
      });
      await page.locator('[data-testid="searchbar-component"] input').click();
      await page
        .locator('[data-testid="searchbar-component"] input')
        .fill(noMatchSearch);
      await emptySearchResponse;
      await waitForAllLoadersToDisappear(
        page.getByTestId('test-case-container')
      );

      await expect(page.getByTestId('empty-placeholder')).toBeVisible();
    }
  );

  test(
    'Table page should show schema tab with count',
    migratedTo.browser(TABLE_PAGE_TEST),
    async ({ dataConsumerPage: page }) => {
      await table1.visitEntityPage(page);

      const count = table1.entity.columns.length;

      await expect(page.getByRole('tab', { name: 'Columns' })).toContainText(
        `${count}`
      );
    }
  );

  test(
    'should persist current page',
    migratedTo.browser(SCHEMA_TABLES_TEST),
    async ({ dataConsumerPage: page }) => {
      await page.goto('/databaseSchema/sample_data.ecommerce_db.shopify', {
        waitUntil: 'domcontentloaded',
      });
      await waitForAllLoadersToDisappear(page);

      await expect(page.getByTestId('databaseSchema-tables')).toBeVisible();

      await page.getByTestId('next').click();

      await waitForAllLoadersToDisappear(page);

      const initialPageIndicator = await page
        .locator('[data-testid="page-indicator"]')
        .textContent();

      // First navigation - click on first table link
      const firstLinkInColumn = getFirstRowColumnLink(page);
      await firstLinkInColumn.click();

      await page.waitForURL('**/table/**', { waitUntil: 'domcontentloaded' });
      await waitForAllLoadersToDisappear(page);

      await page.goBack({ waitUntil: 'domcontentloaded' });

      await waitForAllLoadersToDisappear(page);

      // Verify page indicator is still the same after first navigation
      await expect(page.locator('[data-testid="page-indicator"]')).toHaveText(
        initialPageIndicator ?? ''
      );

      // Second navigation - click on second table link
      const secondLinkInColumn = getFirstRowColumnLink(page);
      await secondLinkInColumn.click();

      await page.waitForURL('**/table/**', { waitUntil: 'domcontentloaded' });
      await waitForAllLoadersToDisappear(page);

      await page.goBack({ waitUntil: 'domcontentloaded' });

      await waitForAllLoadersToDisappear(page);

      // Verify page indicator is still the same after second navigation
      await expect(page.locator('[data-testid="page-indicator"]')).toHaveText(
        initialPageIndicator ?? ''
      );
    }
  );

  test(
    'should persist page size',
    migratedTo.browser(SCHEMA_TABLES_TEST),
    async ({ dataConsumerPage: page }) => {
      await page.goto('/databaseSchema/sample_data.ecommerce_db.shopify', {
        waitUntil: 'domcontentloaded',
      });

      await waitForAllLoadersToDisappear(page);

      await expect(page.getByTestId('databaseSchema-tables')).toBeVisible();

      const pageSizeDropdown = page.getByTestId('page-size-selection-dropdown');
      await expect(pageSizeDropdown).toBeVisible();
      await expect(pageSizeDropdown).toBeEnabled();

      // NextPrevious wraps the button in an Ant Dropdown with the default hover
      // trigger, so a bare click only fires preventDefault. Open and pick inside
      // one retry: the menu can close between a visibility check and the click,
      // and a click left outside the loop then waits on a hidden option for the
      // rest of the test. Asserting the trigger's new label retries the whole
      // open-and-pick when it did not take.
      const pageSizeOption = page.getByRole('menuitem', { name: '25 / Page' });
      await expect(async () => {
        await pageSizeDropdown.hover();
        if (!(await pageSizeOption.isVisible())) {
          await pageSizeDropdown.click();
        }
        await expect(pageSizeOption).toBeVisible({ timeout: 2_000 });
        await pageSizeOption.click({ timeout: 5_000 });

        await expect(pageSizeDropdown).toContainText('25 / Page');
      }).toPass({ timeout: 30_000, intervals: [500, 1_000, 2_000] });
      await waitForAllLoadersToDisappear(page);

      const linkInColumn = getFirstRowColumnLink(page);
      const entityApiResponse = page.waitForResponse(
        '/api/v1/permissions/table/name/*'
      );
      await linkInColumn.click();

      await entityApiResponse;
      await waitForAllLoadersToDisappear(page);

      await page.goBack({ waitUntil: 'domcontentloaded' });
      await waitForAllLoadersToDisappear(page);
      await page
        .getByTestId('page-size-selection-dropdown')
        .scrollIntoViewIfNeeded();

      await expect(page.getByTestId('page-size-selection-dropdown')).toHaveText(
        '25 / Page'
      );
    }
  );
});

test.describe('Table & Data Model columns table pagination', () => {
  test(
    'expand collapse should only visible for nested columns',
    migratedTo.browser(TABLE_PAGE_TEST),
    async ({ page }) => {
      test.slow();
      await page.goto('/table/sample_data.ecommerce_db.shopify.dim_location', {
        waitUntil: 'domcontentloaded',
      });

      await waitForAllLoadersToDisappear(page);

      // Should show expand icon for nested columns
      await expect(
        page
          .locator(
            '[data-row-key="sample_data.ecommerce_db.shopify.dim_location.address"]'
          )
          .getByTestId('expand-icon')
      ).toBeVisible();

      // Should not show expand icon for non-nested columns
      await expect(
        page
          .locator(
            '[data-row-key="sample_data.ecommerce_db.shopify.dim_location.location_id"]'
          )
          .getByTestId('expand-icon')
      ).not.toBeVisible();

      // Should not show expand icon for non-nested columns
      await expect(
        page
          .locator(
            '[data-row-key="sample_data.ecommerce_db.shopify.dim_location.shop_id"]'
          )
          .getByTestId('expand-icon')
      ).not.toBeVisible();

      // verify column profile table
      await page.getByRole('tab', { name: 'Data Observability' }).click();
      await waitForAllLoadersToDisappear(page);

      const colsResponse = page.waitForResponse(
        (response) =>
          response
            .url()
            .includes(
              '/api/v1/tables/name/sample_data.ecommerce_db.shopify.dim_location/columns'
            ) && response.request().method() === 'GET'
      );
      await page.getByRole('tab', { name: 'Column Profile' }).click();

      const data = await colsResponse;
      expect(data.status()).toBe(200);
      await waitForAllLoadersToDisappear(page);

      // Should show expand icon for nested columns
      await expect(
        page
          .locator(
            '[data-row-key="sample_data.ecommerce_db.shopify.dim_location.address"]'
          )
          .getByTestId('expand-icon')
      ).toBeVisible();

      // Should not show expand icon for non-nested columns
      await expect(
        page
          .locator(
            '[data-row-key="sample_data.ecommerce_db.shopify.dim_location.location_id"]'
          )
          .getByTestId('expand-icon')
      ).not.toBeVisible();

      // Should not show expand icon for non-nested columns
      await expect(
        page
          .locator(
            '[data-row-key="sample_data.ecommerce_db.shopify.dim_location.shop_id"]'
          )
          .getByTestId('expand-icon')
      ).not.toBeVisible();
    }
  );

  test(
    'expand / collapse should not appear after updating nested fields table',
    migratedTo.browser(TABLE_PAGE_TEST),
    async ({ page }) => {
      // A page of rich-text column descriptions mounts at once on this page; on a
      // busy CI runner that stalls the browser long enough to outlast the default
      // tag-picker open retry and the 60s budget for two tag round-trips.
      test.slow();

      await page.goto(
        '/table/sample_data.ecommerce_db.shopify.performance_test_table',
        { waitUntil: 'domcontentloaded' }
      );

      await waitForAllLoadersToDisappear(page);

      await assignTagToChildren({
        page,
        tag: 'PersonalData.Personal',
        rowId:
          'sample_data.ecommerce_db.shopify.performance_test_table.test_col_0004',
        entityEndpoint: 'tables',
        pickerTimeout: LONG_ACTION_TIMEOUT,
      });

      // Should not show expand icon for non-nested columns
      await expect(
        page
          .locator(
            '[data-row-key="sample_data.ecommerce_db.shopify.performance_test_table.test_col_0004"]'
          )
          .getByTestId('expand-icon')
      ).not.toBeVisible();

      await removeTagsFromChildren({
        page,
        tags: ['PersonalData.Personal'],
        rowId:
          'sample_data.ecommerce_db.shopify.performance_test_table.test_col_0004',
        entityEndpoint: 'tables',
        pickerTimeout: LONG_ACTION_TIMEOUT,
      });
    }
  );
});

test.describe('Tags and glossary terms should be consistent for search ', () => {
  let glossary: Glossary;
  let glossaryTerm: GlossaryTerm;
  let testClassification: ClassificationClass;
  let testTag: TagClass;

  test.beforeAll(async ({ browser }) => {
    glossary = new Glossary();
    glossaryTerm = new GlossaryTerm(glossary);
    testClassification = new ClassificationClass();
    testTag = new TagClass({
      classification: testClassification.data.name,
    });

    const { apiContext, afterAction } = await performAdminLogin(browser);

    try {
      await glossary.create(apiContext);
      await glossaryTerm.create(apiContext);
      await testClassification.create(apiContext);
      await testTag.create(apiContext);
    } finally {
      await afterAction();
    }
  });

  // Hard-deleting the glossary and classification also strips their labels
  // from the shared dim_customer columns when a test fails mid-way.
  test.afterAll(async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);

    try {
      await glossary.delete(apiContext);
      await testClassification.delete(apiContext);
    } finally {
      await afterAction();
    }
  });

  test(
    'Glossary term should be consistent for search',
    migratedTo.browser(TABLE_PAGE_TEST),
    async ({ dataConsumerPage: page }) => {
      const tableRoute = '/table/sample_data.ecommerce_db.shopify.dim_customer';
      const glossaryRowSelector =
        '[data-row-key="sample_data.ecommerce_db.shopify.dim_customer.customer_id"]';

      await page.goto(tableRoute, { waitUntil: 'domcontentloaded' });
      await waitForAllLoadersToDisappear(page).catch(() => undefined);
      await page.locator(glossaryRowSelector).waitFor({ state: 'visible' });

      const glossaryTagsCell = page.locator(
        `${glossaryRowSelector} [data-testid*="glossary-tags"]`
      );
      await expect(glossaryTagsCell).toBeVisible({ timeout: ACTION_TIMEOUT });

      // Check if add button exists and is visible
      const rowSelector =
        '[data-row-key="sample_data.ecommerce_db.shopify.dim_customer.customer_id"] [data-testid*="glossary-tags"]';

      const addButton = glossaryTagsCell.getByTestId('add-tag');
      await openGlossaryPicker(
        page,
        (await addButton.isVisible().catch(() => false))
          ? addButton
          : glossaryTagsCell.getByTestId('edit-button')
      );

      await toggleGlossaryTermInPicker(page, {
        name: glossaryTerm.data.name,
        displayName: glossaryTerm.data.displayName,
        fullyQualifiedName: glossaryTerm.responseData.fullyQualifiedName,
      });

      await applyGlossaryPicker(
        page,
        (response) =>
          response.url().includes('/api/v1/columns/name/') &&
          ['PUT', 'PATCH'].includes(response.request().method()) &&
          response.ok()
      );
      await waitForAllLoadersToDisappear(page);
      await expect(glossaryTagsCell).toBeVisible({ timeout: ACTION_TIMEOUT });

      // Scoped to the cell: the select keeps its overlay mounted after closing, so the
      // matching dropdown option carries the same testid and an unscoped locator is
      // ambiguous under strict mode.
      await expect(
        glossaryTagsCell.getByTestId(
          `tag-${glossaryTerm.responseData.fullyQualifiedName}`
        )
      ).toBeVisible();

      await page
        .getByTestId('search-bar-container')
        .getByTestId('searchbar')
        .fill('customer_id');
      await waitForAllLoadersToDisappear(page.getByTestId('entity-table'));

      await expect(
        page
          .getByTestId('glossary-tags-0')
          .getByTestId(`tag-${glossaryTerm.responseData.fullyQualifiedName}`)
      ).toBeVisible();

      await openGlossaryPicker(
        page,
        page.locator(`${rowSelector} [data-testid="edit-button"]`)
      );

      await toggleGlossaryTermInPicker(page, {
        name: glossaryTerm.data.name,
        displayName: glossaryTerm.data.displayName,
        fullyQualifiedName: glossaryTerm.responseData.fullyQualifiedName,
      });

      await applyGlossaryPicker(
        page,
        (response) =>
          response.url().includes('/api/v1/columns/name/') &&
          ['PUT', 'PATCH'].includes(response.request().method()) &&
          response.ok()
      );
      await waitForAllLoadersToDisappear(page);

      await expect(
        glossaryTagsCell.getByTestId(
          `tag-${glossaryTerm.responseData.fullyQualifiedName}`
        )
      ).not.toBeVisible();
    }
  );

  test(
    'Tags term should be consistent for search',
    migratedTo.browser(TABLE_PAGE_TEST),
    async ({ dataConsumerPage: page }) => {
      const columnName = 'shop_id';
      const columnFqn = `sample_data.ecommerce_db.shopify.dim_customer.${columnName}`;
      const rowSelector = `[data-row-key="${columnFqn}"] [data-testid*="classification-tags"]`;

      const columnSearchUrl =
        'api/v1/tables/name/sample_data.ecommerce_db.shopify.dim_customer/columns/*';

      const columnsResponse = page.waitForResponse(
        '/api/v1/tables/name/sample_data.ecommerce_db.shopify.dim_customer/columns?*fields=tags*&include=all*'
      );

      await page.goto('/table/sample_data.ecommerce_db.shopify.dim_customer', {
        waitUntil: 'domcontentloaded',
      });

      // Wait for page to be fully loaded
      await columnsResponse;
      await waitForAllLoadersToDisappear(page);

      // Searching first finds the row whatever the column page size or sort order.
      const searchResponse = page.waitForResponse(columnSearchUrl);
      await page
        .getByTestId('search-bar-container')
        .getByTestId('searchbar')
        .fill(columnName);
      await searchResponse;

      const addButton = page.locator(`${rowSelector} [data-testid="add-tag"]`);
      const editButton = page.locator(
        `${rowSelector} [data-testid="edit-button"]`
      );

      await expect(addButton.or(editButton)).toBeVisible({ timeout: 15000 });

      await openClassificationTagPicker(page, addButton.or(editButton));

      const addSearchResponse = page.waitForResponse(
        `/api/v1/search/query?q=*${encodeURIComponent(
          escapeESReservedCharacters(testTag.data.name)
        )}*`
      );
      await page
        .getByTestId('classification-tag-picker-search')
        .fill(testTag.data.name);
      await addSearchResponse;

      await page
        .getByTestId(`tree-node-${testTag.responseData.fullyQualifiedName}`)
        .click();

      const saveTagResponse = page.waitForResponse('api/v1/columns/name/*');
      await page.getByTestId('update-btn').waitFor({ state: 'visible' });
      await expect(page.getByTestId('update-btn')).toBeEnabled();
      await page.getByTestId('update-btn').click();
      await saveTagResponse;
      await expect(page.getByTestId('update-btn')).not.toBeVisible();

      await expect(
        page
          .locator(rowSelector)
          .getByTestId(`tag-${testTag.responseData.fullyQualifiedName}`)
      ).toBeVisible();

      // The search is kept in the URL, so the reload re-runs it.
      const reloadSearchResponse = page.waitForResponse(columnSearchUrl);
      await page.reload({ waitUntil: 'domcontentloaded' });
      await reloadSearchResponse;
      await waitForAllLoadersToDisappear(page);

      await expect(
        page
          .getByTestId('classification-tags-0')
          .getByTestId(`tag-${testTag.responseData.fullyQualifiedName}`)
      ).toBeVisible();

      await openClassificationTagPicker(
        page,
        page.locator(
          `[data-row-key="${columnFqn}"] [data-testid="classification-tags-0"] [data-testid="edit-button"]`
        )
      );

      const removeSearchResponse = page.waitForResponse(
        `/api/v1/search/query?q=*${encodeURIComponent(
          escapeESReservedCharacters(testTag.data.name)
        )}*`
      );
      await page
        .getByTestId('classification-tag-picker-search')
        .fill(testTag.data.name);
      await removeSearchResponse;

      // Tag is currently selected — clicking again unchecks it
      await page
        .getByTestId(`tree-node-${testTag.responseData.fullyQualifiedName}`)
        .click();

      const removeTagResponse = page.waitForResponse('api/v1/columns/name/*');
      await page.getByTestId('update-btn').waitFor({ state: 'visible' });
      await expect(page.getByTestId('update-btn')).toBeEnabled();
      await page.getByTestId('update-btn').click();
      await removeTagResponse;

      await expect(
        page
          .getByTestId('classification-tags-0')
          .getByTestId(`tag-${testTag.responseData.fullyQualifiedName}`)
      ).not.toBeVisible();
    }
  );
});

test.describe('Large Table Column Search & Copy Link', () => {
  test.use({
    contextOptions: {
      permissions: ['clipboard-read', 'clipboard-write'],
    },
  });

  const largeTable = new TableClass();
  const targetColumnName = 'test_col_071';
  type TableColumn = NonNullable<
    Parameters<TableClass['createAdditionalTable']>[0]['columns']
  >[number];
  type ColumnDataType = TableColumn['dataType'];
  let createdTable: Awaited<ReturnType<TableClass['createAdditionalTable']>>;

  test.beforeAll('Setup large table', async ({ browser }) => {
    // fullyParallel can rerun this hook in the same worker, so the name must be
    // minted per run or the second POST collides with the first table (409).
    const largeTableName = `large_table_${uuid()}`;
    const { apiContext, afterAction } = await performAdminLogin(browser);

    // Create base hierarchy (service, db, schema) - assuming create() does this
    await largeTable.create(apiContext);

    // Generate columns
    const columns: TableColumn[] = [];
    // Create modest number of columns to ensure pagination/search is active
    for (let i = 0; i < 50; i++) {
      columns.push({
        name: `extra_col_${i}`,
        dataType: 'VARCHAR' as ColumnDataType,
        dataLength: 100,
        dataTypeDisplay: 'varchar',
        description: `Extra column ${i}`,
      });
    }
    // Add the target column
    columns.push({
      name: targetColumnName,
      dataType: 'VARCHAR' as ColumnDataType,
      dataLength: 100,
      dataTypeDisplay: 'varchar',
      description: 'Target column for search test',
    });

    // Create table with these columns using createAdditionalTable
    // Note: TableClass.createAdditionalTable merges provided data with default entity structure
    createdTable = await largeTable.createAdditionalTable(
      {
        name: largeTableName,
        displayName: largeTableName,
        columns: columns,
      },
      apiContext
    );

    await afterAction();
  });

  test(
    'Search for column, copy link, and verify side panel behavior',
    migratedTo.browser(TABLE_PAGE_TEST),
    async ({ page }) => {
      test.slow();
      await redirectToHomePage(page);

      const columnsResponse = page.waitForResponse(
        `/api/v1/tables/name/${createdTable.fullyQualifiedName}/columns?*`
      );
      // 1. Visit the table page directly
      await page.goto(`/table/${createdTable.fullyQualifiedName}`, {
        waitUntil: 'domcontentloaded',
      });
      await columnsResponse;
      await waitForAllLoadersToDisappear(page);

      // Ensure entity table is visible
      await expect(page.getByTestId('entity-table')).toBeVisible();

      // 2. Search for the specific column
      const searchBar = page.getByTestId('searchbar');
      await searchBar.waitFor({ state: 'visible' });
      const columnSearchResponse = page.waitForResponse(
        `/api/v1/tables/name/${createdTable.fullyQualifiedName}/columns/search?*${targetColumnName}*`
      );
      await searchBar.fill(targetColumnName);
      await columnSearchResponse;

      // Wait for search results filters the rows
      // We look for the row with our target column key
      const rowSelector = page.locator(
        `[data-row-key="${createdTable.fullyQualifiedName}.${targetColumnName}"]`
      );
      await rowSelector.waitFor({ state: 'visible' });

      // 3. Click "Copy Link" for that column
      const copyButton = rowSelector.getByTestId('copy-column-link-button');

      // 4. Read clipboard
      const clipboardText = await copyAndGetClipboardText(page, copyButton);

      // Copying the link must not open the column detail panel (#35350)
      await expect(rowSelector).toBeVisible();
      await expect(page.locator('.column-detail-panel')).not.toBeVisible();

      // Verify URL format structure
      expect(clipboardText).toContain(
        `/table/${createdTable.fullyQualifiedName}`
      );
      expect(clipboardText).toContain(targetColumnName);

      // 5. Visit the copied Link — assert single-column GET fires with
      // entityType/fields query params.
      const columnGetResponsePromise = page.waitForResponse((response) => {
        if (
          !response.url().includes('/api/v1/columns/name/') ||
          response.request().method() !== 'GET'
        ) {
          return false;
        }
        const url = new URL(response.url());

        return (
          url.searchParams.get('entityType') === 'table' &&
          url.searchParams.get('fields') ===
            'tags,customMetrics,extension,profile'
        );
      });
      await page.goto(clipboardText, { waitUntil: 'domcontentloaded' });
      const columnGetResponse = await columnGetResponsePromise;

      expect(columnGetResponse.status()).toBe(200);
      await waitForAllLoadersToDisappear(page);

      // 6. Verify Side Panel is open
      const sidePanel = page.locator('.column-detail-panel');
      await expect(sidePanel).toBeVisible();

      // Verify title in side panel matches column name
      await expect(sidePanel).toContainText(targetColumnName);

      // 7. Verify URL Cleanup on Close
      await page.getByTestId('close-button').click();
      await expect(sidePanel).not.toBeVisible();

      // The column part leaves the URL; the page the link jumped to stays.
      await expect(page).toHaveURL(
        new RegExp(`/table/${createdTable.fullyQualifiedName}(\\?|$)`)
      );
    }
  );

  test(
    'Opening and closing a column detail panel on page 2 keeps the columns list on page 2',
    migratedTo.browser(TABLE_PAGE_TEST),
    async ({ page }) => {
      test.slow();

      const tableFqn = String(createdTable.fullyQualifiedName);
      const columnsPath = `/api/v1/tables/name/${tableFqn}/columns`;
      const isColumnsPage = (response: Response, offset: string) => {
        const url = new URL(response.url());

        return (
          url.pathname.endsWith(columnsPath) &&
          url.searchParams.get('offset') === offset &&
          response.request().method() === 'GET'
        );
      };

      const firstPageResponse = waitForResponseWithStatus(
        page,
        (response) => isColumnsPage(response, '0'),
        200
      );
      await page.goto(`/table/${tableFqn}`, { waitUntil: 'domcontentloaded' });
      await firstPageResponse;
      await waitForAllLoadersToDisappear(page);

      const pageIndicator = page.getByTestId('page-indicator');
      await expect(pageIndicator).toContainText('Page 1 of');

      const secondPageResponse = waitForResponseWithStatus(
        page,
        (response) => isColumnsPage(response, '15'),
        200
      );
      await clickIgnoringToasts(page.getByTestId('next'));
      const {
        data: [pageTwoColumn],
      } = await okJson<{
        data: { name: string; fullyQualifiedName: string }[];
      }>(await secondPageResponse, 'columns page 2');
      await waitForAllLoadersToDisappear(page);

      const pageTwoRow = page.locator(
        `[data-row-key="${pageTwoColumn.fullyQualifiedName}"]`
      );
      await expect(pageTwoRow).toBeVisible();
      await expect(pageIndicator).toContainText('Page 2 of');
      await expect(page).toHaveURL(/currentPage=2/);

      const sidePanel = page.locator('.column-detail-panel');
      await pageTwoRow.getByTestId('column-name').click();

      await expect(sidePanel).toBeVisible();
      await expect(sidePanel).toContainText(pageTwoColumn.name);
      await expect(page).toHaveURL(/currentPage=2/);
      await expect(pageIndicator).toContainText('Page 2 of');
      await expect(pageTwoRow).toBeVisible();

      await sidePanel.getByTestId('close-button').click();

      await expect(sidePanel).not.toBeVisible();
      await expect(page).toHaveURL(/currentPage=2/);
      await expect(pageIndicator).toContainText('Page 2 of');
      await expect(pageTwoRow).toBeVisible();
    }
  );

  test(
    'Opening a column link lands on the page holding the column and highlights it',
    migratedTo.browser(SCHEMA_TABLE_TEST),
    async ({ page }) => {
      test.slow();

      const tableFqn = String(createdTable.fullyQualifiedName);
      const columnFqn = `${tableFqn}.${targetColumnName}`;
      const columnsPath = `/api/v1/tables/name/${tableFqn}/columns`;
      const requestedOffsets: string[] = [];
      page.on('request', (request) => {
        const url = new URL(request.url());
        if (url.pathname.endsWith(columnsPath)) {
          requestedOffsets.push(url.searchParams.get('offset') ?? '');
        }
      });

      // 51 columns at 15 per page: the target sorts last (by name or position), so page 4.
      const targetPageResponse = waitForResponseWithStatus(
        page,
        (response) => {
          const url = new URL(response.url());

          return (
            url.pathname.endsWith(columnsPath) &&
            url.searchParams.get('offset') === '45'
          );
        },
        200
      );
      await page.goto(`/table/${columnFqn}`, { waitUntil: 'domcontentloaded' });
      await targetPageResponse;
      await waitForAllLoadersToDisappear(page);

      const targetRow = page.locator(`[data-row-key="${columnFqn}"]`);
      await expect(targetRow).toHaveClass(/highlighted-row/);
      await expect(targetRow).toBeInViewport();
      await expect(page.getByTestId('page-indicator')).toContainText(
        'Page 4 of'
      );
      await expect(page).toHaveURL(/currentPage=4/);
      await expect(page.locator('.column-detail-panel')).toContainText(
        targetColumnName
      );
      expect(requestedOffsets).not.toContain('0');
    }
  );
});

test.describe('dbt Tab Visibility for Seed Files', () => {
  const tableWithDbtData = new TableClass();

  test.beforeAll('Setup table with dbt dataModel', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);

    // Create a table
    await tableWithDbtData.create(apiContext);

    await afterAction();
  });

  test(
    'should show dbt tab if only path is present',
    migratedTo.browser(TABLE_PAGE_TEST),
    async ({ page }) => {
      await redirectToHomePage(page);

      // Intercept the table API call to add dataModel field to save test time
      // Since dataModel can only be added through ingestion
      await page.route(
        '**/api/v1/tables/name/**?fields=columns*dataModel*',
        async (route) => {
          const response = await route.fetch();
          const json = await response.json();

          // Add the dataModel field to the response
          json.dataModel = {
            modelType: 'DBT',
            resourceType: 'seed',
            path: 'seeds/sample_seed.csv',
          };

          await route.fulfill({
            response,
            json,
          });
        }
      );

      // Visit the table page
      await tableWithDbtData.visitEntityPage(page);
      await waitForAllLoadersToDisappear(page);

      // Verify dbt tab is visible
      const dbtTab = page.getByTestId('dbt');
      await expect(dbtTab).toBeVisible();

      // Click on dbt tab
      await dbtTab.click();
      await waitForAllLoadersToDisappear(page);

      // Verify path is displayed
      await expect(page.getByText('seeds/sample_seed.csv')).toBeVisible();

      // Verify SQL-related elements are NOT visible since this is a seed file (no SQL query)
      await expect(
        page
          .getByRole('tabpanel', { name: 'dbt' })
          .getByTestId('no-data-placeholder')
      ).toBeVisible();
      await expect(page.getByTestId('query-line')).not.toBeVisible();
      await expect(
        page.getByTestId('query-entity-copy-button')
      ).not.toBeVisible();
    }
  );

  test(
    'should show dbt tab if only source project is present',
    migratedTo.browser(TABLE_PAGE_TEST),
    async ({ page }) => {
      await redirectToHomePage(page);

      // Intercept the table API call to add dataModel field to save test time
      // Since dataModel can only be added through ingestion
      await page.route(
        '**/api/v1/tables/name/**?fields=columns*dataModel*',
        async (route) => {
          const response = await route.fetch();
          const json = await response.json();

          // Add the dataModel field to the response
          json.dataModel = {
            modelType: 'DBT',
            resourceType: 'seed',
            dbtSourceProject: 'test_dbt_project',
          };

          await route.fulfill({
            response,
            json,
          });
        }
      );

      // Visit the table page
      await tableWithDbtData.visitEntityPage(page);
      await waitForAllLoadersToDisappear(page);

      // Verify dbt tab is visible
      const dbtTab = page.getByTestId('dbt');
      await expect(dbtTab).toBeVisible();

      // Click on dbt tab
      await dbtTab.click();
      await waitForAllLoadersToDisappear(page);

      // Verify dbt Source Project info is displayed
      await expect(page.getByTestId('dbt-source-project-id')).toContainText(
        'test_dbt_project'
      );

      // Verify SQL-related elements are NOT visible since this is a seed file (no SQL query)
      await expect(
        page
          .getByRole('tabpanel', { name: 'dbt' })
          .getByTestId('no-data-placeholder')
      ).toBeVisible();
      await expect(page.getByTestId('query-line')).not.toBeVisible();
      await expect(
        page.getByTestId('query-entity-copy-button')
      ).not.toBeVisible();
    }
  );
});

test.describe('Table source URL header button', () => {
  const sourceUrlTable = new TableClass();
  const SOURCE_URL = 'https://example.com/table/source';

  test.beforeAll('Setup table with source URL', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    await sourceUrlTable.create(apiContext);
    await sourceUrlTable.patch({
      apiContext,
      patchData: [{ op: 'add', path: '/sourceUrl', value: SOURCE_URL }],
    });

    await afterAction();
  });

  test.afterAll('Cleanup table', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    await sourceUrlTable.delete(apiContext);

    await afterAction();
  });

  test(
    'source URL button links to the configured source',
    migratedTo.browser(TABLE_PAGE_TEST),
    async ({ page }) => {
      await redirectToHomePage(page);
      await sourceUrlTable.visitEntityPage(page);

      const sourceUrlButton = page.getByTestId('source-url-button');
      await expect(sourceUrlButton).toBeVisible();
      await expect(sourceUrlButton).toHaveAttribute('href', SOURCE_URL);
      await expect(sourceUrlButton).toHaveAttribute('target', '_blank');
    }
  );
});

test.describe('Table open-task header stat', () => {
  const openTaskTable = new TableClass();
  let openTask: TaskClass;

  test.beforeAll('Setup table with an open task', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    await openTaskTable.create(apiContext);

    const loggedInUser = await (
      await apiContext.get('/api/v1/users/loggedInUser')
    ).json();
    openTask = new TaskClass({
      about: `<#E::table::${openTaskTable.entityResponseData.fullyQualifiedName}>`,
      assignees: [loggedInUser.name],
    });
    await openTask.create(apiContext);

    await afterAction();
  });

  test.afterAll('Cleanup', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    await openTask.delete(apiContext);
    await openTaskTable.delete(apiContext);

    await afterAction();
  });

  test(
    'open-task stat shows the count and links to the Tasks tab',
    migratedTo.browser(TABLE_PAGE_TEST),
    async ({ page }) => {
      await redirectToHomePage(page);
      await openTaskTable.visitEntityPage(page);

      const openTaskStat = page.getByTestId('open-task-stat');
      await expect(openTaskStat).toBeVisible();
      await expect(openTaskStat).toContainText('1');

      await openTaskStat.click();

      await page.waitForURL('**/activity_feed/tasks', {
        waitUntil: 'domcontentloaded',
      });
      await expect(page).toHaveURL(/\/activity_feed\/tasks/);
    }
  );
});
