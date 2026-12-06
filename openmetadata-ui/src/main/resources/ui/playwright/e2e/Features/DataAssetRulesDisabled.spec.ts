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
import { expect } from '@playwright/test';
import { migratedTo } from '../../constant/migration';
import { SERVICE_TYPE } from '../../constant/service';
import { DataProduct } from '../../support/domain/DataProduct';
import { Domain } from '../../support/domain/Domain';
import { ApiCollectionClass } from '../../support/entity/ApiCollectionClass';
import { ApiEndpointClass } from '../../support/entity/ApiEndpointClass';
import { ChartClass } from '../../support/entity/ChartClass';
import { ContainerClass } from '../../support/entity/ContainerClass';
import { DashboardClass } from '../../support/entity/DashboardClass';
import { DashboardDataModelClass } from '../../support/entity/DashboardDataModelClass';
import { DatabaseClass } from '../../support/entity/DatabaseClass';
import { DatabaseSchemaClass } from '../../support/entity/DatabaseSchemaClass';
import { DirectoryClass } from '../../support/entity/DirectoryClass';
import { FileClass } from '../../support/entity/FileClass';
import { MetricClass } from '../../support/entity/MetricClass';
import { MlModelClass } from '../../support/entity/MlModelClass';
import { PipelineClass } from '../../support/entity/PipelineClass';
import { SearchIndexClass } from '../../support/entity/SearchIndexClass';
import { ApiServiceClass } from '../../support/entity/service/ApiServiceClass';
import { DashboardServiceClass } from '../../support/entity/service/DashboardServiceClass';
import { DatabaseServiceClass } from '../../support/entity/service/DatabaseServiceClass';
import { DriveServiceClass } from '../../support/entity/service/DriveServiceClass';
import { MessagingServiceClass } from '../../support/entity/service/MessagingServiceClass';
import { MlmodelServiceClass } from '../../support/entity/service/MlmodelServiceClass';
import { PipelineServiceClass } from '../../support/entity/service/PipelineServiceClass';
import { SearchIndexServiceClass } from '../../support/entity/service/SearchIndexServiceClass';
import { StorageServiceClass } from '../../support/entity/service/StorageServiceClass';
import { SpreadsheetClass } from '../../support/entity/SpreadsheetClass';
import { StoredProcedureClass } from '../../support/entity/StoredProcedureClass';
import { TableClass } from '../../support/entity/TableClass';
import { TopicClass } from '../../support/entity/TopicClass';
import { WorksheetClass } from '../../support/entity/WorksheetClass';
import { Glossary } from '../../support/glossary/Glossary';
import { GlossaryTerm } from '../../support/glossary/GlossaryTerm';
import { TeamClass } from '../../support/team/TeamClass';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import {
  assignDataProduct,
  descriptionBoxReadOnly,
  redirectToHomePage,
  toastNotification,
} from '../../utils/common';
import { DATA_ASSET_RULES } from '../../utils/dataAssetRules';
import { addAssetsToDataProduct } from '../../utils/domain';
import { setDomain } from '../../utils/domainPicker';
import {
  addMultiOwner,
  assignGlossaryTerm,
  waitForAllLoadersToDisappear,
} from '../../utils/entity';
import {
  createDatabaseRowDetails,
  createDatabaseSchemaRowDetails,
  createTableRowDetails,
  fillRowDetails,
  validateImportStatus,
} from '../../utils/importUtils';
import { visitServiceDetailsPage } from '../../utils/service';
import { test } from '../fixtures/pages';

const entities = [
  ApiEndpointClass,
  TableClass,
  StoredProcedureClass,
  DashboardClass,
  PipelineClass,
  TopicClass,
  MlModelClass,
  ContainerClass,
  SearchIndexClass,
  DashboardDataModelClass,
  MetricClass,
  ChartClass,
  DirectoryClass,
  FileClass,
  SpreadsheetClass,
  WorksheetClass,
  ApiServiceClass,
  ApiCollectionClass,
  DatabaseServiceClass,
  DashboardServiceClass,
  MessagingServiceClass,
  MlmodelServiceClass,
  PipelineServiceClass,
  SearchIndexServiceClass,
  StorageServiceClass,
  DatabaseClass,
  DatabaseSchemaClass,
  DriveServiceClass,
] as const;

// The specs' types split across two browser test files: data assets, and
// services with the database, schema and API collection pages under them.
const SERVICE_LEVEL_TYPES = ['Database', 'Database Schema', 'Api Collection'];
const rulesBrowserTest = (entityName: string) =>
  `src/test/browser/data-asset-rules/DataAssetRulesOff.${
    entityName.includes('Service') || SERVICE_LEVEL_TYPES.includes(entityName)
      ? 'Services'
      : 'DataAssets'
  }.browser.test.tsx`;

const user = new UserClass();
const user2 = new UserClass();
const team = new TeamClass();
const table = new TableClass();
const table2 = new TableClass();
const table3 = new TableClass();
const domain = new Domain();
const domain2 = new Domain();
const testDataProducts = [new DataProduct([domain]), new DataProduct([domain])];
const createdDataProducts: DataProduct[] = [];
const glossary = new Glossary();
const glossaryTerm = new GlossaryTerm(glossary);
const glossaryTerm2 = new GlossaryTerm(glossary);

test.beforeAll('Setup pre-requests', async ({ browser }) => {
  createdDataProducts.length = 0;
  test.setTimeout(test.info().timeout * 3);

  const { apiContext, afterAction } = await performAdminLogin(browser);
  await user.create(apiContext);
  await user2.create(apiContext);
  await team.create(apiContext);
  await table.create(apiContext);
  await table2.create(apiContext);
  await table3.create(apiContext);
  await domain.create(apiContext);
  await domain2.create(apiContext);
  for (const dp of testDataProducts) {
    await dp.create(apiContext);
    createdDataProducts.push(dp);
  }
  await glossary.create(apiContext);
  await glossaryTerm.create(apiContext);
  await glossaryTerm2.create(apiContext);

  // Enable All the Data Asset Rules
  await apiContext.put(`/api/v1/system/settings`, {
    data: {
      config_type: 'entityRulesSettings',
      config_value: {
        entitySemantics: DATA_ASSET_RULES.map((item) => ({
          ...item,
          enabled: false,
        })),
      },
    },
    headers: {
      'Content-Type': 'application/json',
    },
  });

  await afterAction();
});

test.describe(
  `Data Asset Rules Disabled`,
  {
    tag: '@dataAssetRules',
  },
  () => {
    for (const EntityClass of entities) {
      const entity = new EntityClass();
      const entityName = entity.getType();

      test(
        `Verify the ${entityName} entity item action after rules disabled`,
        migratedTo.split(
          rulesBrowserTest(entityName),
          'DataAssetRulesIT#rulesOff_acceptSeveralOwnersDomainsDataProductsAndGlossaryTerms'
        ),
        async ({ page, browser }) => {
          test.slow(true);

          const { apiContext, afterAction } = await performAdminLogin(browser);
          await entity.create(apiContext);
          await afterAction();

          await redirectToHomePage(page);
          await entity.visitEntityPage(page);

          // Assign and Team and User both owner together
          const teamName = team.responseData.displayName;
          await addMultiOwner({
            page,
            ownerNames: [user.getUserDisplayName(), user2.getUserDisplayName()],
            activatorBtnDataTestId: 'edit-owner',
            resultTestId: 'data-assets-header',
            endpoint: entity.endpoint,
            type: 'Users',
          });

          await page.click(`[data-testid="edit-owner"]`);

          await expect(
            page.locator("[data-testid='select-owner-tabs']")
          ).toBeVisible();

          await waitForAllLoadersToDisappear(
            page.getByRole('tabpanel', { name: /Users/ })
          );

          await page
            .locator("[data-testid='select-owner-tabs']")
            .getByRole('tab', { name: 'Teams' })
            .click();

          await waitForAllLoadersToDisappear(
            page.getByRole('tabpanel', { name: 'Teams' })
          );

          const teamsSearchBar = page.getByTestId(
            'owner-select-teams-search-bar'
          );
          await teamsSearchBar.waitFor({ state: 'visible' });

          const searchUser = page.waitForResponse(
            `/api/v1/search/query?q=*${encodeURIComponent(teamName)}*`
          );
          await teamsSearchBar.fill(teamName);
          await searchUser;

          const ownerItem = page
            .locator('[data-testid="owner-option"]')
            .filter({ hasText: teamName });

          await ownerItem.waitFor({ state: 'visible' });
          await ownerItem.click();
          const patchRequest = page.waitForResponse(
            `/api/v1/${entity.endpoint}/*`
          );
          await page
            .locator('[data-testid="owner-select-teams-panel"]')
            .getByTestId('selectable-list-update-btn')
            .click();
          await patchRequest;

          for (const name of [
            user.getUserDisplayName(),
            user2.getUserDisplayName(),
            teamName,
          ]) {
            await expect(
              page.getByTestId('data-assets-header').getByTestId(`${name}`)
            ).toBeVisible();
          }

          await setDomain(page, domain.responseData);
          await setDomain(page, domain2.responseData, { verify: 'none' });

          await expect(page.getByTestId('show-all-domains')).toBeVisible();

          // Add Multiple DataProduct, since default single select is off
          if (!entityName.includes('Service')) {
            await assignDataProduct(page, domain.responseData, [
              createdDataProducts[0].responseData,
            ]);

            await assignDataProduct(
              page,
              domain.responseData,
              [createdDataProducts[1].responseData],
              'Edit'
            );
          }

          // Add Multiple GlossaryTerm to Table
          await assignGlossaryTerm(
            page,
            glossaryTerm.responseData,
            'Add',
            entity.endpoint
          );
          await assignGlossaryTerm(
            page,
            glossaryTerm2.responseData,
            'Edit',
            entity.endpoint
          );
        }
      );
    }
  }
);

// Stays in Playwright: each test runs the real async CSV import job (with its
// websocket progress) against a server whose rules are off. The bulk-edit grid
// itself is covered by the BulkImport.* browser tests.
test.describe(
  `Data Asset Rules Disabled Bulk Edit Actions`,
  {
    tag: '@dataAssetRules',
  },
  () => {
    const glossaryDetails = {
      name: glossaryTerm.data.name,
      parent: glossary.data.name,
    };

    const databaseSchemaDetails1 = {
      ...createDatabaseSchemaRowDetails(),
      glossary: glossaryDetails,
    };

    const tableDetails1 = {
      ...createTableRowDetails(),
      glossary: glossaryDetails,
    };

    test.beforeEach(async ({ page }) => {
      await redirectToHomePage(page);
    });

    test('Database service', async ({ page, browser }) => {
      test.slow(true);

      // Bulk-edit-import runs at the service level with recursive=false and
      // asserts passed/processed counts — a shared service would contain
      // other workers' databases and break the count.
      const table = new TableClass({ service: new DatabaseServiceClass() });

      const { apiContext, afterAction } = await performAdminLogin(browser);
      await table.create(apiContext);

      await test.step('Perform bulk edit action', async () => {
        const databaseDetails = {
          ...createDatabaseRowDetails(),
          domains: domain.responseData,
          glossary: glossaryDetails,
        };

        await visitServiceDetailsPage(
          page,
          {
            name: table.service.name,
            type: SERVICE_TYPE.Database,
          },
          false
        );
        await page.click('[data-testid="bulk-edit-table"]');

        await waitForAllLoadersToDisappear(page);

        // Adding some assertion to make sure that CSV loaded correctly
        await expect(page.locator('.rdg-header-row')).toBeVisible();
        await expect(page.getByRole('button', { name: 'Next' })).toBeVisible();
        await expect(
          page.getByRole('button', { name: 'Previous' })
        ).not.toBeVisible();

        // Wait for grid cells to be ready for interaction
        await page
          .locator('.rdg-cell[role="gridcell"]')
          .first()
          .waitFor({ state: 'visible' });

        // Click on first cell and edit

        await page.click('.rdg-cell[role="gridcell"]');
        await fillRowDetails(
          {
            ...databaseDetails,
            name: table.database.name,
            owners: [
              user.responseData?.['displayName'],
              user2.responseData?.['displayName'],
            ],
            teamOwners: [team.responseData?.['displayName']],
            retentionPeriod: undefined,
            sourceUrl: undefined,
          },
          page,
          undefined,
          undefined,
          true
        );

        await page.getByRole('button', { name: 'Next' }).click();

        await validateImportStatus(page, {
          passed: '1',
          processed: '1',
          failed: '0',
        });

        const updateButtonResponse = page.waitForResponse(
          `/api/v1/services/databaseServices/name/*/importAsync?*dryRun=false&recursive=false*`
        );
        const navigationPromise = page.waitForEvent('framenavigated');

        await page.getByRole('button', { name: 'Update' }).click();

        await page
          .locator('.inovua-react-toolkit-load-mask__background-layer')
          .waitFor({ state: 'detached' });
        await updateButtonResponse;
        await navigationPromise;
        await toastNotification(page, /details updated successfully/);

        await page.click('[data-testid="databases"]');

        // Verify Details updated
        await expect(page.getByTestId('column-name')).toHaveText(
          `${table.database.name}${databaseDetails.displayName}`
        );

        await expect(
          page.locator(`td ${descriptionBoxReadOnly}`)
        ).toContainText('Playwright Database description.');

        // Verify Owners
        await expect(
          page.getByTestId(user.responseData?.['displayName'])
        ).toBeVisible();
        await expect(
          page.getByTestId(user2.responseData?.['displayName'])
        ).toBeVisible();

        await expect(
          page.getByTestId(team.responseData?.['displayName'])
        ).toBeVisible();

        // Verify Tags
        await expect(
          page.getByRole('link', {
            name: 'Sensitive',
          })
        ).toBeVisible();

        // Verify Tier
        await expect(
          page.getByRole('link', {
            name: 'Tier1',
          })
        ).toBeVisible();

        // Verify Certification
        await expect(
          page.getByRole('link', {
            name: 'Gold',
          })
        ).toBeVisible();

        await expect(
          page.getByRole('link', {
            name: glossaryTerm.data.displayName,
          })
        ).toBeVisible();
      });

      await table.delete(apiContext);
      await afterAction();
    });

    test('Database', async ({ page, browser }) => {
      test.slow(true);

      // Navigates the service page and picks the database row by name — a
      // shared databaseService listing contains other workers' databases
      // and hides the target row under pagination.
      const table = new TableClass({ service: new DatabaseServiceClass() });

      const { apiContext, afterAction } = await performAdminLogin(browser);
      await table.create(apiContext);

      await test.step('Perform bulk edit action', async () => {
        // visit entity Page
        await visitServiceDetailsPage(
          page,
          {
            name: table.service.name,
            type: SERVICE_TYPE.Database,
          },
          false
        );

        const databaseResponse = page.waitForResponse(
          `/api/v1/databases/name/*${table.database.name}?**`
        );
        await page.getByTestId(table.database.name).click();
        await databaseResponse;

        await page.click('[data-testid="bulk-edit-table"]');

        await waitForAllLoadersToDisappear(page);

        // Adding some assertion to make sure that CSV loaded correctly
        await expect(page.locator('.rdg-header-row')).toBeVisible();
        await expect(page.getByRole('button', { name: 'Next' })).toBeVisible();
        await expect(
          page.getByRole('button', { name: 'Previous' })
        ).not.toBeVisible();

        // Wait for grid cells to be ready for interaction
        await page
          .locator('.rdg-cell[role="gridcell"]')
          .first()
          .waitFor({ state: 'visible' });

        // click on last row first cell
        await page.click('.rdg-cell[role="gridcell"]');

        // Click on first cell and edit
        await fillRowDetails(
          {
            ...databaseSchemaDetails1,
            name: table.schema.name,
            owners: [
              user.responseData?.['displayName'],
              user2.responseData?.['displayName'],
            ],
            teamOwners: [team.responseData?.['displayName']],
            domains: domain.responseData,
          },
          page,
          undefined,
          undefined,
          true
        );

        await page.getByRole('button', { name: 'Next' }).click();
        const loader = page.locator(
          '.inovua-react-toolkit-load-mask__background-layer'
        );

        await loader.waitFor({ state: 'hidden' });

        await validateImportStatus(page, {
          passed: '1',
          processed: '1',
          failed: '0',
        });

        await page.locator('.rdg-header-row').waitFor({
          state: 'visible',
        });
        const updateButtonResponse = page.waitForResponse(
          `/api/v1/databases/name/*/importAsync?*dryRun=false&recursive=false*`
        );
        const navigationPromise = page.waitForEvent('framenavigated');
        await page.getByRole('button', { name: 'Update' }).click();
        await page
          .locator('.inovua-react-toolkit-load-mask__background-layer')
          .waitFor({ state: 'detached' });
        await updateButtonResponse;
        await navigationPromise;
        await toastNotification(page, /details updated successfully/);

        // Verify Details updated
        await expect(page.getByTestId('column-name')).toHaveText(
          `${table.schema.name}${databaseSchemaDetails1.displayName}`
        );

        await expect(
          page.locator(`td ${descriptionBoxReadOnly}`)
        ).toContainText('Playwright Database Schema description.');

        // Verify Owners
        await expect(
          page.getByTestId(user.responseData?.['displayName'])
        ).toBeVisible();

        await expect(
          page.getByTestId(user2.responseData?.['displayName'])
        ).toBeVisible();

        await expect(
          page.getByTestId(team.responseData?.['displayName'])
        ).toBeVisible();

        await page.getByTestId('column-display-name').click();

        await waitForAllLoadersToDisappear(page);

        // Verify Tags
        await expect(
          page.getByRole('link', {
            name: 'Sensitive',
          })
        ).toBeVisible();

        // Verify Tier
        await expect(
          page.getByRole('link', {
            name: 'Tier1',
          })
        ).toBeVisible();

        // Verify Certification
        await expect(
          page.getByRole('link', {
            name: 'Gold',
          })
        ).toBeVisible();

        await expect(
          page.getByRole('link', {
            name: glossaryTerm.data.displayName,
          })
        ).toBeVisible();
      });

      await table.delete(apiContext);
      await afterAction();
    });

    test('Database Schema', async ({ page, browser }) => {
      test.slow(true);

      // Navigates service → database → schema; the shared listing pollutes
      // every hop with other workers' rows.
      const table = new TableClass({ service: new DatabaseServiceClass() });

      const { apiContext, afterAction } = await performAdminLogin(browser);
      await table.create(apiContext);

      await test.step('Perform bulk edit action', async () => {
        // visit entity page
        await visitServiceDetailsPage(
          page,
          {
            name: table.service.name,
            type: SERVICE_TYPE.Database,
          },
          false
        );

        const databaseResponse = page.waitForResponse(
          `/api/v1/databases/name/*${table.database.name}?**`
        );
        await page.getByTestId(table.database.name).click();
        await databaseResponse;
        const databaseSchemaResponse = page.waitForResponse(
          `/api/v1/databaseSchemas/name/*${table.schema.name}?*`
        );
        await page.getByTestId(table.schema.name).click();
        await databaseSchemaResponse;

        await page.click('[data-testid="bulk-edit-table"]');

        // Adding some assertion to make sure that CSV loaded correctly
        await expect(page.locator('.rdg-header-row')).toBeVisible();
        await expect(page.getByRole('button', { name: 'Next' })).toBeVisible();
        await expect(
          page.getByRole('button', { name: 'Previous' })
        ).not.toBeVisible();

        // Wait for grid cells to be ready for interaction
        await page
          .locator('.rdg-cell[role="gridcell"]')
          .first()
          .waitFor({ state: 'visible' });

        // Click on first cell and edit
        await page.click('.rdg-cell[role="gridcell"]');
        await fillRowDetails(
          {
            ...tableDetails1,
            name: table.entity.name,
            owners: [
              user.responseData?.['displayName'],
              user2.responseData?.['displayName'],
            ],
            teamOwners: [team.responseData?.['displayName']],
            domains: domain.responseData,
          },
          page,
          undefined,
          undefined,
          true
        );

        await page.getByRole('button', { name: 'Next' }).click();

        await validateImportStatus(page, {
          passed: '1',
          processed: '1',
          failed: '0',
        });
        const updateButtonResponse = page.waitForResponse(
          `/api/v1/databaseSchemas/name/*/importAsync?*dryRun=false&recursive=false*`
        );
        const navigationPromise = page.waitForEvent('framenavigated');
        await page.getByRole('button', { name: 'Update' }).click();

        await updateButtonResponse;
        await navigationPromise;
        await toastNotification(page, /details updated successfully/);

        // Verify Details updated
        await expect(page.getByTestId('column-name')).toHaveText(
          `${table.entity.name}${tableDetails1.displayName}`
        );

        await expect(
          page.locator(`td ${descriptionBoxReadOnly}`)
        ).toContainText('Playwright Table description');

        // Go to Table Page
        await page
          .getByTestId('column-display-name')
          .getByTestId(table.entity.name)
          .click();
        await waitForAllLoadersToDisappear(page);

        // Verify Domain
        await expect(
          page.getByTestId(
            `domain-tag-${domain.responseData.fullyQualifiedName}`
          )
        ).toBeVisible();

        // Verify Owners
        await expect(
          page.getByTestId(user.responseData?.['displayName'])
        ).toBeVisible();

        await expect(
          page.getByTestId(user2.responseData?.['displayName'])
        ).toBeVisible();

        await expect(
          page.getByTestId(team.responseData?.['displayName'])
        ).toBeVisible();

        // Verify Tags
        await expect(
          page.getByRole('link', {
            name: 'Sensitive',
          })
        ).toBeVisible();

        // Verify Tier
        await expect(
          page.getByRole('link', {
            name: 'Tier1',
          })
        ).toBeVisible();

        // Verify Certification
        await expect(
          page.getByTestId('certification-Certification.Gold')
        ).toBeVisible();

        // Scoped to the entity's own glossary panel: a term on a table is inherited by every one
        // of its columns, so an unscoped link lookup also matches the chip rendered on each column
        // row and trips strict mode.
        await expect(
          page.getByTestId('KnowledgePanel.GlossaryTerms').getByRole('link', {
            name: glossaryTerm.data.displayName,
          })
        ).toBeVisible();
      });

      await table.delete(apiContext);
      await afterAction();
    });
  }
);

test.describe(
  `GlossaryTerm Domain Entity Rules Disabled`,
  {
    tag: '@dataAssetRules',
  },
  () => {
    // Verify glossary term allows multiple domains when entity rules are disabled
    test(
      'should allow multiple domain selection for glossary term when entity rules are disabled',
      migratedTo.split(
        'src/test/browser/data-asset-rules/DataAssetRulesDomains.browser.test.tsx',
        'DataAssetRulesIT#rulesOff_acceptSeveralOwnersDomainsDataProductsAndGlossaryTerms'
      ),
      async ({ page, browser }) => {
        test.slow(true);
        const { apiContext, afterAction } = await performAdminLogin(browser);
        const testDomain1 = new Domain();
        const testDomain2 = new Domain();
        const testGlossary = new Glossary();
        const testGlossaryTerm = new GlossaryTerm(testGlossary);

        try {
          await testDomain1.create(apiContext);
          await testDomain2.create(apiContext);
          await testGlossary.create(apiContext);
          await testGlossaryTerm.create(apiContext);

          // Navigate to glossary term page with full page load
          await page.goto(
            `/glossary/${encodeURIComponent(
              testGlossaryTerm.responseData.fullyQualifiedName
            )}`,
            { waitUntil: 'domcontentloaded' }
          );

          // Wait for page to be fully loaded
          await page.waitForLoadState('domcontentloaded');
          await waitForAllLoadersToDisappear(page);

          // Open domain selector to verify multi-select mode (checkboxes visible)
          await page.getByTestId('add-domain').click();
          await waitForAllLoadersToDisappear(page);

          // Verify checkboxes ARE present (multi-select mode)
          await expect(
            page
              .getByTestId('domain-selectable-tree-popover')
              .locator('[data-testid^="checkbox-"]')
          ).not.toHaveCount(0);

          // Close the selector by clicking cancel btn
          await page.getByTestId('close-btn').click();

          // Wait for domain selector to be fully closed
          await page.getByTestId('domain-selectable-tree-search').waitFor({
            state: 'detached',
          });

          // Assign first domain (multi-select mode)
          await setDomain(page, testDomain1.responseData);

          // Assign second domain (should ADD to first, not replace)
          await setDomain(page, testDomain2.responseData, {
            trigger: 'edit-domain',
          });

          // Verify both domains are visible (multi-select mode allows multiple)
          // Use filter to find specific domain links
          await expect(
            page.getByTestId(
              `domain-tag-${testDomain1.responseData.fullyQualifiedName}`
            )
          ).toBeVisible();
          await expect(
            page.getByTestId(
              `domain-tag-${testDomain2.responseData.fullyQualifiedName}`
            )
          ).toBeVisible();
        } finally {
          await testGlossaryTerm.delete(apiContext);
          await testGlossary.delete(apiContext);
          await testDomain1.delete(apiContext);
          await testDomain2.delete(apiContext);
          await afterAction();
        }
      }
    );
  }
);

test.describe(
  `Data Product Domain Validation Rule Disabled`,
  {
    tag: '@dataAssetRules',
  },
  () => {
    const assetDomain = new Domain();
    const productDomain = new Domain();
    const crossDomainDataProduct = new DataProduct([productDomain]);
    const crossTable = new TableClass();
    // Dedicated fixtures for the "Add Assets" picker test so its precondition
    // (the Data Product starts with zero assets) is not affected by the
    // asset-level assignment performed by the first test.
    const pickerDataProduct = new DataProduct([productDomain]);
    const pickerTable = new TableClass();

    test.beforeAll('Setup cross-domain data', async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      await assetDomain.create(apiContext);
      await productDomain.create(apiContext);
      await crossDomainDataProduct.create(apiContext);
      await crossTable.create(apiContext);
      await pickerDataProduct.create(apiContext);
      await pickerTable.create(apiContext);
      // The picker table lives in a different domain than the Data Product.
      await pickerTable.patch({
        apiContext,
        patchData: [
          {
            op: 'add',
            path: '/domains',
            value: [{ id: assetDomain.responseData.id, type: 'domain' }],
          },
        ],
      });
      await afterAction();
    });

    test.afterAll('Cleanup cross-domain data', async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      await pickerTable.delete(apiContext);
      await pickerDataProduct.delete(apiContext);
      await crossTable.delete(apiContext);
      await crossDomainDataProduct.delete(apiContext);
      await productDomain.delete(apiContext);
      await assetDomain.delete(apiContext);
      await afterAction();
    });

    // With the "Data Product Domain Validation" rule disabled, the Data Product
    // dropdown is no longer scoped to the asset's domain, so an asset can be
    // assigned a Data Product that belongs to a different domain.
    test(
      'should allow assigning a Data Product from a different domain',
      migratedTo.split(
        'src/test/browser/data-asset-rules/DataAssetRulesDomains.browser.test.tsx',
        'DataAssetRulesIT#rulesOff_acceptSeveralOwnersDomainsDataProductsAndGlossaryTerms'
      ),
      async ({ page }) => {
        await redirectToHomePage(page);
        await crossTable.visitEntityPage(page);

        // Asset belongs to assetDomain only.
        await setDomain(page, assetDomain.responseData);

        // The Data Product from productDomain can be assigned even though the
        // asset is in assetDomain, because the domain validation rule is disabled
        // and the dropdown lists Data Products across all domains.
        await assignDataProduct(page, assetDomain.responseData, [
          crossDomainDataProduct.responseData,
        ]);

        await expect(
          page
            .getByTestId('KnowledgePanel.DataProducts')
            .getByTestId('data-products-list')
            .getByTestId(
              `data-product-${crossDomainDataProduct.responseData.fullyQualifiedName}`
            )
        ).toBeVisible();
      }
    );

    // With the rule disabled, the "Add Assets" picker on a Data Product must
    // surface assets from every domain, not only the Data Product's own domain,
    // so a cross-domain asset can be added. This mirrors the asset-side fix from
    // the reverse direction (#32297).
    test(
      'should list cross-domain assets in the Add Assets picker',
      migratedTo.split(
        'src/test/browser/data-asset-rules/DataAssetRulesDomains.browser.test.tsx',
        'DataAssetRulesIT#domainRule_decidesWhetherADataProductTakesAnAssetFromAnotherDomain'
      ),
      async ({ page }) => {
        await redirectToHomePage(page);
        await pickerDataProduct.visitEntityPage(page);

        // pickerTable belongs to assetDomain while pickerDataProduct belongs to
        // productDomain; the helper fails if the card never appears in the picker.
        await addAssetsToDataProduct(
          page,
          pickerDataProduct.responseData.fullyQualifiedName,
          [pickerTable]
        );
      }
    );
  }
);
