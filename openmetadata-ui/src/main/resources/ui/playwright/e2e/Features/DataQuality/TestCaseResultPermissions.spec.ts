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
  DELETE_RESULTS_POLICY,
  EDIT_RESULTS_POLICY,
  PARTIAL_DELETE_TABLE_ONLY_POLICY,
  PARTIAL_DELETE_TC_ONLY_POLICY,
  TABLE_EDIT_RESULTS_POLICY,
  VIEW_RESULTS_POLICY,
} from '../../../constant/dataQualityPermissions';
import { migratedTo } from '../../../constant/migration';
import { TableClass } from '../../../support/entity/TableClass';
import { expect, test as base } from '../../../support/fixtures/base';
import { UserClass } from '../../../support/user/UserClass';
import { performAdminLogin } from '../../../utils/admin';
import { getApiContext, redirectToHomePage } from '../../../utils/common';
import { getCurrentMillis } from '../../../utils/dateTime';
import { waitForAllLoadersToDisappear } from '../../../utils/entity';
import {
  verifyTestCaseLastRunBanner,
  waitForTestCaseDetailsResponse,
} from '../../../utils/testCases';

// --- Objects ---
const viewResultsUser = new UserClass();
const editResultsUser = new UserClass();
const tableEditResultsUser = new UserClass();
const deleteResultsUser = new UserClass();
const partialDeleteTcUser = new UserClass();
const partialDeleteTableUser = new UserClass();

let table: TableClass;

// --- Fixtures ---
const test = base.extend<{
  adminPage: Page;
  viewResultsPage: Page;
  editResultsPage: Page;
  tableEditResultsPage: Page;
  deleteResultsPage: Page;
  partialDeleteTcPage: Page;
  partialDeleteTablePage: Page;
}>({
  adminPage: async ({ browser }, use) => {
    const { page, afterAction } = await performAdminLogin(browser, {
      navigate: true,
    });
    await use(page);
    await afterAction();
  },
  viewResultsPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await viewResultsUser.signIn(page);
    await use(page);
    await page.close();
  },
  editResultsPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await editResultsUser.signIn(page);
    await use(page);
    await page.close();
  },
  tableEditResultsPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await tableEditResultsUser.signIn(page);
    await use(page);
    await page.close();
  },
  deleteResultsPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await deleteResultsUser.signIn(page);
    await use(page);
    await page.close();
  },
  partialDeleteTcPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await partialDeleteTcUser.signIn(page);
    await use(page);
    await page.close();
  },
  partialDeleteTablePage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await partialDeleteTableUser.signIn(page);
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
    let resultTimestamp: number;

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

      // Add a test case result so we have one to query/patch/delete
      resultTimestamp = getCurrentMillis();
      await table.addTestCaseResult(apiContext, testCaseFqn, {
        result: 'Found value 10 vs expected 100.',
        testCaseStatus: 'Failed',
        testResultValue: [
          { name: 'minValue', value: '10' },
          { name: 'maxValue', value: '100' },
        ],
        timestamp: resultTimestamp,
      });

      // Setup all users (policy + role + team via setCustomRulePolicy)
      await viewResultsUser.create(apiContext, false);
      await viewResultsUser.setCustomRulePolicy(
        apiContext,
        VIEW_RESULTS_POLICY,
        'PW-DQ-result-view'
      );

      await editResultsUser.create(apiContext, false);
      await editResultsUser.setCustomRulePolicy(
        apiContext,
        EDIT_RESULTS_POLICY,
        'PW-DQ-result-edit'
      );

      await tableEditResultsUser.create(apiContext, false);
      await tableEditResultsUser.setCustomRulePolicy(
        apiContext,
        TABLE_EDIT_RESULTS_POLICY,
        'PW-DQ-result-table-edit'
      );

      await deleteResultsUser.create(apiContext, false);
      await deleteResultsUser.setCustomRulePolicy(
        apiContext,
        DELETE_RESULTS_POLICY,
        'PW-DQ-result-delete'
      );

      await partialDeleteTcUser.create(apiContext, false);
      await partialDeleteTcUser.setCustomRulePolicy(
        apiContext,
        PARTIAL_DELETE_TC_ONLY_POLICY,
        'PW-DQ-result-partial-delete-tc'
      );

      await partialDeleteTableUser.create(apiContext, false);
      await partialDeleteTableUser.setCustomRulePolicy(
        apiContext,
        PARTIAL_DELETE_TABLE_ONLY_POLICY,
        'PW-DQ-result-partial-delete-table'
      );

      await afterAction();
    });

    test.describe('Positive - View Results', () => {
      test(
        'User with TEST_CASE.VIEW_ALL can view test case and results in UI',
        migratedTo.browser(
          'src/test/browser/data-quality/test-case-details/TestCaseDetailsPermissions.browser.test.tsx'
        ),
        async ({ viewResultsPage }) => {
          await visitProfilerPage(viewResultsPage, table);
          await expect(viewResultsPage.getByTestId(testCaseName)).toBeVisible();

          await visitTestCaseDetailsPage(viewResultsPage);
          await expect(
            viewResultsPage.getByTestId('test-case-result-tab-container')
          ).toBeVisible();
        }
      );

      test(
        'User with TEST_CASE.VIEW_ALL can view test RESULT CONTENT in UI',
        migratedTo.browser(
          'src/test/browser/data-quality/test-case-details/TestCaseDetailsPermissions.browser.test.tsx'
        ),
        async ({ viewResultsPage }) => {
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
        }
      );

      test(
        'User with TABLE.VIEW_TESTS can view test case and results in UI (alternative)',
        migratedTo.browser(
          'src/test/browser/data-quality/test-case-details/TestCaseDetailsPermissions.browser.test.tsx'
        ),
        async ({ tableEditResultsPage }) => {
          await visitProfilerPage(tableEditResultsPage, table);
          await expect(
            tableEditResultsPage.getByTestId(testCaseName)
          ).toBeVisible();

          await visitTestCaseDetailsPage(tableEditResultsPage);
          await expect(
            tableEditResultsPage.getByTestId('test-case-result-tab-container')
          ).toBeVisible();
        }
      );

      test(
        'User with only TABLE.EDIT_TESTS (no TEST_CASE.VIEW_ALL) can still view results in UI via TABLE.VIEW_TESTS',
        migratedTo.browser(
          'src/test/browser/data-quality/test-case-details/TestCaseDetailsPermissions.browser.test.tsx'
        ),
        async ({ tableEditResultsPage }) => {
          await visitTestCaseDetailsPage(tableEditResultsPage);
          await expect(
            tableEditResultsPage.getByTestId('test-case-result-tab-container')
          ).toBeVisible();
        }
      );
    });

    test.describe('Positive - Edit Results', () => {
      test(
        'User with TEST_CASE.EDIT_ALL can see edit action on test case',
        migratedTo.browser(
          'src/test/browser/data-quality/permissions/DataQualityPermissions.browser.test.tsx'
        ),
        async ({ editResultsPage }) => {
          await visitProfilerPage(editResultsPage, table);
          const actionDropdown = editResultsPage.getByTestId(
            `action-dropdown-${testCaseName}`
          );
          await expect(actionDropdown).toBeVisible();
          await actionDropdown.click();
          await expect(
            editResultsPage.getByTestId(`edit-${testCaseName}`)
          ).toBeVisible();
          await editResultsPage.keyboard.press('Escape');
        }
      );

      test(
        'User with TABLE.EDIT_TESTS can see edit action on test case (alternative)',
        migratedTo.browser(
          'src/test/browser/data-quality/permissions/DataQualityPermissions.browser.test.tsx'
        ),
        async ({ tableEditResultsPage }) => {
          await visitProfilerPage(tableEditResultsPage, table);
          const actionDropdown = tableEditResultsPage.getByTestId(
            `action-dropdown-${testCaseName}`
          );
          await expect(actionDropdown).toBeVisible();
          await actionDropdown.click();
          await expect(
            tableEditResultsPage.getByTestId(`edit-${testCaseName}`)
          ).toBeVisible();
          await tableEditResultsPage.keyboard.press('Escape');
        }
      );
    });

    test.describe('Positive - Delete Results', () => {
      test(
        'User with TABLE.DELETE + TEST_CASE.DELETE can see delete option for test case',
        migratedTo.browser(
          'src/test/browser/data-quality/permissions/DataQualityPermissions.browser.test.tsx'
        ),
        async ({ deleteResultsPage }) => {
          await visitProfilerPage(deleteResultsPage, table);
          const actionDropdown = deleteResultsPage.getByTestId(
            `action-dropdown-${testCaseName}`
          );
          await expect(actionDropdown).toBeVisible();
          await actionDropdown.click();
          await expect(
            deleteResultsPage.getByTestId(`delete-${testCaseName}`)
          ).toBeVisible();
          await deleteResultsPage.keyboard.press('Escape');
        }
      );
    });

    test.describe('Negative - Edit Results', () => {
      test(
        'User with only VIEW cannot see edit action and cannot POST results',
        migratedTo.javaIT(
          'TestCaseResultAuthorizationIT#viewOnlyUserCannotCreateResult_403'
        ),
        async ({ viewResultsPage }) => {
          await visitProfilerPage(viewResultsPage, table);
          const actionDropdown = viewResultsPage.getByTestId(
            `action-dropdown-${testCaseName}`
          );

          await expect(actionDropdown).toBeVisible();
          await expect(actionDropdown).toBeDisabled();
          await viewResultsPage.keyboard.press('Escape');

          const { apiContext } = await getApiContext(viewResultsPage);
          const res = await apiContext.post(
            `/api/v1/dataQuality/testCases/testCaseResults/${encodeURIComponent(
              testCaseFqn
            )}`,
            {
              data: {
                result: 'Should be forbidden.',
                testCaseStatus: 'Success',
                testResultValue: [{ name: 'value', value: '10' }],
                timestamp: getCurrentMillis() + 9000,
              },
            }
          );
          expect(res.status()).toBe(403);
        }
      );

      test(
        'User with only VIEW cannot PATCH results',
        migratedTo.javaIT(
          'TestCaseResultAuthorizationIT#viewOnlyUserCannotPatchResult_403'
        ),
        async ({ viewResultsPage }) => {
          await visitProfilerPage(viewResultsPage, table);
          const actionDropdown = viewResultsPage.getByTestId(
            `action-dropdown-${testCaseName}`
          );

          await expect(actionDropdown).toBeVisible();
          await expect(actionDropdown).toBeDisabled();
          await viewResultsPage.keyboard.press('Escape');

          const { apiContext } = await getApiContext(viewResultsPage);

          const res = await apiContext.patch(
            `/api/v1/dataQuality/testCases/testCaseResults/${encodeURIComponent(
              testCaseFqn
            )}/${resultTimestamp}`,
            {
              data: [
                {
                  op: 'add',
                  path: '/testCaseFailureStatus',
                  value: {
                    testCaseFailureStatusType: 'Resolved',
                    testCaseFailureReason: 'FalsePositive',
                  },
                },
              ],
              headers: { 'Content-Type': 'application/json-patch+json' },
            }
          );
          expect(res.status()).toBe(403);
        }
      );
    });

    test.describe('Positive - Delete Results (ANY logic)', () => {
      test(
        'User with only TEST_CASE.DELETE (no TABLE.DELETE) can DELETE results',
        migratedTo.javaIT(
          'TestCaseResultAuthorizationIT#testCaseOnlyDeletePermissionIsSufficient'
        ),
        async ({ partialDeleteTcPage, adminPage }) => {
          await visitProfilerPage(partialDeleteTcPage, table);
          await visitTestCaseDetailsPage(partialDeleteTcPage);
          await waitForAllLoadersToDisappear(partialDeleteTcPage);
          await expect(
            partialDeleteTcPage.getByTestId('test-case-result-tab-container')
          ).toBeVisible();

          const { apiContext: adminContext } = await getApiContext(adminPage);
          const ts = getCurrentMillis() + 10000;
          const postRes = await adminContext.post(
            `/api/v1/dataQuality/testCases/testCaseResults/${encodeURIComponent(
              testCaseFqn
            )}`,
            {
              data: {
                result: 'Partial delete attempt (TC only).',
                testCaseStatus: 'Failed',
                testResultValue: [{ name: 'value', value: '0' }],
                timestamp: ts,
              },
            }
          );

          const { apiContext } = await getApiContext(partialDeleteTcPage);
          const res = await apiContext.delete(
            `/api/v1/dataQuality/testCases/testCaseResults/${encodeURIComponent(
              testCaseFqn
            )}/${ts}`
          );
          expect(res.status()).toBe(200);

          if (!res.ok() && postRes.ok()) {
            await adminContext.delete(
              `/api/v1/dataQuality/testCases/testCaseResults/${encodeURIComponent(
                testCaseFqn
              )}/${ts}`
            );
          }
        }
      );

      test(
        'User with only TABLE.DELETE (no TEST_CASE.DELETE) can DELETE results',
        migratedTo.javaIT(
          'TestCaseResultAuthorizationIT#tableOnlyDeletePermissionIsSufficient'
        ),
        async ({ partialDeleteTablePage, adminPage }) => {
          await visitProfilerPage(partialDeleteTablePage, table);
          await visitTestCaseDetailsPage(partialDeleteTablePage);
          await expect(
            partialDeleteTablePage.getByTestId('test-case-result-tab-container')
          ).toBeVisible();

          const { apiContext: adminContext } = await getApiContext(adminPage);
          const ts = getCurrentMillis() + 11000;
          const postRes = await adminContext.post(
            `/api/v1/dataQuality/testCases/testCaseResults/${encodeURIComponent(
              testCaseFqn
            )}`,
            {
              data: {
                result: 'Partial delete attempt (Table only).',
                testCaseStatus: 'Failed',
                testResultValue: [{ name: 'value', value: '0' }],
                timestamp: ts,
              },
            }
          );

          const { apiContext } = await getApiContext(partialDeleteTablePage);
          const res = await apiContext.delete(
            `/api/v1/dataQuality/testCases/testCaseResults/${encodeURIComponent(
              testCaseFqn
            )}/${ts}`
          );
          expect(res.status()).toBe(200);

          if (!res.ok() && postRes.ok()) {
            await adminContext.delete(
              `/api/v1/dataQuality/testCases/testCaseResults/${encodeURIComponent(
                testCaseFqn
              )}/${ts}`
            );
          }
        }
      );
    });
  }
);
