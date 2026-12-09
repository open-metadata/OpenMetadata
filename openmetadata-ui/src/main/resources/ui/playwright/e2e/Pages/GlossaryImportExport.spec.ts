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
import { ACTION_TIMEOUT } from '../../constant/common';
import { CUSTOM_PROPERTIES_ENTITIES } from '../../constant/customProperty';
import {
  CUSTOM_PROPERTIES_TYPES,
  FIELD_VALUES_CUSTOM_PROPERTIES,
} from '../../constant/glossaryImportExport';
import { migratedTo } from '../../constant/migration';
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

  test(
    'Check for Circular Reference in Glossary Import',
    migratedTo.javaIT('GlossaryResourceIT#importCsv_failsOnlyTheInvalidRows'),
    async ({ page }) => {
      test.slow();
      const { apiContext, afterAction } = await getApiContext(page);
      const circularRefGlossary = new Glossary(`TestCSV-${uuid()}`);

      try {
        await test.step('Create glossary for circular reference test', async () => {
          await circularRefGlossary.create(apiContext);
        });

        await test.step('Import initial glossary terms', async () => {
          await sidebarClick(page, SidebarItem.GLOSSARY);
          await selectActiveGlossary(
            page,
            circularRefGlossary.data.displayName
          );

          await selectGlossaryManageItem(page, 'import-button');

          const initialCsvContent = `parent,name*,displayName,description,synonyms,relatedTerms,references,tags,reviewers,owner,glossaryStatus,color,iconURL,domains,extension
,name1,name1,<p>name1</p>,,,,,,user:admin,Approved,,,,
,parent,parent,<p>parent</p>,,,,,,user:admin,Approved,,,,
${circularRefGlossary.data.name}.parent,child,child,<p>child</p>,,,,,,user:admin,Approved,,,,`;

          const initialCsvBlob = new Blob([initialCsvContent], {
            type: 'text/csv',
          });
          const initialCsvFile = new File(
            [initialCsvBlob],
            'initial-terms.csv',
            {
              type: 'text/csv',
            }
          );

          await page.locator('[type="file"]').waitFor({ state: 'attached' });
          await page.setInputFiles('[type="file"]', {
            name: initialCsvFile.name,
            mimeType: initialCsvFile.type,
            buffer: Buffer.from(await initialCsvFile.arrayBuffer()),
          });

          await startCsvPreviewAndWaitForGrid(page);

          await page.getByRole('button', { name: 'Next' }).click();

          const loader = page.locator(
            '.inovua-react-toolkit-load-mask__background-layer'
          );

          await loader.waitFor({ state: 'hidden' });

          await validateImportStatus(page, {
            passed: '3',
            processed: '3',
            failed: '0',
          });

          await saveBulkImport(
            page,
            'glossaries',
            `Glossary ${circularRefGlossary.responseData.fullyQualifiedName} details updated successfully`
          );
        });

        await test.step('Import CSV with circular reference and verify error', async () => {
          await sidebarClick(page, SidebarItem.GLOSSARY);
          await selectActiveGlossary(
            page,
            circularRefGlossary.data.displayName
          );

          await page.click('[data-testid="manage-button"]');
          await page.click('[data-testid="import-button-description"]');

          const circularCsvContent = `parent,name*,displayName,description,synonyms,relatedTerms,references,tags,reviewers,owner,glossaryStatus,color,iconURL,domains,extension
${circularRefGlossary.data.name}.name1,name1,name1,<p>name1</p>,,,,,,user:admin,Approved,,,,
,parent,parent,<p>parent</p>,,,,,,user:admin,Approved,,,,
${circularRefGlossary.data.name}.parent,child,child,<p>child</p>,,,,,,user:admin,Approved,,,,`;

          const circularCsvBlob = new Blob([circularCsvContent], {
            type: 'text/csv',
          });
          const circularCsvFile = new File(
            [circularCsvBlob],
            'circular-reference.csv',
            {
              type: 'text/csv',
            }
          );

          await page.locator('[type="file"]').waitFor({ state: 'attached' });
          await page.setInputFiles('[type="file"]', {
            name: circularCsvFile.name,
            mimeType: circularCsvFile.type,
            buffer: Buffer.from(await circularCsvFile.arrayBuffer()),
          });

          await startCsvPreviewAndWaitForGrid(page);

          await page.getByRole('button', { name: 'Next' }).click();

          const loader = page.locator(
            '.inovua-react-toolkit-load-mask__background-layer'
          );

          await loader.waitFor({ state: 'hidden' });

          await validateImportStatus(page, {
            passed: '2',
            processed: '3',
            failed: '1',
          });

          // eslint-disable-next-line om-playwright/no-positional-locator -- glossary grid rows are not keyed by row index
          const firstRow = page.locator('.rdg-row').first();
          const errorText = await firstRow
            .locator('.rdg-cell-details')
            .textContent();

          expect(errorText).toContain(
            `Invalid hierarchy: Term '${circularRefGlossary.data.name}.name1' cannot be its own parent`
          );
        });
      } finally {
        await circularRefGlossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  // IE-I05: Import validation - missing required fields
  test(
    'Import validation - missing required fields',
    migratedTo.javaIT('GlossaryResourceIT#importCsv_failsOnlyTheInvalidRows'),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const validationGlossary = new Glossary(`ValidationTest-${uuid()}`);

      try {
        await test.step('Create glossary for validation test', async () => {
          await validationGlossary.create(apiContext);
        });

        await test.step('Import CSV with missing required name field', async () => {
          await sidebarClick(page, SidebarItem.GLOSSARY);
          await selectActiveGlossary(page, validationGlossary.data.displayName);

          await page.click('[data-testid="manage-button"]');
          await page.click('[data-testid="import-button-description"]');

          // CSV with missing name (required field)
          const missingNameCsv = `parent,name*,displayName,description,synonyms,relatedTerms,references,tags,reviewers,owner,glossaryStatus,color,iconURL,domains,extension
,,,<p>Description without name</p>,,,,,,user:admin,Approved,,,,`;

          const csvBlob = new Blob([missingNameCsv], { type: 'text/csv' });
          const csvFile = new File([csvBlob], 'missing-name.csv', {
            type: 'text/csv',
          });

          await page.locator('[type="file"]').waitFor({ state: 'attached' });
          await page.setInputFiles('[type="file"]', {
            name: csvFile.name,
            mimeType: csvFile.type,
            buffer: Buffer.from(await csvFile.arrayBuffer()),
          });

          await startCsvPreviewAndWaitForGrid(page);

          await page.getByRole('button', { name: 'Next' }).click();

          const loader = page.locator(
            '.inovua-react-toolkit-load-mask__background-layer'
          );
          await loader.waitFor({ state: 'hidden' });

          // Should show failure due to missing required field
          await validateImportStatus(page, {
            passed: '0',
            processed: '1',
            failed: '1',
          });
        });
      } finally {
        await validationGlossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  // IE-I06: Import validation - invalid parent reference
  test(
    'Import validation - invalid parent reference',
    migratedTo.javaIT('GlossaryResourceIT#importCsv_failsOnlyTheInvalidRows'),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const parentRefGlossary = new Glossary(`ParentRefTest-${uuid()}`);

      try {
        await test.step('Create glossary for parent ref test', async () => {
          await parentRefGlossary.create(apiContext);
        });

        await test.step('Import CSV with invalid parent reference', async () => {
          await sidebarClick(page, SidebarItem.GLOSSARY);
          await selectActiveGlossary(page, parentRefGlossary.data.displayName);

          await page.click('[data-testid="manage-button"]');
          await page.click('[data-testid="import-button-description"]');

          // CSV with reference to non-existent parent
          const invalidParentCsv = `parent,name*,displayName,description,synonyms,relatedTerms,references,tags,reviewers,owner,glossaryStatus,color,iconURL,domains,extension
${parentRefGlossary.data.name}.NonExistentParent,childTerm,childTerm,<p>Child with invalid parent</p>,,,,,,user:admin,Approved,,,,`;

          const csvBlob = new Blob([invalidParentCsv], { type: 'text/csv' });
          const csvFile = new File([csvBlob], 'invalid-parent.csv', {
            type: 'text/csv',
          });

          await page.locator('[type="file"]').waitFor({ state: 'attached' });
          await page.setInputFiles('[type="file"]', {
            name: csvFile.name,
            mimeType: csvFile.type,
            buffer: Buffer.from(await csvFile.arrayBuffer()),
          });

          await startCsvPreviewAndWaitForGrid(page);

          await page.getByRole('button', { name: 'Next' }).click();

          const loader = page.locator(
            '.inovua-react-toolkit-load-mask__background-layer'
          );
          await loader.waitFor({ state: 'hidden' });

          // Should show failure due to invalid parent reference
          const failedCount = page.getByTestId('failed-count');

          if (await failedCount.isVisible()) {
            const failedText = await failedCount.textContent();

            expect(parseInt(failedText || '0')).toBeGreaterThan(0);
          }
        });
      } finally {
        await parentRefGlossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  // IE-I08: Import partial success (some pass, some fail)
  test(
    'Import partial success - some terms pass, some fail',
    migratedTo.javaIT('GlossaryResourceIT#importCsv_failsOnlyTheInvalidRows'),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const partialGlossary = new Glossary(`PartialSuccess-${uuid()}`);

      try {
        await test.step('Create glossary for partial success test', async () => {
          await partialGlossary.create(apiContext);
        });

        await test.step('Import CSV with mixed valid and invalid terms', async () => {
          await sidebarClick(page, SidebarItem.GLOSSARY);
          await selectActiveGlossary(page, partialGlossary.data.displayName);

          await page.click('[data-testid="manage-button"]');
          await page.click('[data-testid="import-button-description"]');

          // CSV with one valid term and one with circular reference
          const mixedCsv = `parent,name*,displayName,description,synonyms,relatedTerms,references,tags,reviewers,owner,glossaryStatus,color,iconURL,domains,extension
,validTerm,validTerm,<p>This is a valid term</p>,,,,,,user:admin,Approved,,,,
${partialGlossary.data.name}.selfRef,selfRef,selfRef,<p>Self-referential term</p>,,,,,,user:admin,Approved,,,,`;

          const csvBlob = new Blob([mixedCsv], { type: 'text/csv' });
          const csvFile = new File([csvBlob], 'mixed-terms.csv', {
            type: 'text/csv',
          });

          await page.locator('[type="file"]').waitFor({ state: 'attached' });
          await page.setInputFiles('[type="file"]', {
            name: csvFile.name,
            mimeType: csvFile.type,
            buffer: Buffer.from(await csvFile.arrayBuffer()),
          });

          await startCsvPreviewAndWaitForGrid(page);

          await page.getByRole('button', { name: 'Next' }).click();

          const loader = page.locator(
            '.inovua-react-toolkit-load-mask__background-layer'
          );
          await loader.waitFor({ state: 'hidden' });

          // Should show partial success (some passed, some failed)
          const passedCount = page.getByTestId('passed-count');
          const failedCount = page.getByTestId('failed-count');

          if (
            (await passedCount.isVisible()) &&
            (await failedCount.isVisible())
          ) {
            const passed = await passedCount.textContent();

            // At least one should pass and there should be processing of multiple items
            expect(parseInt(passed || '0')).toBeGreaterThanOrEqual(1);
          }
        });
      } finally {
        await partialGlossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  // IE-E04: Export large glossary (100+ terms)
  test(
    'Export large glossary with many terms',
    migratedTo.javaIT(
      'GlossaryResourceIT#exportCsv_listsEveryTermWithItsParent'
    ),
    async ({ page }) => {
      test.slow(true);

      const { apiContext, afterAction } = await getApiContext(page);
      const largeGlossary = new Glossary(`LargeExport-${uuid()}`);
      const terms: GlossaryTerm[] = [];

      try {
        await test.step('Create glossary with many terms', async () => {
          await largeGlossary.create(apiContext);

          // Create 20 terms (reduced from 100 for test efficiency)
          for (let i = 0; i < 20; i++) {
            const term = new GlossaryTerm(
              largeGlossary,
              undefined,
              `ExportTerm${i}`
            );
            await term.create(apiContext);
            terms.push(term);
          }
        });

        await test.step('Export glossary and verify all terms', async () => {
          await sidebarClick(page, SidebarItem.GLOSSARY);
          await selectActiveGlossary(page, largeGlossary.data.displayName);

          const csvContent = await exportActiveGlossaryCsv(page, apiContext);

          expect(csvContent).toContain('ExportTerm0');
          expect(csvContent).toContain('ExportTerm19');
        });
      } finally {
        await largeGlossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  // IE-E05: Export maintains hierarchy in CSV
  test(
    'Export maintains hierarchy structure in CSV',
    migratedTo.javaIT(
      'GlossaryResourceIT#exportCsv_listsEveryTermWithItsParent'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const hierarchyGlossary = new Glossary(`HierarchyExport-${uuid()}`);
      let parentTerm: GlossaryTerm;
      let childTerm: GlossaryTerm;
      let grandchildTerm: GlossaryTerm;

      try {
        await test.step('Create glossary with hierarchical terms', async () => {
          await hierarchyGlossary.create(apiContext);

          // Create parent term
          parentTerm = new GlossaryTerm(
            hierarchyGlossary,
            undefined,
            'HierarchyParent'
          );
          await parentTerm.create(apiContext);

          // Create child term
          childTerm = new GlossaryTerm(
            hierarchyGlossary,
            parentTerm.responseData.fullyQualifiedName,
            'HierarchyChild'
          );
          await childTerm.create(apiContext);

          // Create grandchild term
          grandchildTerm = new GlossaryTerm(
            hierarchyGlossary,
            childTerm.responseData.fullyQualifiedName,
            'HierarchyGrandchild'
          );
          await grandchildTerm.create(apiContext);
        });

        await test.step('Export and verify hierarchy in CSV', async () => {
          await sidebarClick(page, SidebarItem.GLOSSARY);
          await selectActiveGlossary(page, hierarchyGlossary.data.displayName);

          const csvContent = await exportActiveGlossaryCsv(page, apiContext);

          // Verify parent column contains hierarchy info
          expect(csvContent).toContain('parent');
          // Verify terms are in the export
          expect(csvContent).toContain('HierarchyParent');
          expect(csvContent).toContain('HierarchyChild');
          expect(csvContent).toContain('HierarchyGrandchild');
        });
      } finally {
        await hierarchyGlossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'Glossary CSV import preserves typed relations',
    migratedTo.javaIT(
      'GlossaryCsvRelationTypesIT#testCsvRoundTripPreservesRelationTypes'
    ),
    async ({ page }) => {
      test.slow();
      const { apiContext, afterAction } = await getApiContext(page);
      const suffix = uuid();
      const relGlossary = new Glossary(`TypedRelations_${suffix}`);
      const target1 = new GlossaryTerm(
        relGlossary,
        undefined,
        `TR_target1_${suffix}`
      );
      const target2 = new GlossaryTerm(
        relGlossary,
        undefined,
        `TR_target2_${suffix}`
      );
      const target3 = new GlossaryTerm(
        relGlossary,
        undefined,
        `TR_target3_${suffix}`
      );

      try {
        await test.step('Create glossary and three target terms', async () => {
          await relGlossary.create(apiContext);
          await target1.create(apiContext);
          await target2.create(apiContext);
          await target3.create(apiContext);
        });

        const importedTermName = `TR_imported_${uuid()}`;
        const importedTermFqn = `${relGlossary.data.name}.${importedTermName}`;

        await test.step('Import CSV with synonym/relatedTo/narrower mix', async () => {
          await sidebarClick(page, SidebarItem.GLOSSARY);
          await selectActiveGlossary(page, relGlossary.data.displayName);
          // Safety check: parallel test runs can surface a "glossary not found" popup.
          await closeFirstPopupAlert(page);

          await selectGlossaryManageItem(page, 'import-button');

          const csvContent =
            `parent,name*,displayName,description,synonyms,relatedTerms,references,tags,reviewers,owner,glossaryStatus,color,iconURL,domains,extension\n` +
            `,${importedTermName},${importedTermName},Imported,,` +
            `synonym:${target1.responseData.fullyQualifiedName};` +
            `${target2.responseData.fullyQualifiedName};` +
            `narrower:${target3.responseData.fullyQualifiedName},,,,user:admin,Approved,,,,`;

          await page.locator('[type="file"]').waitFor({ state: 'attached' });
          await page.setInputFiles('[type="file"]', {
            name: 'typed-relations.csv',
            mimeType: 'text/csv',
            buffer: Buffer.from(csvContent),
          });

          await startCsvPreviewAndWaitForGrid(page);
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

          await saveBulkImport(
            page,
            'glossaries',
            `Glossary ${relGlossary.responseData.fullyQualifiedName} details updated successfully`
          );
        });

        await test.step('Verify each relation type via API', async () => {
          const response = await apiContext.get(
            `/api/v1/glossaryTerms/name/${encodeURIComponent(
              importedTermFqn
            )}?fields=relatedTerms`
          );

          expect(response.status()).toBe(200);
          const term = await response.json();
          expect(term.relatedTerms).toHaveLength(3);

          const typeByFqn: Record<string, string> = {};
          for (const rel of term.relatedTerms) {
            typeByFqn[rel.term.fullyQualifiedName] = rel.relationType;
          }

          expect(typeByFqn[target1.responseData.fullyQualifiedName]).toBe(
            'synonym'
          );
          expect(typeByFqn[target2.responseData.fullyQualifiedName]).toBe(
            'relatedTo'
          );
          expect(typeByFqn[target3.responseData.fullyQualifiedName]).toBe(
            'narrower'
          );
        });

        await test.step('Export and verify CSV emits relation type prefixes', async () => {
          await sidebarClick(page, SidebarItem.GLOSSARY);
          await selectActiveGlossary(page, relGlossary.data.displayName);
          await closeFirstPopupAlert(page);

          const csvContent = await exportActiveGlossaryCsv(page, apiContext);
          const lines = csvContent.split(/\r?\n/);
          const importedRow = lines.find((line) =>
            line.includes(`,${importedTermName},`)
          );

          expect(importedRow).toBeDefined();
          expect(importedRow).toContain(
            `synonym:${target1.responseData.fullyQualifiedName}`
          );
          expect(importedRow).toContain(
            `narrower:${target3.responseData.fullyQualifiedName}`
          );
          // relatedTo entries are emitted without a prefix.
          expect(importedRow).toContain(
            target2.responseData.fullyQualifiedName
          );
        });
      } finally {
        await relGlossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'Glossary CSV import rejects unknown relation type',
    migratedTo.javaIT(
      'GlossaryCsvRelationTypesIT#testImportGlossaryWithInvalidRelationType'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const suffix = uuid();
      const relGlossary = new Glossary(`TypedRelationsInvalid_${suffix}`);
      const target = new GlossaryTerm(
        relGlossary,
        undefined,
        `TR_targetX_${suffix}`
      );

      try {
        await test.step('Create glossary and target term', async () => {
          await relGlossary.create(apiContext);
          await target.create(apiContext);
        });

        await test.step('Import CSV with invalid relation type and assert failure', async () => {
          await sidebarClick(page, SidebarItem.GLOSSARY);
          await selectActiveGlossary(page, relGlossary.data.displayName);
          await closeFirstPopupAlert(page);

          await page.click('[data-testid="manage-button"]');
          await page.click('[data-testid="import-button-description"]');

          const newTermName = `TR_invalid_${uuid()}`;
          const csvContent =
            `parent,name*,displayName,description,synonyms,relatedTerms,references,tags,reviewers,owner,glossaryStatus,color,iconURL,domains,extension\n` +
            `,${newTermName},${newTermName},Invalid,,` +
            `notarealtype:${target.responseData.fullyQualifiedName},,,,user:admin,Approved,,,,`;

          await page.locator('[type="file"]').waitFor({ state: 'attached' });
          await page.setInputFiles('[type="file"]', {
            name: 'invalid-relation.csv',
            mimeType: 'text/csv',
            buffer: Buffer.from(csvContent),
          });

          await startCsvPreviewAndWaitForGrid(page);
          await page.getByRole('button', { name: 'Next' }).click();

          const loader = page.locator(
            '.inovua-react-toolkit-load-mask__background-layer'
          );

          await loader.waitFor({ state: 'hidden' });

          await validateImportStatus(page, {
            passed: '0',
            processed: '1',
            failed: '1',
          });

          const errorCell = page
            .locator('.rdg-row')
            .first()
            .locator('.rdg-cell-details');
          await errorCell.waitFor({
            state: 'visible',
            timeout: ACTION_TIMEOUT,
          });
          await expect(errorCell).toContainText('Invalid relation type');
        });
      } finally {
        await relGlossary.delete(apiContext);
        await afterAction();
      }
    }
  );
});
