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
// 5 per level here, so most of them are not loaded. Each parent has its own
// database, so filtering on a parent's database matches that parent alone.
const PARENTS = 13;
const NODES_PER_LAYER = 5;

const root = new TableClass();
const parents = Array.from(
  { length: PARENTS },
  () => new TableClass({ database: new DatabaseClass() })
);

const showFiveNodesPerLevel = async (page: Page) => {
  await page.getByTestId('lineage-config').click();
  await page.getByTestId('field-nodes-per-layer').waitFor({ state: 'visible' });
  await page.getByTestId('field-upstream').fill('1');
  await page.getByTestId('field-downstream').fill('0');
  await page.getByTestId('field-nodes-per-layer').fill(String(NODES_PER_LAYER));
  const lineageRes = page.waitForResponse('/api/v1/lineage/getLineage?*');
  await page.getByText('OK').click();
  await page.getByRole('dialog').waitFor({ state: 'hidden' });
  const loaded = await (await lineageRes).json();
  await waitForAllLoadersToDisappear(page);

  return Object.keys(loaded.nodes ?? {});
};

const nodeOf = (page: Page, table: TableClass) =>
  page.getByTestId(
    `lineage-node-${table.entityResponseData.fullyQualifiedName}`
  );

/**
 * Opens the root's lineage at 5 nodes per level and returns a parent the first
 * page left out, read from the page the graph loaded rather than assumed from
 * the order the edges were added (a reindex can change that order).
 */
const openRootLineage = async (page: Page) => {
  await redirectToHomePage(page);
  await root.visitEntityPage(page);
  await visitLineageTab(page);
  const loaded = await showFiveNodesPerLevel(page);
  const target = parents.find(
    (parent) => !loaded.includes(parent.entityResponseData.fullyQualifiedName)
  );
  if (!target) {
    throw new Error('Every parent was on the first page');
  }
  await fitToScreen(page);

  await expect(nodeOf(page, target)).toHaveCount(0);

  return target;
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
      for (const parent of parents) {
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
      for (const table of [root, ...parents]) {
        await table.delete(apiContext);
      }
      await afterAction();
    });

    test('Load more says how many of the root parents are not loaded', async ({
      page,
    }) => {
      await openRootLineage(page);
      const loadMore = page.getByText(
        `Load more (${PARENTS - NODES_PER_LAYER} more)`
      );

      await expect(loadMore).toBeVisible();
    });

    test('A filter finds a parent outside the loaded page', async ({
      page,
    }) => {
      const target = await openRootLineage(page);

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
      for (const other of parents.filter((parent) => parent !== target)) {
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
      const target = await openRootLineage(page);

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
      const target = await openRootLineage(page);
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
      for (let page_ = 0; page_ < PARENTS; page_++) {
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

      for (const parent of parents) {
        await expectLineageNodeVisible(
          page,
          parent.entityResponseData.fullyQualifiedName
        );
      }
    });
  }
);

// A diamond: the root feeds a hub and a side table, and the hub feeds the side
// table too, plus more leaves than one level shows. The side table and the
// leaves share a database, so filtering on it keeps the hub only as their
// path. Walked from the root, the side table is on the hub's level and the
// hub's children are the leaves; walked from the hub, the side table would be
// one of them, which is what used to make the hub's Load more repeat a leaf.
const DIAMOND_LEAVES = 7;
const diamondDatabase = new DatabaseClass();
const diamondRoot = new TableClass();
const diamondHub = new TableClass();
const diamondTables = Array.from(
  { length: DIAMOND_LEAVES + 1 },
  () => new TableClass({ database: diamondDatabase })
);
let diamondSide: TableClass;
let diamondLeaves: TableClass[];

test.describe.serial(
  'Lineage graph Load more under a filtered parent',
  PLAYWRIGHT_BASIC_TEST_TAG_OBJ,
  () => {
    test.beforeAll(async ({ browser }) => {
      const { apiContext, afterAction } = await getDefaultAdminAPIContext(
        browser
      );
      await diamondDatabase.create(apiContext);
      const root = await diamondRoot.create(apiContext);
      const hub = await diamondHub.create(apiContext);
      for (const table of diamondTables) {
        await table.create(apiContext);
      }
      // The side table sorts before every leaf, the order that made the old
      // Load more start one leaf early. The server orders by UTF-16 code
      // units, as plain string comparison does here.
      const fqnOf = (table: TableClass) =>
        table.entityResponseData.fullyQualifiedName;
      const byFqn = [...diamondTables].sort((a, b) =>
        fqnOf(a) < fqnOf(b) ? -1 : 1
      );
      [diamondSide, ...diamondLeaves] = byFqn;
      const edge = async (from: { id: string }, to: { id: string }) =>
        connectEdgeBetweenNodesViaAPI(
          apiContext,
          { id: from.id, type: 'table' },
          { id: to.id, type: 'table' }
        );
      await edge(root.entity, hub.entity);
      await edge(root.entity, diamondSide.entityResponseData);
      await edge(hub.entity, diamondSide.entityResponseData);
      for (const leaf of diamondLeaves) {
        await edge(hub.entity, leaf.entityResponseData);
      }
      await afterAction();
    });

    test.afterAll(async ({ browser }) => {
      const { apiContext, afterAction } = await getDefaultAdminAPIContext(
        browser
      );
      for (const table of [diamondRoot, diamondHub, ...diamondTables]) {
        await table.delete(apiContext);
      }
      await diamondDatabase.delete(apiContext);
      await afterAction();
    });

    test('Load more under a filtered parent loads each of its children once', async ({
      page,
    }) => {
      await redirectToHomePage(page);
      await diamondRoot.visitEntityPage(page);
      await visitLineageTab(page);
      await page.getByTestId('lineage-config').click();
      await page
        .getByTestId('field-nodes-per-layer')
        .waitFor({ state: 'visible' });
      await page.getByTestId('field-upstream').fill('0');
      await page.getByTestId('field-downstream').fill('2');
      await page
        .getByTestId('field-nodes-per-layer')
        .fill(String(NODES_PER_LAYER));
      const configRes = page.waitForResponse('/api/v1/lineage/getLineage?*');
      await page.getByText('OK').click();
      await page.getByRole('dialog').waitFor({ state: 'hidden' });
      await configRes;
      await waitForAllLoadersToDisappear(page);

      await page.getByTestId('filters-button').click();
      const optionsRes = page.waitForResponse('/api/v1/lineage/aggregate');
      await page.getByTestId('search-dropdown-Database').click();
      await optionsRes;
      await page
        .getByTestId('drop-down-menu')
        .getByRole('menuitemcheckbox', {
          name: diamondDatabase.entityResponseData.name,
        })
        .click();
      const filterRes = page.waitForResponse('/api/v1/lineage/getLineage?*');
      await page.getByTestId('update-btn').click();
      await filterRes;
      await waitForAllLoadersToDisappear(page);
      await fitToScreen(page);

      const loadMore = page.getByText(
        `Load more (${DIAMOND_LEAVES - NODES_PER_LAYER} more)`
      );

      await expect(loadMore).toBeVisible();

      // Each click must load leaves not drawn yet; a page that repeats one
      // keeps a Load more on screen forever.
      const anyLoadMore = page.getByText(/^Load more \(/);
      for (let click = 0; click < DIAMOND_LEAVES; click++) {
        if ((await anyLoadMore.count()) === 0) {
          break;
        }
        const pageRes = page.waitForResponse('/api/v1/lineage/getLineage/*');
        await anyLoadMore.click();
        await pageRes;
        await waitForAllLoadersToDisappear(page);
        await fitToScreen(page);
      }

      await expect(anyLoadMore).toHaveCount(0);

      for (const leaf of diamondLeaves) {
        await expectLineageNodeVisible(
          page,
          leaf.entityResponseData.fullyQualifiedName
        );
      }
    });
  }
);
