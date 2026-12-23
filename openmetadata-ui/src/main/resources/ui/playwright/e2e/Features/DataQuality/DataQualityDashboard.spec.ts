/*
 *  Copyright 2025 Collate.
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

import test, { expect } from '@playwright/test';
import { TestCaseResolutionStatusTypes } from '../../../../src/generated/tests/testCaseResolutionStatus';
import { DOMAIN_TAGS } from '../../../constant/config';
import { TableClass } from '../../../support/entity/TableClass';
import { createNewPage, getApiContext } from '../../../utils/common';
import { waitForIncidentToBeIndexed } from '../../../utils/dataQuality';
import { getCurrentMillis } from '../../../utils/dateTime';
import { waitForAllLoadersToDisappear } from '../../../utils/entity';
import { visitDataQualityTab } from '../../../utils/testCases';

test.use({
  storageState: 'playwright/.auth/admin.json',
});

let table: TableClass;
let testCaseName: string;
let testCaseFqn: string;

test.describe(
  'Data Quality Dashboard',
  {
    tag: [`${DOMAIN_TAGS.OBSERVABILITY}:Data_Quality`],
  },
  () => {
    test.beforeAll('setup pre-test', async ({ browser }) => {
      table = new TableClass();

      const { apiContext, afterAction } = await createNewPage(browser);

      await table.create(apiContext);

      // Failed result with a resolved incident.
      const testCase = await table.createTestCase(apiContext);
      testCaseName = testCase.name;
      testCaseFqn = testCase.fullyQualifiedName;

      const failedAt = getCurrentMillis();
      await table.addTestCaseResult(apiContext, testCaseFqn, {
        testCaseStatus: 'Failed',
        result: 'Check failed.',
        timestamp: failedAt,
      });

      await waitForIncidentToBeIndexed(apiContext, testCaseFqn, failedAt);

      const resolveTs = getCurrentMillis();
      await apiContext.post(
        '/api/v1/dataQuality/testCases/testCaseIncidentStatus',
        {
          data: {
            testCaseReference: testCaseFqn,
            testCaseResolutionStatusType: 'Resolved',
          },
        }
      );

      await waitForIncidentToBeIndexed(
        apiContext,
        testCaseFqn,
        resolveTs,
        'Resolved'
      );

      await afterAction();
    });

    test.afterAll('cleanup', async ({ browser }) => {
      const { apiContext, afterAction } = await createNewPage(browser);

      await table.delete(apiContext);

      await afterAction();
    });

    // Resolved incidents stay visible, but starting another incident preserves
    // the completed incident and its history under the original stateId.
    test('Start a distinct incident from a resolved incident on the Test Case page', async ({
      page,
    }) => {
      let resolvedStateId = '';

      await test.step('Open the resolved test case from the DQ tab', async () => {
        await visitDataQualityTab(page, table);
        await page.getByTestId(testCaseName).getByText(testCaseName).click();
        await waitForAllLoadersToDisappear(page);
      });

      await test.step('Test Case page shows the resolved incident with its edit affordance', async () => {
        const { apiContext } = await getApiContext(page);
        const fetchLatestIncident = () =>
          apiContext
            .get(
              `/api/v1/dataQuality/testCases/testCaseIncidentStatus?latest=true` +
                `&startTs=0&endTs=${getCurrentMillis()}` +
                `&testCaseFQN=${testCaseFqn}`
            )
            .then((res) => res.json());

        let latest = await fetchLatestIncident();
        // A failed earlier attempt may have left a new incident open;
        // restore the resolved precondition so retries stay deterministic.
        if (
          latest.data?.[0]?.testCaseResolutionStatusType !==
          TestCaseResolutionStatusTypes.Resolved
        ) {
          await apiContext.post(
            '/api/v1/dataQuality/testCases/testCaseIncidentStatus',
            {
              data: {
                testCaseReference: testCaseFqn,
                testCaseResolutionStatusType:
                  TestCaseResolutionStatusTypes.Resolved,
              },
            }
          );
          await page.reload();
          await waitForAllLoadersToDisappear(page);
          latest = await fetchLatestIncident();
        }
        resolvedStateId = latest.data?.[0]?.stateId ?? '';

        expect(resolvedStateId).not.toBe('');

        await expect(
          page.locator(`[data-testid="${testCaseName}-status"]`)
        ).toContainText('Resolved');
        await expect(
          page.locator('[data-testid="edit-resolution-icon"]')
        ).toBeVisible();
      });

      await test.step('Start a new incident and preserve the resolved incident', async () => {
        await page.click('[data-testid="edit-resolution-icon"]');
        await page
          .getByTestId('test-case-resolution-status-type')
          .getByRole('button')
          .click();
        await expect(
          page.getByRole('option', { name: 'Ack', exact: true })
        ).toHaveCount(0);
        await page.getByRole('option', { name: 'New', exact: true }).click();

        const createResponse = page.waitForResponse(
          (response) =>
            new URL(response.url()).pathname === '/api/v1/tasks' &&
            response.request().method() === 'POST'
        );
        await page.click('#update-status-button');
        const response = await createResponse;

        expect(response.status()).toBe(201);

        const newIncident = await response.json();

        expect(newIncident.id).toBeTruthy();
        expect(newIncident.id).not.toBe(resolvedStateId);

        await expect(
          page.locator(`[data-testid="${testCaseName}-status"]`)
        ).toContainText('New');

        const { apiContext } = await getApiContext(page);
        const resolvedResponse = await apiContext.get(
          `/api/v1/tasks/${resolvedStateId}`
        );

        expect(resolvedResponse.status()).toBe(200);
        expect(await resolvedResponse.json()).toMatchObject({
          id: resolvedStateId,
          status: 'Completed',
          workflowStageId: 'resolved',
        });
      });
    });
  }
);
