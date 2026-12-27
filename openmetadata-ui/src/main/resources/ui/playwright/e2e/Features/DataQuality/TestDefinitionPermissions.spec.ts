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
import { DOMAIN_TAGS } from '../../../constant/config';
import { PolicyClass } from '../../../support/access-control/PoliciesClass';
import { RolesClass } from '../../../support/access-control/RolesClass';
import { expect, test as base } from '../../../support/fixtures/base';
import { UserClass } from '../../../support/user/UserClass';
import { performAdminLogin } from '../../../utils/admin';
import { redirectToHomePage, uuid } from '../../../utils/common';

const TEST_DEFINITION_DATA_STEWARD_RULES = [
  {
    name: `test-definition-data-steward-${uuid()}`,
    resources: ['testDefinition'],
    operations: ['ViewAll', 'ViewBasic', 'EditAll'],
    effect: 'allow',
  },
];

const dataStewardPolicy = new PolicyClass();
const dataStewardRole = new RolesClass();
const dataStewardUser = new UserClass();

const test = base.extend<{
  dataStewardPage: Page;
}>({
  dataStewardPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await dataStewardUser.signIn(page);
    await use(page);
    await page.close();
  },
});

test.beforeAll(async ({ browser }) => {
  const { apiContext, afterAction } = await performAdminLogin(browser);

  // Create data steward user with policy and role
  await dataStewardUser.create(apiContext, false);
  const dataStewardPolicyResponse = await dataStewardPolicy.create(
    apiContext,
    TEST_DEFINITION_DATA_STEWARD_RULES
  );
  const dataStewardRoleResponse = await dataStewardRole.create(apiContext, [
    dataStewardPolicyResponse.fullyQualifiedName,
  ]);
  await dataStewardUser.patch({
    apiContext,
    patchData: [
      {
        op: 'add',
        path: '/roles/0',
        value: {
          id: dataStewardRoleResponse.id,
          type: 'role',
          name: dataStewardRoleResponse.name,
        },
      },
    ],
  });

  await afterAction();
});

test.afterAll(async ({ browser }) => {
  const { apiContext, afterAction } = await performAdminLogin(browser);

  // Cleanup users, roles, and policies
  await dataStewardUser.delete(apiContext);
  await dataStewardRole.delete(apiContext);
  await dataStewardPolicy.delete(apiContext);

  await afterAction();
});

test.describe(
  'Test Definition Permissions - Data Steward',
  { tag: `${DOMAIN_TAGS.OBSERVABILITY}:Rules_Library` },
  () => {
    // Target the definition this spec creates rather than whichever row sorts
    // first. The Test Library is shared across the whole run, and specs seed
    // definitions named to sort to the top (TestLibrary.spec.ts creates
    // `AaaaExternalTest*`); an external definition's toggle is disabled by
    // design, so a positional locator asserts on a row this spec never owned.
    const stewardDefinitionName = `aaaColumnTestDefinition-${uuid()}`;
    let stewardDefinitionId: string | undefined;

    test.beforeAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      const response = await apiContext.post(
        '/api/v1/dataQuality/testDefinitions',
        {
          data: {
            name: stewardDefinitionName,
            description: `A Column test definition`,
            entityType: 'COLUMN',
            testPlatforms: ['OpenMetadata'],
          },
        }
      );
      stewardDefinitionId = (await response.json())?.id;
      await afterAction();
    });

    // Without this the definition outlives the run. The Test Library is
    // paginated with no search, and every worker adds another `aaa*` row that
    // sorts alongside this one, so leaked definitions eventually push the row
    // this spec targets off the first page.
    test.afterAll(async ({ browser }) => {
      if (!stewardDefinitionId) {
        return;
      }

      const { apiContext, afterAction } = await performAdminLogin(browser);
      await apiContext.delete(
        `/api/v1/dataQuality/testDefinitions/${stewardDefinitionId}?hardDelete=true`
      );
      await afterAction();
    });

    test('should allow viewing and editing but not creating or deleting test definitions', async ({
      dataStewardPage,
    }) => {
      await redirectToHomePage(dataStewardPage);

      // Navigate to Test Library
      await dataStewardPage.goto('/test-library', {
        waitUntil: 'domcontentloaded',
      });

      // Wait for table to load
      await dataStewardPage
        .getByTestId('test-definition-table')
        .waitFor({ state: 'visible' });

      // Verify user can view the table
      await expect(
        dataStewardPage.getByTestId('test-definition-table')
      ).toBeVisible();

      // Data Steward should NOT have Create permission
      const addButton = dataStewardPage.getByTestId(
        'add-test-definition-button'
      );

      await expect(addButton).not.toBeVisible();

      // Data Steward should be able to toggle enabled/disabled switches (EditAll permission)
      const stewardSwitch = dataStewardPage.getByTestId(
        `enable-switch-${stewardDefinitionName}`
      );

      await expect(stewardSwitch.getByRole('switch')).toBeEnabled();

      // Wait for API call
      const response = dataStewardPage.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/dataQuality/testDefinitions/') &&
          response.request().method() === 'PATCH'
      );

      // Try to toggle the switch
      await stewardSwitch.click();
      await response;

      // Verify switch state changed
      await expect(stewardSwitch.getByRole('switch')).not.toBeChecked();

      const response2 = dataStewardPage.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/dataQuality/testDefinitions/') &&
          response.request().method() === 'PATCH'
      );
      // Toggle back to original state
      await stewardSwitch.click();
      await response2;

      await expect(stewardSwitch.getByRole('switch')).toBeChecked();

      // Data Steward should NOT see delete buttons (no Delete permission)
      await expect(
        dataStewardPage.getByTestId(
          `delete-test-definition-${stewardDefinitionName}`
        )
      ).toBeDisabled();
    });
  }
);
