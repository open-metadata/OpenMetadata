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

import { TableClass } from '../../../support/entity/TableClass';
import { createNewPage, redirectToHomePage, uuid } from '../../../utils/common';
import {
  fillAndSubmitBundleSuiteForm,
  navigateToDataQualityTestCases,
  openCreateNewBundleSuiteForm,
  ownedTestCase,
  OwnedTestCase,
  searchAndSelectTestCase,
  verifyBundleSuitePageLoaded,
  verifyTestCaseSelectionCount,
  waitForTestCasesToBeIndexed,
} from '../../../utils/dataQuality';
import { test } from '../../fixtures/pages';

test.use({ storageState: 'playwright/.auth/admin.json' });

let table1: TableClass;
let bundleSuiteName: string;
// A test case this spec owns. The test acts on it by name rather than on
// whatever happens to be at the top of the shared, globally sorted Test Cases
// list -- see `searchAndSelectTestCase`.
let notNullTestCase: OwnedTestCase;

test.beforeAll(async ({ browser }) => {
  table1 = new TableClass();
  const { apiContext, afterAction } = await createNewPage(browser);

  await table1.create(apiContext);

  notNullTestCase = ownedTestCase('test_column_values_not_null');

  await table1.createTestCase(apiContext, {
    name: notNullTestCase.name,
    entityLink: `<#E::table::${table1.entityResponseData?.['fullyQualifiedName']}::columns::${table1.entity?.columns[0].name}>`,
    parameterValues: [],
    testDefinition: 'columnValuesToBeNotNull',
  });

  // The list page reads from Elasticsearch, so the test cannot search for
  // it until it is indexed.
  await waitForTestCasesToBeIndexed(apiContext, [notNullTestCase]);

  bundleSuiteName = `bundle_suite_${uuid()}`;

  await afterAction();
});

test.beforeEach(async ({ page }) => {
  await redirectToHomePage(page);
});

test('Create new Bundle Suite with bulk selected test cases', async ({
  page,
}) => {
  await test.step('Navigate and select test case', async () => {
    await navigateToDataQualityTestCases(page);
    await searchAndSelectTestCase(page, notNullTestCase);
    await verifyTestCaseSelectionCount(page, 1);
  });

  await test.step('Open create bundle suite form', async () => {
    await openCreateNewBundleSuiteForm(page);
  });

  await test.step('Fill form and create bundle suite', async () => {
    await fillAndSubmitBundleSuiteForm(page, bundleSuiteName);
  });

  await test.step('Verify bundle suite created with test case', async () => {
    await verifyBundleSuitePageLoaded(page, bundleSuiteName, 1);
  });
});
