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
import { APIRequestContext, Page } from '@playwright/test';
import { CUSTOM_PROPERTIES_ENTITIES } from '../../constant/customProperty';
import {
  CUSTOM_PROPERTIES_TYPES,
  FIELD_VALUES_CUSTOM_PROPERTIES,
} from '../../constant/glossaryImportExport';
import { GlobalSettingOptions } from '../../constant/settings';
import { SidebarItem } from '../../constant/sidebar';
import { EntityTypeEndpoint } from '../../support/entity/Entity.interface';
import { expect, test } from '../../support/fixtures/base';
import { Glossary } from '../../support/glossary/Glossary';
import { GlossaryTerm } from '../../support/glossary/GlossaryTerm';
import { UserClass } from '../../support/user/UserClass';
import { createAdminApiContext } from '../../utils/admin';
import {
  closeFirstPopupAlert,
  fetchCompletedCsvAsyncJobResult,
  getApiContext,
  redirectToHomePage,
  uuid,
} from '../../utils/common';
import {
  addCustomPropertiesForEntity,
  deleteCreatedProperty,
} from '../../utils/customProperty';
import {
  addMultiOwner,
  waitForAllLoadersToDisappear,
} from '../../utils/entity';
import { selectActiveGlossary } from '../../utils/glossary';
import {
  createGlossaryTermRowDetails,
  fillGlossaryRowDetails,
  saveBulkImport,
  startCsvPreviewAndWaitForGrid,
  validateImportStatus,
} from '../../utils/importUtils';
import { settingClick, sidebarClick } from '../../utils/sidebar';

// Dedicated admin user for glossary import/export tests. Using a fresh user
// instead of the shared admin.json session prevents completed export/import
// jobs from accumulating in the admin background-jobs tray and blocking other
// admin tests that run in the same CI worker.
const glossaryExportUser = new UserClass(undefined, true);

const user1 = new UserClass();
const user2 = new UserClass();
const user3 = new UserClass();
const glossary1 = new Glossary();
const glossary2 = new Glossary();
const glossaryTerm1 = new GlossaryTerm(glossary1);
const glossaryTerm2 = new GlossaryTerm(glossary2);
const propertiesList = Object.values(CUSTOM_PROPERTIES_TYPES);

const propertyListName: Record<string, string> = {};

const additionalGlossaryTerm = createGlossaryTermRowDetails();

type CsvExportResponse = {
  jobId: string;
};

const selectGlossaryManageItem = async (page: Page, itemTestId: string) => {
  await page.getByTestId('manage-button').click();

  const manageDropdown = page.getByTestId('manage-dropdown-list-container');

  await expect(manageDropdown).toBeVisible();
  await manageDropdown.getByTestId(itemTestId).click();
};

const exportActiveGlossaryCsv = async (
  page: Page,
  apiContext: APIRequestContext
) => {
  const exportResponsePromise = page.waitForResponse(
    (response) =>
      response.url().includes('/api/v1/glossaries/name/') &&
      response.url().includes('/exportAsync') &&
      response.request().method() === 'GET'
  );

  await selectGlossaryManageItem(page, 'export-button');

  const exportResponse = await exportResponsePromise;
  expect(exportResponse.ok()).toBeTruthy();

  const { jobId } = (await exportResponse.json()) as CsvExportResponse;

  return fetchCompletedCsvAsyncJobResult(apiContext, jobId);
};

test.describe('Glossary Bulk Import Export', { tag: '@import-export' }, () => {
  test.beforeAll('setup pre-test', async () => {
    const { apiContext, afterAction } = await createAdminApiContext();

    await glossaryExportUser.create(apiContext);
    await user1.create(apiContext);
    await user2.create(apiContext);
    await user3.create(apiContext);
    await glossary1.create(apiContext);
    await glossary2.create(apiContext);
    await glossaryTerm1.create(apiContext);
    await glossaryTerm2.create(apiContext);

    await afterAction();
  });

  test.afterAll('Cleanup', async () => {
    const { apiContext, afterAction } = await createAdminApiContext();

    await glossaryExportUser.delete(apiContext);
    await user1.delete(apiContext);
    await user2.delete(apiContext);
    await user3.delete(apiContext);
    await glossary1.delete(apiContext);
    await glossary2.delete(apiContext);

    await afterAction();
  });

  test.beforeEach(async ({ page }) => {
    await glossaryExportUser.signIn(page);
    await redirectToHomePage(page);
  });

  test('Glossary Bulk Import Export', async ({ page }) => {
    test.setTimeout(5 * 60 * 1000);
    let glossary1CsvContent = '';

    await test.step('create custom properties for extension edit', async () => {
      for (const property of propertiesList) {
        const entity = CUSTOM_PROPERTIES_ENTITIES.entity_glossaryTerm;
        const propertyName = `pwcustomproperty${entity.name}test${uuid()}`;
        propertyListName[property] = propertyName;

        await settingClick(page, GlobalSettingOptions.GLOSSARY_TERM, true);

        await addCustomPropertiesForEntity({
          page,
          propertyName,
          customPropertyData: entity,
          customType: property,
          tableConfig: {
            columns: FIELD_VALUES_CUSTOM_PROPERTIES.TABLE.columns,
          },
        });
      }
    });

    await test.step('should export data glossary term details', async () => {
      const { apiContext, afterAction } = await getApiContext(page);
      await sidebarClick(page, SidebarItem.GLOSSARY);
      await selectActiveGlossary(page, glossary1.data.displayName);

      try {
        glossary1CsvContent = await exportActiveGlossaryCsv(page, apiContext);
        await page
          .getByRole('button', { name: 'Clear completed', exact: true })
          .click();
        await expect(
          page.getByRole('heading', { name: 'Background jobs', exact: true })
        ).toBeHidden();
      } finally {
        await afterAction();
      }
    });

    await test.step('should import and edit with one additional glossaryTerm', async () => {
      await sidebarClick(page, SidebarItem.GLOSSARY);
      await selectActiveGlossary(page, glossary1.data.displayName);

      // Update Reviewer
      await addMultiOwner({
        page,
        ownerNames: [user3.getUserDisplayName()],
        activatorBtnDataTestId: 'Add',
        resultTestId: 'glossary-reviewer-name',
        endpoint: EntityTypeEndpoint.Glossary,
        type: 'Users',
      });

      // Safety check to close potential glossary not found alert
      // Arrived due to parallel testing
      await closeFirstPopupAlert(page);

      await selectGlossaryManageItem(page, 'import-button');
      await page.locator('[type="file"]').waitFor({ state: 'attached' });
      await page.setInputFiles('[type="file"]', {
        name: `${glossary1.data.displayName}.csv`,
        mimeType: 'text/csv',
        buffer: Buffer.from(glossary1CsvContent),
      });

      await startCsvPreviewAndWaitForGrid(page);

      // Adding some assertion to make sure that CSV loaded correctly
      await expect(page.locator('.rdg-header-row')).toBeVisible();
      await expect(page.getByTestId('add-row-btn')).toBeVisible();
      await expect(page.getByRole('button', { name: 'Next' })).toBeVisible();
      await expect(
        page.getByRole('button', { name: 'Previous' })
      ).toBeVisible();

      const rowCount = await page.locator('.rdg-row').count();
      await page.click('[data-testid="add-row-btn"]');
      await expect(page.locator('.rdg-row')).toHaveCount(rowCount + 1);

      // click on last row first cell
      const lastRow = page.locator('.rdg-row').last();
      const firstCell = lastRow.locator('.rdg-cell').first();
      await firstCell.click();

      // Click on first cell and edit
      await fillGlossaryRowDetails(
        {
          ...additionalGlossaryTerm,
          owners: [user1.responseData?.['displayName']],
          reviewers: [user2.responseData?.['displayName']],
          relatedTerm: {
            parent: glossary2.data.name,
            name: glossaryTerm2.data.name,
          },
        },
        page,
        propertyListName
      );

      await page.getByRole('button', { name: 'Next' }).click();
      const loader = page.locator(
        '.inovua-react-toolkit-load-mask__background-layer'
      );

      await loader.waitFor({ state: 'hidden' });

      await validateImportStatus(page, {
        passed: '2',
        processed: '2',
        failed: '0',
      });

      await page.locator('.rdg-header-row').waitFor({
        state: 'visible',
      });

      const rowStatus = ['Entity updated', 'Entity created'];

      await expect(page.locator('.rdg-cell-details')).toHaveText(rowStatus);

      await saveBulkImport(
        page,
        'glossaries',
        `Glossary ${glossary1.responseData.fullyQualifiedName} details updated successfully`
      );
    });

    await test.step('should verify bulk import details in version history', async () => {
      await sidebarClick(page, SidebarItem.GLOSSARY);
      await selectActiveGlossary(page, glossary1.data.displayName);
      const versionResponse = page.waitForResponse(
        /\/api\/v1\/glossaries\/[^/]+\/versions\/[^/]+$/
      );
      await page.click('[data-testid="version-button"]');
      await versionResponse;
      await page.locator('[role="dialog"]').waitFor({ state: 'visible' });

      await page.getByTestId('processed-row').waitFor();
      await expect(page.locator('[data-testid="processed-row"]')).toHaveText(
        '2'
      );

      await expect(page.locator('[data-testid="passed-row"]')).toHaveText('2');

      await expect(page.locator('[data-testid="failed-row"]')).toHaveText('0');

      await expect(page.getByTestId('view-more-button')).toBeVisible();

      await page.getByTestId('view-more-button').click();

      await expect(page.getByTestId('bulk-import-details-modal')).toBeVisible();

      await expect(
        page.getByTestId('bulk-import-details-modal').locator('.rdg-header-row')
      ).toBeVisible();

      await page
        .getByRole('dialog')
        .filter({ has: page.getByTestId('bulk-import-details-modal') })
        .getByRole('button', { name: 'Close' })
        .click();

      await expect(
        page.getByTestId('bulk-import-details-modal')
      ).not.toBeAttached();
    });

    await test.step('delete custom properties', async () => {
      for (const propertyName of Object.values(propertyListName)) {
        await settingClick(page, GlobalSettingOptions.GLOSSARY_TERM, true);

        await page.waitForURL('**/settings/customProperties/glossaryTerm', {
          waitUntil: 'domcontentloaded',
        });

        await waitForAllLoadersToDisappear(page);

        await deleteCreatedProperty(page, propertyName);
      }
    });
  });
});
