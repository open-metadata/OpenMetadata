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
import { DOMAIN_TAGS } from '../../../constant/config';
import { TableClass } from '../../../support/entity/TableClass';
import { performAdminLogin } from '../../../utils/admin';
import { redirectToHomePage } from '../../../utils/common';
import { waitForSearchIndexed } from '../../../utils/polling';
import {
  cleanupDownloadedCSV,
  performE2EExportImportFlow,
} from '../../../utils/testCases';
import { test } from '../../fixtures/pages';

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
