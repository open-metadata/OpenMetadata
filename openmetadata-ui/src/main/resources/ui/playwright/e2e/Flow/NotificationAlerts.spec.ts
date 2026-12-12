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

import { Page } from '@playwright/test';
import { Domain } from '../../support/domain/Domain';
import { TableClass } from '../../support/entity/TableClass';
import { test as base } from '../../support/fixtures/base';
import { AdminClass } from '../../support/user/AdminClass';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import {
  commonCleanup,
  commonPrerequisites,
  deleteAlert,
  generateAlertName,
} from '../../utils/alert';
import { deleteFixtureEntity } from '../../utils/apiResponse';
import { getApiContext } from '../../utils/common';
import {
  checkAlertDetailsForWithPermissionUser,
  checkAlertFlowForWithoutPermissionUser,
  createAlertForRecentEventsCheck,
  visitNotificationAlertPage,
} from '../../utils/notificationAlert';
import { startWebhookReceiver, stopWebhookReceiver } from '../../utils/webhook';

const table = new TableClass();
const admin = new AdminClass();
const user1 = new UserClass();
const user2 = new UserClass();
const domain = new Domain();

const SOURCE_NAME_5 = 'table';
const SOURCE_DISPLAY_NAME_5 = 'Table';

// Create 3 page and authenticate 1 with admin and others with normal user
const test = base.extend<{
  page: Page;
  userWithPermissionsPage: Page;
  userWithoutPermissionsPage: Page;
}>({
  page: async ({ browser }, use) => {
    const page = await browser.newPage();
    await admin.signIn(page);
    await use(page);
    await page.close();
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

test.beforeAll(async ({ browser }) => {
  const { afterAction, apiContext } = await performAdminLogin(browser);
  await commonPrerequisites({
    apiContext,
    table,
    user1,
    user2,
    domain,
  });

  await afterAction();
});

test.afterAll('Cleanup', async ({ browser }) => {
  const { afterAction, apiContext } = await performAdminLogin(browser);
  await commonCleanup({
    apiContext,
    table,
    user1,
    user2,
    domain,
  });

  await afterAction();
});

/**
 * Alert operations with permissions
 * @description Creates and triggers a Table source alert; verifies alert details for permissive user and limited behavior
 * for a non-permissive user; deletes the alert.
 */
test('Alert operations for a user with and without permissions', async ({
  page,
  userWithPermissionsPage,
  userWithoutPermissionsPage,
}) => {
  test.slow();
  const ALERT_NAME = generateAlertName();
  const { apiContext } = await getApiContext(page);
  // Set while the alert exists, so a test that stops early still removes it.
  let createdAlertId: string | undefined;

  try {
    // A receiver this test runs, so each event is really sent and counted as sent.
    const destinationEndpoint = await startWebhookReceiver();
    await visitNotificationAlertPage(userWithPermissionsPage);

    /**
     * Step: Create and trigger alert
     * @description Creates a Table source alert and triggers recent events via delete/restore.
     */
    await test.step('Create and trigger alert', async () => {
      data.alertDetails = await createAlertForRecentEventsCheck({
        page: userWithPermissionsPage,
        alertName: ALERT_NAME,
        sourceName: SOURCE_NAME_5,
        sourceDisplayName: SOURCE_DISPLAY_NAME_5,
        user: user1,
        destinationEndpoint,
        table,
      });
      createdAlertId = data.alertDetails.id;

      // Trigger alert
      await table.deleteTable(apiContext, false);
      await table.restore(apiContext);
    });

    /**
     * Step: Validate user without permission
     * @description Confirms restricted actions and views for a user without alert permissions.
     */
    await test.step('Checks for user without permission', async () => {
      await checkAlertFlowForWithoutPermissionUser({
        page: userWithoutPermissionsPage,
        alertDetails: data.alertDetails,
        sourceName: SOURCE_NAME_5,
        destinationEndpoint,
        table,
      });
    });

    /**
     * Step: Verify details and Recent Events
     * @description Checks alert details and validates Recent Events for permissive user.
     */
    await test.step('Check alert details page and Recent Events tab', async () => {
      await checkAlertDetailsForWithPermissionUser({
        page: userWithPermissionsPage,
        alertDetails: data.alertDetails,
        sourceName: SOURCE_NAME_5,
        destinationEndpoint,
        table,
      });
    });

    /**
     * Step: Delete alert
     * @description Deletes the Table source alert.
     */
    await test.step('Delete alert', async () => {
      await deleteAlert(userWithPermissionsPage, data.alertDetails);
      createdAlertId = undefined;
    });
  } finally {
    try {
      if (createdAlertId) {
        await deleteFixtureEntity(
          apiContext,
          `/api/v1/events/subscriptions/${createdAlertId}?hardDelete=true`
        );
      }
    } finally {
      await stopWebhookReceiver();
    }
  }
});
