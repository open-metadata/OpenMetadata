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
import { nestedChildrenTestData } from '../../constant/nestedColumnUpdates';
import { expect, test } from '../../support/fixtures/base';
import { createNewPage, redirectToHomePage } from '../../utils/common';
import {
  assignTagToChildren,
  removeTagsFromChildren,
  updateDescriptionForChildren,
  updateDisplayNameForEntityChildren,
} from '../../utils/entity';
import { getNestedColumnDetails } from '../../utils/nestedColumnUpdatesUtils';

test.use({ storageState: 'playwright/.auth/admin.json' });

// Each entity type's tests run in its own NestedChildren.<Type> browser test.
const NESTED_BROWSER_TEST: Record<string, string> = {
  'API Endpoint': 'ApiEndpoint',
  Container: 'Container',
  'Data Model': 'DashboardDataModel',
  File: 'File',
  'Search Index': 'SearchIndex',
  Table: 'Table',
  Topic: 'Topic',
  Worksheet: 'Worksheet',
};

for (const [
  entityType,
  { CreationClass, tabName, supportDisplayNameUpdate },
] of Object.entries(nestedChildrenTestData)) {
  test.describe(entityType, () => {
    test.describe.configure({ mode: 'default' });

    const entity = new CreationClass();
    const migrated = migratedTo.browser(
      `src/test/browser/entity-features/NestedChildren.${NESTED_BROWSER_TEST[entityType]}.browser.test.tsx`
    );

    test.beforeAll(async ({ browser }) => {
      const { apiContext, afterAction } = await createNewPage(browser);

      await entity.create(apiContext);
      await afterAction();
    });

    test.describe('Level 1 Nested Columns', () => {
      test.beforeEach(async ({ page }) => {
        await redirectToHomePage(page);
        const { level0Key, level1Key, expand } = getNestedColumnDetails(
          entityType,
          entity
        );

        await entity.visitEntityPage(page);
        if (tabName) {
          const tab = page.getByRole('tab', { name: tabName });
          await tab.waitFor({ state: 'visible' });

          await tab.click();
        }
        if (expand) {
          await expandNestedColumn(page, level0Key, level1Key);
        }
      });

      test(
        'should update nested column description immediately without page refresh',
        migrated,
        async ({ page }) => {
          const newDescription = 'Updated customer name field description';
          const { level1Key } = getNestedColumnDetails(entityType, entity);

          await expect(
            page.locator(`[data-row-key="${level1Key}"]`)
          ).toBeVisible();

          await updateDescriptionForChildren(
            page,
            newDescription,
            level1Key,
            'data-row-key',
            entity.endpoint
          );

          await expect(
            page
              .locator(`[data-row-key="${level1Key}"]`)
              .getByTestId('description')
          ).toContainText(newDescription);
        }
      );

      test(
        'should add and remove tags to nested column immediately without refresh',
        migrated,
        async ({ page }) => {
          const testTag = 'PII.Sensitive';
          const { level1Key, level2Key } = getNestedColumnDetails(
            entityType,
            entity
          );

          // Confirm against the child so an already-expanded row (Topic expands
          // its whole schema) is left open instead of being toggled shut.
          await expandNestedColumn(page, level1Key, level2Key);

          await expect(
            page.locator(`[data-row-key="${level1Key}"]`)
          ).toBeVisible();

          await assignTagToChildren({
            page,
            tag: testTag,
            rowId: level1Key,
            entityEndpoint: entity.endpoint,
          });

          await expect(
            page
              .locator(`[data-row-key="${level1Key}"]`)
              .getByTestId(`tag-${testTag}`)
          ).toBeVisible();

          await removeTagsFromChildren({
            page,
            rowId: level1Key,
            tags: [testTag],
            entityEndpoint: entity.endpoint,
          });

          await expect(
            page
              .locator(`[data-row-key="${level1Key}"]`)
              .getByTestId(`tag-${testTag}`)
          ).not.toBeVisible();
        }
      );

      if (supportDisplayNameUpdate) {
        test(
          'should update nested column displayName immediately without refresh',
          migrated,
          async ({ page }) => {
            const newDisplayName = 'Customer Full Name';
            const { level1Key, level2Key } = getNestedColumnDetails(
              entityType,
              entity
            );

            await expandNestedColumn(page, level1Key, level2Key);

            await expect(
              page.locator(`[data-row-key="${level1Key}"]`)
            ).toBeVisible();

            await updateDisplayNameForEntityChildren(
              page,
              {
                oldDisplayName: '',
                newDisplayName: newDisplayName,
              },
              level1Key,
              'data-row-key'
            );

            await expect(
              page
                .locator(`[data-row-key="${level1Key}"]`)
                .getByTestId('column-display-name')
            ).toHaveText(newDisplayName);
          }
        );
      }
    });

    test.describe('Level 2 Deeply Nested Columns', () => {
      test.beforeEach(async ({ page }) => {
        await redirectToHomePage(page);
        const { level0Key, level1Key, level2Key } = getNestedColumnDetails(
          entityType,
          entity
        );

        await entity.visitEntityPage(page);
        if (tabName) {
          const tab = page.getByRole('tab', { name: tabName });
          await tab.waitFor({ state: 'visible' });

          await tab.click();
        }
        await expandNestedColumn(page, level0Key, level1Key);
        await expandNestedColumn(page, level1Key, level2Key);
      });

      test(
        'should update nested column description immediately without page refresh',
        migrated,
        async ({ page }) => {
          const newDescription = 'Updated street address description';
          const { level2Key } = getNestedColumnDetails(entityType, entity);

          await expect(
            page.locator(`[data-row-key="${level2Key}"]`)
          ).toBeVisible();

          await updateDescriptionForChildren(
            page,
            newDescription,
            level2Key,
            'data-row-key',
            entity.endpoint
          );

          await expect(
            page
              .locator(`[data-row-key="${level2Key}"]`)
              .getByTestId('description')
          ).toContainText(newDescription);
        }
      );

      test(
        'should add and remove tags to nested column immediately without refresh',
        migrated,
        async ({ page }) => {
          const testTag = 'PII.Sensitive';
          const { level2Key } = getNestedColumnDetails(entityType, entity);

          await expect(
            page.locator(`[data-row-key="${level2Key}"]`)
          ).toBeVisible();

          await assignTagToChildren({
            page,
            tag: testTag,
            rowId: level2Key,
            entityEndpoint: entity.endpoint,
          });

          await expect(
            page
              .locator(`[data-row-key="${level2Key}"]`)
              .getByTestId(`tag-${testTag}`)
          ).toBeVisible();

          await removeTagsFromChildren({
            page,
            rowId: level2Key,
            tags: [testTag],
            entityEndpoint: entity.endpoint,
          });

          await expect(
            page
              .locator(`[data-row-key="${level2Key}"]`)
              .getByTestId(`tag-${testTag}`)
          ).not.toBeVisible();
        }
      );

      if (supportDisplayNameUpdate) {
        test(
          'should update nested column displayName immediately without refresh',
          migrated,
          async ({ page }) => {
            const newDisplayName = 'Street Full Name';
            const { level2Key } = getNestedColumnDetails(entityType, entity);

            await expect(
              page.locator(`[data-row-key="${level2Key}"]`)
            ).toBeVisible();

            await updateDisplayNameForEntityChildren(
              page,
              {
                oldDisplayName: '',
                newDisplayName: newDisplayName,
              },
              level2Key,
              'data-row-key'
            );

            await expect(
              page
                .locator(`[data-row-key="${level2Key}"]`)
                .getByTestId('column-display-name')
            ).toHaveText(newDisplayName);
          }
        );
      }
    });
  });
}

// check-click-confirm inside toPass: skips the click when the child is already
// shown (Topic auto-expands its first level, so a blind click would toggle it
// shut), and a click that lands wrong fails the confirm so the retry corrects
// it. Also absorbs the row remount and below-the-fold scroll.
const expandNestedColumn = async (
  page: Page,
  nestedColumnFqn: string,
  childKey?: string
) => {
  const childRow = childKey
    ? page.locator(`[data-row-key="${childKey}"]`)
    : undefined;
  const expandIcon = page.locator(
    `[data-row-key="${nestedColumnFqn}"] [data-testid="expand-icon"]`
  );
  await expect(async () => {
    if (childRow && (await childRow.isVisible())) {
      return;
    }
    await expandIcon.scrollIntoViewIfNeeded();
    await expandIcon.click({ timeout: 10_000 });
    if (childRow) {
      await expect(childRow).toBeVisible({ timeout: 5_000 });
    }
  }).toPass({ timeout: 60_000 });
};
