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

import { Page } from '@playwright/test';
import { ACTION_TIMEOUT } from '../../constant/common';
import { PLAYWRIGHT_BASIC_TEST_TAG_OBJ } from '../../constant/config';
import { migratedTo } from '../../constant/migration';
import { expect, test } from '../../support/fixtures/base';
import { redirectToHomePage, uuid } from '../../utils/common';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import {
  advanceToServiceConnectionStep,
  selectServiceConnector,
} from '../../utils/serviceIngestion';

const BROWSER_TEST =
  'src/test/browser/service-connection/TestConnectionModal.browser.test.tsx';

const MOCK_WORKFLOW_ID = 'mock-test-workflow-id';

const MOCK_STEPS = [
  {
    name: 'CheckAccess',
    mandatory: true,
    description: 'Check database connectivity',
  },
  {
    name: 'GetDatabases',
    mandatory: true,
    description: 'Get list of databases',
  },
];

async function setupWorkflowApiMocks(page: Page, workflowGetResponse: object) {
  // Mock the test connection step definitions
  await page.route(
    '**/api/v1/services/testConnectionDefinitions/name/**',
    async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ steps: MOCK_STEPS }),
      });
    }
  );

  // Mock create + delete workflow
  await page.route('**/api/v1/automations/workflows', async (route) => {
    if (route.request().method() === 'POST') {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          id: MOCK_WORKFLOW_ID,
          name: 'TestConnection.Mysql.localhost',
          workflowType: 'TestConnection',
          status: 'Pending',
          request: {
            connection: { config: {} },
            serviceType: 'Database',
            connectionType: 'Mysql',
          },
        }),
      });
    } else {
      await route.continue();
    }
  });

  // Mock trigger workflow
  await page.route(
    `**/api/v1/automations/workflows/trigger/${MOCK_WORKFLOW_ID}`,
    async (route) => {
      await route.fulfill({ status: 200, body: '' });
    }
  );

  // Mock get workflow (polling)
  await page.route(
    `**/api/v1/automations/workflows/${MOCK_WORKFLOW_ID}**`,
    async (route) => {
      if (route.request().method() === 'GET') {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify(workflowGetResponse),
        });
      } else {
        // DELETE - workflow cleanup
        await route.fulfill({ status: 200, body: '' });
      }
    }
  );
}

async function navigateToMysqlConnectionForm(page: Page) {
  await page.goto('/databaseServices/add-service', {
    waitUntil: 'domcontentloaded',
  });
  await waitForAllLoadersToDisappear(page);
  await selectServiceConnector(page, 'Mysql');
  await fillServiceNameAndWaitForValidation(page, `pw-tc-modal-test-${uuid()}`);
  await advanceToServiceConnectionStep(page);
  await page.fill('[id="root\\/username"]', 'test-user');
  await page.fill('[id="root\\/hostPort"]', 'localhost:3306');
}

async function fillServiceNameAndWaitForValidation(
  page: Page,
  serviceName: string
) {
  const validationResponse = page.waitForResponse(
    (response) =>
      response.request().method() === 'GET' &&
      response
        .url()
        .includes(`/api/v1/services/databaseServices/name/${serviceName}`)
  );

  await page.fill('#service-name', serviceName);
  await validationResponse;
}

async function navigateToMysqlFormWithoutFilling(page: Page) {
  await page.goto('/databaseServices/add-service', {
    waitUntil: 'domcontentloaded',
  });
  await waitForAllLoadersToDisappear(page);
  await selectServiceConnector(page, 'Mysql');
  await advanceToServiceConnectionStep(page);
}

test.describe(
  'TestConnectionModal UI states',
  PLAYWRIGHT_BASIC_TEST_TAG_OBJ,
  async () => {
    test.use({ storageState: 'playwright/.auth/admin.json' });

    test.beforeEach(async ({ page }) => {
      await page.route(
        '**/api/v1/services/ingestionPipelines/status',
        async (route) => {
          await route.fulfill({
            status: 200,
            contentType: 'application/json',
            body: JSON.stringify({ code: 200, platform: 'airflow' }),
          });
        }
      );
      await redirectToHomePage(page);
    });

    test(
      'validation shows all required field errors on first click when all fields are empty',
      migratedTo.browser(BROWSER_TEST),
      async ({ page }) => {
        await navigateToMysqlFormWithoutFilling(page);

        await page.getByTestId('test-connection-btn').click();

        await expect(page.getByText('Service Name is required.')).toBeVisible();
        await expect(page.getByText('Username is required.')).toBeVisible();
        await expect(page.getByText('Host Port is required.')).toBeVisible();
      }
    );

    test(
      'validation shows RJSF field errors on first click when only service name is filled',
      migratedTo.browser(BROWSER_TEST),
      async ({ page }) => {
        await navigateToMysqlFormWithoutFilling(page);
        await fillServiceNameAndWaitForValidation(
          page,
          `pw-validation-test-${uuid()}`
        );

        await page.getByTestId('test-connection-btn').click();

        await expect(page.getByText('Username is required.')).toBeVisible();
        await expect(page.getByText('Host Port is required.')).toBeVisible();
      }
    );

    test(
      'modal opens with gate card and capability checks sections',
      migratedTo.browser(BROWSER_TEST),
      async ({ page }) => {
        const successResponse = {
          id: MOCK_WORKFLOW_ID,
          status: 'Successful',
          response: {
            status: 'Successful',
            steps: [
              { name: 'CheckAccess', passed: true, mandatory: true },
              { name: 'GetDatabases', passed: true, mandatory: true },
            ],
          },
        };

        await navigateToMysqlConnectionForm(page);
        await setupWorkflowApiMocks(page, successResponse);

        await page.getByTestId('test-connection-btn').click();

        await expect(page.getByTestId('connection-gate-phase')).toBeVisible();
        await expect(page.getByTestId('capability-checks-phase')).toBeVisible();
      }
    );

    test(
      'success state shows Done button and hides Edit Connection and Retry Test',
      migratedTo.browser(BROWSER_TEST),
      async ({ page }) => {
        const successResponse = {
          id: MOCK_WORKFLOW_ID,
          status: 'Successful',
          response: {
            status: 'Successful',
            steps: [
              { name: 'CheckAccess', passed: true, mandatory: true },
              { name: 'GetDatabases', passed: true, mandatory: true },
            ],
          },
        };

        await navigateToMysqlConnectionForm(page);
        await setupWorkflowApiMocks(page, successResponse);

        await page.getByTestId('test-connection-btn').click();

        await expect(page.getByRole('button', { name: /done/i })).toBeVisible({
          timeout: ACTION_TIMEOUT,
        });
        await expect(
          page.getByTestId('edit-connection-button')
        ).not.toBeVisible();
        await expect(page.getByTestId('retry-test-button')).not.toBeVisible();
      }
    );

    test(
      'changing a form field after a successful test resets the connection badge',
      migratedTo.browser(BROWSER_TEST),
      async ({ page }) => {
        const successResponse = {
          id: MOCK_WORKFLOW_ID,
          status: 'Successful',
          response: {
            status: 'Successful',
            steps: [
              { name: 'CheckAccess', passed: true, mandatory: true },
              { name: 'GetDatabases', passed: true, mandatory: true },
            ],
          },
        };

        await navigateToMysqlConnectionForm(page);
        await setupWorkflowApiMocks(page, successResponse);

        await page.getByTestId('test-connection-btn').click();

        await expect(page.getByRole('button', { name: /done/i })).toBeVisible({
          timeout: ACTION_TIMEOUT,
        });
        await page.getByRole('button', { name: /done/i }).click();

        await expect(
          page.getByTestId('test-connection-card-Successful')
        ).toBeVisible();
        await expect(page.getByTestId('test-connection-btn')).toHaveText(
          'Re-test Connection'
        );

        await page.fill('[id="root\\/hostPort"]', 'localhost:3307');

        await expect(
          page.getByTestId('test-connection-card-Successful')
        ).not.toBeVisible();
        await expect(
          page.getByTestId('test-connection-card-ready-to-test')
        ).toBeVisible();
        await expect(page.getByTestId('test-connection-btn')).toHaveText(
          'Test Connection'
        );
      }
    );

    test(
      'failure state shows Edit Connection button and Retry Test button',
      migratedTo.browser(BROWSER_TEST),
      async ({ page }) => {
        const failureResponse = {
          id: MOCK_WORKFLOW_ID,
          status: 'Failed',
          response: {
            status: 'Failed',
            steps: [
              {
                name: 'CheckAccess',
                passed: false,
                mandatory: true,
                errorLog: 'Connection refused: localhost:3306',
              },
            ],
          },
        };

        await navigateToMysqlConnectionForm(page);
        await setupWorkflowApiMocks(page, failureResponse);

        await page.getByTestId('test-connection-btn').click();

        await expect(page.getByTestId('edit-connection-button')).toBeVisible({
          timeout: ACTION_TIMEOUT,
        });
        await expect(page.getByTestId('retry-test-button')).toBeVisible();
      }
    );

    test(
      'failure state shows remediation card with error content',
      migratedTo.browser(BROWSER_TEST),
      async ({ page }) => {
        const failureResponse = {
          id: MOCK_WORKFLOW_ID,
          status: 'Failed',
          response: {
            status: 'Failed',
            steps: [
              {
                name: 'CheckAccess',
                passed: false,
                mandatory: true,
                errorLog: 'Connection refused: localhost:3306',
              },
            ],
          },
        };

        await navigateToMysqlConnectionForm(page);
        await setupWorkflowApiMocks(page, failureResponse);

        await page.getByTestId('test-connection-btn').click();

        await expect(
          page.getByTestId('connection-remediation-card')
        ).toBeVisible({ timeout: ACTION_TIMEOUT });
      }
    );

    test(
      'a long stack trace scrolls inside the remediation card instead of filling the modal',
      migratedTo.browser(BROWSER_TEST),
      async ({ page }) => {
        // A driver that dumps a full stack trace (teradatasql, JDBC, ...) used to
        // push the card past the height of the modal, burying the capability
        // checks and the footer actions below it.
        const longTrace = Array.from(
          { length: 40 },
          (_, index) => `  at some/driver/frame.method StackFrame.go:${index}`
        ).join('\n');

        const failureResponse = {
          id: MOCK_WORKFLOW_ID,
          status: 'Failed',
          response: {
            status: 'Failed',
            steps: [
              {
                name: 'CheckAccess',
                passed: false,
                mandatory: true,
                errorLog: `OperationalError: connection failed\n${longTrace}`,
              },
            ],
          },
        };

        await navigateToMysqlConnectionForm(page);
        await setupWorkflowApiMocks(page, failureResponse);

        await page.getByTestId('test-connection-btn').click();

        const card = page.getByTestId('connection-remediation-card');

        await expect(card).toBeVisible({ timeout: 30000 });

        const trace = card.locator('pre');
        const box = await trace.boundingBox();

        expect(box).not.toBeNull();
        // Capped, and scrollable rather than truncated.
        expect(box!.height).toBeLessThanOrEqual(240);
        expect(
          await trace.evaluate((el) => el.scrollHeight > el.clientHeight)
        ).toBe(true);
      }
    );

    test(
      'a long stack trace scrolls inside an expanded capability check',
      migratedTo.browser(BROWSER_TEST),
      async ({ page }) => {
        // A failed capability step carries its trace in the step's own log,
        // not the remediation card, so the cap has to hold there too.
        const longTrace = Array.from(
          { length: 40 },
          (_, index) => `  at some/driver/frame.method StackFrame.go:${index}`
        ).join('\n');

        const failureResponse = {
          id: MOCK_WORKFLOW_ID,
          status: 'Failed',
          response: {
            status: 'Failed',
            steps: [
              { name: 'CheckAccess', passed: true, mandatory: true },
              {
                name: 'GetDatabases',
                passed: false,
                mandatory: true,
                errorLog: `OperationalError: permission denied\n${longTrace}`,
              },
            ],
          },
        };

        await navigateToMysqlConnectionForm(page);
        await setupWorkflowApiMocks(page, failureResponse);

        await page.getByTestId('test-connection-btn').click();

        // The row renders while the test is still running, when it cannot be
        // expanded yet, so wait for the result before clicking it.
        await expect(
          page.getByTestId('connection-remediation-card')
        ).toBeVisible({ timeout: 30000 });

        await page.getByTestId('test-connection-step-GetDatabases').click();

        const trace = page
          .getByTestId('capability-checks-phase')
          .locator('pre');

        await expect(trace).toBeVisible();

        const box = await trace.boundingBox();

        expect(box).not.toBeNull();
        expect(box!.height).toBeLessThanOrEqual(240);
        expect(
          await trace.evaluate((el) => el.scrollHeight > el.clientHeight)
        ).toBe(true);
      }
    );

    test(
      'Edit Connection click dismisses the modal',
      migratedTo.browser(BROWSER_TEST),
      async ({ page }) => {
        const failureResponse = {
          id: MOCK_WORKFLOW_ID,
          status: 'Failed',
          response: {
            status: 'Failed',
            steps: [
              {
                name: 'CheckAccess',
                passed: false,
                mandatory: true,
                errorLog: 'Auth failed',
              },
            ],
          },
        };

        await navigateToMysqlConnectionForm(page);
        await setupWorkflowApiMocks(page, failureResponse);

        await page.getByTestId('test-connection-btn').click();

        await expect(page.getByTestId('edit-connection-button')).toBeVisible({
          timeout: ACTION_TIMEOUT,
        });

        await page.getByTestId('edit-connection-button').click();

        await expect(
          page.getByTestId('connection-gate-phase')
        ).not.toBeVisible();
      }
    );

    test(
      'raw log toggle shows and hides connection log',
      migratedTo.browser(BROWSER_TEST),
      async ({ page }) => {
        const failureResponse = {
          id: MOCK_WORKFLOW_ID,
          status: 'Failed',
          response: {
            status: 'Failed',
            steps: [
              {
                name: 'CheckAccess',
                passed: false,
                mandatory: true,
                message: 'Connection failed',
                errorLog: 'Connection refused: localhost:3306',
              },
            ],
          },
        };

        await navigateToMysqlConnectionForm(page);
        await setupWorkflowApiMocks(page, failureResponse);

        await page.getByTestId('test-connection-btn').click();

        await expect(page.getByText(/show.*raw.*connection.*log/i)).toBeVisible(
          {
            timeout: ACTION_TIMEOUT,
          }
        );

        await page.getByText(/show.*raw.*connection.*log/i).click();

        await expect(page.getByTestId('raw-connection-log')).toBeVisible();

        await page.getByText(/hide.*raw.*connection.*log/i).click();

        await expect(page.getByTestId('raw-connection-log')).not.toBeVisible();
      }
    );
  }
);
