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
import { expect, mergeTests } from '@playwright/test';
import { SERVICE_TYPE } from '../../constant/service';
import { Domain } from '../../support/domain/Domain';
import { DatabaseServiceClass } from '../../support/entity/service/DatabaseServiceClass';
import { TableClass } from '../../support/entity/TableClass';
import { test as isolatedUserTest } from '../../support/fixtures/isolatedUser';
import { Glossary } from '../../support/glossary/Glossary';
import { GlossaryTerm } from '../../support/glossary/GlossaryTerm';
import { TeamClass } from '../../support/team/TeamClass';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import {
  descriptionBoxReadOnly,
  redirectToHomePage,
  toastNotification,
} from '../../utils/common';
import { DATA_ASSET_RULES } from '../../utils/dataAssetRules';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import {
  createDatabaseRowDetails,
  createDatabaseSchemaRowDetails,
  createTableRowDetails,
  fillRowDetails,
  validateImportStatus,
} from '../../utils/importUtils';
import { visitServiceDetailsPage } from '../../utils/service';
import { test as base } from '../fixtures/pages';

// An admin of its own per worker: the server caps each user at 5 queued or
// running import/export jobs, and the shared admin's slots are taken by every
// other import/export spec running in parallel.
const test = mergeTests(base, isolatedUserTest);

test.use({ isolatedUserOptions: { isAdmin: true } });

const user = new UserClass();
const user2 = new UserClass();
const team = new TeamClass();
const domain = new Domain();
const glossary = new Glossary();
const glossaryTerm = new GlossaryTerm(glossary);

test.beforeAll('Setup pre-requests', async ({ browser }) => {
  test.setTimeout(test.info().timeout * 3);

  const { apiContext, afterAction } = await performAdminLogin(browser);
  await user.create(apiContext);
  await user2.create(apiContext);
  await team.create(apiContext);
  await domain.create(apiContext);
  await glossary.create(apiContext);
  await glossaryTerm.create(apiContext);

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

    test.beforeEach(async ({ isolatedUserPage: page }) => {
      await redirectToHomePage(page);
    });

    test('Database service', async ({ isolatedUserPage: page, browser }) => {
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

    test('Database', async ({ isolatedUserPage: page, browser }) => {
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

    test('Database Schema', async ({ isolatedUserPage: page, browser }) => {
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
