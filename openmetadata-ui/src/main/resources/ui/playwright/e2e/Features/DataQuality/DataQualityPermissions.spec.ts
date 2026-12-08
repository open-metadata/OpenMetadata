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
  CREATE_TEST_CASE_POLICY,
  DELETE_TEST_CASE_POLICY,
  EDIT_TESTS_ON_TEST_CASE_POLICY,
  EDIT_TEST_CASE_POLICY,
  TABLE_CREATE_TESTS_POLICY,
  TABLE_EDIT_TESTS_POLICY,
  TEST_CASE_VIEW_BASIC_POLICY,
  TEST_SUITE_EDIT_ONLY_POLICY,
  TEST_SUITE_POLICY,
  VIEW_ALL_TEST_CASE_POLICY,
} from '../../../constant/dataQualityPermissions';
import { migratedTo } from '../../../constant/migration';
import { TableClass } from '../../../support/entity/TableClass';
import { expect, test as base } from '../../../support/fixtures/base';
import { UserClass } from '../../../support/user/UserClass';
import { performAdminLogin } from '../../../utils/admin';
import { redirectToHomePage, uuid } from '../../../utils/common';
import { waitForAllLoadersToDisappear } from '../../../utils/entity';
import {
  verifyTestCaseLastRunBanner,
  visitTestSuiteDetailsPage,
  visitTestSuitesPage,
  waitForPermissionsResponse,
  waitForTableEntityPermissionsResponse,
  waitForTestCaseDetailsResponse,
  waitForTestCaseListResponse,
} from '../../../utils/testCases';

let createUser: UserClass;
let deleteUser: UserClass;
let suiteUser: UserClass;
let viewBasicUser: UserClass;
let tableCreateTestsUser: UserClass;
let editTestCaseUser: UserClass;
let tableEditTestsUser: UserClass;
let editTestsOnTcUser: UserClass;
let viewAllTcUser: UserClass;
let suiteEditOnlyUser: UserClass;

let dataConsumerUser: UserClass;
let dataStewardUser: UserClass;

let table: TableClass;

// --- Fixtures ---
const test = base.extend<{
  adminPage: Page;
  createPage: Page;
  deletePage: Page;
  suitePage: Page;
  viewBasicPage: Page;
  consumerPage: Page;
  stewardPage: Page;
  tableCreateTestsPage: Page;
  editPage: Page;
  tableEditPage: Page;
  editTestsPage: Page;
  viewAllPage: Page;
  suiteEditOnlyPage: Page;
}>({
  adminPage: async ({ browser }, use) => {
    const { page, afterAction } = await performAdminLogin(browser, {
      navigate: true,
    });
    await use(page);
    await afterAction();
  },
  createPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await createUser.signIn(page);
    await use(page);
    await page.close();
  },
  deletePage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await deleteUser.signIn(page);
    await use(page);
    await page.close();
  },
  suitePage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await suiteUser.signIn(page);
    await use(page);
    await page.close();
  },
  viewBasicPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await viewBasicUser.signIn(page);
    await use(page);
    await page.close();
  },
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
  tableCreateTestsPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await tableCreateTestsUser.signIn(page);
    await use(page);
    await page.close();
  },
  editPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await editTestCaseUser.signIn(page);
    await use(page);
    await page.close();
  },
  tableEditPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await tableEditTestsUser.signIn(page);
    await use(page);
    await page.close();
  },
  editTestsPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await editTestsOnTcUser.signIn(page);
    await use(page);
    await page.close();
  },
  viewAllPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await viewAllTcUser.signIn(page);
    await use(page);
    await page.close();
  },
  suiteEditOnlyPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await suiteEditOnlyUser.signIn(page);
    await use(page);
    await page.close();
  },
});

test.describe(
  'Observability Permission Coverage',
  { tag: `${DOMAIN_TAGS.OBSERVABILITY}:Data_Quality` },
  () => {
    let logicalTestSuiteFqn: string;

    test.beforeAll(async ({ browser }) => {
      test.setTimeout(test.info().timeout * 3);
      createUser = new UserClass();
      deleteUser = new UserClass();
      suiteUser = new UserClass();
      viewBasicUser = new UserClass();
      tableCreateTestsUser = new UserClass();
      editTestCaseUser = new UserClass();
      tableEditTestsUser = new UserClass();
      editTestsOnTcUser = new UserClass();
      viewAllTcUser = new UserClass();
      suiteEditOnlyUser = new UserClass();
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

      // Create a logical test suite for logical test case tests
      const logicalSuiteRes = await apiContext.post(
        '/api/v1/dataQuality/testSuites',
        {
          data: {
            name: `logical_perm_suite_${uuid()}`,
            description: 'Logical suite for permission tests',
          },
        }
      );
      const logicalSuiteData = await logicalSuiteRes.json();
      logicalTestSuiteFqn =
        logicalSuiteData.fullyQualifiedName ?? logicalSuiteData.name;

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

      // 3. Setup custom policies via team (setCustomRulePolicy)
      await createUser.create(apiContext, false);
      await createUser.setCustomRulePolicy(
        apiContext,
        CREATE_TEST_CASE_POLICY,
        'PW-DQ-create-test-case'
      );

      await deleteUser.create(apiContext, false);
      await deleteUser.setCustomRulePolicy(
        apiContext,
        DELETE_TEST_CASE_POLICY,
        'PW-DQ-delete-test-case'
      );

      await suiteUser.create(apiContext, false);
      await suiteUser.setCustomRulePolicy(
        apiContext,
        TEST_SUITE_POLICY,
        'PW-DQ-test-suite'
      );

      await viewBasicUser.create(apiContext, false);
      await viewBasicUser.setCustomRulePolicy(
        apiContext,
        TEST_CASE_VIEW_BASIC_POLICY,
        'PW-DQ-view-basic'
      );

      await tableCreateTestsUser.create(apiContext, false);
      await tableCreateTestsUser.setCustomRulePolicy(
        apiContext,
        TABLE_CREATE_TESTS_POLICY,
        'PW-DQ-table-create-tests'
      );

      await editTestCaseUser.create(apiContext, false);
      await editTestCaseUser.setCustomRulePolicy(
        apiContext,
        EDIT_TEST_CASE_POLICY,
        'PW-DQ-edit-test-case'
      );

      await tableEditTestsUser.create(apiContext, false);
      await tableEditTestsUser.setCustomRulePolicy(
        apiContext,
        TABLE_EDIT_TESTS_POLICY,
        'PW-DQ-table-edit-tests'
      );

      await editTestsOnTcUser.create(apiContext, false);
      await editTestsOnTcUser.setCustomRulePolicy(
        apiContext,
        EDIT_TESTS_ON_TEST_CASE_POLICY,
        'PW-DQ-edit-tests-on-tc'
      );

      await viewAllTcUser.create(apiContext, false);
      await viewAllTcUser.setCustomRulePolicy(
        apiContext,
        VIEW_ALL_TEST_CASE_POLICY,
        'PW-DQ-view-all-tc'
      );

      await suiteEditOnlyUser.create(apiContext, false);
      await suiteEditOnlyUser.setCustomRulePolicy(
        apiContext,
        TEST_SUITE_EDIT_ONLY_POLICY,
        'PW-DQ-suite-edit-only'
      );

      await afterAction();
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
      test(
        'Data Consumer cannot create or delete test cases',
        migratedTo.browser(
          'src/test/browser/data-quality/permissions/DataQualityPermissions.browser.test.tsx'
        ),
        async ({ consumerPage }) => {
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
        }
      );

      test(
        'Data Consumer can VIEW test cases but sees no edit controls in UI',
        migratedTo.browser(
          'src/test/browser/data-quality/permissions/DataQualityPermissions.browser.test.tsx'
        ),
        async ({ consumerPage }) => {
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
        }
      );

      test(
        'Data Steward cannot create or delete test cases (default)',
        migratedTo.browser(
          'src/test/browser/data-quality/permissions/DataQualityPermissions.browser.test.tsx'
        ),
        async ({ stewardPage }) => {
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
        }
      );

      test(
        'Data Consumer cannot create or delete test suites',
        migratedTo.browser(
          'src/test/browser/data-quality/permissions/DataQualityPermissions.browser.test.tsx'
        ),
        async ({ consumerPage }) => {
          await visitTestSuitesPage(consumerPage);

          await expect(
            consumerPage.getByTestId('add-test-suite-btn')
          ).toBeHidden();
        }
      );

      test(
        'Data Consumer cannot edit test case',
        migratedTo.browser(
          'src/test/browser/data-quality/permissions/DataQualityPermissions.browser.test.tsx'
        ),
        async ({ consumerPage }) => {
          await visitProfilerPage(consumerPage);
          const testCaseName = table.testCasesResponseData[0].name;
          const actionDropdown = consumerPage.getByTestId(
            `action-dropdown-${testCaseName}`
          );

          await expect(actionDropdown).toBeVisible();
          await expect(actionDropdown).toBeDisabled();
          await consumerPage.keyboard.press('Escape');
        }
      );
    });

    test.describe('Cross-Permission Negative Scenarios', () => {
      test(
        'User with TEST_CASE.CREATE cannot delete test cases',
        migratedTo.browser(
          'src/test/browser/data-quality/permissions/DataQualityPermissions.browser.test.tsx'
        ),
        async ({ createPage }) => {
          await visitProfilerPage(createPage);
          const testCaseName = table.testCasesResponseData[0].name;

          const actionDropdown = createPage.getByTestId(
            `action-dropdown-${testCaseName}`
          );
          await expect(actionDropdown).toBeVisible();

          await actionDropdown.click();
          await expect(
            createPage.getByTestId(`delete-${testCaseName}`)
          ).toBeDisabled();
          await createPage.keyboard.press('Escape');
        }
      );

      test(
        'User with TEST_CASE.DELETE cannot create test cases',
        migratedTo.browser(
          'src/test/browser/data-quality/permissions/DataQualityPermissions.browser.test.tsx'
        ),
        async ({ deletePage }) => {
          test.slow();
          await visitProfilerPage(deletePage);

          await expect(
            deletePage.getByTestId('profiler-add-table-test-btn')
          ).toBeHidden();
        }
      );

      test(
        'User with TEST_CASE.VIEW_BASIC cannot edit test cases',
        migratedTo.browser(
          'src/test/browser/data-quality/permissions/DataQualityPermissions.browser.test.tsx'
        ),
        async ({ viewBasicPage }) => {
          await visitProfilerPage(viewBasicPage);
          const testCaseName = table.testCasesResponseData[0].name;
          const actionDropdown = viewBasicPage.getByTestId(
            `action-dropdown-${testCaseName}`
          );

          await expect(actionDropdown).toBeVisible();
          await expect(actionDropdown).toBeDisabled();
          await viewBasicPage.keyboard.press('Escape');
        }
      );

      test(
        'User without TEST_SUITE.CREATE cannot create test suites',
        migratedTo.browser(
          'src/test/browser/data-quality/permissions/DataQualityPermissions.browser.test.tsx'
        ),
        async ({ viewBasicPage }) => {
          await visitTestSuitesPage(viewBasicPage);

          await expect(
            viewBasicPage.getByTestId('add-test-suite-btn')
          ).toBeHidden();
        }
      );

      test(
        'User without TEST_SUITE.DELETE cannot delete test suites',
        migratedTo.browser(
          'src/test/browser/data-quality/permissions/DataQualityPermissions.browser.test.tsx'
        ),
        async ({ suiteEditOnlyPage }) => {
          await visitTestSuiteDetailsPage(
            suiteEditOnlyPage,
            logicalTestSuiteFqn
          );

          await suiteEditOnlyPage.getByTestId('manage-button').click();
          await expect(
            suiteEditOnlyPage.getByTestId('delete-button')
          ).not.toBeVisible();
        }
      );

      test(
        'User without TEST_SUITE.EDIT cannot add test case to logical suite',
        migratedTo.browser(
          'src/test/browser/data-quality/permissions/DataQualityPermissions.browser.test.tsx'
        ),
        async ({ viewBasicPage }) => {
          await visitTestSuiteDetailsPage(viewBasicPage, logicalTestSuiteFqn);

          await expect(
            viewBasicPage.getByTestId('add-test-case-btn')
          ).toBeHidden();
        }
      );
    });

    test.describe('Granular Permissions - TestCase CRUD', () => {
      test(
        'User with TEST_CASE.CREATE can see Add button for test case',
        migratedTo.browser(
          'src/test/browser/data-quality/permissions/DataQualityPermissions.browser.test.tsx'
        ),
        async ({ createPage }) => {
          await visitProfilerPage(createPage);

          const testCaseName = table.testCasesResponseData[0].name;
          await expect(createPage.getByTestId(testCaseName)).toBeVisible();

          await expect(
            createPage.getByTestId('profiler-add-table-test-btn')
          ).toBeVisible();
        }
      );

      test(
        'User with TEST_CASE.DELETE can see delete option for test case',
        migratedTo.browser(
          'src/test/browser/data-quality/permissions/DataQualityPermissions.browser.test.tsx'
        ),
        async ({ deletePage }) => {
          await visitProfilerPage(deletePage);
          const testCaseName = table.testCasesResponseData[0].name;
          const actionDropdown = deletePage.getByTestId(
            `action-dropdown-${testCaseName}`
          );
          await expect(actionDropdown).toBeVisible();
          await actionDropdown.click();
          await expect(
            deletePage.getByTestId(`delete-${testCaseName}`)
          ).toBeVisible();
          await deletePage.keyboard.press('Escape');
        }
      );

      test(
        'User with TABLE.CREATE_TESTS can see Add button (Table Permission)',
        migratedTo.browser(
          'src/test/browser/data-quality/permissions/DataQualityPermissions.browser.test.tsx'
        ),
        async ({ tableCreateTestsPage }) => {
          await visitProfilerPage(tableCreateTestsPage);

          const testCaseName = table.testCasesResponseData[0].name;
          await expect(
            tableCreateTestsPage.getByTestId(testCaseName)
          ).toBeVisible();

          await expect(
            tableCreateTestsPage.getByTestId('profiler-add-table-test-btn')
          ).toBeVisible();
        }
      );
    });

    test.describe('Granular Permissions - TestCase Edit/PATCH', () => {
      test(
        'User with TEST_CASE.EDIT_ALL can see edit action on test case',
        migratedTo.browser(
          'src/test/browser/data-quality/permissions/DataQualityPermissions.browser.test.tsx'
        ),
        async ({ editPage }) => {
          await visitProfilerPage(editPage);
          const testCaseName = table.testCasesResponseData[0].name;

          const actionDropdown = editPage.getByTestId(
            `action-dropdown-${testCaseName}`
          );
          await expect(actionDropdown).toBeVisible();
          await actionDropdown.click();
          await expect(
            editPage.getByTestId(`edit-${testCaseName}`)
          ).toBeVisible();
          await editPage.keyboard.press('Escape');
        }
      );

      test(
        'User with TABLE.EDIT_TESTS can see edit action on test case',
        migratedTo.browser(
          'src/test/browser/data-quality/permissions/DataQualityPermissions.browser.test.tsx'
        ),
        async ({ tableEditPage }) => {
          await visitProfilerPage(tableEditPage);
          const testCaseName = table.testCasesResponseData[0].name;

          const actionDropdown = tableEditPage.getByTestId(
            `action-dropdown-${testCaseName}`
          );
          await expect(actionDropdown).toBeVisible();
          await actionDropdown.click();
          await expect(
            tableEditPage.getByTestId(`edit-${testCaseName}`)
          ).toBeVisible();
          await tableEditPage.keyboard.press('Escape');
        }
      );

      test(
        'User with VIEW_BASIC cannot see edit action in UI',
        migratedTo.browser(
          'src/test/browser/data-quality/permissions/DataQualityPermissions.browser.test.tsx'
        ),
        async ({ viewBasicPage }) => {
          await visitProfilerPage(viewBasicPage);
          const testCaseName = table.testCasesResponseData[0].name;

          const actionDropdown = viewBasicPage.getByTestId(
            `action-dropdown-${testCaseName}`
          );
          await expect(actionDropdown).toBeVisible();
          await expect(actionDropdown).toBeDisabled();
        }
      );
    });

    test.describe('Granular Permissions - TestCase GET Endpoints', () => {
      test(
        'User with TEST_CASE.VIEW_BASIC can view test case in UI',
        migratedTo.browser(
          'src/test/browser/data-quality/permissions/DataQualityPermissions.browser.test.tsx'
        ),
        async ({ viewBasicPage }) => {
          await visitProfilerPage(viewBasicPage);
          const testCaseName = table.testCasesResponseData[0].name;

          await expect(viewBasicPage.getByTestId(testCaseName)).toBeVisible();

          await expect(
            viewBasicPage.getByTestId('profiler-add-table-test-btn')
          ).toBeHidden();
        }
      );

      test(
        'User with TEST_CASE.VIEW_BASIC can view test case CONTENT details in UI',
        migratedTo.browser(
          'src/test/browser/data-quality/test-case-details/TestCaseDetailsPermissions.browser.test.tsx'
        ),
        async ({ viewBasicPage }) => {
          test.slow();
          const testCaseName = table.testCasesResponseData[0].name;
          const testCaseFqn = table.testCasesResponseData[0].fullyQualifiedName;

          await visitProfilerPage(viewBasicPage);
          await expect(viewBasicPage.getByTestId(testCaseName)).toBeVisible();

          const testCaseDetailsPromise =
            waitForTestCaseDetailsResponse(viewBasicPage);
          await viewBasicPage.goto(
            `/test-case/${encodeURIComponent(testCaseFqn)}`,
            { waitUntil: 'domcontentloaded' }
          );
          await testCaseDetailsPromise;
          await verifyTestCaseLastRunBanner(viewBasicPage, 'not-run-yet');

          await expect(
            viewBasicPage.getByTestId('entity-page-header')
          ).toBeVisible();

          // Target the header's definition link: the configuration card renders the
          // same name once the definition loads, so matching by text is ambiguous.
          await expect(
            viewBasicPage.getByTestId('test-definition-name')
          ).toHaveText(/Table Row Count To Be Between/i);
        }
      );
    });

    test.describe('Granular Permissions - TestSuite', () => {
      test(
        'User with TEST_SUITE.CREATE can see Add test suite button',
        migratedTo.browser(
          'src/test/browser/data-quality/permissions/DataQualityPermissions.browser.test.tsx'
        ),
        async ({ suitePage }) => {
          await visitTestSuitesPage(suitePage);

          await expect(
            suitePage.getByTestId('add-test-suite-btn')
          ).toBeVisible();
        }
      );

      test(
        'User with TEST_SUITE.VIEW_ALL can view test suites page and list suites',
        migratedTo.browser(
          'src/test/browser/data-quality/permissions/DataQualityPermissions.browser.test.tsx'
        ),
        async ({ suitePage }) => {
          await visitTestSuitesPage(suitePage);

          await expect(
            suitePage.getByTestId('add-test-suite-btn')
          ).toBeVisible();
          await expect(
            suitePage.getByTestId('table-suite-radio-btn')
          ).toBeAttached();
        }
      );

      test(
        'User with TEST_SUITE.VIEW_ALL can view test suite CONTENT but cannot add test case',
        migratedTo.browser(
          'src/test/browser/data-quality/permissions/DataQualityPermissions.browser.test.tsx'
        ),
        async ({ viewBasicPage }) => {
          await visitTestSuiteDetailsPage(viewBasicPage, logicalTestSuiteFqn);
          await waitForAllLoadersToDisappear(viewBasicPage);

          await expect(
            viewBasicPage.getByTestId('add-test-case-btn')
          ).toBeHidden();
        }
      );

      test(
        'User with TEST_SUITE.EDIT_ALL can see add test case button on suite details',
        migratedTo.browser(
          'src/test/browser/data-quality/permissions/DataQualityPermissions.browser.test.tsx'
        ),
        async ({ suitePage }) => {
          await visitTestSuiteDetailsPage(suitePage, logicalTestSuiteFqn);

          await expect(
            suitePage.getByTestId('add-test-case-btn')
          ).toBeVisible();
        }
      );

      test(
        'User with TABLE.VIEW_TESTS can view test suites page (alternative permission)',
        migratedTo.browser(
          'src/test/browser/data-quality/permissions/DataQualityPermissions.browser.test.tsx'
        ),
        async ({ viewAllPage }) => {
          await visitTestSuitesPage(viewAllPage);

          await expect(
            viewAllPage.getByTestId('add-test-suite-btn')
          ).toBeHidden();
          await expect(
            viewAllPage.getByTestId('table-suite-radio-btn')
          ).toBeAttached();
        }
      );
    });

    test.describe('Admin Full Access', () => {
      test(
        'Admin can see Data Quality UI controls (add test case, add test suite)',
        migratedTo.browser(
          'src/test/browser/data-quality/permissions/DataQualityPermissions.browser.test.tsx'
        ),
        async ({ adminPage }) => {
          await visitProfilerPage(adminPage);
          await expect(
            adminPage.getByTestId('profiler-add-table-test-btn')
          ).toBeVisible();

          await visitTestSuitesPage(adminPage);

          await expect(
            adminPage.getByTestId('add-test-suite-btn')
          ).toBeVisible();
        }
      );
    });
  }
);
