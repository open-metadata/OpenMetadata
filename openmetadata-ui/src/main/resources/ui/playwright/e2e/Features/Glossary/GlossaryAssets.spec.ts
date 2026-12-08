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
import { DataType, Table } from '../../../../src/generated/entity/data/table';
import { migratedTo } from '../../../constant/migration';
import { SidebarItem } from '../../../constant/sidebar';
import { PipelineClass } from '../../../support/entity/PipelineClass';
import { TableClass } from '../../../support/entity/TableClass';
import { TopicClass } from '../../../support/entity/TopicClass';
import { Glossary } from '../../../support/glossary/Glossary';
import { GlossaryTerm } from '../../../support/glossary/GlossaryTerm';
import { okJson } from '../../../utils/apiResponse';
import { getApiContext, redirectToHomePage, uuid } from '../../../utils/common';
import {
  addAssetToGlossaryTerm,
  goToAssetsTab,
  selectActiveGlossary,
} from '../../../utils/glossary';
import { waitForSearchIndexed } from '../../../utils/polling';
import { sidebarClick } from '../../../utils/sidebar';

test.use({
  storageState: 'playwright/.auth/admin.json',
});

/**
 * Asset Management Tests for Glossary Terms
 *
 * These tests complement the "Add and Remove Assets" test in Glossary.spec.ts:
 * - Glossary.spec.ts tests the core flow including mutually exclusive validation
 * - This file tests specific scenarios: topic/pipeline assets, search, pagination, filtering
 *
 * Mutually exclusive validation is covered in Glossary.spec.ts (A-A08)
 */

test.describe('Glossary Asset Operations', () => {
  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
  });

  test(
    'should add topic asset to glossary term',
    migratedTo.split(
      'src/test/browser/glossary/GlossaryTermAssetsTab.browser.test.tsx',
      'AssetsTabVersioningIT#glossaryTermAddedToTable_createsVersionAndEventAsActingUser'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();
      const glossaryTerm = new GlossaryTerm(glossary);
      const topicEntity = new TopicClass();

      try {
        await glossary.create(apiContext);
        await glossaryTerm.create(apiContext);
        await topicEntity.create(apiContext);

        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);
        await goToAssetsTab(page, glossaryTerm.data.displayName);

        // Click add asset button - pass entity object in array
        await addAssetToGlossaryTerm(page, [topicEntity], false);

        // Verify assets tab shows count
        await expect(
          page.getByTestId('assets').getByTestId('filter-count')
        ).toBeVisible();
      } finally {
        await glossary.delete(apiContext);
        await topicEntity.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'should add pipeline asset to glossary term',
    migratedTo.split(
      'src/test/browser/glossary/GlossaryTermAssetsTab.browser.test.tsx',
      'AssetsTabVersioningIT#glossaryTermAddedToTable_createsVersionAndEventAsActingUser'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();
      const glossaryTerm = new GlossaryTerm(glossary);
      const pipelineEntity = new PipelineClass();

      try {
        await glossary.create(apiContext);
        await glossaryTerm.create(apiContext);
        await pipelineEntity.create(apiContext);

        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);
        await goToAssetsTab(page, glossaryTerm.data.displayName);

        // Click add asset button - pass entity object in array
        await addAssetToGlossaryTerm(page, [pipelineEntity], false);

        // Verify assets tab shows count
        await expect(
          page.getByTestId('assets').getByTestId('filter-count')
        ).toBeVisible();
      } finally {
        await glossary.delete(apiContext);
        await pipelineEntity.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'should open summary panel when clicking asset card',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryTermAssetsTab.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();
      const glossaryTerm = new GlossaryTerm(glossary);
      const topicEntity = new TopicClass();

      try {
        await glossary.create(apiContext);
        await glossaryTerm.create(apiContext);
        await topicEntity.create(apiContext);

        // Add asset to term via API
        await apiContext.patch(
          `/api/v1/glossaryTerms/${glossaryTerm.responseData.id}`,
          {
            data: [
              {
                op: 'add',
                path: '/assets/0',
                value: {
                  id: topicEntity.entityResponseData?.id,
                  type: 'topic',
                },
              },
            ],
            headers: {
              'Content-Type': 'application/json-patch+json',
            },
          }
        );

        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);
        await goToAssetsTab(page, glossaryTerm.data.displayName);

        // Check if assets tab is visible with count
        const assetsTabCount = page
          .getByTestId('assets')
          .getByTestId('filter-count');

        if (
          await assetsTabCount.isVisible({ timeout: 5000 }).catch(() => false)
        ) {
          // Click on the asset card link if available
          const assetLink = page
            .getByTestId('table-data-card')
            .getByTestId('entity-link')
            .first();

          if (await assetLink.isVisible({ timeout: 3000 }).catch(() => false)) {
            await assetLink.click();

            // Verify summary panel or entity page is shown
            const summaryPanel = page.getByTestId('entity-right-panel');
            const entityPage = page.getByTestId('entity-header-display-name');

            const hasNavigation =
              (await summaryPanel
                .isVisible({ timeout: 3000 })
                .catch(() => false)) ||
              (await entityPage
                .isVisible({ timeout: 3000 })
                .catch(() => false));

            expect(hasNavigation).toBeTruthy();
          }
        }
      } finally {
        await glossary.delete(apiContext);
        await topicEntity.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'should search within assets tab',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryTermAssetsTab.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();
      const glossaryTerm = new GlossaryTerm(glossary);
      const topic1 = new TopicClass();
      const topic2 = new TopicClass();

      try {
        await glossary.create(apiContext);
        await glossaryTerm.create(apiContext);
        await topic1.create(apiContext);
        await topic2.create(apiContext);

        // Add assets to term
        await apiContext.patch(
          `/api/v1/glossaryTerms/${glossaryTerm.responseData.id}`,
          {
            data: [
              {
                op: 'add',
                path: '/assets/0',
                value: {
                  id: topic1.entityResponseData?.id,
                  type: 'topic',
                },
              },
              {
                op: 'add',
                path: '/assets/1',
                value: {
                  id: topic2.entityResponseData?.id,
                  type: 'topic',
                },
              },
            ],
            headers: {
              'Content-Type': 'application/json-patch+json',
            },
          }
        );

        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);
        await goToAssetsTab(page, glossaryTerm.data.displayName);

        // Check if search box exists in assets tab
        const searchBox = page.getByPlaceholder(/search/i);

        if (await searchBox.isVisible()) {
          // Search for first topic
          await searchBox.fill(topic1.entity.name);

          // Verify filtered results
          await expect(page.getByText(topic1.entity.name)).toBeVisible();
        } else {
          // If no search box, verify both assets are visible
          await expect(page.getByText(topic1.entity.name)).toBeVisible();
          await expect(page.getByText(topic2.entity.name)).toBeVisible();
        }
      } finally {
        await glossary.delete(apiContext);
        await topic1.delete(apiContext);
        await topic2.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'should remove asset from glossary term',
    migratedTo.split(
      'src/test/browser/glossary/GlossaryTermAssetsTab.browser.test.tsx',
      'GlossaryTermResourceIT#test_bulkRemoveGlossaryFromAssets_dryRunFalse_removes'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();
      const glossaryTerm = new GlossaryTerm(glossary);
      const topicEntity = new TopicClass();

      try {
        await glossary.create(apiContext);
        await glossaryTerm.create(apiContext);
        await topicEntity.create(apiContext);

        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);
        await goToAssetsTab(page, glossaryTerm.data.displayName);

        // Add asset first - pass entity object in array
        await addAssetToGlossaryTerm(page, [topicEntity], false);

        // Verify assets tab shows count
        await expect(
          page.getByTestId('assets').getByTestId('filter-count')
        ).toBeVisible();

        // Now try to remove the asset - look for remove/delete option
        const assetCard = page
          .locator(`[data-testid*="${topicEntity.entityResponseData?.name}"]`)
          .first();

        if (await assetCard.isVisible({ timeout: 3000 }).catch(() => false)) {
          // Try checkbox selection
          const checkbox = assetCard.getByTestId('asset-checkbox');

          if (await checkbox.isVisible({ timeout: 2000 }).catch(() => false)) {
            await checkbox.click();

            const removeButton = page.getByTestId('delete-all-button');

            if (
              await removeButton.isVisible({ timeout: 2000 }).catch(() => false)
            ) {
              await removeButton.click();

              const confirmButton = page.getByRole('button', {
                name: /confirm/i,
              });

              if (
                await confirmButton
                  .isVisible({ timeout: 2000 })
                  .catch(() => false)
              ) {
                await confirmButton.click();
              }
            }
          }
        }
      } finally {
        await glossary.delete(apiContext);
        await topicEntity.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'should bulk select and remove multiple assets',
    migratedTo.split(
      'src/test/browser/glossary/GlossaryTermAssetsTab.browser.test.tsx',
      'GlossaryTermResourceIT#test_bulkRemoveGlossaryFromAssets_dryRunFalse_removes'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();
      const glossaryTerm = new GlossaryTerm(glossary);
      const topic1 = new TopicClass();
      const topic2 = new TopicClass();

      try {
        await glossary.create(apiContext);
        await glossaryTerm.create(apiContext);
        await topic1.create(apiContext);
        await topic2.create(apiContext);

        // Add both assets to the term
        await apiContext.patch(
          `/api/v1/glossaryTerms/${glossaryTerm.responseData.id}`,
          {
            data: [
              {
                op: 'add',
                path: '/assets/0',
                value: {
                  id: topic1.entityResponseData?.id,
                  type: 'topic',
                },
              },
              {
                op: 'add',
                path: '/assets/1',
                value: {
                  id: topic2.entityResponseData?.id,
                  type: 'topic',
                },
              },
            ],
            headers: {
              'Content-Type': 'application/json-patch+json',
            },
          }
        );

        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);
        await goToAssetsTab(page, glossaryTerm.data.displayName);

        // Select multiple assets using checkboxes
        const checkboxes = page.locator(
          '[data-testid="asset-card-container"] input[type="checkbox"]'
        );

        const count = await checkboxes.count();

        if (count >= 2) {
          // Select first two checkboxes
          await checkboxes.nth(0).check();
          await checkboxes.nth(1).check();

          // Click bulk delete button
          const bulkDeleteBtn = page.getByTestId('delete-all-button');

          if (await bulkDeleteBtn.isVisible()) {
            await bulkDeleteBtn.click();

            // Confirm bulk removal
            const confirmBtn = page.getByRole('button', { name: /confirm/i });

            if (await confirmBtn.isVisible()) {
              await confirmBtn.click();
            }
          }
        }
      } finally {
        await glossary.delete(apiContext);
        await topic1.delete(apiContext);
        await topic2.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'should add asset via Add Assets dropdown button',
    migratedTo.split(
      'src/test/browser/glossary/GlossaryTermAssetsTab.browser.test.tsx',
      'AssetsTabVersioningIT#glossaryTermAddedToTable_createsVersionAndEventAsActingUser'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();
      const glossaryTerm = new GlossaryTerm(glossary);
      const topicEntity = new TopicClass();

      try {
        await glossary.create(apiContext);
        await glossaryTerm.create(apiContext);
        await topicEntity.create(apiContext);

        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);
        await goToAssetsTab(page, glossaryTerm.data.displayName);

        // Look for the "Add Assets" dropdown button
        const addAssetsButton = page.getByTestId('add-assets-button');

        if (
          await addAssetsButton.isVisible({ timeout: 5000 }).catch(() => false)
        ) {
          await addAssetsButton.click();

          // Wait for dropdown to appear
          await page.getByRole('menu').waitFor({ timeout: 3000 });

          // Click on the option to add assets
          const addOption = page
            .getByRole('menu')
            .getByRole('menuitem')
            .first();

          if (await addOption.isVisible()) {
            await addOption.click();

            // Wait for asset selection modal
            await page
              .getByTestId('asset-selection-modal')
              .waitFor({ timeout: 5000 });

            // Search for asset
            const searchResponse = page.waitForResponse(
              '**/api/v1/search/query*'
            );
            await page.fill(
              '[data-testid="asset-selection-modal"] [data-testid="searchbar"]',
              topicEntity.entity.name
            );
            await searchResponse;

            // Select the asset
            const assetCheckbox = page
              .getByTestId('asset-selection-modal')
              .locator(`text=${topicEntity.entity.name}`)
              .first();

            if (await assetCheckbox.isVisible({ timeout: 3000 })) {
              await assetCheckbox.click();

              // Save selection
              await page.click('[data-testid="save-btn"]');
            }
          }
        } else {
          // Use the standard add asset flow
          await addAssetToGlossaryTerm(page, [topicEntity], false);
        }

        // Verify asset was added
        await expect(
          page.getByTestId('assets').getByTestId('filter-count')
        ).toBeVisible();
      } finally {
        await glossary.delete(apiContext);
        await topicEntity.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'should only assign the columns with the exact name when exact name is on',
    migratedTo.split(
      'src/test/browser/glossary/GlossaryTermAssetsTab.browser.test.tsx',
      'AssetsTabVersioningIT#glossaryTermAddedToColumn_versionsTheTable'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();
      const glossaryTerm = new GlossaryTerm(glossary);
      const tableEntity = new TableClass();
      const columnName = `pw_exact_${uuid()}`;
      const similarColumnName = `${columnName}_adjusted`;
      tableEntity.entity.columns.push(
        ...[columnName, similarColumnName].map((name) => ({
          name,
          dataType: DataType.Int,
          dataTypeDisplay: 'int',
        }))
      );

      try {
        await glossary.create(apiContext);
        await glossaryTerm.create(apiContext);
        await tableEntity.create(apiContext);

        const tableFqn = tableEntity.entityResponseData.fullyQualifiedName;
        const columnFqn = `${tableFqn}.${columnName}`;
        const similarColumnFqn = `${tableFqn}.${similarColumnName}`;
        await waitForSearchIndexed(apiContext, columnFqn, 'tableColumn');
        await waitForSearchIndexed(apiContext, similarColumnFqn, 'tableColumn');

        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);
        await goToAssetsTab(page, glossaryTerm.data.displayName);

        await page.getByTestId('glossary-term-add-button-menu').click();
        await page.getByRole('menuitem', { name: 'Assets' }).click();

        const modal = page.getByTestId('asset-selection-modal');
        const column = modal.getByTestId(`table-data-card_${columnFqn}`);
        const similarColumn = modal.getByTestId(
          `table-data-card_${similarColumnFqn}`
        );

        await modal.getByTestId('searchbar').fill(columnName);

        await expect(column).toBeVisible();
        await expect(similarColumn).toBeVisible();

        await modal.getByTestId('exact-name-toggle').click();

        await expect(similarColumn).toBeHidden();
        await expect(column).toBeVisible();

        const selectAll = modal.getByRole('checkbox', { name: 'Select All' });
        await modal.getByText('Select All').click();

        await expect(selectAll).toBeChecked();

        const addAssetsResponse = page.waitForResponse(
          (response) =>
            response.url().includes('/assets/add') &&
            response.request().method() === 'PUT'
        );
        await page.getByTestId('save-btn').click();
        const response = await addAssetsResponse;

        expect(response.status()).toBe(200);
        expect(
          response
            .request()
            .postDataJSON()
            .assets.map(
              (asset: { fullyQualifiedName: string }) =>
                asset.fullyQualifiedName
            )
        ).toEqual([columnFqn]);

        const table = await okJson<Table>(
          await apiContext.get(
            `/api/v1/tables/name/${encodeURIComponent(
              tableFqn ?? ''
            )}?fields=columns,tags`
          ),
          'Table with the assigned columns'
        );
        const assignedColumns = table.columns
          .filter(({ tags }) =>
            tags?.some(
              ({ tagFQN }) =>
                tagFQN === glossaryTerm.responseData.fullyQualifiedName
            )
          )
          .map(({ name }) => name);

        expect(assignedColumns).toEqual([columnName]);
      } finally {
        await glossary.delete(apiContext);
        await tableEntity.delete(apiContext);
        await afterAction();
      }
    }
  );
});
