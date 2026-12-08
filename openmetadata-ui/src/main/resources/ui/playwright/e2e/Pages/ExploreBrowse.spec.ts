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
import { SidebarItem } from '../../constant/sidebar';
import { DashboardClass } from '../../support/entity/DashboardClass';
import { DashboardServiceClass } from '../../support/entity/service/DashboardServiceClass';
import { DatabaseServiceClass } from '../../support/entity/service/DatabaseServiceClass';
import { TableClass } from '../../support/entity/TableClass';
import { expect, test } from '../../support/fixtures/base';
import { createNewPage, redirectToHomePage, uuid } from '../../utils/common';
import {
  getEncodedFqn,
  waitForAllLoadersToDisappear,
} from '../../utils/entity';
import {
  expandDatabaseInExploreTree,
  expandSchemaInExploreTree,
  expandServiceInExploreTree,
} from '../../utils/explore';
import { isAggregationResponse } from '../../utils/searchAggregation';
import { sidebarClick } from '../../utils/sidebar';

const TREE_TEST = 'src/test/browser/explore/ExploreTree.browser.test.tsx';
const RESULTS_TEST = 'src/test/browser/explore/ExploreResults.browser.test.tsx';

test.use({ storageState: 'playwright/.auth/admin.json' });

// Explore tree's service bucket is capped at 166 and sorted alphabetically
// (ElasticSearchAggregationManager orders by _key ASC), so a name starting with
// a digit guarantees these services land within that bucket regardless of how
// many other `pw-*` services have accumulated.
const table = new TableClass({
  service: new DatabaseServiceClass(`0-pw-database-service-${uuid()}`),
});
const dashboard = new DashboardClass({
  service: new DashboardServiceClass(`0-pw-dashboard-service-${uuid()}`),
});

// Expand any tree node by its title testid (works for categories, service
// types, services and entity-type leaves) and wait for the count query.
const expandTreeNode = async (page: Page, titleTestId: string) => {
  const row = page
    .getByTestId('explore-tree')
    .getByRole('row')
    .filter({ has: page.getByTestId(`explore-tree-title-${titleTestId}`) });

  const isExpanded = async () =>
    (await row.getAttribute('aria-expanded')) === 'true';

  if (await isExpanded()) {
    return;
  }

  // Set up response listener BEFORE clicking. After #29642, ExploreTree skips
  // setIsLoading on browse selections, so loader-based waiting is unreliable.
  // Response-based waiting (the same pattern used in expandServiceInExploreTree
  // etc.) anchors on the actual data fetch so children are fully rendered before
  // we interact with them.
  // ServiceType nodes drill down through POST /search/aggregate (service.style
  // top hits for custom icons); every other level still uses GET /search/query.
  // A node only fetches its children the first time it opens though, so a caller
  // re-expanding a node the tree already holds gets no request at all — hence the
  // bound and the tolerance for it never arriving. Left unbounded this waits the
  // full 30s default, which is enough to exhaust a caller's whole retry budget.
  const res = page
    .waitForResponse(
      (response) =>
        response.url().includes('/api/v1/search/query?') ||
        isAggregationResponse(response, {
          field: 'service.displayName.keyword',
          value: null,
        }),
      { timeout: 15_000 }
    )
    .catch(() => undefined);

  await row.getByTestId('tree-expand-btn').click({ timeout: 10_000 });
  await res;
  await expect(row).toHaveAttribute('aria-expanded', 'true');
  await waitForAllLoadersToDisappear(page);
};

const rootTreeNode = (page: Page, titleTestId: string) =>
  page
    .getByTestId(`explore-tree-title-${titleTestId}`)
    .locator('xpath=ancestor::*[@role="row"]');

const goToExplore = async (page: Page) => {
  await redirectToHomePage(page);
  const queryRes = page.waitForResponse(
    '/api/v1/search/query?*index=dataAsset*'
  );
  await sidebarClick(page, SidebarItem.EXPLORE);
  await queryRes;
  await waitForAllLoadersToDisappear(page);
};

const drillToSchema = async (page: Page) => {
  await expandServiceInExploreTree(page, table.serviceResponseData.name);
  await expandDatabaseInExploreTree(page, table.databaseResponseData.name);
  await expandSchemaInExploreTree(page, table.schemaResponseData.name);
};

const selectDataAssetType = async (page: Page, optionKey: string) => {
  await page.getByTestId('search-dropdown-Data Assets').click();
  await page.getByTestId('drop-down-menu').waitFor({ state: 'visible' });
  const applyRes = page.waitForResponse(
    '/api/v1/search/query?*index=dataAsset*'
  );
  await page.getByTestId('drop-down-menu').getByTestId(optionKey).click();
  await applyRes;
  await page.keyboard.press('Escape');
  await waitForAllLoadersToDisappear(page);
};

const removeQueryChip = async (page: Page, chipKey: string) => {
  const clearRes = page.waitForResponse(
    '/api/v1/search/query?*index=dataAsset*'
  );
  await page.getByTestId(`remove-chip-${chipKey}`).click();
  await clearRes;
  await waitForAllLoadersToDisappear(page);
};

const selectTreeNode = async (page: Page, titleTestId: string) => {
  const browseRes = page.waitForResponse(
    '/api/v1/search/query?*index=dataAsset*'
  );
  await page.getByTestId(`explore-tree-title-${titleTestId}`).click();
  await browseRes;
  await waitForAllLoadersToDisappear(page);
};

const removeBrowseChip = async (page: Page, chipKey: string) => {
  const clearRes = page.waitForResponse(
    '/api/v1/search/query?*index=dataAsset*'
  );
  await page.getByTestId(`remove-browse-chip-${chipKey}`).click();
  await clearRes;
  await waitForAllLoadersToDisappear(page);
};

test.beforeAll('Setup data-asset fixtures', async ({ browser }) => {
  const { apiContext, afterAction } = await createNewPage(browser);
  await table.create(apiContext);
  await dashboard.create(apiContext);
  await afterAction();
});

test.afterAll('Cleanup', async ({ browser }) => {
  const { apiContext, afterAction } = await createNewPage(browser);
  await table.delete(apiContext);
  await dashboard.delete(apiContext);
  await afterAction();
});

test.beforeEach(async ({ page }) => {
  await goToExplore(page);
});

test.describe(
  'Explore - data asset browsing',
  { tag: ['@Pages', '@Discovery'] },
  () => {
    test(
      'drills the database hierarchy down to the Tables and Columns leaves with counts',
      migratedTo.browser(TREE_TEST),
      async ({ page }) => {
        test.slow();

        await drillToSchema(page);

        await test.step('Both entity-type leaves render with count badges', async () => {
          const tablesLeaf = page.getByTestId('explore-tree-title-table');
          const columnsLeaf = page.getByTestId(
            'explore-tree-title-tableColumn'
          );

          await expect(tablesLeaf).toBeVisible();
          await expect(columnsLeaf).toBeVisible();
          await expect(
            tablesLeaf.locator('..').locator('.explore-node-count')
          ).toBeVisible();
          await expect(
            columnsLeaf.locator('..').locator('.explore-node-count')
          ).toBeVisible();
        });
      }
    );

    test(
      'the entity-type leaf respects the Data Assets filter (Table hides Columns)',
      migratedTo.browser(TREE_TEST),
      async ({ page }) => {
        test.slow();

        await test.step('Selecting Table hides the Columns leaf', async () => {
          await selectDataAssetType(page, 'table');
          await drillToSchema(page);

          await expect(
            page.getByTestId('explore-tree-title-table')
          ).toBeVisible();
          await expect(
            page.getByTestId('explore-tree-title-tableColumn')
          ).toHaveCount(0);
        });

        await test.step('Clearing the Table filter brings the Columns leaf back', async () => {
          await removeQueryChip(page, 'entityType.keyword-table');
          await drillToSchema(page);

          await expect(
            page.getByTestId('explore-tree-title-table')
          ).toBeVisible();
          await expect(
            page.getByTestId('explore-tree-title-tableColumn')
          ).toBeVisible();
        });
      }
    );

    test(
      'a non-leaf node count reflects the active Data Assets filter',
      migratedTo.split(
        TREE_TEST,
        'SearchResourceIT#testSearchAggregationsWithQueryFilter'
      ),
      async ({ page }) => {
        test.slow();

        const schemaCount = async () => {
          const badge = page
            .getByTestId(`explore-tree-title-${table.schemaResponseData.name}`)
            .locator('..')
            .locator('.explore-node-count');
          await expect(badge).toBeVisible();
          const text = await badge.innerText();

          return Number.parseInt(text.replace(/[^0-9]/g, ''), 10);
        };

        // Unfiltered, the schema subtree counts every object under it — the table
        // and its columns.
        await expandServiceInExploreTree(page, table.serviceResponseData.name);
        await expandDatabaseInExploreTree(
          page,
          table.databaseResponseData.name
        );
        const unfilteredCount = await schemaCount();

        // Filtering to Table re-counts the same node over tables only, so the
        // column documents drop out and the badge shrinks.
        await selectDataAssetType(page, 'table');
        await expandServiceInExploreTree(page, table.serviceResponseData.name);
        await expandDatabaseInExploreTree(
          page,
          table.databaseResponseData.name
        );
        const filteredCount = await schemaCount();

        expect(filteredCount).toBeGreaterThan(0);
        expect(filteredCount).toBeLessThan(unfilteredCount);
      }
    );

    test(
      'every result-card breadcrumb links to its hierarchy destination',
      migratedTo.browser(RESULTS_TEST),
      async ({ page }) => {
        test.slow();

        // Search the fixture table so its service / database / schema breadcrumb
        // (a deep path) renders on the result card.
        const searchRes = page.waitForResponse('/api/v1/search/query?*');
        await page.getByTestId('searchBox').fill(table.entityResponseData.name);
        await page.getByTestId('searchBox').press('Enter');
        await searchRes;
        await waitForAllLoadersToDisappear(page);

        const card = page.getByTestId(
          `table-data-card_${table.entityResponseData.fullyQualifiedName}`
        );
        const breadcrumb = card.getByRole('list', { name: 'Breadcrumb' });
        const serviceLink = breadcrumb.getByRole('link', {
          name: table.serviceResponseData.name,
        });
        const schemaLink = breadcrumb.getByRole('link', {
          name: table.schemaResponseData.name,
        });

        await expect(serviceLink).toHaveAttribute(
          'href',
          `/service/databaseServices/${getEncodedFqn(
            table.serviceResponseData.name
          )}`
        );
        await expect(schemaLink).toHaveAttribute(
          'href',
          `/databaseSchema/${getEncodedFqn(
            table.schemaResponseData.fullyQualifiedName
          )}`
        );

        // The middle crumb is collapsed into a clickable "…" menu — the trail
        // stays compact (first / … / last) instead of spanning the whole card.
        const collapseButton = breadcrumb.getByRole('button', {
          name: 'Show hidden breadcrumbs',
        });
        await expect(collapseButton).toBeVisible();

        await collapseButton.click();
        const hiddenBreadcrumbs = page.getByRole('menu', {
          name: 'Hidden breadcrumbs',
        });
        const databaseLink = hiddenBreadcrumbs.getByRole('menuitemradio', {
          name: table.databaseResponseData.name,
        });

        await expect(databaseLink).toHaveAttribute(
          'href',
          `/database/${getEncodedFqn(
            table.databaseResponseData.fullyQualifiedName
          )}`
        );

        await page.keyboard.press('Escape');
        await schemaLink.click();
        await expect(page).toHaveURL(
          new RegExp(
            `/databaseSchema/${getEncodedFqn(
              table.schemaResponseData.fullyQualifiedName
            )}$`
          )
        );
      }
    );

    test(
      'browsing the tree stacks removable QUERY chips and filters results',
      migratedTo.browser(TREE_TEST),
      async ({ page }) => {
        test.slow();

        await expandServiceInExploreTree(page, table.serviceResponseData.name);

        await test.step('Selecting a service in the tree adds browse chips', async () => {
          await page
            .getByTestId(`explore-tree-title-${table.serviceResponseData.name}`)
            .click();
          await waitForAllLoadersToDisappear(page);

          await expect(
            page.getByTestId('browse-chip-serviceType')
          ).toBeVisible();
          expect(page.url()).toContain('browsePath');
        });

        await test.step('Removing the service-type chip clears the browse', async () => {
          await page.getByTestId('remove-browse-chip-serviceType').click();
          await waitForAllLoadersToDisappear(page);

          await expect(
            page.getByTestId('browse-chip-serviceType')
          ).not.toBeVisible();
        });
      }
    );

    test(
      'service type drill-down disables unrelated roots and query-panel Clear resets it',
      migratedTo.browser(TREE_TEST),
      async ({ page }) => {
        test.slow();

        await test.step('Selecting a database service type narrows the browse tree directionally', async () => {
          const serviceTitle = page.getByTestId(
            `explore-tree-title-${table.service.serviceType.toLowerCase()}`
          );

          await waitForAllLoadersToDisappear(page);
          if (!(await serviceTitle.isVisible())) {
            await expandTreeNode(page, 'Databases');
          }
          await expect(serviceTitle).toBeVisible();
          await serviceTitle.click();
          await expect(
            page.getByTestId('browse-chip-serviceType')
          ).toBeVisible();

          await waitForAllLoadersToDisappear(page);

          await expect(
            page.getByTestId('browse-chip-serviceType')
          ).toBeVisible();
          await expect(page.getByTestId('clear-all-chips')).toBeVisible();
          await expect(page.getByTestId('clear-filters')).toHaveCount(0);

          await expect(rootTreeNode(page, 'Databases')).not.toHaveAttribute(
            'aria-disabled',
            'true'
          );
          await expect(rootTreeNode(page, 'Dashboards')).toHaveAttribute(
            'aria-disabled',
            'true'
          );
          expect(page.url()).toContain('browsePath');
        });

        await test.step('Query-panel Clear restores the full browse estate', async () => {
          await page.getByTestId('clear-all-chips').click();
          await waitForAllLoadersToDisappear(page);

          const url = new URL(page.url());
          expect(url.searchParams.get('browsePath')).toBeNull();
          expect(url.searchParams.get('quickFilter')).toBeNull();

          await expect(
            page.getByTestId('browse-chip-serviceType')
          ).not.toBeVisible();
          await expect(rootTreeNode(page, 'Dashboards')).not.toHaveAttribute(
            'aria-disabled',
            'true'
          );
        });
      }
    );

    test(
      'drills a non-database hierarchy (Dashboards) down to the entity-type leaf',
      migratedTo.browser(TREE_TEST),
      async ({ page }) => {
        test.slow();

        // Dashboards collapse straight to an entity-type leaf under their service
        // (no database/schema levels), so this exercises a different tree shape
        // than the table hierarchy.
        await expandTreeNode(page, 'Dashboards');
        await expandTreeNode(page, 'superset');
        await expandTreeNode(page, dashboard.serviceResponseData.name);

        const dashboardLeaf = page.getByTestId('explore-tree-title-dashboard');
        await expect(dashboardLeaf).toBeVisible();
        await expect(
          dashboardLeaf.locator('..').locator('.explore-node-count')
        ).toBeVisible();
      }
    );

    test(
      'selecting a schema keeps the drilled path expanded and highlights it',
      migratedTo.browser(TREE_TEST),
      async ({ page }) => {
        test.slow();

        const serviceName = table.serviceResponseData.name;
        const dbName = table.databaseResponseData.name;
        const schemaName = table.schemaResponseData.name;

        await drillToSchema(page);

        // Selecting a hierarchical node used to rebuild the tree from the static
        // structure, collapsing the drilled path and clearing the highlight.
        const browseRes = page.waitForResponse(
          '/api/v1/search/query?*index=dataAsset*'
        );
        await page.getByTestId(`explore-tree-title-${schemaName}`).click();
        await browseRes;
        await waitForAllLoadersToDisappear(page);

        await test.step('the drilled path stays expanded (no collapse)', async () => {
          expect(page.url()).toContain('browsePath');
          await expect(
            page.getByTestId(`explore-tree-title-${serviceName}`)
          ).toBeVisible();
          await expect(
            page.getByTestId(`explore-tree-title-${dbName}`)
          ).toBeVisible();
          await expect(
            page.getByTestId(`explore-tree-title-${schemaName}`)
          ).toBeVisible();
        });

        await test.step('the selected schema stays highlighted', async () => {
          await expect(rootTreeNode(page, schemaName)).toHaveAttribute(
            'aria-selected',
            'true'
          );
        });
      }
    );

    test(
      'removing browse chips keeps the tree expanded to the remaining path',
      migratedTo.browser(TREE_TEST),
      async ({ page }) => {
        test.slow();

        const serviceName = table.serviceResponseData.name;
        const dbName = table.databaseResponseData.name;
        const schemaName = table.schemaResponseData.name;

        await drillToSchema(page);
        await selectTreeNode(page, schemaName);

        await test.step('removing the schema chip leaves the database expanded and highlighted', async () => {
          await removeBrowseChip(page, 'databaseSchema.displayName');

          await expect(
            page.getByTestId('browse-chip-database.displayName')
          ).toBeVisible();
          await expect(
            page.getByTestId(`explore-tree-title-${serviceName}`)
          ).toBeVisible();
          await expect(rootTreeNode(page, dbName)).toHaveAttribute(
            'aria-selected',
            'true'
          );
        });

        await test.step('removing the database chip leaves the service expanded and highlighted', async () => {
          await removeBrowseChip(page, 'database.displayName');

          await expect(
            page.getByTestId('browse-chip-service.displayName.keyword')
          ).toBeVisible();
          await expect(rootTreeNode(page, serviceName)).toHaveAttribute(
            'aria-selected',
            'true'
          );
        });
      }
    );

    test(
      'removing the schema chip under an entity-type leaf keeps the database expanded',
      migratedTo.browser(TREE_TEST),
      async ({ page }) => {
        test.slow();

        const dbName = table.databaseResponseData.name;

        await drillToSchema(page);
        await selectTreeNode(page, 'table');
        await removeBrowseChip(page, 'databaseSchema.displayName');

        await expect(
          page.getByTestId('remove-chip-entityType.keyword-table')
        ).toBeVisible();
        await expect(rootTreeNode(page, dbName)).toHaveAttribute(
          'aria-selected',
          'true'
        );
      }
    );

    test(
      'reloading a browse deep link expands the tree to the browsed schema',
      migratedTo.browser(TREE_TEST),
      async ({ page }) => {
        test.slow();

        const serviceName = table.serviceResponseData.name;
        const schemaName = table.schemaResponseData.name;

        await drillToSchema(page);
        await selectTreeNode(page, schemaName);

        const reloadRes = page.waitForResponse(
          '/api/v1/search/query?*index=dataAsset*'
        );
        await page.reload();
        await reloadRes;
        await waitForAllLoadersToDisappear(page);

        await expect(
          page.getByTestId(`explore-tree-title-${serviceName}`)
        ).toBeVisible();
        await expect(rootTreeNode(page, schemaName)).toHaveAttribute(
          'aria-selected',
          'true'
        );
      }
    );

    test(
      'reloading a dashboard service browse link expands the Dashboards branch',
      migratedTo.browser(TREE_TEST),
      async ({ page }) => {
        test.slow();

        const serviceName = dashboard.serviceResponseData.name;

        await expandTreeNode(page, 'Dashboards');
        await expandTreeNode(page, 'superset');
        await selectTreeNode(page, serviceName);

        const reloadRes = page.waitForResponse(
          '/api/v1/search/query?*index=dataAsset*'
        );
        await page.reload();
        await reloadRes;
        await waitForAllLoadersToDisappear(page);

        await expect(rootTreeNode(page, 'Dashboards')).toHaveAttribute(
          'aria-expanded',
          'true'
        );
        await expect(rootTreeNode(page, serviceName)).toHaveAttribute(
          'aria-selected',
          'true'
        );
      }
    );

    test(
      'selecting the Tables leaf highlights the leaf, not its parent schema',
      migratedTo.browser(TREE_TEST),
      async ({ page }) => {
        test.slow();

        const schemaName = table.schemaResponseData.name;

        await drillToSchema(page);

        // The schema expands to its entity-type leaves; clicking Tables stores the
        // type in quickFilter and only the schema path in browsePath. The
        // highlight used to snap back up to the schema because it was re-derived
        // from browsePath, which omits the leaf's type.
        await expect(
          page.getByTestId('explore-tree-title-table')
        ).toBeVisible();

        const browseRes = page.waitForResponse(
          '/api/v1/search/query?*index=dataAsset*'
        );
        await page.getByTestId('explore-tree-title-table').click();
        await browseRes;
        await waitForAllLoadersToDisappear(page);

        await expect(rootTreeNode(page, 'table')).toHaveAttribute(
          'aria-selected',
          'true'
        );
        await expect(rootTreeNode(page, schemaName)).not.toHaveAttribute(
          'aria-selected',
          'true'
        );
      }
    );
  }
);

test.describe(
  'Explore - governance browsing',
  { tag: ['@Pages', '@Governance'] },
  () => {
    const expandGovernance = async (page: Page) => {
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
    };

    test(
      'Tags leaf under Governance filters the results',
      migratedTo.browser(TREE_TEST),
      async ({ page }) => {
        test.slow();

        await expandGovernance(page);

        const tagsRes = page.waitForResponse(
          '/api/v1/search/query?*index=dataAsset*'
        );
        await page.getByTestId('explore-tree-title-Tags').click();
        const tagsResponse = await tagsRes;
        await waitForAllLoadersToDisappear(page);

        expect(tagsResponse.status()).toBe(200);
        await expect(page.getByTestId('explore-tree-title-Tags')).toBeVisible();
      }
    );

    test(
      'Glossary leaf under Governance filters the results',
      migratedTo.browser(TREE_TEST),
      async ({ page }) => {
        test.slow();

        await expandGovernance(page);

        const glossaryRes = page.waitForResponse(
          '/api/v1/search/query?*index=dataAsset*'
        );
        await page.getByTestId('explore-tree-title-Glossaries').click();
        const glossaryResponse = await glossaryRes;
        await waitForAllLoadersToDisappear(page);

        expect(glossaryResponse.status()).toBe(200);
        await expect(
          page.getByTestId('explore-tree-title-Glossaries')
        ).toBeVisible();
      }
    );
  }
);
