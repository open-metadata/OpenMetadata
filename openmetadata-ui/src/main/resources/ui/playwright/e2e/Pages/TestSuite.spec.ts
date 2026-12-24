/*
 *  Copyright 2024 Collate.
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
import { PLAYWRIGHT_INGESTION_TAG_OBJ } from '../../constant/config';
import { EntityTypeEndpoint } from '../../support/entity/Entity.interface';
import { TableClass } from '../../support/entity/TableClass';
import { performAdminLogin } from '../../utils/admin';
import {
  fillDescriptionBox,
  redirectToHomePage,
  toastNotification,
  uuid,
} from '../../utils/common';
import {
  addTestCaseToLogicalTestSuite,
  addTestSuitePipeline,
  removeFirstNTestCasesFromLogicalTestSuite,
} from '../../utils/dataQuality';
import {
  addMultiOwner,
  waitForAllLoadersToDisappear,
} from '../../utils/entity';
import { test } from '../fixtures/pages';

const table = new TableClass();

test.beforeAll(async ({ browser }) => {
  const { apiContext, afterAction } = await performAdminLogin(browser);
  await table.create(apiContext);
  await table.createTestCase(apiContext);
  await table.createTestCase(apiContext);
  await afterAction();
});

test.beforeEach(async ({ page }) => {
  await redirectToHomePage(page);
});

test(
  'Logical TestSuite',
  PLAYWRIGHT_INGESTION_TAG_OBJ,
  async ({ page, ownerPage }) => {
    test.slow();

    const NEW_TEST_SUITE = {
      name: `mysql_matrix-${uuid()}`,
      description: 'mysql critical matrix',
    };
    const testCaseName1 = table.testCasesResponseData?.[0]?.['name'];
    const testCaseName2 = table.testCasesResponseData?.[1]?.['name'];
    await page.goto('/data-quality/test-suites/bundle-suites', {
      waitUntil: 'domcontentloaded',
    });

    const loggedInUserRequest = ownerPage.waitForResponse(
      `/api/v1/users/loggedInUser*`
    );
    await redirectToHomePage(ownerPage);
    const loggedInUserResponse = await loggedInUserRequest;
    const loggedInUser = await loggedInUserResponse.json();

    await test.step('Open create test suite form', async () => {
      const initialListResponse = page.waitForResponse(
        `/api/v1/dataQuality/testCases/search/list*`
      );
      await page.click('[data-testid="add-test-suite-btn"]');
      await initialListResponse;
      await page
        .locator('[data-testid="test-suite-name"] input')
        .fill(NEW_TEST_SUITE.name);
      await fillDescriptionBox(page, NEW_TEST_SUITE.description);
      await page.waitForSelector(
        "[data-testid='test-case-selection-card'] [data-testid='loader']",
        { state: 'detached' }
      );
    });

    await test.step('Select test case and create suite', async () => {
      const testCaseSelectionCard = page.getByTestId(
        'test-case-selection-card'
      );
      const getTestCase = page.waitForResponse(
        `/api/v1/dataQuality/testCases/search/list?*`
      );
      await testCaseSelectionCard
        .getByTestId('searchbar')
        .fill(testCaseName1 ?? '');
      await getTestCase;

      await testCaseSelectionCard.getByTestId(testCaseName1 ?? '').click();
      const createTestSuiteResponse = page.waitForResponse(
        '/api/v1/dataQuality/testSuites'
      );
      await page.click('[data-testid="submit-button"]');
      await createTestSuiteResponse;
      await toastNotification(page, 'Test Suite created successfully.');

      await waitForAllLoadersToDisappear(page);
    });

    await test.step('Assign the owner to the test suite', async () => {
      await addMultiOwner({
        page,
        ownerNames: [loggedInUser.displayName],
        activatorBtnDataTestId: 'edit-owner',
        endpoint: EntityTypeEndpoint.TestSuites,
        type: 'Users',
      });
    });

    await test.step('Add test case to logical test suite by owner', async () => {
      await addTestCaseToLogicalTestSuite(
        ownerPage,
        NEW_TEST_SUITE.name,
        testCaseName2 ?? ''
      );
    });

    await test.step('Add test suite pipeline', async () => {
      await addTestSuitePipeline(page);
    });

    await test.step('Remove test case from logical test suite by owner', async () => {
      await removeFirstNTestCasesFromLogicalTestSuite(ownerPage, 1);
    });

    await test.step('Test suite filters', async () => {
      const owner = loggedInUser.displayName;
      const testSuite = page.waitForResponse(
        '/api/v1/dataQuality/testSuites/search/list?*testSuiteType=logical*'
      );
      await page.getByRole('link', { name: 'Test Suites' }).click();
      await testSuite;

      await page.click('[data-testid="owner-select-filter"]');
      await page.getByTestId('select-owner-tabs').waitFor({
        state: 'visible',
      });
      await waitForAllLoadersToDisappear(page);
      const getOwnerList = page.waitForResponse(
        '/api/v1/search/query?q=&index=user&*'
      );
      await page
        .getByTestId('select-owner-tabs')
        .getByRole('tab', { name: 'Users' })
        .click();
      await getOwnerList;
      await waitForAllLoadersToDisappear(page);

      const searchOwner = page.waitForResponse(
        'api/v1/search/query?q=*&index=user*'
      );
      await page.fill('[data-testid="owner-select-users-search-bar"]', owner);
      await searchOwner;

      const testSuiteByOwner = page.waitForResponse(
        '/api/v1/dataQuality/testSuites/search/list?*owner=*'
      );
      await page
        .locator('[data-testid="owner-option"]')
        .filter({ hasText: owner })
        .click();
      await testSuiteByOwner;
      await page.getByTestId(NEW_TEST_SUITE.name).waitFor({
        state: 'visible',
      });

      await expect(
        page.locator(`[data-testid="${NEW_TEST_SUITE.name}"]`)
      ).toBeVisible();

      await page.click(`[data-testid="${NEW_TEST_SUITE.name}"]`);
    });

    await test.step('Delete test suite by owner', async () => {
      await ownerPage.click('[data-testid="manage-button"]');
      await ownerPage.click('[data-testid="delete-button"]');

      const deleteResponse = ownerPage.waitForResponse(
        '/api/v1/dataQuality/testSuites/*?hardDelete=true&recursive=true'
      );
      await ownerPage.click('[data-testid="confirm-button"]');
      await deleteResponse;
      await toastNotification(
        ownerPage,
        `"${NEW_TEST_SUITE.name}" deleted successfully!`
      );
    });
  }
);
