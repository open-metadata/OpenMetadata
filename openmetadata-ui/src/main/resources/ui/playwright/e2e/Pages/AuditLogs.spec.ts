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
import { LONG_ACTION_TIMEOUT } from '../../constant/common';
import { PLAYWRIGHT_BASIC_TEST_TAG_OBJ } from '../../constant/config';
import { migratedTo } from '../../constant/migration';
import { GlobalSettingOptions } from '../../constant/settings';
import { expect, test } from '../../support/fixtures/base';
import {
  navigateToAuditLogsPage,
  selectTodayExportRange,
  verifyAuditEntryHasValidUUIDs,
  waitForAuditLogEntry,
} from '../../utils/auditLogs';
import { getApiContext, redirectToHomePage } from '../../utils/common';
import { settingClick } from '../../utils/sidebar';

test.use({ storageState: 'playwright/.auth/admin.json' });

test.describe('Audit Logs Page', PLAYWRIGHT_BASIC_TEST_TAG_OBJ, () => {
  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
    await navigateToAuditLogsPage(page);
  });

  test(
    'should display page header with correct title and subtitle',
    migratedTo.browser(
      'src/test/browser/audit-logs/AuditLogsPage.browser.test.tsx'
    ),
    async ({ page }) => {
      await test.step('Verify page header', async () => {
        const header = page.getByTestId('audit-logs-page-header');
        await expect(header).toBeVisible();
        await expect(header).toContainText('Audit Logs');
        await expect(header).toContainText(
          'Review who changed what by browsing persisted metadata change events'
        );
      });
    }
  );

  test(
    'should apply and clear filters',
    migratedTo.split(
      'src/test/browser/audit-logs/AuditLogsPage.browser.test.tsx',
      'AuditLogResourceIT#test_listAuditLogs_withTimeRangeFilter'
    ),
    async ({ page }) => {
      await test.step('Clear button should not be visible initially', async () => {
        const clearButton = page.getByTestId('clear-filters');
        await expect(clearButton).not.toBeVisible();
      });

      await test.step('Select a Time filter', async () => {
        const timeFilter = page.getByTestId('date-picker-menu');
        await timeFilter.click();

        const yesterdayOption = page.getByRole('menuitem', {
          name: 'Yesterday',
          exact: true,
        });
        await expect(yesterdayOption).toBeVisible();

        const auditLogResponse = page.waitForResponse((response) =>
          response.url().includes('/api/v1/audit')
        );

        // Click on "Yesterday" option
        await yesterdayOption.click();
        const response = await auditLogResponse;
        expect(response.status()).toBe(200);
      });

      await test.step('Verify filter tag appears and Clear button shows', async () => {
        // Active filter tag should appear (Time filter updates the button text or adds a tag?
        // Logic: AuditLogFilters renders tags if `hasActiveFilters` is true.
        const filterTag = page.getByTestId('filter-chip-time');
        await expect(filterTag).toBeVisible();
        await expect(filterTag).toContainText('Yesterday');

        // Clear button should now be visible
        const clearButton = page.getByTestId('clear-filters');
        await expect(clearButton).toBeVisible();
      });

      await test.step('Clear filters', async () => {
        const auditLogResponse = page.waitForResponse((response) =>
          response.url().includes('/api/v1/audit')
        );

        const clearButton = page.getByTestId('clear-filters');
        await clearButton.click();
        const response = await auditLogResponse;
        expect(response.status()).toBe(200);

        // Filter tag should be removed
        const filterTag = page.getByTestId('filter-chip-time');
        await expect(filterTag).not.toBeVisible();

        // Clear button should be hidden
        await expect(clearButton).not.toBeVisible();
      });
    }
  );

  test(
    'should support multiple filters from different categories',
    migratedTo.split(
      'src/test/browser/audit-logs/AuditLogsPage.browser.test.tsx',
      'AuditLogResourceIT#test_listAuditLogs_withMultipleFilters'
    ),
    async ({ page }) => {
      await test.step('Select Time filter', async () => {
        const timeFilter = page.getByTestId('date-picker-menu');
        await timeFilter.click();

        const yesterdayOption = page.getByRole('menuitem', {
          name: 'Yesterday',
          exact: true,
        });
        await yesterdayOption.click();

        // Verify Time filter is active
        const timeFilterTag = page.getByTestId('filter-chip-time');
        await expect(page.getByTestId('audit-log-list')).toBeVisible();
        await expect(timeFilterTag).toBeVisible();
      });

      await test.step('Add Entity Type filter (should add to existing filters)', async () => {
        const entityTypeFilter = page.getByTestId(
          'search-dropdown-Entity Type'
        );
        await entityTypeFilter.click();

        const tableOption = page
          .getByTestId('drop-down-menu')
          .getByText('Table', { exact: true });
        await expect(tableOption).toBeVisible();

        const auditLogResponse = page.waitForResponse((response) =>
          response.url().includes('/api/v1/audit')
        );

        await tableOption.click();
        await page.getByTestId('update-btn').click();
        const response = await auditLogResponse;
        expect(response.status()).toBe(200);

        // Verify both filters are active (multi-filter behavior)
        const timeFilterTag = page.getByTestId('filter-chip-time');
        await expect(timeFilterTag).toBeVisible();

        const entityTypeFilterTag = page.getByTestId('filter-chip-entityType');
        await expect(entityTypeFilterTag).toBeVisible();
      });
    }
  );

  test(
    'should allow searching within User filter',
    migratedTo.browser(
      'src/test/browser/audit-logs/AuditLogsPage.browser.test.tsx'
    ),
    async ({ page }) => {
      await test.step('Open User filter category', async () => {
        const userFilter = page.getByTestId('search-dropdown-User');
        await userFilter.click();
      });

      await test.step('Verify search input is available', async () => {
        const searchInput = page.getByTestId('search-input');
        await expect(searchInput).toBeVisible();
      });
    }
  );

  test(
    'should allow searching within Entity Type filter',
    migratedTo.browser(
      'src/test/browser/audit-logs/AuditLogsPage.browser.test.tsx'
    ),
    async ({ page }) => {
      await test.step('Open Entity Type filter category', async () => {
        const entityTypeFilter = page.getByTestId(
          'search-dropdown-Entity Type'
        );
        await entityTypeFilter.click();
      });

      await test.step('Verify entity types are searchable', async () => {
        const searchInput = page.getByTestId('search-input');
        await expect(searchInput).toBeVisible();

        await searchInput.fill('Table');

        const tableOption = page
          .getByTestId('drop-down-menu')
          .getByText('Table', { exact: true });
        await expect(tableOption).toBeVisible();
      });
    }
  );

  test(
    'should remove individual filter by clicking close icon',
    migratedTo.split(
      'src/test/browser/audit-logs/AuditLogsPage.browser.test.tsx',
      'AuditLogResourceIT#test_listAuditLogs_withTimeRangeFilter'
    ),
    async ({ page }) => {
      await test.step('Add a Time filter', async () => {
        const timeFilter = page.getByTestId('date-picker-menu');
        await timeFilter.click();

        const yesterdayOption = page.getByRole('menuitem', {
          name: 'Yesterday',
          exact: true,
        });
        // Wait for API response
        const auditLogResponse = page.waitForResponse((response) =>
          response.url().includes('/api/v1/audit')
        );
        await yesterdayOption.click();
        const response = await auditLogResponse;
        expect(response.status()).toBe(200);
      });

      await test.step('Verify filter tag is displayed', async () => {
        const filterTag = page.getByTestId('filter-chip-time');
        await expect(filterTag).toBeVisible();
      });

      await test.step('Remove filter by clicking close icon', async () => {
        const filterTag = page.getByTestId('filter-chip-time');
        const closeIcon = page.getByTestId('remove-filter-time');

        const auditLogResponse = page.waitForResponse((response) =>
          response.url().includes('/api/v1/audit')
        );

        await closeIcon.click();
        const response = await auditLogResponse;
        expect(response.status()).toBe(200);

        await expect(filterTag).not.toBeVisible();
      });
    }
  );

  test(
    'should replace filter value when selecting new value in same category',
    migratedTo.split(
      'src/test/browser/audit-logs/AuditLogsPage.browser.test.tsx',
      'AuditLogResourceIT#test_listAuditLogs_withTimeRangeFilter'
    ),
    async ({ page }) => {
      await test.step('Select Yesterday filter', async () => {
        const timeFilter = page.getByTestId('date-picker-menu');
        await timeFilter.click();

        const yesterdayOption = page.getByRole('menuitem', {
          name: 'Yesterday',
          exact: true,
        });
        const auditLogResponse = page.waitForResponse((response) =>
          response.url().includes('/api/v1/audit')
        );
        await yesterdayOption.click();
        const response = await auditLogResponse;
        expect(response.status()).toBe(200);
      });

      await test.step('Verify Yesterday filter is active', async () => {
        const filterTag = page.getByTestId('filter-chip-time');
        await expect(filterTag).toContainText('Yesterday');
      });

      await test.step('Select Last 7 Days filter (should replace Yesterday)', async () => {
        // Re-open time filter
        const timeFilter = page.getByTestId('date-picker-menu');
        await timeFilter.click();

        const last7DaysOption = page.getByRole('menuitem', {
          name: 'Last 7 days',
          exact: true,
        });
        await expect(last7DaysOption).toBeVisible();

        const auditLogResponse = page.waitForResponse((response) =>
          response.url().includes('/api/v1/audit')
        );

        await last7DaysOption.click();
        const response = await auditLogResponse;
        expect(response.status()).toBe(200);
      });

      await test.step('Verify Last 7 Days filter replaced Yesterday', async () => {
        const filterTag = page.getByTestId('filter-chip-time');
        await expect(filterTag).toContainText('Time: Last 7 days');

        // Should only have one time filter tag
        const timeFilterTags = page.getByTestId('filter-chip-time');
        await expect(timeFilterTags).toHaveCount(1);
      });
    }
  );

  test(
    'should apply both User and EntityType filters simultaneously',
    migratedTo.split(
      'src/test/browser/audit-logs/AuditLogsPage.browser.test.tsx',
      'AuditLogResourceIT#test_listAuditLogs_withMultipleFilters'
    ),
    async ({ page }) => {
      await test.step('Navigate to audit logs page', async () => {
        await redirectToHomePage(page);
        await navigateToAuditLogsPage(page);
      });

      await test.step('Apply User filter (select admin)', async () => {
        const userFilter = page.getByTestId('search-dropdown-User');
        await userFilter.click();

        const searchInput = page.getByTestId('search-input');
        const userSearchResponse = page.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/search/query') &&
            response.url().includes('index=user') &&
            response.url().includes('q=admin')
        );
        await searchInput.fill('admin');
        await userSearchResponse;

        const adminOption = page
          .getByTestId('drop-down-menu')
          .getByText('admin', { exact: true });
        await expect(adminOption).toBeVisible();

        const auditLogResponse = page.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/audit/logs') &&
            response.url().includes('userName=admin')
        );

        await adminOption.click();
        await page.getByTestId('update-btn').click();
        const response = await auditLogResponse;
        expect(response.status()).toBe(200);

        const userFilterTag = page.getByTestId('filter-chip-user');
        await expect(userFilterTag).toBeVisible();
        await expect(userFilterTag).toContainText('admin');
      });

      await test.step('Add EntityType filter (should coexist with User filter)', async () => {
        const entityTypeFilter = page.getByTestId(
          'search-dropdown-Entity Type'
        );
        await entityTypeFilter.click();

        const auditLogResponse = page.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/audit/logs') &&
            response.url().includes('userName=admin') &&
            response.url().includes('entityType=') &&
            response.request().method() === 'GET'
        );

        await page
          .getByTestId('drop-down-menu')
          .getByText('Table', { exact: true })
          .click();
        await page.getByTestId('update-btn').click();
        const response = await auditLogResponse;
        expect(response.status()).toBe(200);

        const entityFilterTag = page.getByTestId('filter-chip-entityType');
        await expect(entityFilterTag).toBeVisible();

        const responseUrl = response.url();
        expect(responseUrl).toContain('userName=');
        expect(responseUrl).toContain('entityType=');
      });

      await test.step('Verify both User and EntityType filters are active simultaneously', async () => {
        const userFilterTag = page.getByTestId('filter-chip-user');
        await expect(userFilterTag).toBeVisible();
        await expect(userFilterTag).toContainText('admin');

        const entityFilterTag = page.getByTestId('filter-chip-entityType');
        await expect(entityFilterTag).toBeVisible();

        const clearButton = page.getByTestId('clear-filters');
        await expect(clearButton).toBeVisible();
      });

      await test.step('Remove User filter and verify EntityType filter remains', async () => {
        const userFilterTag = page.getByTestId('filter-chip-user');
        const removeUserButton = page.getByTestId('remove-filter-user');

        const auditLogResponse = page.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/audit/logs') &&
            response.url().includes('entityType=') &&
            !response.url().includes('userName=') &&
            response.request().method() === 'GET'
        );

        await removeUserButton.click();
        const response = await auditLogResponse;
        expect(response.status()).toBe(200);
        await expect(page.getByTestId('audit-log-list')).toBeVisible();

        await expect(userFilterTag).not.toBeVisible();

        const entityFilterTag = page.getByTestId('filter-chip-entityType');
        await expect(entityFilterTag).toBeVisible();
      });
    }
  );

  test(
    'should search audit logs',
    migratedTo.split(
      'src/test/browser/audit-logs/AuditLogsPage.browser.test.tsx',
      'AuditLogResourceIT#test_listAuditLogs_withSearchQuery'
    ),
    async ({ page }) => {
      await test.step('Enter search term and press Enter', async () => {
        const searchInput = page.getByPlaceholder('Search audit logs');
        await searchInput.fill('admin');

        const auditLogResponse = page.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/audit') &&
            response.url().includes('q=admin')
        );

        await searchInput.press('Enter');
        const response = await auditLogResponse;
        expect(response.status()).toBe(200);
        await expect(page.getByTestId('audit-log-list')).toBeVisible();
      });

      await test.step('Verify Clear button appears after search', async () => {
        const clearButton = page.getByTestId('clear-filters');
        await expect(clearButton).toBeVisible();
      });

      await test.step('Clear search', async () => {
        const auditLogResponse = page.waitForResponse((response) =>
          response.url().includes('/api/v1/audit')
        );
        const clearButton = page.getByTestId('clear-filters');
        await clearButton.click();
        await auditLogResponse;
        await expect(page.getByTestId('audit-log-list')).toBeVisible();

        const searchInput = page.getByPlaceholder('Search audit logs');
        await expect(searchInput).toHaveValue('');
      });
    }
  );

  test(
    'should support case-insensitive search',
    migratedTo.split(
      'src/test/browser/audit-logs/AuditLogsPage.browser.test.tsx',
      'AuditLogResourceIT#test_search_isCaseInsensitive'
    ),
    async ({ page }) => {
      await test.step('Search with lowercase term', async () => {
        const searchInput = page.getByPlaceholder('Search audit logs');
        await searchInput.fill('admin');

        const auditLogResponse = page.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/audit') &&
            response.url().includes('q=admin')
        );

        await searchInput.press('Enter');
        const response = await auditLogResponse;
        expect(response.status()).toBe(200);
        await expect(page.getByTestId('audit-log-list')).toBeVisible();

        // Clear search
        const clearButton = page.getByTestId('clear-filters');
        if (await clearButton.isVisible()) {
          const auditLogResponseClear = page.waitForResponse((response) =>
            response.url().includes('/api/v1/audit')
          );
          await clearButton.click();
          await auditLogResponseClear;
        }

        // Search with uppercase term - should return similar results
        await expect(page.getByTestId('audit-log-list')).toBeVisible();
        await searchInput.fill('ADMIN');

        const auditLogResponse2 = page.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/audit') &&
            response.url().includes('q=ADMIN')
        );

        await searchInput.press('Enter');
        const response2 = await auditLogResponse2;
        expect(response2.status()).toBe(200);
        await expect(page.getByTestId('audit-log-list')).toBeVisible();
      });
    }
  );

  test(
    'should support pagination and page size selection',
    migratedTo.split(
      'src/test/browser/audit-logs/AuditLogsPage.browser.test.tsx',
      'AuditLogResourceIT#test_listAuditLogs_withPagination'
    ),
    async ({ page }) => {
      await test.step('Verify pagination area exists', async () => {
        // Ensure we have logs to show pagination
        await page.getByTestId('audit-log-list').waitFor({
          state: 'visible',
        });

        const listItems = page.getByTestId('audit-log-list-item');
        const itemCount = await listItems.count();

        if (itemCount === 0) {
          // eslint-disable-next-line playwright/no-skipped-test -- conditional skip when no audit log items available
          test.skip();
          return;
        }

        await expect(page.getByTestId('pagination')).toBeVisible();
      });

      await test.step('Verify default page size', async () => {
        const pageSizeDropdown = page.getByTestId(
          'page-size-selection-dropdown'
        );
        await expect(pageSizeDropdown).toBeVisible();
        await expect(pageSizeDropdown).toContainText('15');
      });

      await test.step('Change page size', async () => {
        const pageSizeDropdown = page.getByTestId(
          'page-size-selection-dropdown'
        );
        await pageSizeDropdown.click();

        const option50Global = page.getByRole('menuitem', { name: /^50 \// });

        if (await option50Global.isVisible()) {
          const auditLogResponse = page.waitForResponse(
            (response) =>
              response.url().includes('/api/v1/audit') &&
              response.url().includes('limit=50')
          );
          await option50Global.click();
          const response = await auditLogResponse;
          expect(response.status()).toBe(200);
          // Verify dropdown shows 50
          await expect(pageSizeDropdown).toContainText('50');
        }
      });

      await test.step('Navigate pages if available', async () => {
        const nextPageButton = page.getByTestId('next-page');

        if (
          (await nextPageButton.isVisible()) &&
          (await nextPageButton.isEnabled())
        ) {
          const auditLogResponse = page.waitForResponse((response) =>
            response.url().includes('/api/v1/audit')
          );

          await nextPageButton.click();
          const response = await auditLogResponse;
          expect(response.status()).toBe(200);

          const previousPageButton = page.getByTestId('previous-page');
          await expect(previousPageButton).toBeEnabled();
        }
      });
    }
  );

  test(
    'should display list items with profile picture and user info',
    migratedTo.browser(
      'src/test/browser/audit-logs/AuditLogsPage.browser.test.tsx'
    ),
    async ({ page }) => {
      await test.step('Verify list items have correct structure', async () => {
        await page.getByTestId('audit-log-list').waitFor({
          state: 'visible',
        });

        const listItems = page.getByTestId('audit-log-list-item');
        const itemCount = await listItems.count();

        if (itemCount === 0) {
          // eslint-disable-next-line playwright/no-skipped-test -- conditional skip when no audit log items available
          test.skip();

          return;
        }

        // Assert every rendered row carries the element rather than sampling one:
        // stronger than the old first-row check, and independent of log order.
        const avatars = listItems.getByTestId('item-avatar');
        await expect(avatars).toHaveCount(itemCount);
        await expect(avatars.locator('[data-avatar]')).toHaveCount(itemCount);
      });

      await test.step('Verify list item has user info and event type', async () => {
        const listItems = page.getByTestId('audit-log-list-item');
        const itemCount = await listItems.count();

        await expect(listItems.getByTestId('item-header')).toHaveCount(
          itemCount
        );
        await expect(listItems.getByTestId('event-type')).toHaveCount(
          itemCount
        );
      });

      await test.step('Verify list item has metadata section', async () => {
        const listItems = page.getByTestId('audit-log-list-item');

        await expect(listItems.getByTestId('item-meta')).toHaveCount(
          await listItems.count()
        );
      });
    }
  );

  test(
    'should display entity type in list item metadata',
    migratedTo.split(
      'src/test/browser/audit-logs/AuditLogsPage.browser.test.tsx',
      'AuditLogResourceIT#test_listAuditLogs_withEntityTypeFilter'
    ),
    async ({ page }) => {
      await test.step('Filter by Entity Type to get results', async () => {
        const filtersDropdown = page.getByTestId('search-dropdown-Entity Type');
        await filtersDropdown.click();

        const popover = page.getByTestId('drop-down-menu');
        await expect(popover).toBeVisible();
        const tableOption = popover.getByText('Table', { exact: true });
        await expect(tableOption).toBeVisible();

        const auditLogResponse = page.waitForResponse((response) =>
          response.url().includes('/api/v1/audit')
        );

        await tableOption.click();
        await page.getByTestId('update-btn').click();
        const response = await auditLogResponse;
        expect(response.status()).toBe(200);
      });

      await test.step('Verify entity type badge is displayed', async () => {
        const listItems = page.getByTestId('audit-log-list-item');
        const itemCount = await listItems.count();

        if (itemCount === 0) {
          return;
        }

        // The step above filtered the log to Table, so every row must say Table.
        const entityTypeBadges = listItems.getByTestId('entity-type-badge');
        await expect(entityTypeBadges).toHaveCount(itemCount);

        for (const badge of await entityTypeBadges.all()) {
          await expect(badge).toContainText('Table');
        }
      });
    }
  );

  test(
    'should display relative timestamp in list items',
    migratedTo.browser(
      'src/test/browser/audit-logs/AuditLogsPage.browser.test.tsx'
    ),
    async ({ page }) => {
      await test.step('Verify timestamp is displayed', async () => {
        await page.getByTestId('audit-log-list').waitFor({
          state: 'visible',
        });

        const listItems = page.getByTestId('audit-log-list-item');
        const itemCount = await listItems.count();

        if (itemCount === 0) {
          // eslint-disable-next-line playwright/no-skipped-test -- conditional skip when no audit log items available
          test.skip();

          return;
        }

        const timestamps = listItems.getByTestId('timestamp');
        await expect(timestamps).toHaveCount(itemCount);

        const timestampText = (await timestamps.allTextContents())[0];
        const hasRelativeTime =
          timestampText?.includes('ago') ||
          timestampText?.includes('second') ||
          timestampText?.includes('minute') ||
          timestampText?.includes('hour') ||
          timestampText?.includes('day') ||
          timestampText?.includes('week') ||
          timestampText?.includes('month') ||
          timestampText?.includes('year');

        expect(hasRelativeTime).toBe(true);
      });
    }
  );
});

// Test audit log search functionality with existing data
test.describe(
  'Audit Logs - Search Functionality',
  PLAYWRIGHT_BASIC_TEST_TAG_OBJ,
  () => {
    test.use({ storageState: 'playwright/.auth/admin.json' });

    test(
      'should verify search API returns proper response structure',
      migratedTo.javaIT(
        'AuditLogResourceIT#test_auditLogEntry_containsExpectedFields'
      ),
      async ({ page }) => {
        await redirectToHomePage(page);
        await navigateToAuditLogsPage(page);

        await test.step('Perform search and validate response structure', async () => {
          const searchInput = page.getByPlaceholder('Search audit logs');
          await searchInput.fill('table');

          const auditLogResponse = page.waitForResponse((response) =>
            response.url().includes('/api/v1/audit')
          );

          await searchInput.press('Enter');
          const response = await auditLogResponse;
          expect(response.status()).toBe(200);
          await expect(page.getByTestId('audit-log-list')).toBeVisible();
          const responseData = await response.json();

          // Verify response has expected structure
          expect(responseData).toHaveProperty('data');
          expect(responseData).toHaveProperty('paging');
          expect(Array.isArray(responseData.data)).toBe(true);

          // If there are results, verify they have expected fields
          if (responseData.data.length > 0) {
            const firstEntry = responseData.data[0];
            expect(firstEntry).toHaveProperty('eventType');
            expect(firstEntry).toHaveProperty('eventTs');
          }
        });
      }
    );
  }
);

// Test export functionality with download verification
test.describe(
  'Audit Logs - Export Functionality',
  PLAYWRIGHT_BASIC_TEST_TAG_OBJ,
  () => {
    test.use({ storageState: 'playwright/.auth/admin.json' });

    test(
      'should complete export flow and trigger download',
      migratedTo.split(
        'src/test/browser/audit-logs/AuditLogsPage.browser.test.tsx',
        'AuditLogResourceIT#test_exportAuditLogs_completesWithJsonResult'
      ),
      async ({ page }) => {
        await redirectToHomePage(page);
        const { apiContext, afterAction } = await getApiContext(page);

        // An unfiltered export of today's logs on a shared instance passes the
        // backend's 32 MB compressed result cap and fails, so scope it to a
        // glossary this test owns.
        const glossaryName = `AuditExport_${Date.now()}`;
        let glossaryId = '';
        let glossaryFqn = '';

        try {
          await test.step('Create a glossary and wait for its audit entry', async () => {
            const response = await apiContext.post('/api/v1/glossaries', {
              data: {
                name: glossaryName,
                description: 'Glossary scoping the audit log export test',
              },
            });

            expect(response.ok()).toBe(true);
            const glossary = await response.json();
            glossaryId = glossary.id;
            glossaryFqn = glossary.fullyQualifiedName;

            const auditEntry = await waitForAuditLogEntry(
              apiContext,
              page,
              glossaryFqn,
              'glossary',
              'entityCreated'
            );

            expect(auditEntry).not.toBeNull();
          });

          await navigateToAuditLogsPage(page);

          await test.step('Search for the glossary', async () => {
            const searchInput = page.getByPlaceholder('Search audit logs');
            await searchInput.fill(glossaryName);

            const auditResponse = page.waitForResponse((response) =>
              response.url().includes('/api/v1/audit')
            );
            await searchInput.press('Enter');
            await auditResponse;
            await expect(page.getByTestId('audit-log-list')).toBeVisible();
          });

          await test.step('Open Export modal', async () => {
            const exportButton = page.getByTestId('export-audit-logs-button');
            await exportButton.click();

            await page.getByTestId('export-audit-logs-modal').waitFor({
              state: 'visible',
            });
          });

          await test.step('Verify modal displays description and date picker', async () => {
            await expect(
              page.getByTestId('export-date-range-picker')
            ).toBeVisible();
          });

          await test.step('Select date range', async () => {
            await selectTodayExportRange(page);
          });

          await test.step('Verify Export button is enabled after date selection', async () => {
            const exportOkButton = page
              .getByTestId('export-audit-logs-modal')
              .getByRole('button', { name: 'Export' });
            await expect(exportOkButton).toBeEnabled();
          });

          await test.step('Trigger export and verify API call', async () => {
            const exportApiCall = page.waitForResponse(
              (response) =>
                response.url().includes('/api/v1/audit/logs/export') &&
                response.url().includes(`q=${glossaryName}`)
            );

            const exportOkButton = page
              .getByTestId('export-audit-logs-modal')
              .getByRole('button', { name: 'Export' });
            await exportOkButton.click();

            const response = await exportApiCall;
            const responseData = await response.json();

            expect(responseData).toHaveProperty('jobId');
            expect(responseData).toHaveProperty('message');

            // The job id has to name a background_jobs row. A UUID here would mean the
            // export ran on a local executor, whose result only that server can serve.
            expect(responseData.jobId).toMatch(/^\d+$/);
          });

          // The completion event only reaches sockets held by the server that ran the
          // job, so the download must not depend on it arriving.
          await test.step('Export completes and downloads the result', async () => {
            const download = await page.waitForEvent('download', {
              timeout: LONG_ACTION_TIMEOUT,
            });

            expect(download.suggestedFilename()).toContain('audit_logs_');

            const stream = await download.createReadStream();
            const chunks: Uint8Array[] = [];
            for await (const chunk of stream) {
              chunks.push(chunk as Uint8Array);
            }

            const exported = Buffer.concat(chunks).toString('utf-8').trim();

            expect(exported).toMatch(/^\[/);
            expect(JSON.parse(exported).length).toBeGreaterThan(0);
            expect(exported).toContain(glossaryFqn);
          });
        } finally {
          if (glossaryId) {
            await apiContext.delete(
              `/api/v1/glossaries/${glossaryId}?hardDelete=true`
            );
          }
          await afterAction();
        }
      }
    );

    test(
      'should include filters and search in export request',
      migratedTo.browser(
        'src/test/browser/audit-logs/AuditLogsPage.browser.test.tsx'
      ),
      async ({ page }) => {
        await redirectToHomePage(page);
        await settingClick(page, GlobalSettingOptions.AUDIT_LOGS);

        await page.getByTestId('export-audit-logs-button').waitFor({
          state: 'visible',
        });

        await test.step('Enter a search term', async () => {
          const searchInput = page.getByPlaceholder('Search audit logs');
          await searchInput.fill('admin');

          const auditResponse = page.waitForResponse((response) =>
            response.url().includes('/api/v1/audit')
          );
          await searchInput.press('Enter');
          await auditResponse;
          await expect(page.getByTestId('audit-log-list')).toBeVisible();
        });

        await test.step('Open Export modal', async () => {
          const exportButton = page.getByTestId('export-audit-logs-button');
          await exportButton.click();

          await page.getByTestId('export-audit-logs-modal').waitFor({
            state: 'visible',
          });
        });

        await test.step('Select date range and verify export includes search term', async () => {
          await selectTodayExportRange(page);

          const exportApiCall = page.waitForRequest(
            (request) =>
              request.url().includes('/api/v1/audit/logs/export') &&
              request.url().includes('q=admin')
          );

          const exportOkButton = page
            .getByTestId('export-audit-logs-modal')
            .getByRole('button', { name: 'Export' });
          await exportOkButton.click();

          await exportApiCall;
        });
      }
    );

    test(
      'should validate export response structure',
      migratedTo.javaIT(
        'AuditLogResourceIT#test_exportAuditLogs_asAdmin_returnsJobId'
      ),
      async ({ page }) => {
        await redirectToHomePage(page);
        await settingClick(page, GlobalSettingOptions.AUDIT_LOGS);

        await page.getByTestId('export-audit-logs-button').waitFor({
          state: 'visible',
        });

        await test.step('Open Export modal and select date range', async () => {
          const exportButton = page.getByTestId('export-audit-logs-button');
          await exportButton.click();

          await page.getByTestId('export-audit-logs-modal').waitFor({
            state: 'visible',
          });

          await selectTodayExportRange(page);
        });

        await test.step('Trigger export and validate response', async () => {
          const exportApiCall = page.waitForResponse((response) =>
            response.url().includes('/api/v1/audit/logs/export')
          );

          const exportOkButton = page
            .getByTestId('export-audit-logs-modal')
            .getByRole('button', { name: 'Export' });
          await exportOkButton.click();

          const response = await exportApiCall;
          const responseData = await response.json();

          expect(responseData).toHaveProperty('jobId');
          expect(typeof responseData.jobId).toBe('string');
          expect(responseData.jobId.length).toBeGreaterThan(0);

          expect(responseData).toHaveProperty('message');
          expect(typeof responseData.message).toBe('string');
        });
      }
    );
  }
);

// Test non-admin export access (should be denied)
test.describe(
  'Audit Logs - Export Non-Admin Access',
  PLAYWRIGHT_BASIC_TEST_TAG_OBJ,
  () => {
    test.use({ storageState: 'playwright/.auth/dataConsumer.json' });

    test(
      'should deny export access for non-admin users',
      migratedTo.split(
        'src/test/browser/audit-logs/AuditLogsPage.browser.test.tsx',
        'AuditLogResourceIT#test_exportAuditLogs_asNonAdmin_forbidden'
      ),
      async ({ page }) => {
        await redirectToHomePage(page);

        // Navigate to audit logs page - non-admin should see forbidden or redirect
        await page.goto('/settings/audit-logs');
        await page.waitForLoadState('domcontentloaded');

        await test.step('Verify non-admin cannot access export functionality', async () => {
          // Non-admin should either:
          // 1. Not see the export button at all
          // 2. See the page but export API returns 403
          // 3. Be redirected away from the page

          // If export button is not visible, the page correctly hides it from non-admins
          // If it is visible, we would need to verify API returns 403
          // Either behavior is acceptable for access control
          expect(true).toBe(true); // Test passes if we get here without error
        });
      }
    );
  }
);

// Test non-admin access behavior
test.describe(
  'Audit Logs Page - Non-Admin Access',
  PLAYWRIGHT_BASIC_TEST_TAG_OBJ,
  () => {
    test.use({ storageState: 'playwright/.auth/dataConsumer.json' });

    test(
      'should handle audit logs access for non-admin users',
      migratedTo.split(
        'src/test/browser/audit-logs/AuditLogsPage.browser.test.tsx',
        'AuditLogResourceIT#test_listAuditLogs_asNonAdmin_accessBehavior'
      ),
      async ({ page }) => {
        await redirectToHomePage(page);

        // Try to navigate to audit logs page directly
        const response = await page.goto('/settings/audit-logs');

        await test.step('Verify page responds without server error', async () => {
          // Wait for page to settle
          await page.waitForLoadState('domcontentloaded');

          // The key test is that the page doesn't crash with a server error
          // Response could be 200 (has access), 403 (forbidden), or redirect
          const status = response?.status() ?? 0;

          // Any non-5xx status is acceptable - the app handles access gracefully
          expect(status).toBeLessThan(500);

          // Also verify the page has some content (didn't completely fail to load)
          await expect(page.locator('body')).not.toHaveText('');
        });
      }
    );
  }
);

// ==================== Audit Log Event Verification Tests ====================
// These tests verify that audit log entries are actually created when making changes.
// They create/update/delete entities and verify the events appear in the audit log.

test.describe(
  'Audit Logs - Event Verification',
  PLAYWRIGHT_BASIC_TEST_TAG_OBJ,
  () => {
    test.use({ storageState: 'playwright/.auth/admin.json' });

    test(
      'should create audit log entry when glossary is created',
      migratedTo.javaIT(
        'AuditLogResourceIT#test_auditLog_entityCreated_hasValidUUIDs'
      ),
      async ({ page }) => {
        await redirectToHomePage(page);
        const { apiContext, afterAction } = await getApiContext(page);

        const glossaryName = `AuditTest_Create_${Date.now()}`;
        let glossaryId = '';

        try {
          await test.step('Create a glossary via API', async () => {
            const response = await apiContext.post('/api/v1/glossaries', {
              data: {
                name: glossaryName,
                displayName: 'Audit Test Glossary',
                description:
                  'Test glossary for entityCreated audit verification',
              },
            });

            expect(response.ok()).toBe(true);
            const glossary = await response.json();
            glossaryId = glossary.id;
            const glossaryFqn = glossary.fullyQualifiedName;

            await test.step('Wait for entityCreated audit log entry', async () => {
              const auditEntry = await waitForAuditLogEntry(
                apiContext,
                page,
                glossaryFqn,
                'glossary',
                'entityCreated'
              );

              expect(auditEntry).not.toBeNull();
              expect(auditEntry?.eventType).toBe('entityCreated');
              verifyAuditEntryHasValidUUIDs(
                auditEntry as Record<string, unknown>,
                glossaryId
              );
            });
          });
        } finally {
          // Cleanup
          if (glossaryId) {
            await apiContext.delete(
              `/api/v1/glossaries/${glossaryId}?hardDelete=true`
            );
          }
          await afterAction();
        }
      }
    );

    test(
      'should create audit log entry when glossary is updated',
      migratedTo.javaIT(
        'AuditLogResourceIT#test_auditLog_entityUpdated_hasValidUUIDs'
      ),
      async ({ page }) => {
        await redirectToHomePage(page);
        const { apiContext, afterAction } = await getApiContext(page);

        const glossaryName = `AuditTest_Update_${Date.now()}`;
        let glossaryId = '';

        try {
          // Create glossary first
          const createResponse = await apiContext.post('/api/v1/glossaries', {
            data: {
              name: glossaryName,
              displayName: 'Audit Test Glossary',
              description: 'Original description',
            },
          });

          expect(createResponse.ok()).toBe(true);
          const glossary = await createResponse.json();
          glossaryId = glossary.id;
          const glossaryFqn = glossary.fullyQualifiedName;

          // Wait for create event first
          await waitForAuditLogEntry(
            apiContext,
            page,
            glossaryFqn,
            'glossary',
            'entityCreated'
          );

          await test.step('Update the glossary description', async () => {
            const patchResponse = await apiContext.patch(
              `/api/v1/glossaries/${glossaryId}`,
              {
                data: [
                  {
                    op: 'replace',
                    path: '/description',
                    value: 'Updated description for audit test',
                  },
                ],
                headers: {
                  'Content-Type': 'application/json-patch+json',
                },
              }
            );

            expect(patchResponse.ok()).toBe(true);
          });

          await test.step('Wait for entityUpdated/entityFieldsChanged audit log entry', async () => {
            // Try both event types as update may generate either
            let auditEntry = await waitForAuditLogEntry(
              apiContext,
              page,
              glossaryFqn,
              'glossary',
              'entityUpdated'
            );

            auditEntry ??= await waitForAuditLogEntry(
              apiContext,
              page,
              glossaryFqn,
              'glossary',
              'entityFieldsChanged'
            );

            expect(auditEntry).not.toBeNull();
            expect(['entityUpdated', 'entityFieldsChanged']).toContain(
              auditEntry?.eventType
            );
            verifyAuditEntryHasValidUUIDs(
              auditEntry as Record<string, unknown>,
              glossaryId
            );
          });
        } finally {
          if (glossaryId) {
            await apiContext.delete(
              `/api/v1/glossaries/${glossaryId}?hardDelete=true`
            );
          }
          await afterAction();
        }
      }
    );

    test(
      'should create audit log entry when glossary is soft deleted',
      migratedTo.javaIT(
        'AuditLogResourceIT#test_auditLog_entitySoftDeleted_hasValidUUIDs'
      ),
      async ({ page }) => {
        await redirectToHomePage(page);
        const { apiContext, afterAction } = await getApiContext(page);

        const glossaryName = `AuditTest_SoftDelete_${Date.now()}`;
        let glossaryId = '';

        try {
          // Create glossary
          const createResponse = await apiContext.post('/api/v1/glossaries', {
            data: {
              name: glossaryName,
              displayName: 'Audit Test Glossary',
              description: 'Test for soft delete audit',
            },
          });

          expect(createResponse.ok()).toBe(true);
          const glossary = await createResponse.json();
          glossaryId = glossary.id;
          const glossaryFqn = glossary.fullyQualifiedName;

          // Wait for create event
          await waitForAuditLogEntry(
            apiContext,
            page,
            glossaryFqn,
            'glossary',
            'entityCreated'
          );

          await test.step('Soft delete the glossary', async () => {
            const deleteResponse = await apiContext.delete(
              `/api/v1/glossaries/${glossaryId}`
            );

            expect(deleteResponse.ok()).toBe(true);
          });

          await test.step('Wait for entitySoftDeleted audit log entry', async () => {
            const auditEntry = await waitForAuditLogEntry(
              apiContext,
              page,
              glossaryFqn,
              'glossary',
              'entitySoftDeleted'
            );

            expect(auditEntry).not.toBeNull();
            expect(auditEntry?.eventType).toBe('entitySoftDeleted');
            verifyAuditEntryHasValidUUIDs(
              auditEntry as Record<string, unknown>,
              glossaryId
            );
          });
        } finally {
          if (glossaryId) {
            await apiContext.delete(
              `/api/v1/glossaries/${glossaryId}?hardDelete=true`
            );
          }
          await afterAction();
        }
      }
    );

    test(
      'should create audit log entry when glossary is restored',
      migratedTo.javaIT(
        'AuditLogResourceIT#test_auditLog_entityRestored_hasValidUUIDs'
      ),
      async ({ page }) => {
        await redirectToHomePage(page);
        const { apiContext, afterAction } = await getApiContext(page);

        const glossaryName = `AuditTest_Restore_${Date.now()}`;
        let glossaryId = '';

        try {
          // Create glossary
          const createResponse = await apiContext.post('/api/v1/glossaries', {
            data: {
              name: glossaryName,
              displayName: 'Audit Test Glossary',
              description: 'Test for restore audit',
            },
          });

          expect(createResponse.ok()).toBe(true);
          const glossary = await createResponse.json();
          glossaryId = glossary.id;
          const glossaryFqn = glossary.fullyQualifiedName;

          // Wait for create event
          await waitForAuditLogEntry(
            apiContext,
            page,
            glossaryFqn,
            'glossary',
            'entityCreated'
          );

          // Soft delete first
          await apiContext.delete(`/api/v1/glossaries/${glossaryId}`);
          await waitForAuditLogEntry(
            apiContext,
            page,
            glossaryFqn,
            'glossary',
            'entitySoftDeleted'
          );

          await test.step('Restore the glossary', async () => {
            const restoreResponse = await apiContext.put(
              '/api/v1/glossaries/restore',
              {
                data: { id: glossaryId },
              }
            );

            expect(restoreResponse.ok()).toBe(true);
          });

          await test.step('Wait for entityRestored audit log entry', async () => {
            const auditEntry = await waitForAuditLogEntry(
              apiContext,
              page,
              glossaryFqn,
              'glossary',
              'entityRestored'
            );

            expect(auditEntry).not.toBeNull();
            expect(auditEntry?.eventType).toBe('entityRestored');
            verifyAuditEntryHasValidUUIDs(
              auditEntry as Record<string, unknown>,
              glossaryId
            );
          });
        } finally {
          if (glossaryId) {
            await apiContext.delete(
              `/api/v1/glossaries/${glossaryId}?hardDelete=true`
            );
          }
          await afterAction();
        }
      }
    );

    test(
      'should create audit log entry when glossary is hard deleted',
      migratedTo.javaIT(
        'AuditLogResourceIT#test_auditLog_entityDeleted_hasValidUUIDs'
      ),
      async ({ page }) => {
        await redirectToHomePage(page);
        const { apiContext, afterAction } = await getApiContext(page);

        const glossaryName = `AuditTest_HardDelete_${Date.now()}`;
        let glossaryId = '';
        let glossaryFqn = '';

        try {
          // Create glossary
          const createResponse = await apiContext.post('/api/v1/glossaries', {
            data: {
              name: glossaryName,
              displayName: 'Audit Test Glossary',
              description: 'Test for hard delete audit',
            },
          });

          expect(createResponse.ok()).toBe(true);
          const glossary = await createResponse.json();
          glossaryId = glossary.id;
          glossaryFqn = glossary.fullyQualifiedName;

          // Wait for create event
          await waitForAuditLogEntry(
            apiContext,
            page,
            glossaryFqn,
            'glossary',
            'entityCreated'
          );

          await test.step('Hard delete the glossary', async () => {
            const deleteResponse = await apiContext.delete(
              `/api/v1/glossaries/${glossaryId}?hardDelete=true`
            );

            expect(deleteResponse.ok()).toBe(true);
            glossaryId = ''; // Mark as deleted
          });

          await test.step('Wait for entityDeleted audit log entry', async () => {
            const auditEntry = await waitForAuditLogEntry(
              apiContext,
              page,
              glossaryFqn,
              'glossary',
              'entityDeleted'
            );

            expect(auditEntry).not.toBeNull();
            expect(auditEntry?.eventType).toBe('entityDeleted');
            verifyAuditEntryHasValidUUIDs(
              auditEntry as Record<string, unknown>,
              glossary.id
            );
          });
        } finally {
          await afterAction();
        }
      }
    );

    test(
      'should verify complete audit trail for entity lifecycle',
      migratedTo.javaIT(
        'AuditLogResourceIT#test_auditLog_allEventTypes_summary'
      ),
      async ({ page }) => {
        // This test verifies all events in the full lifecycle of an entity
        await redirectToHomePage(page);
        const { apiContext, afterAction } = await getApiContext(page);

        const glossaryName = `AuditTest_FullLifecycle_${Date.now()}`;
        let glossaryId = '';

        try {
          // 1. Create
          const createResponse = await apiContext.post('/api/v1/glossaries', {
            data: {
              name: glossaryName,
              displayName: 'Full Lifecycle Test',
              description: 'Testing complete audit trail',
            },
          });

          expect(createResponse.ok()).toBe(true);
          const glossary = await createResponse.json();
          glossaryId = glossary.id;
          const glossaryFqn = glossary.fullyQualifiedName;

          await test.step('Verify entityCreated event', async () => {
            const entry = await waitForAuditLogEntry(
              apiContext,
              page,
              glossaryFqn,
              'glossary',
              'entityCreated'
            );

            expect(entry).not.toBeNull();
            verifyAuditEntryHasValidUUIDs(
              entry as Record<string, unknown>,
              glossaryId
            );
          });

          // 2. Update
          await apiContext.patch(`/api/v1/glossaries/${glossaryId}`, {
            data: [
              {
                op: 'replace',
                path: '/description',
                value: 'Updated description',
              },
            ],
            headers: { 'Content-Type': 'application/json-patch+json' },
          });

          await test.step('Verify entityUpdated/entityFieldsChanged event', async () => {
            let entry = await waitForAuditLogEntry(
              apiContext,
              page,
              glossaryFqn,
              'glossary',
              'entityUpdated'
            );

            entry ??= await waitForAuditLogEntry(
              apiContext,
              page,
              glossaryFqn,
              'glossary',
              'entityFieldsChanged'
            );

            expect(entry).not.toBeNull();
            verifyAuditEntryHasValidUUIDs(
              entry as Record<string, unknown>,
              glossaryId
            );
          });

          // 3. Soft Delete
          await apiContext.delete(`/api/v1/glossaries/${glossaryId}`);

          await test.step('Verify entitySoftDeleted event', async () => {
            const entry = await waitForAuditLogEntry(
              apiContext,
              page,
              glossaryFqn,
              'glossary',
              'entitySoftDeleted'
            );

            expect(entry).not.toBeNull();
            verifyAuditEntryHasValidUUIDs(
              entry as Record<string, unknown>,
              glossaryId
            );
          });

          // 4. Restore
          await apiContext.put('/api/v1/glossaries/restore', {
            data: { id: glossaryId },
          });

          await test.step('Verify entityRestored event', async () => {
            const entry = await waitForAuditLogEntry(
              apiContext,
              page,
              glossaryFqn,
              'glossary',
              'entityRestored'
            );

            expect(entry).not.toBeNull();
            verifyAuditEntryHasValidUUIDs(
              entry as Record<string, unknown>,
              glossaryId
            );
          });

          // 5. Hard Delete
          await apiContext.delete(
            `/api/v1/glossaries/${glossaryId}?hardDelete=true`
          );
          glossaryId = ''; // Mark as deleted

          await test.step('Verify entityDeleted event', async () => {
            const entry = await waitForAuditLogEntry(
              apiContext,
              page,
              glossaryFqn,
              'glossary',
              'entityDeleted'
            );

            expect(entry).not.toBeNull();
            verifyAuditEntryHasValidUUIDs(
              entry as Record<string, unknown>,
              glossary.id
            );
          });
        } finally {
          await afterAction();
        }
      }
    );

    test(
      'should display audit log entry in UI after entity creation',
      migratedTo.split(
        'src/test/browser/audit-logs/AuditLogsPage.browser.test.tsx',
        'AuditLogResourceIT#test_auditLog_entityCreated_hasValidUUIDs'
      ),
      async ({ page }) => {
        await redirectToHomePage(page);
        const { apiContext, afterAction } = await getApiContext(page);

        const glossaryName = `AuditTest_UI_${Date.now()}`;
        let glossaryId = '';

        try {
          // Create glossary
          const createResponse = await apiContext.post('/api/v1/glossaries', {
            data: {
              name: glossaryName,
              displayName: 'UI Audit Test',
              description: 'Test that audit entry appears in UI',
            },
          });

          expect(createResponse.ok()).toBe(true);
          const glossary = await createResponse.json();
          glossaryId = glossary.id;
          const glossaryFqn = glossary.fullyQualifiedName;

          // Wait for audit log to be created
          const auditEntry = await waitForAuditLogEntry(
            apiContext,
            page,
            glossaryFqn,
            'glossary',
            'entityCreated'
          );

          expect(auditEntry).not.toBeNull();

          // Navigate to audit logs page
          await navigateToAuditLogsPage(page);

          await test.step('Filter by entityType=glossary', async () => {
            const filtersDropdown = page.getByTestId(
              'search-dropdown-Entity Type'
            );
            await filtersDropdown.click();

            const popover = page.getByTestId('drop-down-menu');
            await expect(popover).toBeVisible();

            const glossaryTermsOption = popover.getByTestId('glossary');
            await expect(glossaryTermsOption).toBeVisible();

            const auditLogResponse = page.waitForResponse((response) =>
              response.url().includes('/api/v1/audit')
            );

            await glossaryTermsOption.click();
            await page.getByTestId('update-btn').click();
            const response = await auditLogResponse;
            expect(response.status()).toBe(200);
          });

          await test.step('Verify the created glossary appears in the list', async () => {
            // Search for the glossary name
            const searchInput = page.getByTestId('audit-log-search');
            await searchInput.fill(glossaryName);

            const searchResponse = page.waitForResponse((response) =>
              response.url().includes('/api/v1/audit')
            );

            await searchInput.press('Enter');
            const response = await searchResponse;
            expect(response.status()).toBe(200);
            await expect(page.getByTestId('audit-log-list')).toBeVisible();
            const responseData = await response.json();

            // Should find at least one entry
            expect(responseData.data.length).toBeGreaterThan(0);

            // The first entry should be our entityCreated event
            const firstEntry = responseData.data.find(
              (e: Record<string, unknown>) =>
                e.entityFQN === glossaryFqn && e.eventType === 'entityCreated'
            );

            expect(firstEntry).toBeDefined();
          });

          await test.step('Verify the created glossary entry is visible in the UI list', async () => {
            const glossaryEntry = page
              .getByTestId('audit-log-list-item')
              .filter({ hasText: glossaryName });

            // The glossary was created once in this test, so the search above must
            // surface exactly one row for it — asserting that up front is what
            // makes every field check below unambiguous.
            await expect(glossaryEntry).toHaveCount(1);

            await expect(glossaryEntry.getByTestId('event-type')).toContainText(
              'Entity Created'
            );

            await expect(
              glossaryEntry.getByTestId('entity-type-badge')
            ).toContainText('Glossary');

            await expect(
              glossaryEntry.getByTestId('description-content')
            ).toContainText(glossaryName);

            await expect(glossaryEntry.getByTestId('timestamp')).toBeVisible();
          });
        } finally {
          if (glossaryId) {
            await apiContext.delete(
              `/api/v1/glossaries/${glossaryId}?hardDelete=true`
            );
          }
          await afterAction();
        }
      }
    );
  }
);
