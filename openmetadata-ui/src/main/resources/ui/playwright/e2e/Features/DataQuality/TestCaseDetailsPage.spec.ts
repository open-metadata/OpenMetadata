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
import { expect } from '@playwright/test';
import { TableClass } from '../../../support/entity/TableClass';
import { performAdminLogin } from '../../../utils/admin';
import { getCurrentMillis } from '../../../utils/dateTime';
import {
  openTestCaseDetailsPage,
  verifyTestCaseLastRunBanner,
} from '../../../utils/testCases';
import { test } from '../../fixtures/pages';
import { enableAiAppMode } from '../../Utils/appMode';

test.describe(
  'Test Case Details Page - Incident strip',
  { tag: ['@Observability'] },
  () => {
    let failedTable: TableClass;
    let failedTestCase: { name: string; fullyQualifiedName: string };

    test.beforeAll(
      'Create a test case whose failed run opens an incident',
      async ({ browser }) => {
        const { apiContext, afterAction } = await performAdminLogin(browser);

        failedTable = new TableClass();
        await failedTable.create(apiContext);
        const testCase = await failedTable.createTestCase(apiContext);
        failedTestCase = {
          name: testCase.name as string,
          fullyQualifiedName: testCase.fullyQualifiedName as string,
        };

        const failedTimestamp = getCurrentMillis();
        await failedTable.addTestCaseResult(
          apiContext,
          failedTestCase.fullyQualifiedName,
          {
            result: 'Found rowCount=2 vs. the expected range 12 to 34',
            testCaseStatus: 'Failed',
            timestamp: failedTimestamp,
          }
        );

        // The incident is opened asynchronously by the server once the failed
        // result lands, so the strip has nothing to render until it exists.
        await expect
          .poll(
            async () => {
              // Filtered by FQN server-side: an unfiltered window holds every
              // incident other workers opened at the same time, and the
              // endpoint's default page of 10 can drop this one.
              const response = await apiContext.get(
                `/api/v1/dataQuality/testCases/testCaseIncidentStatus?latest=true&testCaseFQN=${encodeURIComponent(
                  failedTestCase.fullyQualifiedName
                )}&startTs=${failedTimestamp - 60_000}&endTs=${
                  failedTimestamp + 60_000
                }`
              );
              const { data } = await response.json();

              return Boolean(data?.length);
            },
            { timeout: 60_000, intervals: [1_000, 2_000, 5_000] }
          )
          .toBe(true);

        await afterAction();
      }
    );

    test.afterAll('Cleanup', async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      await failedTable.delete(apiContext);
      await afterAction();
    });

    test('acknowledges the incident from the failed run banner', async ({
      page,
    }) => {
      await enableAiAppMode(page);
      await openTestCaseDetailsPage(page, failedTestCase.fullyQualifiedName);

      const banner = await verifyTestCaseLastRunBanner(page, 'failed');
      const strip = page.getByTestId('test-case-last-run-incident');
      const acknowledge = strip.getByTestId('acknowledge-incident-button');
      const headerStatus = page.getByTestId(`${failedTestCase.name}-status`);

      await test.step('The strip carries the reason and a new incident', async () => {
        await expect(banner).toContainText(
          'Found rowCount=2 vs. the expected range 12 to 34'
        );
        await expect(strip).toBeVisible();
        await expect(strip.getByTestId('test-case-incident-status')).toHaveText(
          'New'
        );
        await expect(acknowledge).toBeVisible();
      });

      await test.step('Acknowledge updates the strip and the header chip', async () => {
        const transition = page.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/tasks/') &&
            response.url().endsWith('/resolve') &&
            response.request().method() === 'POST'
        );
        await acknowledge.click();
        await transition;

        await expect(strip.getByTestId('test-case-incident-status')).toHaveText(
          'Acknowledged'
        );
        await expect(acknowledge).toBeHidden();
        await expect(headerStatus).toContainText('Ack');
      });
    });
  }
);
