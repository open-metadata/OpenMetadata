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
import { TableClass } from '../../support/entity/TableClass';
import { test as base } from '../../support/fixtures/isolatedUser';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import {
  commonCleanup,
  commonPrerequisites,
  deleteAlert,
  generateAlertName,
  inputBasicAlertInformation,
  saveAlertAndVerifyResponse,
} from '../../utils/alert';
import { deleteFixtureEntity, settleAll } from '../../utils/apiResponse';
import { getApiContext, getWorkerAdminAPIContext } from '../../utils/common';
import {
  addExternalDestination,
  checkAlertDetailsForWithPermissionUser,
  checkAlertFlowForWithoutPermissionUser,
  createCommonObservabilityAlert,
  visitObservabilityAlertPage,
} from '../../utils/observabilityAlert';
import { waitForSearchIndexed } from '../../utils/polling';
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
let domain: Domain;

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

test.beforeAll(async ({ browser }) => {
  test.setTimeout(EXTENDED_TEST_TIMEOUT);
  table1 = new TableClass();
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

  // The alert filter's table picker only offers what the search API returns,
  // so wait for the table to be indexed before the UI flow runs.
  await waitForSearchIndexed(
    apiContext,
    table1.entityResponseData.fullyQualifiedName ?? '',
    'table'
  );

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
  } finally {
    await afterAction();
  }
});

test.beforeEach(async ({ page }) => {
  await visitObservabilityAlertPage(page);
});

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
