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
import { Page } from '@playwright/test';
import { DOMAIN_TAGS } from '../../../constant/config';
import { TableClass } from '../../../support/entity/TableClass';
import { expect, test as base } from '../../../support/fixtures/base';
import { UserClass } from '../../../support/user/UserClass';
import { performAdminLogin } from '../../../utils/admin';
import { settleAll } from '../../../utils/apiResponse';
import { redirectToHomePage } from '../../../utils/common';
import {
  visitTestSuitesPage,
  waitForPermissionsResponse,
  waitForTableEntityPermissionsResponse,
  waitForTestCaseListResponse,
} from '../../../utils/testCases';

let dataConsumerUser: UserClass;
let dataStewardUser: UserClass;

let table: TableClass;

// --- Fixtures ---
const test = base.extend<{
  consumerPage: Page;
  stewardPage: Page;
}>({
  consumerPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await dataConsumerUser.signIn(page);
    await use(page);
    await page.close();
  },
  stewardPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await dataStewardUser.signIn(page);
    await use(page);
    await page.close();
  },
});

test.describe(
  'Observability Permission Coverage',
  { tag: `${DOMAIN_TAGS.OBSERVABILITY}:Data_Quality` },
  () => {
    test.beforeAll(async ({ browser }) => {
      dataConsumerUser = new UserClass();
      dataStewardUser = new UserClass();
      table = new TableClass();

      const { apiContext, afterAction } = await performAdminLogin(browser);

      await table.create(apiContext);

      // Create executable test suite for the table explicitly
      const suiteRes = await apiContext.post(
        '/api/v1/dataQuality/testSuites/executable',
        {
          data: {
            executableEntityReference:
              table.entityResponseData.fullyQualifiedName,
          },
        }
      );
      await suiteRes.json();

      // Create a sample test case so we have one to view/delete
      await table.createTestCase(apiContext);

      // 1. Setup Data Consumer
      await dataConsumerUser.create(apiContext, true);

      // 2. Setup Data Steward
      await dataStewardUser.create(apiContext, false);
      const dsRoleRes = await apiContext.get('/api/v1/roles/name/DataSteward');
      const dsRole = await dsRoleRes.json();
      await dataStewardUser.patch({
        apiContext,
        patchData: [
          {
            op: 'add',
            path: '/roles/0',
            value: { id: dsRole.id, type: 'role', name: 'DataSteward' },
          },
        ],
      });

      await afterAction();
    });

    test.afterAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      try {
        await settleAll([
          table.delete(apiContext),
          dataConsumerUser.delete(apiContext),
          dataStewardUser.delete(apiContext),
        ]);
      } finally {
        await afterAction();
      }
    });

    const visitProfilerPage = async (page: Page) => {
      const permissionsPromise = waitForPermissionsResponse(page);
      const tablePermissionsPromise =
        waitForTableEntityPermissionsResponse(page);
      await redirectToHomePage(page);
      await table.visitEntityPage(page);
      await page.getByTestId('profiler').click();
      const testCaseListPromise = waitForTestCaseListResponse(page);
      await page.getByRole('tab', { name: 'Data Quality' }).click();
      await Promise.all([
        testCaseListPromise,
        permissionsPromise,
        tablePermissionsPromise,
      ]);

      // The list response resolving is not the same as its rows being on
      // screen. Most tests below reach straight for `action-dropdown-<name>`,
      // which exists only once that row has rendered, so gate it here instead
      // of leaving each of them to race the render. Every caller is a user who
      // can see the test case; the negative cases are about the controls on
      // the row, never the row itself.
      await expect(
        page.getByTestId(table.testCasesResponseData[0].name)
      ).toBeVisible();
    };

    test.describe('Standard Roles (Negative Scenarios)', () => {
      test('Data Consumer cannot create or delete test cases', async ({
        consumerPage,
      }) => {
        await visitProfilerPage(consumerPage);

        await expect(
          consumerPage.getByTestId('profiler-add-table-test-btn')
        ).toBeHidden();

        const testCaseName = table.testCasesResponseData[0].name;
        const actionDropdown = consumerPage.getByTestId(
          `action-dropdown-${testCaseName}`
        );

        await expect(actionDropdown).toBeVisible();
        await expect(actionDropdown).toBeDisabled();
        await consumerPage.keyboard.press('Escape');
      });

      test('Data Consumer can VIEW test cases but sees no edit controls in UI', async ({
        consumerPage,
      }) => {
        await visitProfilerPage(consumerPage);
        const testCaseName = table.testCasesResponseData[0].name;

        await expect(consumerPage.getByTestId(testCaseName)).toBeVisible();

        await expect(
          consumerPage.getByTestId('profiler-add-table-test-btn')
        ).toBeHidden();

        const actionDropdown = consumerPage.getByTestId(
          `action-dropdown-${testCaseName}`
        );

        await expect(actionDropdown).toBeVisible();
        await expect(actionDropdown).toBeDisabled();
      });

      test('Data Steward cannot create or delete test cases (default)', async ({
        stewardPage,
      }) => {
        await visitProfilerPage(stewardPage);

        await expect(
          stewardPage.getByTestId('profiler-add-table-test-btn')
        ).toBeHidden();

        const testCaseName = table.testCasesResponseData[0].name;
        const actionDropdown = stewardPage.getByTestId(
          `action-dropdown-${testCaseName}`
        );

        await expect(actionDropdown).toBeVisible();
        await expect(actionDropdown).toBeDisabled();
        await stewardPage.keyboard.press('Escape');
      });

      test('Data Consumer cannot create or delete test suites', async ({
        consumerPage,
      }) => {
        await visitTestSuitesPage(consumerPage);

        await expect(
          consumerPage.getByTestId('add-test-suite-btn')
        ).toBeHidden();
      });

      test('Data Consumer cannot edit test case', async ({ consumerPage }) => {
        await visitProfilerPage(consumerPage);
        const testCaseName = table.testCasesResponseData[0].name;
        const actionDropdown = consumerPage.getByTestId(
          `action-dropdown-${testCaseName}`
        );

        await expect(actionDropdown).toBeVisible();
        await expect(actionDropdown).toBeDisabled();
        await consumerPage.keyboard.press('Escape');
      });
    });
  }
);
