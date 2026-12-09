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
import { migratedTo } from '../../../constant/migration';
import { PolicyClass } from '../../../support/access-control/PoliciesClass';
import { RolesClass } from '../../../support/access-control/RolesClass';
import { TableClass } from '../../../support/entity/TableClass';
import { UserClass } from '../../../support/user/UserClass';
import { performAdminLogin } from '../../../utils/admin';
import { redirectToHomePage, uuid } from '../../../utils/common';
import { waitForSearchIndexed } from '../../../utils/polling';
import {
  cleanupDownloadedCSV,
  performE2EExportImportFlow,
} from '../../../utils/testCases';
import { test as base } from '../../fixtures/pages';

// A CSV import authorizes each row as its REST write, so the new rows this flow
// imports need Create on testCase (ADR:2026-11-02-a-csv-import-authorizes-each-row-as-its-own-write).
const TEST_CASE_EDIT_ALL_RULES = [
  {
    name: `test-case-e2e-edit-${uuid()}`,
    resources: ['testCase'],
    operations: ['ViewAll', 'ViewBasic', 'EditAll', 'Create'],
    effect: 'allow',
  },
  {
    name: `test-case-e2e-view-${uuid()}`,
    resources: ['all'],
    operations: ['ViewAll'],
    effect: 'allow',
  },
];

// Setup user, role, and policy
const testCaseEditPolicy = new PolicyClass();
const testCaseEditRole = new RolesClass();
const testCaseEditUser = new UserClass();

// Extend test with custom user page
const test = base.extend<{
  testCaseEditPage: Page;
}>({
  testCaseEditPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await testCaseEditUser.signIn(page);
    await use(page);
    await page.close();
  },
});

test.describe(
  'Test Case Import/Export/Edit - End-to-End Flow with Admin',
  { tag: [`${DOMAIN_TAGS.OBSERVABILITY}:Data_Quality`, '@import-export'] },
  () => {
    const table = new TableClass();

    test.beforeAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      await table.create(apiContext);
      await table.createTestCase(apiContext);

      // The export step inside performE2EExportImportFlow reads the table's
      // test cases via search. Without waiting for ES indexing here, the
      // just-created test case is missing from the exported CSV, so the
      // import sees only the 4 added rows (not 5 = 1 existing + 4 added) and
      // `processed-row` reports "4" instead of the expected "5".
      await waitForSearchIndexed(
        apiContext,
        table.testCasesResponseData[0]?.fullyQualifiedName,
        'test_case_search_index'
      );

      await afterAction();
    });

    test.afterAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      await table.delete(apiContext);
      cleanupDownloadedCSV(table.entity.name);
      await afterAction();
    });

    /**
     * @description Test Case Description:
     * 1. Export test cases to download folder
     * 2. Import CSV with new rows (Complete, Missing Name, Missing Definition, Missing EntityFQN)
     * 3. Validate import status and error messages
     * 4. Update and verify successful creation
     * 5. Verify Bulk Edit capabilities (Display Name, Tags)
     */
    test('Admin: Complete export-import-validate flow', async ({ page }) => {
      test.setTimeout(300_000);
      await redirectToHomePage(page);
      await performE2EExportImportFlow(page, table, 'admin');
    });
  }
);

test.describe(
  'Test Case Import/Export/Edit - End-to-End Flow with EditAll and Create on TestCase resource',
  { tag: [`${DOMAIN_TAGS.OBSERVABILITY}:Data_Quality`, '@import-export'] },
  () => {
    const table = new TableClass();

    test.beforeAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);

      // Give the importer permission for both existing and newly added rows.
      await testCaseEditUser.create(apiContext, false);
      const editPolicyResponse = await testCaseEditPolicy.create(
        apiContext,
        TEST_CASE_EDIT_ALL_RULES
      );
      const editRoleResponse = await testCaseEditRole.create(apiContext, [
        editPolicyResponse.fullyQualifiedName,
      ]);
      await testCaseEditUser.patch({
        apiContext,
        patchData: [
          {
            op: 'add',
            path: '/roles/0',
            value: {
              id: editRoleResponse.id,
              type: 'role',
              name: editRoleResponse.name,
            },
          },
        ],
      });

      await table.create(apiContext);
      await table.createTestCase(apiContext);

      // See the matching note in the Admin describe — without waiting for
      // ES indexing the export misses the just-created test case and
      // processed-row reports "4" instead of "5".
      await waitForSearchIndexed(
        apiContext,
        table.testCasesResponseData[0]?.fullyQualifiedName,
        'test_case_search_index'
      );

      await afterAction();
    });

    test.afterAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      await table.delete(apiContext);
      await testCaseEditUser.delete(apiContext);
      await testCaseEditRole.delete(apiContext);
      await testCaseEditPolicy.delete(apiContext);
      cleanupDownloadedCSV(table.entity.name);
      await afterAction();
    });

    /**
     * @description Test Case Description:
     * 1. Export test cases to download folder
     * 2. Import CSV with new rows (Complete, Missing Name, Missing Definition, Missing EntityFQN)
     * 3. Validate import status and error messages
     * 4. Update and verify successful creation
     * 5. Verify Bulk Edit capabilities (Display Name, Tags)
     */
    test(
      'EditAll and Create User: Complete export-import-validate flow',
      migratedTo.javaIT(
        'TestCaseResourceIT#csvImport_testCaseCreateAndEditAllUserCanImportAndUpdate'
      ),
      async ({ testCaseEditPage }) => {
        test.setTimeout(300_000);
        await redirectToHomePage(testCaseEditPage);
        await performE2EExportImportFlow(testCaseEditPage, table, 'edituser');
      }
    );
  }
);
