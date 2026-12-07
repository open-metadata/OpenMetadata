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

import { DOMAIN_TAGS } from '../../../constant/config';
import { migratedTo } from '../../../constant/migration';
import {
  ENTITY_TYPE_OPTIONS,
  FILTER_LABELS,
  TEST_PLATFORM_OPTIONS,
} from '../../../constant/testDefinitionFilter';
import { expect, test } from '../../../support/fixtures/base';
import { waitForAllLoadersToDisappear } from '../../../utils/entity';
import {
  closeFilterDropdown,
  navigateToTestLibrary,
  openFilterDropdown,
  toggleFilter,
} from '../../../utils/testDefinitionFilter';

test.use({ storageState: 'playwright/.auth/admin.json' });

test.describe(
  'Test Definition Filters',
  { tag: `${DOMAIN_TAGS.OBSERVABILITY}:Test_Library` },
  () => {
    test.beforeEach(async ({ page }) => {
      await navigateToTestLibrary(page);
    });

    test(
      'should filter test definitions with single-select filters',
      migratedTo.browser(
        'src/test/browser/data-quality/test-library/TestLibraryListing.browser.test.tsx'
      ),
      async ({ page }) => {
        test.slow();
        await test.step('Select entity type filter', async () => {
          const apiResponsePromise = page.waitForResponse(
            (response) =>
              response.url().includes('/api/v1/dataQuality/testDefinitions') &&
              response.url().includes('entityType=TABLE')
          );

          await toggleFilter(
            page,
            FILTER_LABELS.ENTITY_TYPE,
            ENTITY_TYPE_OPTIONS.TABLE
          );

          const response = await apiResponsePromise;
          expect(response.status()).toBe(200);

          expect(page.url()).toContain('entityType=TABLE');

          await expect(page.getByTestId('test-definition-table')).toBeVisible();
        });

        await test.step('Verify radio button is checked', async () => {
          await openFilterDropdown(page, FILTER_LABELS.ENTITY_TYPE);

          await expect(page.getByTestId('TABLE')).toHaveAttribute(
            'aria-checked',
            'true'
          );

          await closeFilterDropdown(page);
        });

        await test.step('Change filter selection', async () => {
          await openFilterDropdown(page, FILTER_LABELS.ENTITY_TYPE);

          const columnOption = page.getByTestId(ENTITY_TYPE_OPTIONS.COLUMN);
          await expect(columnOption).toBeVisible();

          const updateResponse = page.waitForResponse((response) =>
            response.url().includes('entityType=COLUMN')
          );

          await columnOption.click();

          const updateBtn = page.getByTestId('update-btn');
          await updateBtn.click();

          await updateResponse;
          await waitForAllLoadersToDisappear(page);

          expect(page.url()).toContain('entityType=COLUMN');
          expect(page.url()).not.toContain('entityType=TABLE');
        });

        await test.step('Verify previous selection is cleared', async () => {
          await openFilterDropdown(page, FILTER_LABELS.ENTITY_TYPE);

          await expect(page.getByTestId('TABLE')).toHaveAttribute(
            'aria-checked',
            'false'
          );

          await expect(page.getByTestId('COLUMN')).toHaveAttribute(
            'aria-checked',
            'true'
          );

          await closeFilterDropdown(page);
        });
      }
    );

    test(
      'should restore and persist filters from URL',
      migratedTo.browser(
        'src/test/browser/data-quality/test-library/TestLibraryListing.browser.test.tsx'
      ),
      async ({ page }) => {
        test.slow();
        await test.step('Load page with URL parameters', async () => {
          await page.goto(
            '/test-library?entityType=TABLE&testPlatforms=OpenMetadata',
            { waitUntil: 'domcontentloaded' }
          );
          await waitForAllLoadersToDisappear(page);

          expect(page.url()).toContain('entityType=TABLE');
          expect(page.url()).toContain('testPlatforms=OpenMetadata');
        });

        await test.step('Verify filters are pre-selected', async () => {
          await openFilterDropdown(page, FILTER_LABELS.ENTITY_TYPE);

          await expect(page.getByTestId('TABLE')).toHaveAttribute(
            'aria-checked',
            'true'
          );

          await closeFilterDropdown(page);

          await openFilterDropdown(page, FILTER_LABELS.TEST_PLATFORMS);

          await expect(page.getByTestId('OpenMetadata')).toHaveAttribute(
            'aria-checked',
            'true'
          );

          await closeFilterDropdown(page);
        });

        await test.step('Verify persistence through browser navigation', async () => {
          await page.goBack({ waitUntil: 'domcontentloaded' });
          await waitForAllLoadersToDisappear(page);

          expect(page.url()).not.toContain('entityType');
          expect(page.url()).not.toContain('testPlatforms');

          await page.goForward({ waitUntil: 'domcontentloaded' });
          await waitForAllLoadersToDisappear(page);

          expect(page.url()).toContain('entityType=TABLE');
          expect(page.url()).toContain('testPlatforms=OpenMetadata');
        });
      }
    );

    test(
      'should handle filter UI interactions correctly',
      migratedTo.browser(
        'src/test/browser/data-quality/test-library/TestLibraryListing.browser.test.tsx'
      ),
      async ({ page }) => {
        await test.step('Verify radio button rendering', async () => {
          await openFilterDropdown(page, FILTER_LABELS.ENTITY_TYPE);

          const tableRow = page.getByTestId('TABLE');
          await expect(tableRow).toBeVisible();
          // Single-select renders radio semantics on the menu row itself.
          await expect(tableRow).toHaveRole('menuitemradio');

          await closeFilterDropdown(page);
        });

        await test.step('Test toggle selection behavior', async () => {
          await openFilterDropdown(page, FILTER_LABELS.ENTITY_TYPE);

          const tableOption = page.getByTestId(ENTITY_TYPE_OPTIONS.TABLE);
          await expect(tableOption).toBeVisible();
          await tableOption.click();

          await expect(page.getByTestId('TABLE')).toHaveAttribute(
            'aria-checked',
            'true'
          );

          await tableOption.click();

          await expect(page.getByTestId('TABLE')).toHaveAttribute(
            'aria-checked',
            'false'
          );

          await closeFilterDropdown(page);
        });

        await test.step('Verify update button and dropdown closing', async () => {
          await openFilterDropdown(page, FILTER_LABELS.ENTITY_TYPE);

          const tableOption = page.getByTestId(ENTITY_TYPE_OPTIONS.TABLE);
          await tableOption.click();

          const updateBtn = page.getByTestId('update-btn');
          await expect(updateBtn).toBeVisible();
          await expect(updateBtn).toBeEnabled();

          const updateResponse = page.waitForResponse((response) =>
            response.url().includes('/api/v1/dataQuality/testDefinitions')
          );

          await updateBtn.click();

          await updateResponse;
          await waitForAllLoadersToDisappear(page);

          await expect(page.getByTestId('drop-down-menu')).not.toBeVisible();

          expect(page.url()).toContain('entityType=TABLE');
        });

        await test.step('Verify no clear all button in single-select mode', async () => {
          await openFilterDropdown(page, FILTER_LABELS.ENTITY_TYPE);

          const clearButton = page.getByTestId('clear-button');
          await expect(clearButton).not.toBeVisible();

          await closeFilterDropdown(page);
        });
      }
    );

    test(
      'should handle multiple filter operations',
      migratedTo.browser(
        'src/test/browser/data-quality/test-library/TestLibraryListing.browser.test.tsx'
      ),
      async ({ page }) => {
        await test.step('Apply first filter', async () => {
          await toggleFilter(
            page,
            FILTER_LABELS.ENTITY_TYPE,
            ENTITY_TYPE_OPTIONS.COLUMN
          );
          expect(page.url()).toContain('entityType=COLUMN');
        });

        await test.step('Apply second filter', async () => {
          await toggleFilter(
            page,
            FILTER_LABELS.TEST_PLATFORMS,
            TEST_PLATFORM_OPTIONS.OPENMETADATA
          );

          expect(page.url()).toContain('entityType=COLUMN');
          expect(page.url()).toContain('testPlatforms=OpenMetadata');
        });

        await test.step('Remove first filter', async () => {
          await toggleFilter(
            page,
            FILTER_LABELS.ENTITY_TYPE,
            ENTITY_TYPE_OPTIONS.COLUMN
          );

          expect(page.url()).not.toContain('entityType=COLUMN');
          expect(page.url()).toContain('testPlatforms=OpenMetadata');
        });

        await test.step('Remove second filter', async () => {
          await toggleFilter(
            page,
            FILTER_LABELS.TEST_PLATFORMS,
            TEST_PLATFORM_OPTIONS.OPENMETADATA
          );

          expect(page.url()).not.toContain('entityType');
          expect(page.url()).not.toContain('testPlatforms');
        });
      }
    );

    test(
      'should make correct API calls and show filtered results',
      migratedTo.split(
        'src/test/browser/data-quality/test-library/TestLibraryListing.browser.test.tsx',
        'TestDefinitionResourceIT#list_entityTypeFilterIsCaseInsensitive_200_OK'
      ),
      async ({ page }) => {
        await test.step('Apply filter and validate API', async () => {
          const apiResponsePromise = page.waitForResponse(
            (response) =>
              response.url().includes('/api/v1/dataQuality/testDefinitions') &&
              response.url().includes('entityType=TABLE')
          );

          await toggleFilter(
            page,
            FILTER_LABELS.ENTITY_TYPE,
            ENTITY_TYPE_OPTIONS.TABLE
          );

          const response = await apiResponsePromise;
          expect(response.status()).toBe(200);

          const responseData = await response.json();
          expect(responseData.data).toBeDefined();

          const tableTestDefinitions = responseData.data.filter(
            (def: { entityType: string }) =>
              def.entityType === ENTITY_TYPE_OPTIONS.TABLE
          );

          expect(tableTestDefinitions.length).toBeGreaterThan(0);
        });

        await test.step('Verify filtered results in UI', async () => {
          await expect(page.getByTestId('test-definition-table')).toBeVisible();

          const rows = await page.locator('table tbody tr').count();
          expect(rows).toBeGreaterThan(0);
        });
      }
    );

    test(
      'should reset pagination when filters change',
      migratedTo.browser(
        'src/test/browser/data-quality/test-library/TestLibraryListing.browser.test.tsx'
      ),
      async ({ page }) => {
        await test.step('Apply initial filter', async () => {
          await toggleFilter(
            page,
            FILTER_LABELS.ENTITY_TYPE,
            ENTITY_TYPE_OPTIONS.COLUMN
          );
        });

        await test.step('Navigate to page 2 and verify pagination resets on filter change', async () => {
          await expect(page.getByTestId('pagination')).toBeVisible();

          const nextButton = page.getByTestId('next');
          await expect(nextButton).toBeEnabled();

          const nextPageResponse = page.waitForResponse(
            (response) =>
              response.url().includes('/api/v1/dataQuality/testDefinitions') &&
              response.request().method() === 'GET'
          );
          await nextButton.click();
          await nextPageResponse;
          await waitForAllLoadersToDisappear(page);

          // The URL updates asynchronously; a one-off page.url() read races it.
          await expect(page).toHaveURL(/currentPage=2/);

          await toggleFilter(
            page,
            FILTER_LABELS.ENTITY_TYPE,
            ENTITY_TYPE_OPTIONS.TABLE
          );

          await expect(page).not.toHaveURL(/currentPage=2/);
          await expect(page).toHaveURL(/entityType=TABLE/);
        });
      }
    );

    test(
      'should not revert to previous value when changing filter selection',
      migratedTo.browser(
        'src/test/browser/data-quality/test-library/TestLibraryListing.browser.test.tsx'
      ),
      async ({ page }) => {
        test.slow();

        await test.step('Select initial testPlatform filter (dbt)', async () => {
          const response = await toggleFilter(
            page,
            FILTER_LABELS.TEST_PLATFORMS,
            TEST_PLATFORM_OPTIONS.DBT
          );

          const responseData = await response.json();

          expect(page.url()).toContain('testPlatforms=dbt');
          expect(responseData.data).toBeDefined();
        });

        await test.step('Change to a different testPlatform filter (OpenMetadata)', async () => {
          await toggleFilter(
            page,
            FILTER_LABELS.TEST_PLATFORMS,
            TEST_PLATFORM_OPTIONS.OPENMETADATA
          );

          expect(page.url()).toContain('testPlatforms=OpenMetadata');
          expect(page.url()).not.toContain('testPlatforms=dbt');
        });

        await test.step('Verify the new filter persists after page reload', async () => {
          await page.reload({ waitUntil: 'domcontentloaded' });
          await waitForAllLoadersToDisappear(page);

          expect(page.url()).toContain('testPlatforms=OpenMetadata');
          expect(page.url()).not.toContain('testPlatforms=dbt');

          await openFilterDropdown(page, FILTER_LABELS.TEST_PLATFORMS);

          await expect(page.getByTestId('OpenMetadata')).toHaveAttribute(
            'aria-checked',
            'true'
          );

          await closeFilterDropdown(page);
        });

        await test.step('Change back to previous testPlatform filter (dbt)', async () => {
          await toggleFilter(
            page,
            FILTER_LABELS.TEST_PLATFORMS,
            TEST_PLATFORM_OPTIONS.DBT
          );

          expect(page.url()).toContain('testPlatforms=dbt');
          expect(page.url()).not.toContain('testPlatforms=OpenMetadata');
        });

        await test.step('Verify final selection persists', async () => {
          await openFilterDropdown(page, FILTER_LABELS.TEST_PLATFORMS);

          await expect(page.getByTestId('dbt')).toHaveAttribute(
            'aria-checked',
            'true'
          );
          expect(page.url()).toContain('testPlatforms=dbt');

          await closeFilterDropdown(page);
        });
      }
    );
  }
);
