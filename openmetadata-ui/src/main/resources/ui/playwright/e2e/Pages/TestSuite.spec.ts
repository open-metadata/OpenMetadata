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
import { expect, Route } from '@playwright/test';
import { PLAYWRIGHT_INGESTION_TAG_OBJ } from '../../constant/config';
import { migratedTo } from '../../constant/migration';
import { BundleTestSuiteClass } from '../../support/entity/BundleTestSuiteClass';
import { EntityTypeEndpoint } from '../../support/entity/Entity.interface';
import { TableClass } from '../../support/entity/TableClass';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import {
  fillDescriptionBox,
  getApiContext,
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
const user2 = new UserClass();
const bundleTestSuite = new BundleTestSuiteClass();
const TEST_SUITES_LIST_BROWSER_TEST =
  'src/test/browser/data-quality/test-suites/TestSuitesList.browser.test.tsx';

const LIST_PAGE_SIZE = 15;

const createDeferred = () => {
  let resolveDeferred: () => void = () => undefined;
  const promise = new Promise<void>((resolve) => {
    resolveDeferred = resolve;
  });

  return { promise, resolve: resolveDeferred };
};

test.beforeAll(async ({ browser }) => {
  const { apiContext, afterAction } = await performAdminLogin(browser);
  await table.create(apiContext);
  await user2.create(apiContext);
  await table.createTestCase(apiContext);
  await table.createTestCase(apiContext);
  await bundleTestSuite.createBundleTestSuite(apiContext);
  await afterAction();
});

test.afterAll(async ({ browser }) => {
  const bundleSuiteName = bundleTestSuite.bundleTestSuiteResponseData?.name;

  if (bundleSuiteName) {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    await apiContext.delete(
      `/api/v1/dataQuality/testSuites/name/${encodeURIComponent(
        bundleSuiteName
      )}?hardDelete=true&recursive=true`
    );
    await afterAction();
  }
});

test.beforeEach(async ({ page }) => {
  await redirectToHomePage(page);
});

test(
  'Test suite tab switching keeps active bundle suite data after stale table suite response',
  migratedTo.browser(TEST_SUITES_LIST_BROWSER_TEST),
  async ({ page }) => {
    const bundleSuiteName =
      bundleTestSuite.bundleTestSuiteResponseData?.name ?? '';
    const tableFqn = table.entityResponseData?.fullyQualifiedName ?? '';
    const tableSuiteRequestReceived = createDeferred();
    const tableSuiteResponseRelease = createDeferred();
    const tableSuiteResponseFulfilled = createDeferred();

    expect(bundleSuiteName).not.toBe('');
    expect(tableFqn).not.toBe('');

    await page.route(
      '**/api/v1/dataQuality/testSuites/search/list**',
      async (route: Route) => {
        const requestUrl = new URL(route.request().url());
        const testSuiteType = requestUrl.searchParams.get('testSuiteType');

        if (testSuiteType === 'basic') {
          tableSuiteRequestReceived.resolve();
          const tableSuiteResponse = await route.fetch();
          await tableSuiteResponseRelease.promise;

          await route.fulfill({
            response: tableSuiteResponse,
          });
          tableSuiteResponseFulfilled.resolve();

          return;
        }

        await route.continue();
      }
    );

    await page.goto('/data-quality/test-suites/table-suites', {
      waitUntil: 'domcontentloaded',
    });
    await tableSuiteRequestReceived.promise;

    await expect(page.getByTestId('test-suite-table')).toBeVisible();
    await expect(
      page.getByTestId('test-suite-table').getByText(tableFqn)
    ).not.toBeVisible();

    const bundleSuiteListResponse = page.waitForResponse((response) => {
      const responseUrl = new URL(response.url());

      return (
        responseUrl.pathname.includes(
          '/api/v1/dataQuality/testSuites/search/list'
        ) && responseUrl.searchParams.get('testSuiteType') === 'logical'
      );
    });

    await page.getByTestId('bundle-suite-radio-btn').click();
    await bundleSuiteListResponse;

    const bundleSuiteSearchResponse = page.waitForResponse((response) => {
      const responseUrl = new URL(response.url());

      return (
        responseUrl.pathname.includes(
          '/api/v1/dataQuality/testSuites/search/list'
        ) &&
        responseUrl.searchParams.get('testSuiteType') === 'logical' &&
        responseUrl.searchParams.get('q') === bundleSuiteName
      );
    });

    await page.getByPlaceholder('Search Bundle Suites').fill(bundleSuiteName);
    await bundleSuiteSearchResponse;
    await expect(page.getByTestId(bundleSuiteName)).toBeVisible();

    tableSuiteResponseRelease.resolve();
    await tableSuiteResponseFulfilled.promise;

    await expect(page.getByTestId(bundleSuiteName)).toBeVisible();
    await expect(
      page.getByTestId('test-suite-table').getByText(tableFqn)
    ).not.toBeVisible();
  }
);

test(
  'Searching the bundle suites list from a later page resets to the first page',
  migratedTo.browser(TEST_SUITES_LIST_BROWSER_TEST),
  async ({ page }) => {
    const { apiContext, afterAction } = await getApiContext(page);
    // The list is sorted by last result, not relevance, so the target must be
    // the only suite the search matches for its row to be on the first page.
    const targetSuite = `pwpagingtarget${uuid()}`;
    // Seeding a full page beside the target guarantees a page 2 at the
    // 15-row list size, whatever else the server holds.
    const seededSuites = [
      targetSuite,
      ...Array.from(
        { length: LIST_PAGE_SIZE },
        () => `pwpagingfiller${uuid()}`
      ),
    ];
    const bundleSuiteListUrl = (query = '') =>
      `/api/v1/dataQuality/testSuites/search/list?testSuiteType=logical&includeEmptyTestSuites=true${query}`;
    const isBundleSuiteList = (url: URL) =>
      url.pathname.endsWith('/api/v1/dataQuality/testSuites/search/list') &&
      url.searchParams.get('testSuiteType') === 'logical';

    try {
      const createResponses = await Promise.all(
        seededSuites.map((name) =>
          apiContext.post('/api/v1/dataQuality/testSuites', { data: { name } })
        )
      );

      expect(createResponses.map((response) => response.status())).toEqual(
        seededSuites.map(() => 201)
      );

      // Wait until the list spans two pages and the target is indexed.
      await expect
        .poll(
          async () => {
            const [targetResponse, listResponse] = await Promise.all([
              apiContext.get(
                bundleSuiteListUrl(`&q=${encodeURIComponent(targetSuite)}`)
              ),
              apiContext.get(bundleSuiteListUrl()),
            ]);
            const targetTotal = (await targetResponse.json())?.paging?.total;
            const listTotal = (await listResponse.json())?.paging?.total;

            return targetTotal > 0 && listTotal > LIST_PAGE_SIZE;
          },
          { timeout: 30_000, intervals: [1_000, 2_000, 5_000] }
        )
        .toBe(true);

      await test.step('Go to page 2 of the bundle suites list', async () => {
        const listResponse = page.waitForResponse((response) =>
          isBundleSuiteList(new URL(response.url()))
        );
        await page.goto(
          `/data-quality/test-suites/bundle-suites?pageSize=${LIST_PAGE_SIZE}`,
          { waitUntil: 'domcontentloaded' }
        );
        await listResponse;
        await waitForAllLoadersToDisappear(page);

        const nextPageResponse = page.waitForResponse((response) =>
          isBundleSuiteList(new URL(response.url()))
        );
        await page.getByTestId('next').click();
        await nextPageResponse;
        await waitForAllLoadersToDisappear(page);

        await expect(page.getByTestId('page-indicator')).toContainText('2 of');
      });

      await test.step('Search for a single suite', async () => {
        const searchResponse = page.waitForResponse((response) => {
          const url = new URL(response.url());

          return (
            isBundleSuiteList(url) && url.searchParams.get('q') === targetSuite
          );
        });
        await page.getByTestId('searchbar').fill(targetSuite);
        expect((await searchResponse).status()).toBe(200);
        await waitForAllLoadersToDisappear(page);

        // Keeping the page-2 offset for this single-result search rendered the
        // "No matching suites" empty state instead (issue #33399).
        await expect(page.getByTestId(targetSuite)).toBeVisible();
      });

      await test.step('Clearing the search returns to the first page', async () => {
        // No network wait: the unfiltered first page can be served from the
        // list's 30s response cache, so the request may never be sent.
        await page.getByTestId('searchbar').clear();

        await expect(page.getByTestId('page-indicator')).toContainText('1 of');
      });
    } finally {
      await Promise.all(
        seededSuites.map((name) =>
          apiContext.delete(
            `/api/v1/dataQuality/testSuites/name/${encodeURIComponent(
              name
            )}?hardDelete=true&recursive=true`
          )
        )
      );
      await afterAction();
    }
  }
);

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

    // The create form's filters and select all, the domain picker and adding
    // and removing another owner are in
    // src/test/browser/data-quality/test-suites/. The journey needs only the
    // signed-in owner, who adds and removes test cases below.
    await test.step('Assign the signed-in user as owner', async () => {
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
