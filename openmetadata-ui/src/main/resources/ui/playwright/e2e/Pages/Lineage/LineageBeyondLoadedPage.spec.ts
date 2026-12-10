/*
 *  Copyright 2026 Collate.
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
import { expect, Page } from '@playwright/test';
import { PLAYWRIGHT_BASIC_TEST_TAG_OBJ } from '../../../constant/config';
import { DatabaseClass } from '../../../support/entity/DatabaseClass';
import { TableClass } from '../../../support/entity/TableClass';
import {
  getDefaultAdminAPIContext,
  redirectToHomePage,
} from '../../../utils/common';
import { waitForAllLoadersToDisappear } from '../../../utils/entity';
import {
  connectEdgeBetweenNodesViaAPI,
  expectLineageNodeVisible,
  fitToScreen,
  visitLineageTab,
} from '../../../utils/lineage';
import { test } from '../../fixtures/pages';

// More direct upstream nodes than one page of the graph holds. The graph draws
// 5 per level here, so most of them are not loaded. A level of upstream nodes
// is paged in the order its edges were added, and the target's edge is added
// last, so the target is never on the first page.
const OTHER_PARENTS = 12;
const NODES_PER_LAYER = 5;

const root = new TableClass();
const others = Array.from({ length: OTHER_PARENTS }, () => new TableClass());
// The other tables share one database; the target gets its own, so filtering
// on its database matches the target alone.
const target = new TableClass({ database: new DatabaseClass() });

const showFiveNodesPerLevel = async (page: Page) => {
  await page.getByTestId('lineage-config').click();
  await page.getByTestId('field-nodes-per-layer').waitFor({ state: 'visible' });
  await page.getByTestId('field-upstream').fill('1');
  await page.getByTestId('field-downstream').fill('0');
  await page.getByTestId('field-nodes-per-layer').fill(String(NODES_PER_LAYER));
  const lineageRes = page.waitForResponse('/api/v1/lineage/getLineage?*');
  await page.getByText('OK').click();
  await page.getByRole('dialog').waitFor({ state: 'hidden' });
  await lineageRes;
  await waitForAllLoadersToDisappear(page);
};

const targetNode = (page: Page) =>
  page.getByTestId(
    `lineage-node-${target.entityResponseData.fullyQualifiedName}`
  );

const openRootLineage = async (page: Page) => {
  await redirectToHomePage(page);
  await root.visitEntityPage(page);
  await visitLineageTab(page);
  await showFiveNodesPerLevel(page);
  // The canvas draws only what is in view: fit it, then check the target is
  // not among the loaded nodes.
  await fitToScreen(page);

  await expect(targetNode(page)).toHaveCount(0);
};

test.describe.serial(
  'Lineage graph filters and search cover nodes outside the loaded page',
  PLAYWRIGHT_BASIC_TEST_TAG_OBJ,
  () => {
    test.beforeAll(async ({ browser }) => {
      const { apiContext, afterAction } = await getDefaultAdminAPIContext(
        browser
      );
      const rootResponse = await root.create(apiContext);
      const parentResponses = [];
      for (const parent of [...others, target]) {
        parentResponses.push(await parent.create(apiContext));
      }
      for (const parentResponse of parentResponses) {
        await connectEdgeBetweenNodesViaAPI(
          apiContext,
          { id: parentResponse.entity.id, type: 'table' },
          { id: rootResponse.entity.id, type: 'table' }
        );
      }
      await afterAction();
    });

    test.afterAll(async ({ browser }) => {
      const { apiContext, afterAction } = await getDefaultAdminAPIContext(
        browser
      );
      for (const table of [root, ...others, target]) {
        await table.delete(apiContext);
      }
      await afterAction();
    });

    test('Load more says how many of the root parents are not loaded', async ({
      page,
    }) => {
      await openRootLineage(page);
      const loadMore = page.getByText(
        `Load more (${OTHER_PARENTS + 1 - NODES_PER_LAYER} more)`
      );

      await expect(loadMore).toBeVisible();
    });

    test('A filter finds a parent outside the loaded page', async ({
      page,
    }) => {
      await openRootLineage(page);

      await page.getByTestId('filters-button').click();
      const optionsRes = page.waitForResponse('/api/v1/lineage/aggregate');
      await page.getByTestId('search-dropdown-Database').click();
      await optionsRes;
      const targetDatabase = page
        .getByTestId('drop-down-menu')
        .getByRole('menuitemcheckbox', {
          name: target.databaseResponseData.name,
        });

      await expect(targetDatabase).toBeVisible();

      await targetDatabase.click();
      const filterRes = page.waitForResponse('/api/v1/lineage/getLineage?*');
      await page.getByTestId('update-btn').click();
      await filterRes;
      await waitForAllLoadersToDisappear(page);

      await expectLineageNodeVisible(
        page,
        target.entityResponseData.fullyQualifiedName
      );
      // Only the target matches, so none of the other parents is kept.
      for (const other of others) {
        await expect(
          page.getByTestId(
            `lineage-node-${other.entityResponseData.fullyQualifiedName}`
          )
        ).toHaveCount(0);
      }
    });

    test('Search finds a parent outside the loaded page and draws it', async ({
      page,
    }) => {
      await openRootLineage(page);

      const searchRes = page.waitForResponse('/api/v1/lineage/aggregate');
      await page
        .getByTestId('lineage-search')
        .getByRole('combobox')
        .fill(target.entity.name);
      await searchRes;
      await page
        .getByTestId(`option-${target.entityResponseData.fullyQualifiedName}`)
        .click();

      await expectLineageNodeVisible(
        page,
        target.entityResponseData.fullyQualifiedName
      );
    });

    test('Load more after a search loads every remaining parent', async ({
      page,
    }) => {
      await openRootLineage(page);
      const searchRes = page.waitForResponse('/api/v1/lineage/aggregate');
      await page
        .getByTestId('lineage-search')
        .getByRole('combobox')
        .fill(target.entity.name);
      await searchRes;
      await page
        .getByTestId(`option-${target.entityResponseData.fullyQualifiedName}`)
        .click();
      await expectLineageNodeVisible(
        page,
        target.entityResponseData.fullyQualifiedName
      );
      // Picking a result opens its details; close them to reach the canvas.
      await page.getByTestId('drawer-close-icon').click();

      // The search drew one parent out of order; every page must still load
      // the parents it has not drawn, and Load more must go away at the end.
      // There is one Load more node, under the root.
      const loadMore = page.getByText(/^Load more \(/);
      for (let page_ = 0; page_ < OTHER_PARENTS; page_++) {
        await fitToScreen(page);
        if ((await loadMore.count()) === 0) {
          break;
        }
        const pageRes = page.waitForResponse('/api/v1/lineage/getLineage/*');
        await loadMore.click();
        await pageRes;
        await waitForAllLoadersToDisappear(page);
      }

      await fitToScreen(page);

      await expect(loadMore).toHaveCount(0);

      for (const parent of [...others, target]) {
        await expectLineageNodeVisible(
          page,
          parent.entityResponseData.fullyQualifiedName
        );
      }
    });
  }
);
