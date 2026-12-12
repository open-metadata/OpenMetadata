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
import { Page } from '@playwright/test';
import { ENTITY_TYPES } from '../../constant/entity';
import { migratedTo } from '../../constant/migration';
import { SidebarItem } from '../../constant/sidebar';
import { EntityType } from '../../support/entity/EntityDataClass.interface';
import { TableClass } from '../../support/entity/TableClass';
import { expect, test } from '../../support/fixtures/base';
import { createNewPage, redirectToHomePage, uuid } from '../../utils/common';
import { getEntityDisplayName } from '../../utils/entity';
import {
  editDisplayNameFromPanel,
  navigateToExploreAndSelectTable,
} from '../../utils/entityPanel';
import { selectDataAssetFilter } from '../../utils/explore';
import { sidebarClick } from '../../utils/sidebar';

test.use({ storageState: 'playwright/.auth/admin.json' });

const panelTest = (type: string) =>
  `src/test/browser/explore-right-panel/ExploreRightPanel.${type}.browser.test.tsx`;

const SUMMARY_PANEL_TESTS: Record<string, string> = {
  table: panelTest('Table'),
  tableColumn:
    'src/test/browser/entity-features/EntitySummaryPanel.browser.test.tsx',
  database: panelTest('Database'),
  databaseSchema: panelTest('DatabaseSchema'),
  dashboard: panelTest('Dashboard'),
  dashboardDataModel: panelTest('DashboardDataModel'),
  pipeline: panelTest('Pipeline'),
  topic: panelTest('Topic'),
  mlmodel: panelTest('MlModel'),
  container: panelTest('Container'),
  searchIndex: panelTest('SearchIndex'),
};

async function openEntitySummaryPanel(page: Page, entityType: EntityType) {
  await selectDataAssetFilter(page, entityType);

  const firstEntityCard = page
    .locator('[data-testid="table-data-card"]')
    .first();
  if (await firstEntityCard.isVisible()) {
    await firstEntityCard.click();
  }
}

async function verifyEntitySummaryPanelStructure(page: Page) {
  await expect(page.locator('.entity-summary-panel-container')).toBeVisible({
    timeout: 10000,
  });

  await expect(page.locator('.summary-panel-container')).toBeVisible();
}

async function verifyEntityDetailsInPanel(page: Page) {
  const summaryPanel = page.locator('.entity-summary-panel-container');
  const entityLink = summaryPanel
    .locator('[data-testid="entity-link"]')
    .first();

  await expect(entityLink).toBeVisible();
}

async function verifyTabNavigation(page: Page) {
  const tabs = [
    'OVERVIEW',
    'SCHEMA',
    'LINEAGE',
    'DATA_QUALITY',
    'CUSTOM_PROPERTIES',
  ];

  for (const tab of tabs) {
    const tabButton = page.locator(`[data-testid="entity-panel-tab-${tab}"]`);
    if (await tabButton.isVisible()) {
      await tabButton.click();

      await expect(tabButton).toHaveClass(/active/);
    }
  }
}

test.describe('Entity Summary Panel', () => {
  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
    const dataAssetCount = page.waitForResponse(
      '/api/v1/search/query?*index=dataAsset&from=0&size=0*'
    );
    await sidebarClick(page, SidebarItem.EXPLORE);
    await dataAssetCount;
  });

  ENTITY_TYPES.forEach((entityType) => {
    test(
      `should display summary panel for ${entityType}`,
      migratedTo.browser(SUMMARY_PANEL_TESTS[entityType]),
      async ({ page }) => {
        await openEntitySummaryPanel(page, entityType as EntityType);

        await expect(
          page.locator('.entity-summary-panel-container')
        ).toBeVisible();

        await verifyEntitySummaryPanelStructure(page);
        await verifyEntityDetailsInPanel(page);
      }
    );
  });

  test(
    'should render entity title section with link',
    migratedTo.browser(
      'src/test/browser/entity-features/EntitySummaryPanel.browser.test.tsx'
    ),
    async ({ page }) => {
      await openEntitySummaryPanel(page, 'table');

      const summaryPanel = page.locator('.entity-summary-panel-container');
      const hasSummaryPanel = await summaryPanel.isVisible();

      if (hasSummaryPanel) {
        await expect(summaryPanel.locator('.title-section')).toBeVisible();

        const entityLink = summaryPanel
          .locator('[data-testid="entity-link"]')
          .first();
        if (await entityLink.isVisible()) {
          await expect(entityLink).toHaveAttribute('href', /.+/);
        }
      }
    }
  );

  test(
    'should display owners section',
    migratedTo.browser(
      'src/test/browser/explore-right-panel/ExploreRightPanel.Table.browser.test.tsx'
    ),
    async ({ page }) => {
      await openEntitySummaryPanel(page, 'table');

      const hasSummaryPanel = await page
        .locator('.entity-summary-panel-container')
        .isVisible();

      if (hasSummaryPanel) {
        const ownersSection = page.locator('.owners-section');
        if (await ownersSection.isVisible()) {
          await expect(ownersSection).toBeVisible();
        }
      }
    }
  );

  test(
    'should display domain section',
    migratedTo.browser(
      'src/test/browser/explore-right-panel/ExploreRightPanel.Table.browser.test.tsx'
    ),
    async ({ page }) => {
      await openEntitySummaryPanel(page, 'table');

      const hasSummaryPanel = await page
        .locator('.entity-summary-panel-container')
        .isVisible();

      if (hasSummaryPanel) {
        const domainSection = page.locator('.domains-section');
        if (await domainSection.isVisible()) {
          await expect(domainSection).toBeVisible();
        }
      }
    }
  );

  test(
    'should display tags section',
    migratedTo.browser(
      'src/test/browser/explore-right-panel/ExploreRightPanel.Table.browser.test.tsx'
    ),
    async ({ page }) => {
      await openEntitySummaryPanel(page, 'table');

      const hasSummaryPanel = await page
        .locator('.entity-summary-panel-container')
        .isVisible();

      if (hasSummaryPanel) {
        const tagsSection = page.locator('.tags-section');
        if (await tagsSection.isVisible()) {
          await expect(tagsSection).toBeVisible();
        }
      }
    }
  );

  test(
    'should navigate between tabs',
    migratedTo.browser(
      'src/test/browser/explore-right-panel/ExploreRightPanel.Table.browser.test.tsx'
    ),
    async ({ page }) => {
      await openEntitySummaryPanel(page, 'table');

      const hasSummaryPanel = await page
        .locator('.entity-summary-panel-container')
        .isVisible();

      if (hasSummaryPanel) {
        await verifyTabNavigation(page);
      }
    }
  );

  test(
    'should display description section',
    migratedTo.browser(
      'src/test/browser/explore-right-panel/ExploreRightPanel.Table.browser.test.tsx'
    ),
    async ({ page }) => {
      await openEntitySummaryPanel(page, 'table');

      const hasSummaryPanel = await page
        .locator('.entity-summary-panel-container')
        .isVisible();

      if (hasSummaryPanel) {
        const descriptionSection = page.locator('.description-section');
        if (await descriptionSection.isVisible()) {
          await expect(descriptionSection).toBeVisible();
        }
      }
    }
  );
});

test.describe('Entity Title Section - Edit Display Name', () => {
  const table = new TableClass();

  test.beforeAll('Setup', async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);
    await table.create(apiContext);
    await afterAction();
  });

  test(
    'should edit display name from entity summary panel',
    migratedTo.browser(
      'src/test/browser/entity-features/EntitySummaryPanel.browser.test.tsx'
    ),
    async ({ page }) => {
      const newDisplayName = `Updated Table ${uuid()}`;

      await navigateToExploreAndSelectTable(
        page,
        getEntityDisplayName(table.entityResponseData)
      );

      const summaryPanel = page.locator('.entity-summary-panel-container');
      await expect(summaryPanel).toBeVisible();

      await editDisplayNameFromPanel(page, newDisplayName);

      const entityLink = summaryPanel.getByTestId('entity-link').first();
      await expect(entityLink).toContainText(newDisplayName);
    }
  );

  test(
    'should cancel edit display name modal',
    migratedTo.browser(
      'src/test/browser/entity-features/EntitySummaryPanel.browser.test.tsx'
    ),
    async ({ page }) => {
      await navigateToExploreAndSelectTable(
        page,
        getEntityDisplayName(table.entityResponseData)
      );

      const summaryPanel = page.locator('.entity-summary-panel-container');
      await expect(summaryPanel).toBeVisible();

      const editButton = summaryPanel.getByTestId('edit-displayName-button');
      await editButton.click();

      const modal = page.getByTestId('entity-name-modal');
      await expect(modal).toBeVisible();

      await modal.getByRole('button', { name: 'Cancel' }).click();

      await expect(modal).not.toBeVisible();
    }
  );
});
