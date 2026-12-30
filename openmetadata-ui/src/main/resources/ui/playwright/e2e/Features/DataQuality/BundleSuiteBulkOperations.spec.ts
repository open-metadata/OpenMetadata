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

import { BundleTestSuiteClass } from '../../../support/entity/BundleTestSuiteClass';
import { TableClass } from '../../../support/entity/TableClass';
import { createNewPage, redirectToHomePage, uuid } from '../../../utils/common';
import {
  fillAndSubmitBundleSuiteForm,
  navigateToDataQualityTestCases,
  openAddToExistingBundleSuiteModal,
  openCreateNewBundleSuiteForm,
  ownedTestCase,
  OwnedTestCase,
  searchAndSelectTestCase,
  selectExistingBundleSuite,
  submitAddToExistingBundleSuite,
  verifyBundleSuitePageLoaded,
  verifyTestCaseSelectionCount,
  waitForTestCasesToBeIndexed,
} from '../../../utils/dataQuality';
import { test } from '../../fixtures/pages';

test.use({ storageState: 'playwright/.auth/admin.json' });

let table1: TableClass;
const bundleTestSuite = new BundleTestSuiteClass();
let bundleSuiteName: string;
let existingBundleSuiteName: string;
// A test case this spec owns. The test acts on it by name rather than on
// whatever happens to be at the top of the shared, globally sorted Test Cases
// list -- see `searchAndSelectTestCase`.
let notNullTestCase: OwnedTestCase;
let uniqueTestCase: OwnedTestCase;

test.beforeAll(async ({ browser }) => {
  table1 = new TableClass();
  const { apiContext, afterAction } = await createNewPage(browser);

  await table1.create(apiContext);

  notNullTestCase = ownedTestCase('test_column_values_not_null');
  uniqueTestCase = ownedTestCase('test_column_values_unique');

  await table1.createTestCase(apiContext, {
    name: notNullTestCase.name,
    entityLink: `<#E::table::${table1.entityResponseData?.['fullyQualifiedName']}::columns::${table1.entity?.columns[0].name}>`,
    parameterValues: [],
    testDefinition: 'columnValuesToBeNotNull',
  });

  await table1.createTestCase(apiContext, {
    name: uniqueTestCase.name,
    entityLink: `<#E::table::${table1.entityResponseData?.['fullyQualifiedName']}::columns::${table1.entity?.columns[0].name}>`,
    parameterValues: [],
    testDefinition: 'columnValuesToBeUnique',
  });

  await bundleTestSuite.createBundleTestSuite(apiContext);

  // The list page reads from Elasticsearch, so the tests cannot search for
  // these until they are indexed.
  await waitForTestCasesToBeIndexed(apiContext, [
    notNullTestCase,
    uniqueTestCase,
  ]);

  bundleSuiteName = `bundle_suite_${uuid()}`;
  existingBundleSuiteName =
    bundleTestSuite.bundleTestSuiteResponseData?.name ?? '';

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

test('Add test case to existing Bundle Suite', async ({ page }) => {
  await test.step('Navigate and select test case', async () => {
    await navigateToDataQualityTestCases(page);
    await searchAndSelectTestCase(page, uniqueTestCase);
    await verifyTestCaseSelectionCount(page, 1);
  });

  await test.step('Add to existing bundle suite', async () => {
    await openAddToExistingBundleSuiteModal(page);
    await selectExistingBundleSuite(page, existingBundleSuiteName);
    await submitAddToExistingBundleSuite(page);
  });

  await test.step('Verify test case added to bundle suite', async () => {
    await verifyBundleSuitePageLoaded(page, existingBundleSuiteName, 1);
  });
});
