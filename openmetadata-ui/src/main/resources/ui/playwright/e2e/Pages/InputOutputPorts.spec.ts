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

import { get } from 'lodash';
import { migratedTo } from '../../constant/migration';
import { SidebarItem } from '../../constant/sidebar';
import { DataProduct } from '../../support/domain/DataProduct';
import { Domain } from '../../support/domain/Domain';
import { DashboardClass } from '../../support/entity/DashboardClass';
import { TableClass } from '../../support/entity/TableClass';
import { TopicClass } from '../../support/entity/TopicClass';
import { expect, test } from '../../support/fixtures/base';
import { performAdminLogin } from '../../utils/admin';
import { runDrawerQuickFilterMatrix } from '../../utils/assetDrawerQuickFilter';
import {
  getApiContext,
  redirectToHomePage,
  toastNotification,
} from '../../utils/common';
import {
  addInputPortToDataProduct,
  addOutputPortToDataProduct,
  expandLineageSection,
  navigateToPortsTab,
  selectDataProduct,
  verifyPortCounts,
  waitForLineageGraph,
  waitForPortRow,
} from '../../utils/domain';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import {
  buildPortDrawerContext,
  cleanupDrawerFilterAssets,
  confirmPortRemoval,
  createAssetRef,
  seedDrawerFilterAssets,
} from '../../utils/inputOutputPorts';
import { sidebarClick } from '../../utils/sidebar';
import {
  waitForOverlayToOpen,
  waitForResponseWithStatus,
} from '../../utils/waitHelpers';

test.use({ storageState: 'playwright/.auth/admin.json' });

const domain = new Domain();

test.describe('Input Output Ports', () => {
  const tables: TableClass[] = [];
  const topics: TopicClass[] = [];
  const dashboards: DashboardClass[] = [];

  test.beforeAll('Setup pre-requests', async ({ browser }) => {
    tables.length = 0;
    topics.length = 0;
    dashboards.length = 0;
    const { apiContext } = await performAdminLogin(browser);

    await domain.create(apiContext);

    for (let i = 0; i < 5; i++) {
      const table = new TableClass();
      await table.create(apiContext);
      await table.patch({
        apiContext,
        patchData: [
          {
            op: 'add',
            path: '/domains',
            value: [{ id: domain.responseData.id, type: 'domain' }],
          },
        ],
      });
      tables.push(table);
    }

    for (let i = 0; i < 2; i++) {
      const topic = new TopicClass();
      await topic.create(apiContext);
      await topic.patch({
        apiContext,
        patchData: [
          {
            op: 'add',
            path: '/domains',
            value: [{ id: domain.responseData.id, type: 'domain' }],
          },
        ],
      });
      topics.push(topic);
    }

    for (let i = 0; i < 2; i++) {
      const dashboard = new DashboardClass();
      await dashboard.create(apiContext);
      await dashboard.patch({
        apiContext,
        patchData: [
          {
            op: 'add',
            path: '/domains',
            value: [{ id: domain.responseData.id, type: 'domain' }],
          },
        ],
      });
      dashboards.push(dashboard);
    }
  });

  test.afterAll('Cleanup', async ({ browser }) => {
    const { apiContext } = await performAdminLogin(browser);
    for (const dashboard of dashboards) {
      await dashboard.delete(apiContext);
    }
    for (const topic of topics) {
      await topic.delete(apiContext);
    }
    for (const table of tables) {
      await table.delete(apiContext);
    }
    await domain.delete(apiContext);
  });

  test.beforeEach('Visit home page', async ({ page }) => {
    await redirectToHomePage(page);
  });

  test.describe('Section 1: Tab Initialization & Empty States', () => {
    test(
      'Input port button visible, output port button hidden when no assets',
      migratedTo.browser(
        'src/test/browser/data-products/InputOutputPorts.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);
        await test.step('Create data product via API', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);
        });

        await test.step('Navigate to data product ports tab', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
        });

        await test.step('Verify button states', async () => {
          // Input port button should be visible in empty state (can add from any asset in system)
          await expect(page.getByTestId('add-input-port-button')).toBeVisible();
          await expect(page.getByTestId('add-input-port-button')).toBeEnabled();
          // Output port button should NOT be visible (requires data product assets first)
          await expect(
            page.getByTestId('add-output-port-button')
          ).not.toBeVisible();
        });
      }
    );

    test(
      'Tab renders with empty state when no ports exist',
      migratedTo.browser(
        'src/test/browser/data-products/InputOutputPorts.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product with assets via API', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);
        });

        await test.step('Navigate to data product', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
        });

        await test.step('Navigate to ports tab', async () => {
          await navigateToPortsTab(page);
        });

        await test.step('Verify empty states', async () => {
          await expect(
            page.getByTestId('input-output-ports-tab')
          ).toBeVisible();

          await expect(
            page.getByTestId('no-input-ports-placeholder')
          ).toBeVisible();
          await expect(
            page.getByTestId('no-output-ports-placeholder')
          ).toBeVisible();

          await expect(page.getByTestId('add-input-port-button')).toBeVisible();
          await expect(
            page.getByTestId('add-output-port-button')
          ).toBeVisible();
          await expect(page.getByTestId('add-input-port-button')).toBeEnabled();
          await expect(
            page.getByTestId('add-output-port-button')
          ).toBeEnabled();
        });

        await test.step('Verify lineage section shows zero counts', async () => {
          await expect(
            page.locator('text=0 input').filter({ visible: true })
          ).not.toHaveCount(0);
          await expect(
            page.locator('text=0 output').filter({ visible: true })
          ).not.toHaveCount(0);
        });
      }
    );

    test(
      'Tab displays correct port counts',
      migratedTo.browser(
        'src/test/browser/data-products/InputOutputPorts.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product with ports via API', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(tables[0], 'table'),
            createAssetRef(tables[1], 'table'),
            createAssetRef(dashboards[0], 'dashboard'),
            createAssetRef(dashboards[1], 'dashboard'),
            createAssetRef(topics[0], 'topic'),
          ]);

          await dataProduct.addInputPorts(apiContext, [
            {
              id: tables[0].entityResponseData.id,
              type: 'table',
            },
            {
              id: tables[1].entityResponseData.id,
              type: 'table',
            },
          ]);

          await dataProduct.addOutputPorts(apiContext, [
            {
              id: dashboards[0].entityResponseData.id,
              type: 'dashboard',
            },
            {
              id: dashboards[1].entityResponseData.id,
              type: 'dashboard',
            },
            {
              id: topics[0].entityResponseData.id,
              type: 'topic',
            },
          ]);
        });

        await test.step('Navigate to data product ports tab', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
        });

        await test.step('Verify port counts', async () => {
          await expect(
            page.locator('text=(2)').filter({ visible: true })
          ).not.toHaveCount(0);
          await expect(
            page.locator('text=(3)').filter({ visible: true })
          ).not.toHaveCount(0);

          await expect(
            page.locator('text=2 input').filter({ visible: true })
          ).not.toHaveCount(0);
          await expect(
            page.locator('text=3 output').filter({ visible: true })
          ).not.toHaveCount(0);
        });
      }
    );

    test(
      'Lineage section is collapsed by default',
      migratedTo.browser(
        'src/test/browser/data-products/InputOutputPorts.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product via API', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);
        });

        await test.step('Navigate to data product', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
        });

        await test.step('Verify lineage is collapsed', async () => {
          await expect(
            page.getByTestId('toggle-lineage-collapse')
          ).toBeVisible();
          await expect(
            page.getByTestId('ports-lineage-view')
          ).not.toBeVisible();
        });
      }
    );
  });

  test.describe('Section 2: Adding Ports', () => {
    test(
      'Add single input port',
      migratedTo.browser(
        'src/test/browser/data-products/InputOutputPorts.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Setup', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);
        });

        await test.step('Navigate to ports tab', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
        });

        await test.step('Add input port', async () => {
          await addInputPortToDataProduct(page, tables[0]);
        });

        await test.step('Verify port was added', async () => {
          await expect(
            page.locator('text=(1)').filter({ visible: true })
          ).not.toHaveCount(0);
          await expect(page.getByTestId('input-ports-list')).toBeVisible();
        });
      }
    );

    test(
      'Add single output port',
      migratedTo.split(
        'src/test/browser/data-products/InputOutputPorts.browser.test.tsx',
        'DataProductResourceIT#test_outputPortSucceedsAfterAddingAsDataProductAsset'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Setup', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(dashboards[0], 'dashboard'),
          ]);
        });

        await test.step('Navigate to ports tab', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
        });

        await test.step('Add output port', async () => {
          await addOutputPortToDataProduct(page, dashboards[0]);
        });

        await test.step('Verify port was added', async () => {
          await expect(page.getByTestId('output-ports-list')).toBeVisible();
        });
      }
    );

    test(
      'Output port picker hides assets that are already input ports',
      migratedTo.split(
        'src/test/browser/data-products/InputOutputPorts.browser.test.tsx',
        'DataProductResourceIT#test_outputPortPickerSearchListsOnlyDataProductAssets'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);
        const inputPortTable = tables[3];
        const outputCandidate = tables[4];

        await test.step('Setup', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(inputPortTable, 'table'),
            createAssetRef(outputCandidate, 'table'),
          ]);
          await dataProduct.addInputPorts(apiContext, [
            { id: inputPortTable.entityResponseData.id, type: 'table' },
          ]);
        });

        await test.step('Navigate to ports tab', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
        });

        await test.step('Open output port picker', async () => {
          const inputPortsRes = page.waitForResponse(
            (res) =>
              res.url().includes('/inputPorts?') &&
              res.request().method() === 'GET'
          );
          const searchRes = page.waitForResponse(
            (res) =>
              res.url().includes('/api/v1/search/query') &&
              res.request().method() === 'GET'
          );
          await page.getByTestId('add-output-port-button').click();
          await inputPortsRes;
          await searchRes;
          await page.getByTestId('asset-selection-modal').waitFor({
            state: 'visible',
          });
        });

        await test.step('Only the non-input-port asset is offered', async () => {
          const modal = page.getByTestId('asset-selection-modal');

          await expect(
            modal.getByTestId(
              `table-data-card_${outputCandidate.entityResponseData.fullyQualifiedName}`
            )
          ).toBeVisible();
          await expect(
            modal.getByTestId(
              `table-data-card_${inputPortTable.entityResponseData.fullyQualifiedName}`
            )
          ).toHaveCount(0);
        });
      }
    );

    test(
      'Add multiple input ports at once',
      migratedTo.browser(
        'src/test/browser/data-products/InputOutputPorts.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Setup', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(tables[0], 'table'),
            createAssetRef(tables[1], 'table'),
          ]);
        });

        await test.step('Navigate to ports tab', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
        });

        await test.step('Add multiple input ports', async () => {
          await page.getByTestId('add-input-port-button').click();

          await page.getByTestId('asset-selection-modal').waitFor({
            state: 'visible',
          });

          await waitForAllLoadersToDisappear(page);

          const table1Name = get(tables[0], 'entityResponseData.name');
          const table1Fqn = get(
            tables[0],
            'entityResponseData.fullyQualifiedName'
          );
          const table2Name = get(tables[1], 'entityResponseData.name');
          const table2Fqn = get(
            tables[1],
            'entityResponseData.fullyQualifiedName'
          );

          const searchBar = page
            .getByTestId('asset-selection-modal')
            .getByTestId('searchbar');

          const searchRes1 = page.waitForResponse(
            (res) =>
              res.url().includes('/api/v1/search/query') &&
              res.request().method() === 'GET'
          );
          await searchBar.fill(table1Name);
          await searchRes1;

          await page
            .locator(`[data-testid="table-data-card_${table1Fqn}"]`)
            .getByTestId('asset-checkbox')
            .click();

          const searchRes2 = page.waitForResponse(
            (res) =>
              res.url().includes('/api/v1/search/query') &&
              res.request().method() === 'GET'
          );
          await searchBar.fill(table2Name);
          await searchRes2;

          await page
            .locator(`[data-testid="table-data-card_${table2Fqn}"]`)
            .getByTestId('asset-checkbox')
            .click();

          const addRes = page.waitForResponse(
            (res) =>
              res.url().includes('/inputPorts/add') &&
              res.request().method() === 'PUT'
          );
          await page.getByTestId('save-btn').click();
          await addRes;
        });

        await test.step('Verify both ports were added', async () => {
          await expect(
            page.locator('text=(2)').filter({ visible: true })
          ).not.toHaveCount(0);
        });
      }
    );

    test(
      'Add different entity types as ports',
      migratedTo.split(
        'src/test/browser/data-products/InputOutputPorts.browser.test.tsx',
        'DataProductResourceIT#test_portsEntityTypeAcrossDifferentEntityTypes'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Setup', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(tables[2], 'table'),
            createAssetRef(topics[1], 'topic'),
            createAssetRef(dashboards[0], 'dashboard'),
          ]);
        });

        await test.step('Navigate to ports tab', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
        });

        await test.step('Add table as input port', async () => {
          await addInputPortToDataProduct(page, tables[2]);
        });

        await test.step('Add topic as input port', async () => {
          await addInputPortToDataProduct(page, topics[1]);
        });

        await test.step('Add dashboard as output port', async () => {
          await addOutputPortToDataProduct(page, dashboards[0]);
        });

        await test.step('Verify different entity types are shown', async () => {
          await expect(page.getByTestId('input-ports-list')).toBeVisible();
          await expect(page.getByTestId('output-ports-list')).toBeVisible();
        });
      }
    );

    test(
      'Cancel adding port',
      migratedTo.browser(
        'src/test/browser/data-products/InputOutputPorts.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Setup', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(tables[3], 'table'),
          ]);
        });

        await test.step('Navigate to ports tab', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
        });

        await test.step('Open and cancel input port drawer', async () => {
          await page.getByTestId('add-input-port-button').click();
          await expect(page.getByTestId('asset-selection-modal')).toBeVisible();
          await page.getByTestId('cancel-btn').click();
          await expect(
            page.getByTestId('asset-selection-modal')
          ).not.toBeVisible();
        });

        await test.step('Verify empty state still shown', async () => {
          await expect(
            page.getByTestId('no-input-ports-placeholder')
          ).toBeVisible();
        });
      }
    );

    test(
      'Input port drawer shows assets from outside data product',
      migratedTo.browser(
        'src/test/browser/data-products/InputOutputPorts.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product with ONE asset', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);
          await dataProduct.addAssets(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);
        });

        await test.step('Navigate to ports tab', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
        });

        await test.step('Open input port drawer and verify unfiltered assets', async () => {
          await page.getByTestId('add-input-port-button').click();
          await page.getByTestId('asset-selection-modal').waitFor({
            state: 'visible',
          });

          await waitForAllLoadersToDisappear(page);

          // Search for an asset NOT in the data product (tables[1])
          const searchBar = page
            .getByTestId('asset-selection-modal')
            .getByTestId('searchbar');
          const table2Name = get(tables[1], 'entityResponseData.name');

          const searchRes = page.waitForResponse(
            (res) =>
              res.url().includes('/api/v1/search/query') &&
              res.request().method() === 'GET'
          );
          await searchBar.fill(table2Name);
          await searchRes;

          // Asset should be visible even though it's not in the data product
          const table2Fqn = get(
            tables[1],
            'entityResponseData.fullyQualifiedName'
          );
          await expect(
            page.locator(`[data-testid="table-data-card_${table2Fqn}"]`)
          ).toBeVisible();
        });
      }
    );

    test(
      'Add input port from asset not in data product',
      migratedTo.split(
        'src/test/browser/data-products/InputOutputPorts.browser.test.tsx',
        'DataProductResourceIT#test_inputPortDoesNotRequireDataProductAsset'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product WITHOUT any assets', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);
          // Note: NOT adding any assets to data product
        });

        await test.step('Navigate to ports tab', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
        });

        await test.step('Add input port from external asset', async () => {
          // tables[0] is NOT a data product asset, but should still be addable as input port
          await addInputPortToDataProduct(page, tables[0]);
        });

        await test.step('Verify port was added', async () => {
          await expect(
            page.locator('text=(1)').filter({ visible: true })
          ).not.toHaveCount(0);
          await expect(page.getByTestId('input-ports-list')).toBeVisible();
        });
      }
    );

    test(
      'Output port drawer shows info banner about data product assets',
      migratedTo.browser(
        'src/test/browser/data-products/InputOutputPorts.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product with assets', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);
          await dataProduct.addAssets(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);
        });

        await test.step('Navigate to ports tab', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
        });

        await test.step('Open output port drawer and verify info banner', async () => {
          await page.getByTestId('add-output-port-button').click();
          await page.getByTestId('asset-selection-modal').waitFor({
            state: 'visible',
          });

          const infoBanner = page
            .getByTestId('asset-selection-modal')
            .getByTestId('asset-selection-info-banner');

          await expect(infoBanner).toBeVisible();
          await expect(infoBanner).toContainText(
            'Output ports can only be added from assets that belong to this Data Product'
          );
        });
      }
    );

    test(
      'Input port drawer does not show info banner',
      migratedTo.browser(
        'src/test/browser/data-products/InputOutputPorts.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);
        });

        await test.step('Navigate to ports tab', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
        });

        await test.step('Open input port drawer and verify no info banner', async () => {
          await page.getByTestId('add-input-port-button').click();
          await page.getByTestId('asset-selection-modal').waitFor({
            state: 'visible',
          });

          // Wait for the drawer body so the absence check is not vacuous.
          await expect(
            page
              .getByTestId('asset-selection-modal')
              .getByTestId('asset-filters')
          ).toBeVisible();
          await expect(
            page
              .getByTestId('asset-selection-modal')
              .getByTestId('asset-selection-info-banner')
          ).toHaveCount(0);
        });
      }
    );

    test(
      'Input port drawer quick filter - behaviour matrix',
      migratedTo.browser(
        'src/test/browser/data-products/InputOutputPorts.browser.test.tsx'
      ),
      async ({ page }) => {
        test.setTimeout(180_000);
        const { apiContext } = await getApiContext(page);
        const seeded = await seedDrawerFilterAssets(apiContext, domain, false);

        try {
          await test.step('Navigate to ports tab', async () => {
            await sidebarClick(page, SidebarItem.DATA_PRODUCT);
            await selectDataProduct(page, seeded.dataProduct.data);
            await navigateToPortsTab(page);
          });

          await runDrawerQuickFilterMatrix(
            page,
            buildPortDrawerContext(
              page,
              'input port',
              'add-input-port-button',
              seeded
            )
          );
        } finally {
          await cleanupDrawerFilterAssets(apiContext, seeded);
        }
      }
    );

    test(
      'Output port drawer quick filter - behaviour matrix',
      migratedTo.split(
        'src/test/browser/data-products/InputOutputPorts.browser.test.tsx',
        'DataProductResourceIT#test_outputPortPickerSearchListsOnlyDataProductAssets'
      ),
      async ({ page }) => {
        test.setTimeout(180_000);
        const { apiContext } = await getApiContext(page);
        const seeded = await seedDrawerFilterAssets(apiContext, domain, true);

        try {
          await test.step('Navigate to ports tab', async () => {
            await sidebarClick(page, SidebarItem.DATA_PRODUCT);
            await selectDataProduct(page, seeded.dataProduct.data);
            await navigateToPortsTab(page);
          });

          await runDrawerQuickFilterMatrix(
            page,
            buildPortDrawerContext(
              page,
              'output port',
              'add-output-port-button',
              seeded
            )
          );
        } finally {
          await cleanupDrawerFilterAssets(apiContext, seeded);
        }
      }
    );

    test(
      'Output port drawer only shows data product assets',
      migratedTo.split(
        'src/test/browser/data-products/InputOutputPorts.browser.test.tsx',
        'DataProductResourceIT#test_outputPortPickerSearchListsOnlyDataProductAssets'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product with specific assets', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);
          // Only add tables[0] as data product asset
          await dataProduct.addAssets(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);
        });

        await test.step('Navigate to ports tab', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
        });

        await test.step('Open output port drawer and verify filtering', async () => {
          await page.getByTestId('add-output-port-button').click();
          await page.getByTestId('asset-selection-modal').waitFor({
            state: 'visible',
          });

          await waitForAllLoadersToDisappear(page);

          // Search for asset NOT in data product - should not appear
          const searchBar = page
            .getByTestId('asset-selection-modal')
            .getByTestId('searchbar');
          const table2Name = get(tables[1], 'entityResponseData.name');

          const searchRes = page.waitForResponse(
            (res) =>
              res.url().includes('/api/v1/search/query') &&
              res.request().method() === 'GET'
          );
          await searchBar.fill(table2Name);
          await searchRes;

          // Asset should NOT be visible (filtered out)
          const table2Fqn = get(
            tables[1],
            'entityResponseData.fullyQualifiedName'
          );
          await expect(
            page.locator(`[data-testid="table-data-card_${table2Fqn}"]`)
          ).not.toBeVisible();
        });
      }
    );
  });

  test.describe('Section 3: Port List Display', () => {
    test(
      'Input ports list displays entity cards',
      migratedTo.browser(
        'src/test/browser/data-products/InputOutputPorts.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product with input ports via API', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(tables[0], 'table'),
            createAssetRef(tables[1], 'table'),
            createAssetRef(tables[2], 'table'),
          ]);

          await dataProduct.addInputPorts(apiContext, [
            createAssetRef(tables[0], 'table'),
            createAssetRef(tables[1], 'table'),
            createAssetRef(tables[2], 'table'),
          ]);
        });

        await test.step('Navigate to ports tab', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
        });

        await test.step('Verify input ports list', async () => {
          await expect(page.getByTestId('input-ports-list')).toBeVisible();

          const table1Name = get(
            tables[0],
            'entityResponseData.fullyQualifiedName',
            ''
          );
          const table2Name = get(
            tables[1],
            'entityResponseData.fullyQualifiedName',
            ''
          );
          const table3Name = get(
            tables[2],
            'entityResponseData.fullyQualifiedName',
            ''
          );

          await expect(
            page.getByTestId(`table-data-card_${table1Name}`)
          ).toBeVisible();
          await expect(
            page.getByTestId(`table-data-card_${table2Name}`)
          ).toBeVisible();
          await expect(
            page.getByTestId(`table-data-card_${table3Name}`)
          ).toBeVisible();
        });
      }
    );

    test(
      'Output ports list displays entity cards',
      migratedTo.browser(
        'src/test/browser/data-products/InputOutputPorts.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product with output ports via API', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(dashboards[0], 'dashboard'),
            createAssetRef(dashboards[1], 'dashboard'),
          ]);

          await dataProduct.addOutputPorts(apiContext, [
            createAssetRef(dashboards[0], 'dashboard'),
            createAssetRef(dashboards[1], 'dashboard'),
          ]);
        });

        await test.step('Navigate to ports tab', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
        });

        await test.step('Verify output ports list', async () => {
          await expect(page.getByTestId('output-ports-list')).toBeVisible();

          await expect(
            page.getByTestId(
              `table-data-card_${dashboards[0].entityResponseData.fullyQualifiedName}`
            )
          ).toBeVisible();
          await expect(
            page.getByTestId(
              `table-data-card_${dashboards[1].entityResponseData.fullyQualifiedName}`
            )
          ).toBeVisible();
        });
      }
    );

    test(
      'Port action dropdown visible with EditAll permission',
      migratedTo.browser(
        'src/test/browser/data-products/InputOutputPorts.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product with ports via API', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);

          await dataProduct.addInputPorts(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);
        });

        await test.step('Navigate to ports tab', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
        });

        await test.step('Verify action dropdown is visible', async () => {
          const portId = tables[0].entityResponseData.id;
          await expect(
            page.getByTestId(`port-actions-${portId}`)
          ).toBeVisible();

          await waitForPortRow(page, portId);
          await page.getByTestId(`port-actions-${portId}`).click();
          await expect(
            page.getByRole('menuitem', { name: 'Remove' })
          ).toBeVisible();
        });
      }
    );
  });

  test.describe('Section 4: Removing Ports', () => {
    test(
      'Remove single input port',
      migratedTo.split(
        'src/test/browser/data-products/InputOutputPorts.browser.test.tsx',
        'DataProductResourceIT#test_removeInputPorts'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product with input ports via API', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(tables[0], 'table'),
            createAssetRef(tables[1], 'table'),
          ]);

          await dataProduct.addInputPorts(apiContext, [
            createAssetRef(tables[0], 'table'),
            createAssetRef(tables[1], 'table'),
          ]);
        });

        await test.step('Navigate to ports tab', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
        });

        await test.step('Remove first input port', async () => {
          const portId = tables[0].entityResponseData.id;

          await page.getByTestId(`port-actions-${portId}`).click();
          await page.getByRole('menuitem', { name: 'Remove' }).click();

          await expect(
            page.getByRole('dialog').filter({ hasNot: page.getByRole('menu') })
          ).toBeVisible();
          await expect(
            page.getByText('Are you sure you want to remove')
          ).toBeVisible();

          await confirmPortRemoval(page, dataProduct.getFqn(), 'input');
          await expect(page.getByTestId(`port-actions-${portId}`)).toBeHidden();
          await expect(
            page.getByTestId(`port-actions-${tables[1].entityResponseData.id}`)
          ).toBeVisible();
        });

        await test.step('Verify port was removed', async () => {
          await expect(
            page.locator('text=(1)').filter({ visible: true })
          ).not.toHaveCount(0);
        });
      }
    );

    test(
      'Remove single output port',
      migratedTo.split(
        'src/test/browser/data-products/InputOutputPorts.browser.test.tsx',
        'DataProductResourceIT#test_removeOutputPorts'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product with output ports via API', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(dashboards[0], 'dashboard'),
            createAssetRef(dashboards[1], 'dashboard'),
          ]);

          await dataProduct.addOutputPorts(apiContext, [
            createAssetRef(dashboards[0], 'dashboard'),
            createAssetRef(dashboards[1], 'dashboard'),
          ]);
        });

        await test.step('Navigate to ports tab', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
        });

        await test.step('Remove first output port', async () => {
          const portId = dashboards[0].entityResponseData.id;

          await waitForPortRow(page, portId);
          await page.getByTestId(`port-actions-${portId}`).click();
          await page.getByRole('menuitem', { name: 'Remove' }).click();

          await confirmPortRemoval(page, dataProduct.getFqn(), 'output');
          await expect(page.getByTestId(`port-actions-${portId}`)).toBeHidden();
          await expect(
            page.getByTestId(
              `port-actions-${dashboards[1].entityResponseData.id}`
            )
          ).toBeVisible();
        });

        await test.step('Verify port was removed', async () => {
          await toastNotification(page, /deleted successfully/i);
        });
      }
    );

    test(
      'Cancel port removal',
      migratedTo.browser(
        'src/test/browser/data-products/InputOutputPorts.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product with input port via API', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);

          await dataProduct.addInputPorts(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);
        });

        await test.step('Navigate to ports tab', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
        });

        await test.step('Open and cancel removal dialog', async () => {
          const portId = tables[0].entityResponseData.id;

          await page.getByTestId(`port-actions-${portId}`).click();
          await page.getByRole('menuitem', { name: 'Remove' }).click();

          const dialog = page.getByRole('dialog', {
            name: 'Remove Port',
            exact: true,
          });
          await waitForOverlayToOpen(dialog);
          await dialog
            .getByRole('button', { name: 'Cancel', exact: true })
            .click();

          await expect(dialog).not.toBeVisible();
        });

        await test.step('Verify port still exists', async () => {
          await expect(
            page.locator('text=(1)').filter({ visible: true })
          ).not.toHaveCount(0);
          await expect(page.getByTestId('input-ports-list')).toBeVisible();
        });
      }
    );

    test(
      'Remove last port shows empty state',
      migratedTo.browser(
        'src/test/browser/data-products/InputOutputPorts.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product with single input port via API', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);

          await dataProduct.addInputPorts(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);
        });

        await test.step('Navigate to ports tab', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
        });

        await test.step('Remove the only input port', async () => {
          const portId = tables[0].entityResponseData.id;

          await waitForPortRow(page, portId);
          await page.getByTestId(`port-actions-${portId}`).click();
          await page.getByRole('menuitem', { name: 'Remove' }).click();

          await confirmPortRemoval(page, dataProduct.getFqn(), 'input');
        });

        await test.step('Verify empty state appears', async () => {
          await toastNotification(page, /deleted successfully/i);
          await expect(
            page.getByTestId('no-input-ports-placeholder')
          ).toBeVisible();
          await expect(
            page.locator('text=(0)').filter({ visible: true })
          ).not.toHaveCount(0);
        });
      }
    );
  });

  test.describe('Section 5: Lineage Visualization', () => {
    test(
      'Lineage loads on expand',
      migratedTo.browser(
        'src/test/browser/data-products/PortsLineage.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product with ports via API', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(tables[0], 'table'),
            createAssetRef(dashboards[0], 'dashboard'),
          ]);

          await dataProduct.addInputPorts(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);
          await dataProduct.addOutputPorts(apiContext, [
            createAssetRef(dashboards[0], 'dashboard'),
          ]);
        });

        await test.step('Navigate to ports tab', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
        });

        await test.step('Expand lineage section', async () => {
          await waitForLineageGraph(page);
        });

        await test.step('Verify lineage view is visible', async () => {
          await expect(page.getByTestId('ports-lineage-view')).toBeVisible();
        });
      }
    );

    test(
      'Lineage displays data product center node',
      migratedTo.browser(
        'src/test/browser/data-products/PortsLineage.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product with ports via API', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);

          await dataProduct.addInputPorts(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);
        });

        await test.step('Navigate to ports tab and expand lineage', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
          await waitForLineageGraph(page);
        });

        await test.step('Verify data product node is visible', async () => {
          const centerNode = page.getByTestId('data-product-center-node');

          await expect(centerNode).toBeVisible();
          await expect(centerNode).toContainText('Data Product');
          await expect(centerNode).toContainText(dataProduct.data.displayName);
        });
      }
    );

    test(
      'Lineage displays input and output ports',
      migratedTo.browser(
        'src/test/browser/data-products/PortsLineage.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product with input and output ports', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(tables[0], 'table'),
            createAssetRef(tables[1], 'table'),
            createAssetRef(dashboards[0], 'dashboard'),
            createAssetRef(dashboards[1], 'dashboard'),
          ]);

          await dataProduct.addInputPorts(apiContext, [
            createAssetRef(tables[0], 'table'),
            createAssetRef(tables[1], 'table'),
          ]);

          await dataProduct.addOutputPorts(apiContext, [
            createAssetRef(dashboards[0], 'dashboard'),
            createAssetRef(dashboards[1], 'dashboard'),
          ]);
        });

        await test.step('Navigate to ports tab and expand lineage', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
          await waitForLineageGraph(page);
        });

        await test.step('Verify input port nodes are visible', async () => {
          const table1Name =
            tables[0].entityResponseData.fullyQualifiedName ?? '';
          const table2Name =
            tables[1].entityResponseData.fullyQualifiedName ?? '';

          await expect(
            page.getByTestId(`port-node-${table1Name}`)
          ).toBeVisible();
          await expect(
            page.getByTestId(`port-node-${table2Name}`)
          ).toBeVisible();
        });

        await test.step('Verify output port nodes are visible', async () => {
          const dashboard1Name =
            dashboards[0].entityResponseData.fullyQualifiedName ?? '';

          const dashboard2Name =
            dashboards[1].entityResponseData.fullyQualifiedName ?? '';

          await expect(
            page.getByTestId(`port-node-${dashboard1Name}`)
          ).toBeVisible();
          await expect(
            page.getByTestId(`port-node-${dashboard2Name}`)
          ).toBeVisible();
        });

        await test.step('Clicking a port node opens it in the preview panel', async () => {
          const table = tables[0].entityResponseData;
          const tableDetailsResponse = waitForResponseWithStatus(
            page,
            (response) =>
              response.url().includes('/api/v1/tables/name/') &&
              response.request().method() === 'GET',
            'ok'
          );

          await page
            .getByTestId(`port-node-${table.fullyQualifiedName}`)
            .click();
          await tableDetailsResponse;

          const summaryPanel = page.getByTestId(
            'entity-summary-panel-container'
          );

          await expect(summaryPanel).toBeVisible();
          await expect(summaryPanel).toContainText(
            table.displayName ?? table.name ?? ''
          );
        });
      }
    );

    test(
      'Lineage with only input ports',
      migratedTo.browser(
        'src/test/browser/data-products/PortsLineage.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product with only input ports', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);

          await dataProduct.addInputPorts(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);
        });

        await test.step('Navigate and expand lineage', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
          await waitForLineageGraph(page);
        });

        await test.step('Verify only input port is shown', async () => {
          await expect(page.getByTestId('ports-lineage-view')).toBeVisible();
          const tableName =
            tables[0].entityResponseData.fullyQualifiedName ?? '';
          await expect(
            page.getByTestId(`port-node-${tableName}`)
          ).toBeVisible();
        });
      }
    );

    test(
      'Lineage with only output ports',
      migratedTo.browser(
        'src/test/browser/data-products/PortsLineage.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product with only output ports', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(dashboards[0], 'dashboard'),
          ]);

          await dataProduct.addOutputPorts(apiContext, [
            createAssetRef(dashboards[0], 'dashboard'),
          ]);
        });

        await test.step('Navigate and expand lineage', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
          await waitForLineageGraph(page);
        });

        await test.step('Verify only output port is shown', async () => {
          await expect(page.getByTestId('ports-lineage-view')).toBeVisible();
          const dashboardName =
            dashboards[0].entityResponseData.fullyQualifiedName ?? '';
          await expect(
            page.getByTestId(`port-node-${dashboardName}`)
          ).toBeVisible();
        });
      }
    );

    test(
      'Lineage controls work',
      migratedTo.browser(
        'src/test/browser/data-products/PortsLineage.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product with ports', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);

          await dataProduct.addInputPorts(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);
        });

        await test.step('Navigate and expand lineage', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
          await waitForLineageGraph(page);
        });

        await test.step('Verify ReactFlow controls are visible', async () => {
          await expect(page.locator('.react-flow__controls')).toBeVisible();
        });
      }
    );
  });

  test.describe('Section 6: Collapse/Expand Behavior', () => {
    test(
      'Lineage section collapse/expand',
      migratedTo.browser(
        'src/test/browser/data-products/InputOutputPorts.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product with ports', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);

          await dataProduct.addInputPorts(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);
        });

        await test.step('Navigate to ports tab', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
        });

        await test.step('Verify initially collapsed', async () => {
          await expect(
            page.getByTestId('ports-lineage-view')
          ).not.toBeVisible();
        });

        await test.step('Expand lineage', async () => {
          await expandLineageSection(page);
          await expect(page.getByTestId('ports-lineage-view')).toBeVisible();
        });

        await test.step('Collapse lineage', async () => {
          await page.getByTestId('toggle-lineage-collapse').click();
          await expect(
            page.getByTestId('ports-lineage-view')
          ).not.toBeVisible();
        });
      }
    );

    test(
      'Input ports section collapse/expand',
      migratedTo.browser(
        'src/test/browser/data-products/InputOutputPorts.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product with input port', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);

          await dataProduct.addInputPorts(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);
        });

        await test.step('Navigate to ports tab', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
        });

        await test.step('Verify initially expanded', async () => {
          await expect(page.getByTestId('input-ports-list')).toBeVisible();
          await expect(page.getByTestId('add-input-port-button')).toBeVisible();
        });

        await test.step('Collapse input ports section', async () => {
          await page.getByTestId('toggle-input-ports-collapse').click();
          await expect(page.getByTestId('input-ports-list')).not.toBeVisible();
          await expect(
            page.getByTestId('add-input-port-button')
          ).not.toBeVisible();
        });

        await test.step('Expand input ports section', async () => {
          await page.getByTestId('toggle-input-ports-collapse').click();
          await expect(page.getByTestId('input-ports-list')).toBeVisible();
          await expect(page.getByTestId('add-input-port-button')).toBeVisible();
        });
      }
    );

    test(
      'Output ports section collapse/expand',
      migratedTo.browser(
        'src/test/browser/data-products/InputOutputPorts.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product with output port', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(dashboards[0], 'dashboard'),
          ]);

          await dataProduct.addOutputPorts(apiContext, [
            createAssetRef(dashboards[0], 'dashboard'),
          ]);
        });

        await test.step('Navigate to ports tab', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
        });

        await test.step('Verify initially expanded', async () => {
          await expect(page.getByTestId('output-ports-list')).toBeVisible();
          await expect(
            page.getByTestId('add-output-port-button')
          ).toBeVisible();
        });

        await test.step('Collapse output ports section', async () => {
          await page.getByTestId('toggle-output-ports-collapse').click();
          await expect(page.getByTestId('output-ports-list')).not.toBeVisible();
          await expect(
            page.getByTestId('add-output-port-button')
          ).not.toBeVisible();
        });

        await test.step('Expand output ports section', async () => {
          await page.getByTestId('toggle-output-ports-collapse').click();
          await expect(page.getByTestId('output-ports-list')).toBeVisible();
          await expect(
            page.getByTestId('add-output-port-button')
          ).toBeVisible();
        });
      }
    );

    test(
      'Multiple sections can be collapsed independently',
      migratedTo.browser(
        'src/test/browser/data-products/InputOutputPorts.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product with ports', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(tables[0], 'table'),
            createAssetRef(dashboards[0], 'dashboard'),
          ]);

          await dataProduct.addInputPorts(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);
          await dataProduct.addOutputPorts(apiContext, [
            createAssetRef(dashboards[0], 'dashboard'),
          ]);
        });

        await test.step('Navigate to ports tab', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
        });

        await test.step('Collapse input ports only', async () => {
          await page.getByTestId('toggle-input-ports-collapse').click();
          await expect(page.getByTestId('input-ports-list')).not.toBeVisible();
          await expect(page.getByTestId('output-ports-list')).toBeVisible();
        });

        await test.step('Expand lineage while keeping input collapsed', async () => {
          await expandLineageSection(page);
          await expect(page.getByTestId('ports-lineage-view')).toBeVisible();
          await expect(page.getByTestId('input-ports-list')).not.toBeVisible();
          await expect(page.getByTestId('output-ports-list')).toBeVisible();
        });
      }
    );
  });

  test.describe('Section 7: Fullscreen Mode', () => {
    test(
      'Toggle fullscreen mode',
      migratedTo.browser(
        'src/test/browser/data-products/PortsLineage.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product with ports', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);

          await dataProduct.addInputPorts(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);
        });

        await test.step('Navigate and expand lineage', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
          await waitForLineageGraph(page);
        });

        await test.step('Enter fullscreen mode', async () => {
          await page.getByTestId('toggle-fullscreen-btn').click();

          const lineageView = page.getByTestId('ports-lineage-view');
          await expect(lineageView).toHaveCSS('position', 'fixed');
        });
      }
    );

    test(
      'Exit fullscreen with button',
      migratedTo.browser(
        'src/test/browser/data-products/PortsLineage.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product with ports', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);

          await dataProduct.addInputPorts(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);
        });

        await test.step('Navigate and expand lineage', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
          await waitForLineageGraph(page);
        });

        await test.step('Enter and exit fullscreen mode', async () => {
          await page.getByTestId('toggle-fullscreen-btn').click();

          const lineageView = page.getByTestId('ports-lineage-view');
          await expect(lineageView).toHaveCSS('position', 'fixed');

          await page.getByTestId('toggle-fullscreen-btn').click();
          await expect(lineageView).toHaveCSS('position', 'relative');
        });
      }
    );

    test(
      'Exit fullscreen with Escape key',
      migratedTo.browser(
        'src/test/browser/data-products/PortsLineage.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product with ports', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);

          await dataProduct.addInputPorts(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);
        });

        await test.step('Navigate and expand lineage', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
          await waitForLineageGraph(page);
        });

        await test.step('Enter fullscreen and exit with Escape', async () => {
          const lineageView = page.getByTestId('ports-lineage-view');
          // React Flow keeps the viewport transform across a container resize,
          // so a graph that was not refit sits off-center (or outside) the pane.
          const graphOffsetFromCenter = async () => {
            const view = await lineageView.boundingBox();
            const graph = await lineageView
              .locator('.react-flow__node')
              .evaluateAll((nodes) => {
                const rects = nodes.map((node) => node.getBoundingClientRect());

                return {
                  left: Math.min(...rects.map((r) => r.left)),
                  right: Math.max(...rects.map((r) => r.right)),
                  top: Math.min(...rects.map((r) => r.top)),
                  bottom: Math.max(...rects.map((r) => r.bottom)),
                };
              });
            if (!view) {
              return Number.POSITIVE_INFINITY;
            }

            return Math.max(
              Math.abs(
                (graph.left + graph.right) / 2 - (view.x + view.width / 2)
              ),
              Math.abs(
                (graph.top + graph.bottom) / 2 - (view.y + view.height / 2)
              )
            );
          };

          await page.getByTestId('toggle-fullscreen-btn').click();
          await expect(lineageView).toHaveCSS('position', 'fixed');
          await expect.poll(graphOffsetFromCenter).toBeLessThan(40);

          await page.keyboard.press('Escape');
          await expect(lineageView).toHaveCSS('position', 'relative');
          await expect.poll(graphOffsetFromCenter).toBeLessThan(40);
        });
      }
    );

    test(
      'Fullscreen lineage is interactive',
      migratedTo.browser(
        'src/test/browser/data-products/PortsLineage.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product with ports', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);

          await dataProduct.addInputPorts(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);
        });

        await test.step('Navigate and expand lineage', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
          await waitForLineageGraph(page);
        });

        await test.step('Enter fullscreen and verify controls', async () => {
          await page.getByTestId('toggle-fullscreen-btn').click();

          await expect(page.locator('.react-flow__controls')).toBeVisible();
        });
      }
    );
  });

  test.describe('Section 8: Pagination', () => {
    test(
      'Input ports list pagination',
      migratedTo.browser(
        'src/test/browser/data-products/InputOutputPorts.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product with many input ports via API', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          const portAssets = tables.map((table) =>
            createAssetRef(table, 'table')
          );

          await dataProduct.addAssets(apiContext, portAssets);
          await dataProduct.addInputPorts(apiContext, portAssets);
        });

        await test.step('Navigate to ports tab', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
        });

        await test.step('Verify ports list displays', async () => {
          await expect(page.getByTestId('input-ports-list')).toBeVisible();
        });
      }
    );
  });

  test.describe('Section 9: Asset Removal Warning for Output Ports', () => {
    test(
      'Warning shown when removing asset that is also an output port',
      migratedTo.browser(
        'src/test/browser/data-products/DataProductAssetsOutputPorts.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product with asset as output port via API', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);

          await dataProduct.addOutputPorts(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);
        });

        await test.step('Navigate to data product assets tab', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          const assetsTab = page.getByTestId('assets');
          await assetsTab.click();
          await waitForAllLoadersToDisappear(page);
        });

        await test.step('Delete asset and verify warning', async () => {
          const tableFqn = get(
            tables[0],
            'entityResponseData.fullyQualifiedName'
          );
          await page.getByTestId(`manage-button-${tableFqn}`).click();
          await page.getByTestId('delete-button').click();

          await page
            .getByTestId('output-port-removal-warning')
            .waitFor({ state: 'visible' });

          await expect(
            page.getByTestId('output-port-removal-warning')
          ).toBeVisible();
          await expect(
            page.locator('text=This asset is also configured as an Output Port')
          ).toBeVisible();
        });
      }
    );

    test(
      'No warning when removing asset that is NOT an output port',
      migratedTo.browser(
        'src/test/browser/data-products/DataProductAssetsOutputPorts.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product with asset (not output port) via API', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(tables[0], 'table'),
            createAssetRef(tables[1], 'table'),
          ]);

          await dataProduct.addOutputPorts(apiContext, [
            createAssetRef(tables[1], 'table'),
          ]);
        });

        await test.step('Navigate to data product assets tab', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          const assetsTab = page.getByTestId('assets');
          await assetsTab.click();
          await waitForAllLoadersToDisappear(page);
        });

        await test.step('Delete asset that is NOT an output port', async () => {
          const tableFqn = get(
            tables[0],
            'entityResponseData.fullyQualifiedName'
          );
          // The asset card body streams tags/owners/counts async — wait
          // for loaders so the manage-button click doesn't retry
          // "element is not stable" through the reflow.
          await waitForAllLoadersToDisappear(page);
          await page.getByTestId(`manage-button-${tableFqn}`).click();
          await page.getByTestId('delete-button').click();

          await expect(
            page.getByTestId('output-port-removal-warning')
          ).not.toBeVisible();
          await expect(
            page.getByText('Are you sure you want to remove')
          ).toBeVisible();
        });
      }
    );

    test(
      'Bulk delete shows warning listing only assets in output ports',
      migratedTo.browser(
        'src/test/browser/data-products/DataProductAssetsOutputPorts.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product with mixed assets via API', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(tables[0], 'table'),
            createAssetRef(tables[1], 'table'),
            createAssetRef(tables[2], 'table'),
          ]);

          await dataProduct.addOutputPorts(apiContext, [
            createAssetRef(tables[0], 'table'),
            createAssetRef(tables[1], 'table'),
          ]);
        });

        await test.step('Navigate to data product assets tab', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          const assetsTab = page.getByTestId('assets');
          await assetsTab.click();
          await waitForAllLoadersToDisappear(page);
        });

        await test.step('Select all assets and click bulk delete', async () => {
          // The core checkbox's <input> is visually hidden; the label takes the click.
          await page.getByTestId('select-all-assets').click();

          await page.getByTestId('delete-all-button').click();

          await expect(
            page.getByTestId('output-port-removal-warning')
          ).toBeVisible();
          await expect(
            page.locator(
              'text=The following asset(s) are also configured as Output Ports'
            )
          ).toBeVisible();

          const table1Name = get(tables[0], 'entityResponseData.displayName');
          const table2Name = get(tables[1], 'entityResponseData.displayName');
          const table3Name = get(tables[2], 'entityResponseData.displayName');

          const warningAlert = page.getByTestId('output-port-removal-warning');

          await expect(
            warningAlert.locator(`li:has-text("${table1Name}")`)
          ).toBeVisible();
          await expect(
            warningAlert.locator(`li:has-text("${table2Name}")`)
          ).toBeVisible();
          await expect(
            warningAlert.locator(`li:has-text("${table3Name}")`)
          ).not.toBeVisible();
        });
      }
    );

    test(
      'No warning when data product has no output ports',
      migratedTo.browser(
        'src/test/browser/data-products/DataProductAssetsOutputPorts.browser.test.tsx'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);

        await test.step('Create data product with assets but no output ports', async () => {
          const { apiContext } = await getApiContext(page);
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(tables[0], 'table'),
          ]);
        });

        await test.step('Navigate and delete asset', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          const assetsTab = page.getByTestId('assets');
          await assetsTab.click();
          await waitForAllLoadersToDisappear(page);

          const tableFqn = get(
            tables[0],
            'entityResponseData.fullyQualifiedName'
          );
          await page.getByTestId(`manage-button-${tableFqn}`).click();
          await page.getByTestId('delete-button').click();

          await expect(
            page.getByTestId('output-port-removal-warning')
          ).not.toBeVisible();
        });
      }
    );

    test(
      'Removing asset from data product also removes it from output ports',
      migratedTo.split(
        'src/test/browser/data-products/DataProductAssetsOutputPorts.browser.test.tsx',
        'DataProductResourceIT#test_removingAssetFromDataProductRemovesItFromOutputPorts'
      ),
      async ({ page }) => {
        const dataProduct = new DataProduct([domain]);
        const { apiContext } = await getApiContext(page);

        await test.step('Create data product with two assets as output ports via API', async () => {
          await dataProduct.create(apiContext);

          await dataProduct.addAssets(apiContext, [
            createAssetRef(tables[0], 'table'),
            createAssetRef(tables[1], 'table'),
          ]);

          await dataProduct.addOutputPorts(apiContext, [
            createAssetRef(tables[0], 'table'),
            createAssetRef(tables[1], 'table'),
          ]);

          await expect
            .poll(async () => {
              const response = await dataProduct.getOutputPorts(apiContext);

              return response?.paging?.total ?? response?.data?.length ?? 0;
            })
            .toBe(2);
        });

        await test.step('Navigate to data product and verify output ports', async () => {
          await sidebarClick(page, SidebarItem.DATA_PRODUCT);
          await selectDataProduct(page, dataProduct.data);
          await navigateToPortsTab(page);
          await verifyPortCounts(page, 0, 2);
        });

        await test.step('Go to assets tab and remove one asset', async () => {
          const assetsTab = page.getByTestId('assets');
          await assetsTab.click();
          await waitForAllLoadersToDisappear(page);

          const tableFqn = get(
            tables[0],
            'entityResponseData.fullyQualifiedName'
          );
          await page
            .locator(`[data-testid="table-data-card_${tableFqn}"]`)
            .getByTestId('asset-checkbox')
            .click();

          await page.getByTestId('delete-all-button').click();

          // Confirmation modal with output port warning should appear
          await expect(
            page.getByTestId('output-port-removal-warning')
          ).toBeVisible();

          const dialog = page.getByRole('dialog');
          await waitForOverlayToOpen(dialog);
          const removeRes = waitForResponseWithStatus(
            page,
            (res) =>
              res.url().includes('/assets/remove') &&
              res.request().method() === 'PUT',
            200
          );
          await dialog.getByTestId('save-button').click();
          await removeRes;

          await expect
            .poll(async () => {
              const response = await dataProduct.getOutputPorts(apiContext);

              return response?.paging?.total ?? response?.data?.length ?? 0;
            })
            .toBe(1);
        });

        await test.step('Verify output port was also removed', async () => {
          await navigateToPortsTab(page);
          await verifyPortCounts(page, 0, 1);
        });
      }
    );
  });
});
