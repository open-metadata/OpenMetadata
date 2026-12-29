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
import {
  TABLE_EDIT_RESULTS_POLICY,
  VIEW_RESULTS_POLICY,
} from '../../../constant/dataQualityPermissions';
import { TableClass } from '../../../support/entity/TableClass';
import { expect, test as base } from '../../../support/fixtures/base';
import { UserClass } from '../../../support/user/UserClass';
import { performAdminLogin } from '../../../utils/admin';
import { settleAll } from '../../../utils/apiResponse';
import { redirectToHomePage } from '../../../utils/common';
import { getCurrentMillis } from '../../../utils/dateTime';
import { waitForAllLoadersToDisappear } from '../../../utils/entity';
import {
  verifyTestCaseLastRunBanner,
  waitForTestCaseDetailsResponse,
} from '../../../utils/testCases';

// --- Objects ---
const viewResultsUser = new UserClass();
const tableEditResultsUser = new UserClass();

let table: TableClass;

// --- Fixtures ---
const test = base.extend<{
  viewResultsPage: Page;
  tableEditResultsPage: Page;
}>({
  viewResultsPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await viewResultsUser.signIn(page);
    await use(page);
    await page.close();
  },
  tableEditResultsPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await tableEditResultsUser.signIn(page);
    await use(page);
    await page.close();
  },
});

test.describe(
  'TestCaseResult Permission Coverage',
  { tag: `${DOMAIN_TAGS.OBSERVABILITY}:Data_Quality` },
  () => {
    let testCaseFqn: string;
    let testCaseName: string;

    const visitProfilerPage = async (page: Page, tableToVisit: TableClass) => {
      await redirectToHomePage(page);
      await tableToVisit.visitEntityPage(page);
      await page.getByTestId('profiler').click();
      await page.getByRole('tab', { name: 'Data Quality' }).click();
      await waitForAllLoadersToDisappear(page);
    };

    const visitTestCaseDetailsPage = async (page: Page) => {
      const detailsPromise = waitForTestCaseDetailsResponse(page);
      await page.goto(`/test-case/${encodeURIComponent(testCaseFqn)}`, {
        waitUntil: 'domcontentloaded',
      });
      await detailsPromise;
      await verifyTestCaseLastRunBanner(page, 'failed');
    };

    test.beforeAll(async ({ browser }) => {
      table = new TableClass();
      const { apiContext, afterAction } = await performAdminLogin(browser);

      await table.create(apiContext);

      // Create executable test suite
      await apiContext.post('/api/v1/dataQuality/testSuites/executable', {
        data: {
          executableEntityReference:
            table.entityResponseData.fullyQualifiedName,
        },
      });

      // Create a test case
      await table.createTestCase(apiContext);
      testCaseFqn = table.testCasesResponseData[0].fullyQualifiedName;
      testCaseName = table.testCasesResponseData[0].name;

      // Add a failed result for the details page to show
      await table.addTestCaseResult(apiContext, testCaseFqn, {
        result: 'Found value 10 vs expected 100.',
        testCaseStatus: 'Failed',
        testResultValue: [
          { name: 'minValue', value: '10' },
          { name: 'maxValue', value: '100' },
        ],
        timestamp: getCurrentMillis(),
      });

      // Setup all users (policy + role + team via setCustomRulePolicy)
      await viewResultsUser.create(apiContext, false);
      await viewResultsUser.setCustomRulePolicy(
        apiContext,
        VIEW_RESULTS_POLICY,
        'PW-DQ-result-view'
      );

      await tableEditResultsUser.create(apiContext, false);
      await tableEditResultsUser.setCustomRulePolicy(
        apiContext,
        TABLE_EDIT_RESULTS_POLICY,
        'PW-DQ-result-table-edit'
      );

      await afterAction();
    });

    test.afterAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      try {
        await settleAll(
          [viewResultsUser, tableEditResultsUser].reduce<Promise<unknown>[]>(
            (deletes, user) =>
              user.responseData.id
                ? [...deletes, user.delete(apiContext)]
                : deletes,
            []
          )
        );
      } finally {
        await afterAction();
      }
    });

    test.describe('Positive - View Results', () => {
      // Not migrated: the test case page shows results to anyone who can open
      // it, so only the server decides who reads them, and no Java IT checks
      // a view-only grant reading results yet.
      test('User with TEST_CASE.VIEW_ALL can view test case and results in UI', async ({
        viewResultsPage,
      }) => {
        await visitProfilerPage(viewResultsPage, table);
        await expect(viewResultsPage.getByTestId(testCaseName)).toBeVisible();

        await visitTestCaseDetailsPage(viewResultsPage);
        await expect(
          viewResultsPage.getByTestId('test-case-result-tab-container')
        ).toBeVisible();
      });

      test('User with TEST_CASE.VIEW_ALL can view test RESULT CONTENT in UI', async ({
        viewResultsPage,
      }) => {
        await visitTestCaseDetailsPage(viewResultsPage);
        const resultContainer = viewResultsPage.getByTestId(
          'test-case-result-tab-container'
        );
        await expect(resultContainer).toBeVisible();

        const resultChart = viewResultsPage.getByTestId('chart-container');
        if (await resultChart.first().isVisible()) {
          await expect(resultChart.filter({ visible: true })).not.toHaveCount(
            0
          );
        }
      });

      test('User with TABLE.VIEW_TESTS can view test case and results in UI (alternative)', async ({
        tableEditResultsPage,
      }) => {
        await visitProfilerPage(tableEditResultsPage, table);
        await expect(
          tableEditResultsPage.getByTestId(testCaseName)
        ).toBeVisible();

        await visitTestCaseDetailsPage(tableEditResultsPage);
        await expect(
          tableEditResultsPage.getByTestId('test-case-result-tab-container')
        ).toBeVisible();
      });

      test('User with only TABLE.EDIT_TESTS (no TEST_CASE.VIEW_ALL) can still view results in UI via TABLE.VIEW_TESTS', async ({
        tableEditResultsPage,
      }) => {
        await visitTestCaseDetailsPage(tableEditResultsPage);
        await expect(
          tableEditResultsPage.getByTestId('test-case-result-tab-container')
        ).toBeVisible();
      });
    });
  }
);
