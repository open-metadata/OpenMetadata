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
import { expect } from '@playwright/test';
import { DOMAIN_TAGS } from '../../../constant/config';
import { TableClass } from '../../../support/entity/TableClass';
import { performAdminLogin } from '../../../utils/admin';
import { redirectToHomePage } from '../../../utils/common';
import {
  clickManageButton,
  navigateToGlobalDataQuality,
  performTestCaseExport,
  verifyButtonVisibility,
  verifyPageAccess,
  visitDataQualityTab,
} from '../../../utils/testCases';
import { test } from '../../fixtures/pages';

// Helper function to get FQN with error check
const getFqn = (table: TableClass): string => {
  const fqn = table.entityResponseData.fullyQualifiedName;
  if (!fqn) {
    throw new Error(
      `Table fullyQualifiedName is missing for ${table.entity.name}`
    );
  }

  return fqn;
};

test.describe(
  'Test Case Import/Export/Edits - Permissions',
  { tag: [`${DOMAIN_TAGS.OBSERVABILITY}:Data_Quality`, '@import-export'] },
  () => {
    test.describe.configure({ mode: 'default' });

    const table = new TableClass();

    test.beforeAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      await table.create(apiContext);
      await afterAction();
    });

    test.afterAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      await table.delete(apiContext);
      await afterAction();
    });

    /**
     * @description Test Case Description:
     * Verify that Data Consumer role has restricted access.
     * Should only see Export option, but not Import or Bulk Edit.
     */
    test('Data Consumer should see export but not import & edit options', async ({
      dataConsumerPage,
    }) => {
      await redirectToHomePage(dataConsumerPage);

      await test.step('Verify Table Level Access', async () => {
        // Navigate to Data Quality tab
        await visitDataQualityTab(dataConsumerPage, table);

        await clickManageButton(dataConsumerPage, 'table');
        await verifyButtonVisibility(dataConsumerPage, {
          export: true,
          import: false,
          bulkEdit: false,
        });
        await dataConsumerPage.keyboard.press('Escape');
      });

      await test.step('Verify Global Level Access', async () => {
        await navigateToGlobalDataQuality(dataConsumerPage);
        await clickManageButton(dataConsumerPage, 'global');
        await verifyButtonVisibility(dataConsumerPage, {
          export: true,
          import: false,
          bulkEdit: false,
        });
      });
    });

    /**
     * @description Test Case Description:
     * Verify that Data Consumer can successfully export test cases.
     */
    test('Data Consumer can successfully export test cases', async ({
      dataConsumerPage,
    }) => {
      await redirectToHomePage(dataConsumerPage);

      // Navigate to Data Quality tab
      await visitDataQualityTab(dataConsumerPage, table);

      await clickManageButton(dataConsumerPage, 'table');
      const download = await performTestCaseExport(dataConsumerPage);
      expect(download.suggestedFilename()).toContain('.csv');
    });

    /**
     * @description Test Case Description:
     * Verify that Data Consumer is blocked from accessing the Import page directly via URL.
     */
    test('Data Consumer should be blocked from import page', async ({
      dataConsumerPage,
    }) => {
      await redirectToHomePage(dataConsumerPage);

      const encodedFqn = encodeURIComponent(getFqn(table));
      const url = `/bulk/import/testCase/${encodedFqn}?sourceEntityType=table`;
      await verifyPageAccess(dataConsumerPage, url, false);
    });

    /**
     * @description Test Case Description:
     * Verify that Data Consumer is blocked from accessing the Bulk Edit page directly via URL.
     */
    test('Data Consumer should be blocked from bulk edit page', async ({
      dataConsumerPage,
    }) => {
      await redirectToHomePage(dataConsumerPage);

      const encodedFqn = encodeURIComponent(getFqn(table));
      const url = `/bulk/edit/testCase/${encodedFqn}?sourceEntityType=table`;
      await verifyPageAccess(dataConsumerPage, url, false);
    });

    /**
     * @description Test Case Description:
     * Verify that Data Steward role has restricted access.
     * Should only see Export option, but not Import or Bulk Edit.
     */
    test('Data Steward should see export but not import & edit options', async ({
      dataStewardPage,
    }) => {
      await redirectToHomePage(dataStewardPage);

      await test.step('Verify Table Level Access', async () => {
        // Navigate to Data Quality tab
        await visitDataQualityTab(dataStewardPage, table);

        await clickManageButton(dataStewardPage, 'table');
        await verifyButtonVisibility(dataStewardPage, {
          export: true,
          import: false,
          bulkEdit: false,
        });
        await dataStewardPage.keyboard.press('Escape');
      });

      await test.step('Verify Global Level Access', async () => {
        await navigateToGlobalDataQuality(dataStewardPage);
        await clickManageButton(dataStewardPage, 'global');
        await verifyButtonVisibility(dataStewardPage, {
          export: true,
          import: false,
          bulkEdit: false,
        });
      });
    });

    /**
     * @description Test Case Description:
     * Verify that Data Steward can successfully export test cases.
     */
    test('Data Steward can successfully export test cases', async ({
      dataStewardPage,
    }) => {
      await redirectToHomePage(dataStewardPage);

      // Navigate to Data Quality tab
      await visitDataQualityTab(dataStewardPage, table);

      await clickManageButton(dataStewardPage, 'table');
      const download = await performTestCaseExport(dataStewardPage);
      expect(download.suggestedFilename()).toContain('.csv');
    });

    /**
     * @description Test Case Description:
     * Verify that Data Steward is blocked from accessing the Import page directly via URL.
     */
    test('Data Steward should be blocked from import page', async ({
      dataStewardPage,
    }) => {
      await redirectToHomePage(dataStewardPage);

      const encodedFqn = encodeURIComponent(getFqn(table));
      const url = `/bulk/import/testCase/${encodedFqn}?sourceEntityType=table`;
      await verifyPageAccess(dataStewardPage, url, false);
    });

    /**
     * @description Test Case Description:
     * Verify that Data Steward is blocked from accessing the Bulk Edit page directly via URL.
     */
    test('Data Steward should be blocked from bulk edit page', async ({
      dataStewardPage,
    }) => {
      await redirectToHomePage(dataStewardPage);

      const encodedFqn = encodeURIComponent(getFqn(table));
      const url = `/bulk/edit/testCase/${encodedFqn}?sourceEntityType=table`;
      await verifyPageAccess(dataStewardPage, url, false);
    });
  }
);
