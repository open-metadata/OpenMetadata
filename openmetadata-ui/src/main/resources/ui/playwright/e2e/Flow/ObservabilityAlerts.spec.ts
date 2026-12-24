/*
 *  Copyright 2022 Collate.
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

import { expect, type Page } from '@playwright/test';
import { WEBHOOK_DELIVERY_COLUMN_NAME } from '../../constant/alert';
import {
  AlertDetails,
  ObservabilityCreationDetails,
} from '../../constant/alert.interface';
import { EXTENDED_TEST_TIMEOUT } from '../../constant/common';
import { Domain } from '../../support/domain/Domain';
import { PipelineClass } from '../../support/entity/PipelineClass';
import { TableClass } from '../../support/entity/TableClass';
import { test as base } from '../../support/fixtures/isolatedUser';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import {
  commonCleanup,
  commonPrerequisites,
  createAlert,
  deleteAlert,
  generateAlertName,
  inputBasicAlertInformation,
  saveAlertAndVerifyResponse,
  verifyAlertDetails,
  visitAlertDetailsPage,
  visitEditAlertPage,
} from '../../utils/alert';
import { deleteFixtureEntity, settleAll } from '../../utils/apiResponse';
import {
  getApiContext,
  getWorkerAdminAPIContext,
  uuid,
} from '../../utils/common';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import {
  addExternalDestination,
  checkAlertDetailsForWithPermissionUser,
  checkAlertFlowForWithoutPermissionUser,
  createCommonObservabilityAlert,
  editObservabilityAlert,
  getObservabilityCreationDetails,
  visitObservabilityAlertPage,
} from '../../utils/observabilityAlert';
import { waitForSearchIndexed } from '../../utils/polling';
import { waitForResponseWithStatus } from '../../utils/waitHelpers';
import {
  clearCapturedWebhookRequests,
  findWebhookDelivery,
  getAddedColumnNames,
  startWebhookReceiver,
  stopWebhookReceiver,
} from '../../utils/webhook';

const user1 = new UserClass();
const user2 = new UserClass();
let table1: TableClass;
let testCaseTable: TableClass;
let pipeline: PipelineClass;
let domain: Domain;

const SOURCE_NAME_1 = 'container';
const SOURCE_DISPLAY_NAME_1 = 'Container';
const SOURCE_NAME_2 = 'pipeline';
const SOURCE_DISPLAY_NAME_2 = 'Pipeline';
const SOURCE_NAME_3 = 'table';
const SOURCE_DISPLAY_NAME_3 = 'Table';

const test = base.extend<{
  userWithPermissionsPage: Page;
  userWithoutPermissionsPage: Page;
}>({
  page: async ({ browser, isolatedUser }, use) => {
    // Cover the migrated classic alert layouts without changing shared admin
    // preferences or relying on a previously cached AI page.
    const apiContext = await getWorkerAdminAPIContext();
    const preference = await apiContext.put(
      `/api/v1/users/${isolatedUser.responseData.id}/preferences/appMode`,
      { data: { type: 'appMode', config: { value: 'classic' } } }
    );
    expect(preference.ok()).toBeTruthy();
    const page = await browser.newPage();
    try {
      await isolatedUser.signIn(page);
      await use(page);
    } finally {
      await page.close();
    }
  },
  userWithPermissionsPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await user1.signIn(page);
    await use(page);
    await page.close();
  },
  userWithoutPermissionsPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await user2.signIn(page);
    await use(page);
    await page.close();
  },
});

test.use({ isolatedUserOptions: { isAdmin: true } });

const data = {
  alertDetails: {
    id: '',
    name: '',
    displayName: '',
    description: '',
    filteringRules: { resources: [] },
    input: { filters: [], actions: [] },
    destinations: [],
  },
};

const observabilityDetailsBySource = new Map<
  string,
  ObservabilityCreationDetails
>();

test.beforeAll(async ({ browser }) => {
  test.setTimeout(EXTENDED_TEST_TIMEOUT);
  table1 = new TableClass();
  testCaseTable = new TableClass();
  pipeline = new PipelineClass();
  domain = new Domain();
  const { afterAction, apiContext } = await performAdminLogin(browser, {
    navigate: true,
  });
  await commonPrerequisites({
    apiContext,
    table: table1,
    user1,
    user2,
    domain,
  });

  await testCaseTable.create(apiContext);
  await testCaseTable.createTestSuiteAndPipelines(apiContext, {
    name: `0-pw-test-suite-${uuid()}`,
  });
  await testCaseTable.createTestCase(apiContext, {
    name: `0-pw-test-case-${uuid()}`,
  });
  await pipeline.create(apiContext);
  // Named per run, not per module: under fullyParallel this hook can run
  // again in the same worker, and the shared pipelineService keeps the name.
  await pipeline.createIngestionPipeline(
    apiContext,
    `0-playwright-ingestion-pipeline-${uuid()}`
  );

  // The alert filter pickers only offer what the search API returns,
  // so wait for the entities to be indexed before the UI flow runs.
  await waitForSearchIndexed(
    apiContext,
    table1.entityResponseData.fullyQualifiedName ?? '',
    'table'
  );
  await waitForSearchIndexed(
    apiContext,
    testCaseTable.entityResponseData.fullyQualifiedName ?? '',
    'table'
  );
  await waitForSearchIndexed(
    apiContext,
    testCaseTable.testSuiteResponseData.fullyQualifiedName ?? '',
    'testSuite'
  );
  await waitForSearchIndexed(
    apiContext,
    testCaseTable.testCasesResponseData[0]?.fullyQualifiedName ?? '',
    'testCase'
  );
  await waitForSearchIndexed(
    apiContext,
    pipeline.ingestionPipelineResponseData.fullyQualifiedName ?? '',
    'ingestionPipeline'
  );

  // The alert filter dropdowns run in mode="multiple", whose option `title`
  // equals the entity FQN, so the expected `inputValue` must be the FQN.
  observabilityDetailsBySource.clear();
  const details = getObservabilityCreationDetails({
    tableName1: testCaseTable.entityResponseData.fullyQualifiedName ?? '',
    tableName2: table1.entityResponseData.fullyQualifiedName ?? '',
    testSuiteFQN: testCaseTable.testSuiteResponseData.fullyQualifiedName ?? '',
    testSuiteName: testCaseTable.testSuiteResponseData.name ?? '',
    testCaseName:
      testCaseTable.testCasesResponseData[0]?.fullyQualifiedName ?? '',
    ingestionPipelineName:
      pipeline.ingestionPipelineResponseData.fullyQualifiedName ?? '',
    domainName: domain.data.name,
    domainDisplayName: domain.data.displayName,
    userName: `${user1.data.firstName}${user1.data.lastName}`,
  });
  for (const detail of details) {
    observabilityDetailsBySource.set(detail.source, detail);
  }

  await afterAction();
});

test.afterAll(async ({ browser }) => {
  const { afterAction, apiContext } = await performAdminLogin(browser, {
    navigate: true,
  });
  try {
    await commonCleanup({
      apiContext,
      table: table1,
      user1,
      user2,
      domain,
    });
    await testCaseTable.delete(apiContext);
    await pipeline.delete(apiContext);
  } finally {
    await afterAction();
  }
});

test.beforeEach(async ({ page }) => {
  await visitObservabilityAlertPage(page);
});

test('Pipeline Alert', async ({ page }) => {
  test.slow();
  const ALERT_NAME = generateAlertName();

  await test.step('Create alert', async () => {
    data.alertDetails = await createAlert({
      page,
      alertName: ALERT_NAME,
      sourceName: SOURCE_NAME_1,
      sourceDisplayName: SOURCE_DISPLAY_NAME_1,
      user: user1,
      createButtonId: 'create-observability',
      selectId: 'Owner Name',
      addTrigger: true,
    });
  });

  await test.step('Verify diagnostic info tab', async () => {
    await visitObservabilityAlertPage(page);
    await visitAlertDetailsPage(page, data.alertDetails);

    const diagnosticTab = page.getByRole('tab', { name: /diagnostic info/i });
    const diagnosticInfoResponse = page.waitForResponse(
      `/api/v1/events/subscriptions/**/diagnosticInfo`
    );
    await diagnosticTab.click();
    await diagnosticInfoResponse;
    await waitForAllLoadersToDisappear(page);

    // The Status row comes first, so its help icon is the first stop after the tab.
    const diagnosticHelp = page.getByRole('button', {
      name: /whether the alert is enabled/i,
    });
    await diagnosticTab.focus();
    await page.keyboard.press('Tab');
    await expect(diagnosticHelp).toBeFocused();
    await expect
      .poll(() =>
        diagnosticHelp.evaluate((element) => {
          const style = getComputedStyle(element);

          return (
            element.matches(':focus-visible') &&
            Number.parseFloat(style.outlineWidth) >= 2 &&
            style.outlineStyle !== 'none' &&
            !/rgba\([^)]*,\s*0\)|transparent/.test(style.outlineColor)
          );
        })
      )
      .toBe(true);
    await expect(
      page.getByRole('tooltip', { name: /whether the alert is enabled/i })
    ).toBeVisible();
    await page.keyboard.press('Escape');
  });

  await test.step('Check created alert details', async () => {
    await visitObservabilityAlertPage(page);
    await visitAlertDetailsPage(page, data.alertDetails);

    await verifyAlertDetails({
      page,
      alertDetails: data.alertDetails,
      isObservabilityAlert: true,
    });
  });

  await test.step('Edit alert', async () => {
    await editObservabilityAlert({
      page,
      alertDetails: data.alertDetails,
      sourceName: SOURCE_NAME_2,
      sourceDisplayName: SOURCE_DISPLAY_NAME_2,
      user: user1,
      domain,
      pipeline,
    });

    const updateAlert = waitForResponseWithStatus(
      page,
      (response) =>
        response.url().includes('/api/v1/events/subscriptions') &&
        response.request().method() === 'PATCH',
      200
    );
    await page.click('[data-testid="save-button"]');
    await updateAlert.then(async (response) => {
      data.alertDetails = await response.json();

      test.expect(response.status()).toEqual(200);

      // Verify the edited alert changes
      await verifyAlertDetails({
        page,
        alertDetails: data.alertDetails,
        isObservabilityAlert: true,
      });
    });
  });

  await test.step('Switch the alert off and back on from its form', async () => {
    const saveAlert = async () => {
      const update = waitForResponseWithStatus(
        page,
        (response) =>
          response.url().includes('/api/v1/events/subscriptions') &&
          response.request().method() === 'PATCH',
        200
      );
      await page.click('[data-testid="save-button"]');

      return (await update).json();
    };

    await visitEditAlertPage(page, data.alertDetails, false);
    const enabledSwitch = page.getByRole('switch', { name: 'Enabled' });
    const enabledDescription = page.getByTestId('alert-enabled-description');
    await expect(enabledSwitch).toBeChecked();
    await expect(page.locator('#displayName')).toBeEnabled();
    await expect(enabledDescription).toContainText('sends notifications');

    await enabledSwitch.press('Space');
    await expect(enabledSwitch).not.toBeChecked();
    await expect(page.locator('#displayName')).toBeDisabled();
    await expect(enabledDescription).toContainText('It sends nothing');
    await expect(page.getByTestId('save-button')).toBeEnabled();
    expect((await saveAlert()).enabled).toBe(false);

    await visitEditAlertPage(page, data.alertDetails, false);
    await expect(enabledSwitch).not.toBeChecked();
    await expect(page.locator('#displayName')).toBeDisabled();

    await enabledSwitch.press('Space');
    await expect(enabledSwitch).toBeChecked();
    await expect(page.locator('#displayName')).toBeEnabled();
    await expect(enabledDescription).toContainText('sends notifications');
    expect((await saveAlert()).enabled).toBe(true);
  });

  await test.step('Delete alert', async () => {
    await deleteAlert(page, data.alertDetails, false);
  });
});

// Test names must be known at module load, but filter/action values must use
// FQNs that only exist after entity creation. Declare the source list statically
// and look up the full details (built in beforeAll) inside each test.
const OBSERVABILITY_SOURCES: Array<{
  source: string;
  sourceDisplayName: string;
}> = [
  { source: 'table', sourceDisplayName: 'Table' },
  { source: 'ingestionPipeline', sourceDisplayName: 'Ingestion Pipeline' },
  { source: 'testCase', sourceDisplayName: 'Test case' },
  { source: 'testSuite', sourceDisplayName: 'Test Suite' },
];

for (const { source, sourceDisplayName } of OBSERVABILITY_SOURCES) {
  test(`${sourceDisplayName} alert`, async ({ page }) => {
    test.slow();
    const alertDetails = observabilityDetailsBySource.get(source);
    if (!alertDetails) {
      throw new Error(
        `Observability creation details missing for source "${source}". ` +
          `Was beforeAll set up correctly?`
      );
    }
    const { filters, actions } = alertDetails;
    const ALERT_NAME = generateAlertName();

    await test.step('Create alert', async () => {
      await createCommonObservabilityAlert({
        page,
        alertName: ALERT_NAME,
        sourceName: source,
        sourceDisplayName: sourceDisplayName,
        alertDetails,
        filters: filters,
        actions: actions,
      });

      data.alertDetails = await saveAlertAndVerifyResponse(page);
    });

    await test.step('Check created alert details', async () => {
      await visitObservabilityAlertPage(page);
      await visitAlertDetailsPage(page, data.alertDetails);

      await verifyAlertDetails({
        page,
        alertDetails: data.alertDetails,
        isObservabilityAlert: true,
      });
    });

    await test.step('Delete alert', async () => {
      await deleteAlert(page, data.alertDetails, false);
    });
  });
}

test('delivers table schema changes to an external webhook', async ({
  page,
}) => {
  test.slow();
  const { afterAction, apiContext } = await getApiContext(page);
  let webhookAlertDetails: AlertDetails | undefined;
  const webhookTableFqn = table1.entityResponseData.fullyQualifiedName ?? '';

  try {
    // Keep network-dependent receiver setup local so AUT routing failures cannot block unrelated
    // observability coverage through this file's shared beforeAll hook.
    const webhookEndpoint = await startWebhookReceiver();
    clearCapturedWebhookRequests();
    const webhookAlertCreationDetails: ObservabilityCreationDetails = {
      source: 'table',
      sourceDisplayName: 'Table',
      filters: [
        {
          name: 'Table Name',
          inputSelector: 'fqn-list-select',
          inputValue: webhookTableFqn,
        },
      ],
      actions: [{ name: 'Get Schema Changes' }],
      destinations: [
        {
          mode: 'external',
          category: 'Webhook',
          inputValue: webhookEndpoint,
        },
      ],
    };
    await visitObservabilityAlertPage(page);
    await createCommonObservabilityAlert({
      page,
      alertName: generateAlertName(),
      sourceName: webhookAlertCreationDetails.source,
      sourceDisplayName: webhookAlertCreationDetails.sourceDisplayName,
      alertDetails: webhookAlertCreationDetails,
      filters: webhookAlertCreationDetails.filters,
      actions: webhookAlertCreationDetails.actions,
    });
    webhookAlertDetails = await saveAlertAndVerifyResponse(page);

    await table1.patch({
      apiContext,
      patchData: [
        {
          op: 'add',
          path: '/columns/4',
          value: {
            name: WEBHOOK_DELIVERY_COLUMN_NAME,
            dataType: 'VARCHAR',
            dataLength: 100,
            dataTypeDisplay: 'varchar(100)',
          },
        },
      ],
    });

    const matchedDelivery: {
      current: ReturnType<typeof findWebhookDelivery>;
    } = { current: undefined };

    await test.expect
      .poll(
        () => {
          matchedDelivery.current = findWebhookDelivery(
            table1.entityResponseData.id,
            WEBHOOK_DELIVERY_COLUMN_NAME
          );

          return matchedDelivery.current !== undefined;
        },
        {
          message: 'Expected the webhook to receive the table change event',
          timeout: 60_000,
        }
      )
      .toBe(true);

    const delivery = matchedDelivery.current;
    if (!delivery) {
      throw new Error('Matching webhook delivery was not captured');
    }

    test.expect(delivery.request.method).toBe('POST');
    test.expect(delivery.payload).toEqual(
      test.expect.objectContaining({
        entityFullyQualifiedName: webhookTableFqn,
        entityId: table1.entityResponseData.id,
        entityType: 'table',
        eventType: 'entityUpdated',
      })
    );
    test
      .expect(getAddedColumnNames(delivery.payload))
      .toContain(WEBHOOK_DELIVERY_COLUMN_NAME);
  } finally {
    try {
      if (webhookAlertDetails) {
        await deleteAlert(page, webhookAlertDetails, false);
      }
    } finally {
      await settleAll([afterAction(), stopWebhookReceiver()]);
    }
  }
});

test('Alert operations for a user with and without permissions', async ({
  page,
  userWithPermissionsPage,
  userWithoutPermissionsPage,
}) => {
  test.slow();

  const ALERT_NAME = generateAlertName();
  const { apiContext, afterAction } = await getApiContext(page);
  let createdAlert: AlertDetails | undefined;

  try {
    const destinationEndpoint = await startWebhookReceiver();
    clearCapturedWebhookRequests();
    await visitObservabilityAlertPage(userWithPermissionsPage);

    const permissionAlertDetails =
      await test.step('Create and trigger alert', async () => {
        await inputBasicAlertInformation({
          page: userWithPermissionsPage,
          name: ALERT_NAME,
          sourceName: SOURCE_NAME_3,
          sourceDisplayName: SOURCE_DISPLAY_NAME_3,
          createButtonId: 'create-observability',
        });
        await userWithPermissionsPage.click('[data-testid="add-filters"]');

        // Select filter
        await userWithPermissionsPage.click('[data-testid="filter-select-0"]');
        await userWithPermissionsPage
          .getByRole('option', { name: 'Table Name', exact: true })
          .click();
        await userWithPermissionsPage
          .getByRole('listbox')
          .waitFor({ state: 'hidden' });

        const table1Fqn = table1.entityResponseData.fullyQualifiedName ?? '';

        await userWithPermissionsPage.click(
          `[data-testid="fqn-list-select"] [role="combobox"]`
        );

        // Search and select filter input value
        const searchOptions = userWithPermissionsPage.waitForResponse(
          '/api/v1/search/query?q=*'
        );
        await userWithPermissionsPage.fill(
          `[data-testid="fqn-list-select"] [role="combobox"]`,
          table1Fqn
        );

        await searchOptions;

        await userWithPermissionsPage
          .getByRole('option', { name: table1Fqn, exact: true })
          .click();

        // Check if option is selected
        await test
          .expect(
            userWithPermissionsPage
              .getByTestId('fqn-list-select')
              .getByTestId('autocomplete-selected-item')
              .filter({ hasText: table1Fqn })
          )
          .toBeAttached();

        // Clicking add-trigger closes the fqn-list-select dropdown (multi-select stays open until click outside)
        await userWithPermissionsPage.click('[data-testid="add-trigger"]');

        // Wait for the fqn-list-select dropdown to fully close before opening the trigger dropdown
        await userWithPermissionsPage
          .getByRole('listbox')
          .waitFor({ state: 'hidden' });

        // Select action
        await userWithPermissionsPage.click('[data-testid="trigger-select-0"]');

        // Adding the dropdown visibility check to avoid flakiness here
        await userWithPermissionsPage.getByRole('listbox').waitFor({
          state: 'visible',
        });
        await userWithPermissionsPage
          .getByRole('option', { name: 'Get Schema Changes', exact: true })
          .click();
        await userWithPermissionsPage.getByRole('listbox').waitFor({
          state: 'hidden',
        });

        await userWithPermissionsPage.click(
          '[data-testid="add-destination-button"]'
        );
        await addExternalDestination({
          page: userWithPermissionsPage,
          destinationNumber: 0,
          category: 'Slack',
          input: destinationEndpoint,
        });

        // Click save
        createdAlert = await saveAlertAndVerifyResponse(
          userWithPermissionsPage
        );

        // Trigger alert
        await table1.patch({
          apiContext,
          patchData: [
            {
              op: 'add',
              path: '/columns/4',
              value: {
                name: 'new_field',
                dataType: 'VARCHAR',
                dataLength: 100,
                dataTypeDisplay: 'varchar(100)',
              },
            },
          ],
        });
        return createdAlert;
      });

    await test.step('Checks for user without permission', async () => {
      await checkAlertFlowForWithoutPermissionUser({
        page: userWithoutPermissionsPage,
        alertDetails: permissionAlertDetails,
        destinationEndpoint,
        sourceName: SOURCE_NAME_3,
        table: table1,
      });
    });

    await test.step('Check alert details page and Recent Events tab', async () => {
      await checkAlertDetailsForWithPermissionUser({
        page: userWithPermissionsPage,
        alertDetails: permissionAlertDetails,
        destinationEndpoint,
        sourceName: SOURCE_NAME_3,
        table: table1,
        user: user2,
      });
    });

    await test.step('Delete alert', async () => {
      await deleteAlert(userWithPermissionsPage, permissionAlertDetails, false);
      createdAlert = undefined;
    });
  } finally {
    try {
      if (createdAlert) {
        await deleteFixtureEntity(
          apiContext,
          `/api/v1/events/subscriptions/${createdAlert.id}?hardDelete=true`
        );
      }
    } finally {
      await settleAll([afterAction(), stopWebhookReceiver()]);
    }
  }
});
