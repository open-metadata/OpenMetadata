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
  CONSUMER_LIKE_POLICY,
  EDIT_INCIDENTS_POLICY,
  TABLE_EDIT_INCIDENTS_POLICY,
  TABLE_VIEW_INCIDENTS_POLICY,
  VIEW_INCIDENTS_POLICY,
} from '../../../constant/dataQualityPermissions';
import { migratedTo } from '../../../constant/migration';
import { PolicyClass } from '../../../support/access-control/PoliciesClass';
import { RolesClass } from '../../../support/access-control/RolesClass';
import { TableClass } from '../../../support/entity/TableClass';
import { expect, test as base } from '../../../support/fixtures/base';
import { UserClass } from '../../../support/user/UserClass';
import { performAdminLogin } from '../../../utils/admin';
import { getApiContext } from '../../../utils/common';
import { getCurrentMillis } from '../../../utils/dateTime';
import { waitForAllLoadersToDisappear } from '../../../utils/entity';
import { setupUserWithPolicy } from '../../../utils/permission';
import { verifyTestCaseLastRunBanner } from '../../../utils/testCases';

// --- Objects ---
let viewIncidentsPolicy: PolicyClass;
let viewIncidentsRole: RolesClass;
let viewIncidentsUser: UserClass;

let editIncidentsPolicy: PolicyClass;
let editIncidentsRole: RolesClass;
let editIncidentsUser: UserClass;

let tableEditIncidentsPolicy: PolicyClass;
let tableEditIncidentsRole: RolesClass;
let tableEditIncidentsUser: UserClass;

let tableViewIncidentsPolicy: PolicyClass;
let tableViewIncidentsRole: RolesClass;
let tableViewIncidentsUser: UserClass;

let consumerLikePolicy: PolicyClass;
let consumerLikeRole: RolesClass;
let consumerLikeUser: UserClass;

let table: TableClass;

// --- Fixtures ---
const test = base.extend<{
  adminPage: Page;
  viewIncidentsPage: Page;
  editIncidentsPage: Page;
  tableEditIncidentsPage: Page;
  tableViewIncidentsPage: Page;
  consumerLikePage: Page;
}>({
  adminPage: async ({ browser }, use) => {
    const { page, afterAction } = await performAdminLogin(browser, {
      navigate: true,
    });
    await use(page);
    await afterAction();
  },
  viewIncidentsPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await viewIncidentsUser.signIn(page);
    await use(page);
    await page.close();
  },
  editIncidentsPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await editIncidentsUser.signIn(page);
    await use(page);
    await page.close();
  },
  tableEditIncidentsPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await tableEditIncidentsUser.signIn(page);
    await use(page);
    await page.close();
  },
  tableViewIncidentsPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await tableViewIncidentsUser.signIn(page);
    await use(page);
    await page.close();
  },
  consumerLikePage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await consumerLikeUser.signIn(page);
    await use(page);
    await page.close();
  },
});

test.describe(
  'TestCaseIncidentStatus Permission Coverage',
  { tag: `${DOMAIN_TAGS.OBSERVABILITY}:Data_Quality` },
  () => {
    let testCaseFqn: string;
    let incidentId: string;

    const visitTestCaseIncidentPage = async (page: Page) => {
      const testCaseResponse = page.waitForResponse(
        '/api/v1/dataQuality/testCases/name/*?*fields=*'
      );
      await page.goto(`/test-case/${encodeURIComponent(testCaseFqn)}`, {
        waitUntil: 'domcontentloaded',
      });
      const testCaseRes = await testCaseResponse;
      expect(testCaseRes.status()).toBe(200);
      await waitForAllLoadersToDisappear(page);
      await expect(page.getByTestId('entity-page-header')).toBeVisible();
      await verifyTestCaseLastRunBanner(page, 'failed');
      const incidentTab = page.getByRole('tab', { name: /Incident/i });
      await expect(incidentTab).toBeVisible();
      await incidentTab.click();
      await waitForAllLoadersToDisappear(page);
      await expect(page.getByTestId('issue-tab-container')).toBeVisible();
    };

    test.beforeAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);

      viewIncidentsPolicy = new PolicyClass();
      viewIncidentsRole = new RolesClass();
      viewIncidentsUser = new UserClass();
      editIncidentsPolicy = new PolicyClass();
      editIncidentsRole = new RolesClass();
      editIncidentsUser = new UserClass();
      tableEditIncidentsPolicy = new PolicyClass();
      tableEditIncidentsRole = new RolesClass();
      tableEditIncidentsUser = new UserClass();
      tableViewIncidentsPolicy = new PolicyClass();
      tableViewIncidentsRole = new RolesClass();
      tableViewIncidentsUser = new UserClass();
      consumerLikePolicy = new PolicyClass();
      consumerLikeRole = new RolesClass();
      consumerLikeUser = new UserClass();
      table = new TableClass();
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

      // Add a FAILED test case result to trigger incident creation
      const failedTimestamp = getCurrentMillis();
      await table.addTestCaseResult(apiContext, testCaseFqn, {
        result: 'Value 10 not within range 100-200.',
        testCaseStatus: 'Failed',
        testResultValue: [
          { name: 'minValue', value: '10' },
          { name: 'maxValue', value: '100' },
        ],
        timestamp: failedTimestamp,
      });

      const incidentUrl = `/api/v1/dataQuality/testCases/testCaseIncidentStatus?latest=true&startTs=${
        failedTimestamp - 60000
      }&endTs=${failedTimestamp + 60000}`;

      // Poll for incident creation — may not be immediate after adding failed result
      await expect
        .poll(
          async () => {
            const incidentListRes = await apiContext.get(incidentUrl);
            const incidentList = await incidentListRes.json();

            if (incidentList.data?.length > 0) {
              const incident = incidentList.data.find(
                (i: { testCaseReference?: { fullyQualifiedName?: string } }) =>
                  i.testCaseReference?.fullyQualifiedName === testCaseFqn
              );
              if (incident) {
                incidentId = incident.id;

                return true;
              }
            }

            return false;
          },
          { timeout: 60_000, intervals: [1_000, 2_000, 5_000] }
        )
        .toBe(true);

      // Setup all users
      await setupUserWithPolicy(
        apiContext,
        viewIncidentsUser,
        viewIncidentsPolicy,
        viewIncidentsRole,
        VIEW_INCIDENTS_POLICY
      );
      await setupUserWithPolicy(
        apiContext,
        editIncidentsUser,
        editIncidentsPolicy,
        editIncidentsRole,
        EDIT_INCIDENTS_POLICY
      );
      await setupUserWithPolicy(
        apiContext,
        tableEditIncidentsUser,
        tableEditIncidentsPolicy,
        tableEditIncidentsRole,
        TABLE_EDIT_INCIDENTS_POLICY
      );
      await setupUserWithPolicy(
        apiContext,
        tableViewIncidentsUser,
        tableViewIncidentsPolicy,
        tableViewIncidentsRole,
        TABLE_VIEW_INCIDENTS_POLICY
      );
      await setupUserWithPolicy(
        apiContext,
        consumerLikeUser,
        consumerLikePolicy,
        consumerLikeRole,
        CONSUMER_LIKE_POLICY
      );

      await afterAction();
    });

    test.afterAll('Cleanup', async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      await viewIncidentsUser.delete(apiContext);
      await editIncidentsUser.delete(apiContext);
      await tableEditIncidentsUser.delete(apiContext);
      await tableViewIncidentsUser.delete(apiContext);
      await consumerLikeUser.delete(apiContext);
      await viewIncidentsRole.delete(apiContext);
      await editIncidentsRole.delete(apiContext);
      await tableEditIncidentsRole.delete(apiContext);
      await tableViewIncidentsRole.delete(apiContext);
      await consumerLikeRole.delete(apiContext);
      await viewIncidentsPolicy.delete(apiContext);
      await editIncidentsPolicy.delete(apiContext);
      await tableEditIncidentsPolicy.delete(apiContext);
      await tableViewIncidentsPolicy.delete(apiContext);
      await consumerLikePolicy.delete(apiContext);
      if (table) {
        await table.delete(apiContext);
      }
      await afterAction();
    });

    test.describe('Positive - View Incidents', () => {
      test(
        'User with TEST_CASE.VIEW_ALL can view incidents in UI',
        migratedTo.browser(
          'src/test/browser/data-quality/test-case-details/TestCaseDetailsPermissions.browser.test.tsx'
        ),
        async ({ viewIncidentsPage }) => {
          await visitTestCaseIncidentPage(viewIncidentsPage);
          await expect(
            viewIncidentsPage.getByTestId('open-task')
          ).toBeVisible();
          await expect(
            viewIncidentsPage.getByTestId('closed-task')
          ).toBeVisible();
          await expect(
            viewIncidentsPage.getByTestId('edit-resolution-icon')
          ).toBeHidden();
        }
      );

      test(
        'User with TEST_CASE.VIEW_ALL can view incident CONTENT in UI',
        migratedTo.browser(
          'src/test/browser/data-quality/test-case-details/TestCaseDetailsPermissions.browser.test.tsx'
        ),
        async ({ viewIncidentsPage }) => {
          await visitTestCaseIncidentPage(viewIncidentsPage);
          await expect(
            viewIncidentsPage.getByTestId('open-task')
          ).toBeVisible();
          await expect(
            viewIncidentsPage.getByTestId('closed-task')
          ).toBeVisible();
          await expect(
            viewIncidentsPage.getByTestId('open-task')
          ).toContainText(/open/i);
          await expect(
            viewIncidentsPage.getByTestId('edit-resolution-icon')
          ).toBeHidden();
        }
      );

      test(
        'User with TABLE.VIEW_TESTS can view incidents in UI (alternative)',
        migratedTo.browser(
          'src/test/browser/data-quality/test-case-details/TestCaseDetailsPermissions.browser.test.tsx'
        ),
        async ({ tableViewIncidentsPage }) => {
          await visitTestCaseIncidentPage(tableViewIncidentsPage);
          await expect(
            tableViewIncidentsPage.getByTestId('open-task')
          ).toBeVisible();
          await expect(
            tableViewIncidentsPage.getByTestId('closed-task')
          ).toBeVisible();
          await expect(
            tableViewIncidentsPage.getByTestId('edit-resolution-icon')
          ).toBeHidden();
        }
      );
    });

    test.describe('Positive - Edit Incidents', () => {
      test(
        'User with TEST_CASE.EDIT_ALL can see edit icon on incidents',
        migratedTo.browser(
          'src/test/browser/data-quality/test-case-details/TestCaseDetailsPermissions.browser.test.tsx'
        ),
        async ({ editIncidentsPage }) => {
          await visitTestCaseIncidentPage(editIncidentsPage);
          await expect(
            editIncidentsPage.getByTestId('open-task')
          ).toBeVisible();
          const editIcon = editIncidentsPage.getByTestId(
            'edit-resolution-icon'
          );
          await expect(editIcon.filter({ visible: true })).not.toHaveCount(0);
        }
      );

      test(
        'User with TABLE.EDIT_TESTS can see edit icon on incidents (alternative)',
        migratedTo.browser(
          'src/test/browser/data-quality/test-case-details/TestCaseDetailsPermissions.browser.test.tsx'
        ),
        async ({ tableEditIncidentsPage }) => {
          await visitTestCaseIncidentPage(tableEditIncidentsPage);
          await expect(
            tableEditIncidentsPage.getByTestId('open-task')
          ).toBeVisible();
          const editIcon = tableEditIncidentsPage.getByTestId(
            'edit-resolution-icon'
          );
          await expect(editIcon.filter({ visible: true })).not.toHaveCount(0);
        }
      );
    });

    test.describe('Negative - Edit Incidents', () => {
      test(
        'User with only VIEW cannot see edit icon and cannot POST incidents',
        migratedTo.javaIT(
          'TestCaseResolutionStatusAuthorizationIT#viewOnlyUserCannotCreateIncidentStatus_403'
        ),
        async ({ viewIncidentsPage }) => {
          await visitTestCaseIncidentPage(viewIncidentsPage);
          await expect(
            viewIncidentsPage.getByTestId('open-task')
          ).toBeVisible();
          await expect(
            viewIncidentsPage.getByTestId('edit-resolution-icon')
          ).toBeHidden();

          const { apiContext } = await getApiContext(viewIncidentsPage);
          const res = await apiContext.post(
            '/api/v1/dataQuality/testCases/testCaseIncidentStatus',
            {
              data: {
                testCaseReference: testCaseFqn,
                testCaseResolutionStatusType: 'Ack',
              },
            }
          );
          expect(res.status()).toBe(403);
        }
      );

      test(
        'User with only VIEW cannot PATCH incidents',
        migratedTo.javaIT(
          'TestCaseResolutionStatusAuthorizationIT#viewOnlyUserCannotPatchIncidentStatus_403'
        ),
        async ({ viewIncidentsPage }) => {
          await visitTestCaseIncidentPage(viewIncidentsPage);
          await expect(
            viewIncidentsPage.getByTestId('edit-resolution-icon')
          ).toBeHidden();

          const { apiContext } = await getApiContext(viewIncidentsPage);
          const res = await apiContext.patch(
            `/api/v1/dataQuality/testCases/testCaseIncidentStatus/${incidentId}`,
            {
              data: [{ op: 'add', path: '/severity', value: 'Severity1' }],
              headers: { 'Content-Type': 'application/json-patch+json' },
            }
          );
          expect(res.status()).toBe(403);
        }
      );

      test(
        'Consumer-like user cannot see edit icon and cannot create/edit incidents',
        migratedTo.split(
          'src/test/browser/data-quality/test-case-details/TestCaseDetailsPermissions.browser.test.tsx',
          'TestCaseResolutionStatusAuthorizationIT#viewOnlyUserCannotCreateIncidentStatus_403, TestCaseResolutionStatusAuthorizationIT#viewOnlyUserCannotPatchIncidentStatus_403'
        ),
        async ({ consumerLikePage }) => {
          await visitTestCaseIncidentPage(consumerLikePage);
          await expect(consumerLikePage.getByTestId('open-task')).toBeVisible();
          await expect(
            consumerLikePage.getByTestId('edit-resolution-icon')
          ).toBeHidden();

          const { apiContext } = await getApiContext(consumerLikePage);
          const postRes = await apiContext.post(
            '/api/v1/dataQuality/testCases/testCaseIncidentStatus',
            {
              data: {
                testCaseReference: testCaseFqn,
                testCaseResolutionStatusType: 'Ack',
              },
            }
          );
          expect(postRes.status()).toBe(403);

          if (incidentId) {
            const patchRes = await apiContext.patch(
              `/api/v1/dataQuality/testCases/testCaseIncidentStatus/${incidentId}`,
              {
                data: [{ op: 'add', path: '/severity', value: 'Severity4' }],
                headers: { 'Content-Type': 'application/json-patch+json' },
              }
            );
            expect(patchRes.status()).toBe(403);
          }
        }
      );
    });
  }
);
