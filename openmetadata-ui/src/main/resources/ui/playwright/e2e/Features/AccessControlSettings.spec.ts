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

import { PLAYWRIGHT_BASIC_TEST_TAG_OBJ } from '../../constant/config';
import { migratedTo } from '../../constant/migration';
import {
  DEFAULT_POLICIES,
  DEFAULT_POLICY_FQNS,
  VIEW_ALL_RULE,
} from '../../constant/permission';
import { PolicyClass } from '../../support/access-control/PoliciesClass';
import { RolesClass } from '../../support/access-control/RolesClass';
import { expect, test } from '../../support/fixtures/base';
import { UserClass } from '../../support/user/UserClass';
import {
  clickDetailTab,
  navigateToPoliciesPanel,
  navigateToPolicyDetail,
  navigateToRoleDetail,
  navigateToRolesPanel,
  openAccessControlSettings,
  returnToAccessControlLanding,
  waitUntilAccessible,
} from '../../utils/accessControl';
import {
  getApiContext,
  redirectToHomePage,
  toastNotification,
  uuid,
} from '../../utils/common';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import { getElementWithPagination } from '../../utils/roles';

test.use({ storageState: 'playwright/.auth/admin.json' });

// Every test in this file now has a browser test, so each describe carries the tag.
const MIGRATED = migratedTo.browser(
  'src/test/browser/access-control/AccessControlSettings.browser.test.tsx'
);
const ACCESS_CONTROL_MIGRATED_DETAILS = {
  tag: [PLAYWRIGHT_BASIC_TEST_TAG_OBJ.tag, MIGRATED.tag],
  annotation: MIGRATED.annotation,
};

test.describe(
  'Access Control Settings — Landing',
  ACCESS_CONTROL_MIGRATED_DETAILS,
  () => {
    test('should show all 4 landing cards and navigate to each panel', async ({
      page,
    }) => {
      await test.step('Open Access Control settings', async () => {
        await openAccessControlSettings(page);
      });

      await test.step('All 4 landing cards are visible', async () => {
        await expect(
          page.getByTestId('access-control-card-roles')
        ).toBeVisible();
        await expect(
          page.getByTestId('access-control-card-policies')
        ).toBeVisible();
        await expect(
          page.getByTestId('access-control-card-permission-debugger')
        ).toBeVisible();
        await expect(
          page.getByTestId('access-control-card-audit-logs')
        ).toBeVisible();
      });

      await test.step('Roles card navigates to roles list', async () => {
        const rolesResponse = page.waitForResponse('/api/v1/roles*');
        await page.getByTestId('access-control-card-roles').click();
        expect((await rolesResponse).status()).toBe(200);
        await waitForAllLoadersToDisappear(page);
        await expect(page.getByTestId('roles-list-container')).toBeVisible();
      });

      await test.step('Policies card navigates to policies list', async () => {
        await returnToAccessControlLanding(page);
        const policiesResponse = page.waitForResponse('/api/v1/policies*');
        await page.getByTestId('access-control-card-policies').click();
        expect((await policiesResponse).status()).toBe(200);
        await waitForAllLoadersToDisappear(page);
        await expect(page.getByTestId('policies-list-container')).toBeVisible();
      });

      await test.step('Permission Debugger card navigates to debugger panel', async () => {
        await returnToAccessControlLanding(page);
        await page
          .getByTestId('access-control-card-permission-debugger')
          .click();
        await waitForAllLoadersToDisappear(page);
        await expect(
          page.getByTestId('admin-permission-debugger')
        ).toBeVisible();
      });

      await test.step('Audit Logs card navigates to audit logs panel', async () => {
        await returnToAccessControlLanding(page);
        const auditResponse = page.waitForResponse('/api/v1/audit/logs*');
        await page.getByTestId('access-control-card-audit-logs').click();
        expect((await auditResponse).status()).toBe(200);
        await waitForAllLoadersToDisappear(page);
        await expect(page.getByTestId('audit-logs-page')).toBeVisible();
      });
    });
  }
);

test.describe(
  'Access Control Settings — Roles',
  ACCESS_CONTROL_MIGRATED_DETAILS,
  () => {
    test('should create a role via the UI and verify via toast', async ({
      page,
    }) => {
      const roleName = `Aa PW-AC-Role-${uuid()}`;

      // Navigate first so IndexedDB is populated before getApiContext
      await openAccessControlSettings(page);
      await navigateToRolesPanel(page);

      const { apiContext, afterAction } = await getApiContext(page);

      await test.step('Click Add Role button', async () => {
        await page.getByTestId('add-role').click();
        await page
          .getByTestId('add-role-container')
          .waitFor({ state: 'visible' });
      });

      await test.step('Fill role name', async () => {
        await page
          .getByTestId('role-name-input')
          .getByRole('textbox')
          .fill(roleName);
      });

      await test.step('Select a policy', async () => {
        const policyAutocomplete = page.getByTestId('role-policies-select');
        await policyAutocomplete.click();
        await policyAutocomplete.getByRole('combobox').fill('Data Consumer');
        await page
          .getByRole('option', { name: DEFAULT_POLICIES.dataConsumerPolicy })
          .click();
      });

      let roleId: string | undefined;

      try {
        await test.step('Submit and verify via toast', async () => {
          const responsePromise = page.waitForResponse(
            (r) =>
              r.url().includes('/api/v1/roles') &&
              r.request().method() === 'POST'
          );
          await page.getByTestId('submit-btn').click();
          const createResponse = await responsePromise;
          expect(createResponse.status()).toBe(201);
          roleId = (await createResponse.json()).id;

          // No search in the list — verify via success toast
          await toastNotification(page, /successfully/i);
        });

        await test.step('Lands on the new role detail', async () => {
          const detail = page.getByTestId('role-detail-container');

          await expect(detail).toBeVisible();
          await expect(
            detail.getByTestId(DEFAULT_POLICIES.dataConsumerPolicy)
          ).toBeVisible();
        });
      } finally {
        // Cleanup via API (the role was just created)
        if (roleId) {
          await apiContext.delete(
            `/api/v1/roles/${roleId}?hardDelete=true&recursive=true`
          );
        }
        await afterAction();
      }
    });

    test('should navigate to role detail and verify all 3 tabs', async ({
      page,
    }) => {
      const roleId = uuid();
      const role = new RolesClass({
        name: `AaPW%Roles-${roleId}`,
        displayName: `AaPW Roles ${roleId}`,
        description: 'playwright for roles description',
      });

      // Navigate to home first so token is available for API pre-creation
      await redirectToHomePage(page);
      const { apiContext, afterAction } = await getApiContext(page);

      await role.create(apiContext, [DEFAULT_POLICY_FQNS.dataConsumerPolicy]);
      await waitUntilAccessible(
        apiContext,
        `/api/v1/roles/name/${encodeURIComponent(role.responseData.name)}`
      );

      // Add a dedicated test user to the role so the Users tab is non-empty.
      // Using a dedicated user avoids mutating the shared admin account in parallel runs.
      const testUser = new UserClass();
      await testUser.create(apiContext);
      await apiContext.patch(`/api/v1/users/${testUser.responseData.id}`, {
        data: [
          {
            op: 'add',
            path: '/roles',
            value: [
              {
                id: role.responseData.id,
                type: 'role',
                name: role.responseData.name,
              },
            ],
          },
        ],
        headers: { 'Content-Type': 'application/json-patch+json' },
      });

      try {
        await openAccessControlSettings(page);
        await navigateToRolesPanel(page);
        await navigateToRoleDetail(page, role.responseData.displayName);

        await test.step('Policies tab (default) shows policy row', async () => {
          await expect(
            page.getByRole('tab', { name: /policies/i })
          ).toBeVisible();
          await expect(
            page.getByText(DEFAULT_POLICIES.dataConsumerPolicy)
          ).toBeVisible();
        });

        await test.step('Teams tab shows empty state', async () => {
          await clickDetailTab(page, 'teams');
          await expect(page.getByText('No Teams Found')).toBeVisible();
        });

        await test.step('Users tab shows pre-added user', async () => {
          await clickDetailTab(page, 'users');
          await expect(
            page.getByRole('rowheader', {
              name: testUser.responseData.displayName,
            })
          ).toBeVisible();
        });
      } finally {
        await testUser.delete(apiContext);
        await role.delete(apiContext);
        await afterAction();
      }
    });

    test('should edit role description', async ({ page }) => {
      const roleId = uuid();
      const role = new RolesClass({
        name: `AaPW%Roles-${roleId}`,
        displayName: `AaPW Roles ${roleId}`,
        description: 'playwright for roles description',
      });

      await redirectToHomePage(page);
      const { apiContext, afterAction } = await getApiContext(page);
      await role.create(apiContext, [DEFAULT_POLICY_FQNS.dataConsumerPolicy]);
      await waitUntilAccessible(
        apiContext,
        `/api/v1/roles/name/${encodeURIComponent(role.responseData.name)}`
      );

      await openAccessControlSettings(page);
      await navigateToRolesPanel(page);
      await navigateToRoleDetail(page, role.responseData.displayName);

      const updatedDescription = `Updated description ${uuid()}`;

      try {
        await test.step('Click edit description and fill', async () => {
          await page.getByTestId('edit-description-btn').click();
          const editor = page.locator(
            '.om-block-editor[contenteditable="true"]'
          );
          await editor.waitFor({ state: 'visible' });
          await editor.clear();
          await editor.fill(updatedDescription);

          const patchPromise = page.waitForResponse(
            (r) =>
              r.url().includes('/api/v1/roles') &&
              r.request().method() === 'PATCH'
          );
          await page
            .getByTestId('role-detail-container')
            .getByRole('button', { name: 'Save' })
            .click();
          const patchResponse = await patchPromise;
          expect(patchResponse.status()).toBe(200);
        });

        await test.step('Verify description updated', async () => {
          await expect(
            page.locator('.om-block-editor[contenteditable="true"]')
          ).not.toBeVisible();
          await expect(page.getByText(updatedDescription)).toBeVisible();
        });
      } finally {
        await role.delete(apiContext);
        await afterAction();
      }
    });

    test('should rename a role', async ({ page }) => {
      const roleId = uuid();
      const role = new RolesClass({
        name: `AaPW%Roles-${roleId}`,
        displayName: `AaPW Roles ${roleId}`,
        description: 'playwright for roles description',
      });

      await redirectToHomePage(page);
      const { apiContext, afterAction } = await getApiContext(page);
      await role.create(apiContext, [DEFAULT_POLICY_FQNS.dataConsumerPolicy]);
      await waitUntilAccessible(
        apiContext,
        `/api/v1/roles/name/${encodeURIComponent(role.responseData.name)}`
      );

      const newDisplayName = `Renamed Role ${uuid()}`;

      await openAccessControlSettings(page);
      await navigateToRolesPanel(page);
      await navigateToRoleDetail(page, role.responseData.displayName);

      try {
        await test.step('Click rename button and fill new name', async () => {
          await page.getByTestId('rename-role-btn').click();
          await page.getByTestId('rename-input').waitFor({ state: 'visible' });
          const renameInput = page
            .getByTestId('rename-input')
            .getByRole('textbox');
          await renameInput.clear();
          await renameInput.fill(newDisplayName);

          const patchPromise = page.waitForResponse(
            (r) =>
              r.url().includes('/api/v1/roles') &&
              r.request().method() === 'PATCH'
          );
          await page
            .getByTestId('profile-content-header')
            .getByRole('button', { name: 'Save' })
            .click();
          const patchResponse = await patchPromise;
          expect(patchResponse.status()).toBe(200);
        });

        await test.step('Verify new display name is shown', async () => {
          await expect(page.getByTestId('rename-input')).not.toBeVisible();
          await expect(page.getByText(newDisplayName)).toHaveCount(2);
        });
      } finally {
        await role.delete(apiContext);
        await afterAction();
      }
    });

    test('should add a policy to an existing role', async ({ page }) => {
      const roleId = uuid();
      const role = new RolesClass({
        name: `AaPW%Roles-${roleId}`,
        displayName: `AaPW Roles ${roleId}`,
        description: 'playwright for roles description',
      });

      await redirectToHomePage(page);
      const { apiContext, afterAction } = await getApiContext(page);
      await role.create(apiContext, [DEFAULT_POLICY_FQNS.dataConsumerPolicy]);
      await waitUntilAccessible(
        apiContext,
        `/api/v1/roles/name/${encodeURIComponent(role.responseData.name)}`
      );

      await openAccessControlSettings(page);
      await navigateToRolesPanel(page);
      await navigateToRoleDetail(page, role.responseData.displayName);

      try {
        await test.step('Click Add Policy button in Policies tab', async () => {
          await page.getByTestId('add-policy').click();
          await page
            .getByTestId('add-policy-select')
            .waitFor({ state: 'visible' });
        });

        await test.step('Select the extra policy', async () => {
          const autocomplete = page.getByTestId('add-policy-select');
          await autocomplete
            .getByRole('combobox')
            .fill('AutoClassification Bot Policy');
          await page
            .getByRole('option', {
              name: 'AutoClassification Bot Policy',
            })
            .click();
          await page.keyboard.press('Escape');
          // The open option list sits over Save; under load it can still be
          // closing when Save is clicked.
          await expect(page.getByRole('listbox')).toBeHidden();
        });

        await test.step('Confirm adding policy', async () => {
          const patchPromise = page.waitForResponse(
            (r) =>
              r.url().includes('/api/v1/roles') &&
              r.request().method() === 'PATCH'
          );
          await page
            .getByTestId('role-detail-container')
            .getByRole('button', { name: 'Save' })
            .click();
          const patchResponse = await patchPromise;
          expect(patchResponse.status()).toBe(200);
        });

        await test.step('Verify new policy appears in the table', async () => {
          await expect(
            page.getByText('AutoClassificationBotPolicy')
          ).toBeVisible();
        });
      } finally {
        await role.delete(apiContext);
        await afterAction();
      }
    });

    test('should remove a policy from a role', async ({ page }) => {
      const roleId = uuid();
      const role = new RolesClass({
        name: `AaPW%Roles-${roleId}`,
        displayName: `AaPW Roles ${roleId}`,
        description: 'playwright for roles description',
      });
      const policyId = uuid();
      const policyToRemove = new PolicyClass({
        name: `AaPW%Policy-${policyId}`,
        displayName: `AaPW Policy ${policyId}`,
        description: 'playwright for policy description',
      });

      await redirectToHomePage(page);
      const { apiContext, afterAction } = await getApiContext(page);
      await policyToRemove.create(apiContext, VIEW_ALL_RULE);
      await waitUntilAccessible(
        apiContext,
        `/api/v1/policies/name/${encodeURIComponent(
          policyToRemove.responseData.name
        )}`
      );
      await role.create(apiContext, [
        DEFAULT_POLICY_FQNS.dataConsumerPolicy,
        policyToRemove.responseData.name,
      ]);
      await waitUntilAccessible(
        apiContext,
        `/api/v1/roles/name/${encodeURIComponent(role.responseData.name)}`
      );

      await openAccessControlSettings(page);
      await navigateToRolesPanel(page);
      await navigateToRoleDetail(page, role.responseData.displayName);

      const policyDisplayName = policyToRemove.responseData.displayName;

      try {
        await test.step('Click remove button for the policy', async () => {
          await page
            .getByTestId(`remove-${policyDisplayName}`)
            .waitFor({ state: 'visible' });
          await page.getByTestId(`remove-${policyDisplayName}`).click();
          await expect(page.getByTestId('remove-entity-popover')).toBeVisible();
        });

        await test.step('Confirm removal', async () => {
          const patchPromise = page.waitForResponse(
            (r) =>
              r.url().includes('/api/v1/roles') &&
              r.request().method() === 'PATCH'
          );
          await page.getByTestId('remove-entity-popover-confirm').click();
          const patchResponse = await patchPromise;
          expect(patchResponse.status()).toBe(200);
        });

        await test.step('Policy is no longer listed', async () => {
          await expect(page.getByText(policyDisplayName)).not.toBeVisible();
        });
      } finally {
        await role.delete(apiContext);
        await policyToRemove.delete(apiContext);
        await afterAction();
      }
    });

    test('should remove a user from a role via the Users tab', async ({
      page,
    }) => {
      const roleId = uuid();
      const role = new RolesClass({
        name: `AaPW%Roles-${roleId}`,
        displayName: `AaPW Roles ${roleId}`,
        description: 'playwright for roles description',
      });

      await redirectToHomePage(page);
      const { apiContext, afterAction } = await getApiContext(page);
      await role.create(apiContext, [DEFAULT_POLICY_FQNS.dataConsumerPolicy]);
      await waitUntilAccessible(
        apiContext,
        `/api/v1/roles/name/${encodeURIComponent(role.responseData.name)}`
      );

      // Use a dedicated test user instead of admin to avoid mutating the shared
      // admin account while other specs run in parallel.
      const testUser = new UserClass();
      await testUser.create(apiContext);
      await apiContext.patch(`/api/v1/users/${testUser.responseData.id}`, {
        data: [
          {
            op: 'add',
            path: '/roles',
            value: [
              {
                id: role.responseData.id,
                type: 'role',
                name: role.responseData.name,
              },
            ],
          },
        ],
        headers: { 'Content-Type': 'application/json-patch+json' },
      });

      try {
        await openAccessControlSettings(page);
        await navigateToRolesPanel(page);
        await navigateToRoleDetail(page, role.responseData.displayName);
        await clickDetailTab(page, 'users');

        await test.step('User row is visible', async () => {
          await expect(
            page.getByRole('rowheader', {
              name: testUser.responseData.displayName,
            })
          ).toBeVisible();
        });

        await test.step('Click remove and confirm', async () => {
          const patchPromise = page.waitForResponse(
            (r) =>
              r.url().includes('/api/v1/users') &&
              r.request().method() === 'PATCH'
          );
          await page
            .getByTestId(`remove-${testUser.responseData.displayName}`)
            .click();
          await expect(page.getByTestId('remove-entity-popover')).toBeVisible();
          await page.getByTestId('remove-entity-popover-confirm').click();
          const patchResponse = await patchPromise;
          expect(patchResponse.status()).toBe(200);
        });

        await test.step('User row is gone', async () => {
          await expect(
            page.getByRole('rowheader', {
              name: testUser.responseData.displayName,
            })
          ).not.toBeVisible();
        });
      } finally {
        await testUser.delete(apiContext);
        await role.delete(apiContext);
        await afterAction();
      }
    });

    test('should delete a role from the roles list table', async ({ page }) => {
      const roleId = uuid();
      const role = new RolesClass({
        name: `AaPW%Roles-${roleId}`,
        displayName: `AaPW Roles ${roleId}`,
        description: 'playwright for roles description',
      });

      await redirectToHomePage(page);
      const { apiContext, afterAction } = await getApiContext(page);
      await role.create(apiContext, [DEFAULT_POLICY_FQNS.dataConsumerPolicy]);
      await waitUntilAccessible(
        apiContext,
        `/api/v1/roles/name/${encodeURIComponent(role.responseData.name)}`
      );

      await openAccessControlSettings(page);
      await navigateToRolesPanel(page);

      const roleName = role.responseData.displayName;
      const rolesContainer = page.getByTestId('roles-list-container');

      await test.step('Find role row via pagination and click delete', async () => {
        const roleRow = rolesContainer.getByTestId(`role-${roleName}`);
        await getElementWithPagination(
          page,
          roleRow,
          false,
          50,
          rolesContainer
        );
        await roleRow.getByTestId(`delete-action-${roleName}`).click();
        await expect(page.getByTestId('delete-role-popover')).toBeVisible();
      });

      await test.step('Confirm deletion and verify toast', async () => {
        const deletePromise = page.waitForResponse(
          (r) =>
            r.url().includes('/api/v1/roles') &&
            r.request().method() === 'DELETE'
        );
        await page.getByTestId('delete-role-popover-confirm').click();
        const deleteResponse = await deletePromise;
        expect(deleteResponse.status()).toBe(200);
        await toastNotification(page, /successfully/i);
      });

      await afterAction();
    });

    test('should delete a role from the role detail header', async ({
      page,
    }) => {
      const roleId = uuid();
      const role = new RolesClass({
        name: `AaPW%Roles-${roleId}`,
        displayName: `AaPW Roles ${roleId}`,
        description: 'playwright for roles description',
      });

      await redirectToHomePage(page);
      const { apiContext, afterAction } = await getApiContext(page);
      await role.create(apiContext, [DEFAULT_POLICY_FQNS.dataConsumerPolicy]);
      await waitUntilAccessible(
        apiContext,
        `/api/v1/roles/name/${encodeURIComponent(role.responseData.name)}`
      );

      await openAccessControlSettings(page);
      await navigateToRolesPanel(page);
      await navigateToRoleDetail(page, role.responseData.displayName);

      await test.step('Click delete role button in header', async () => {
        await page.getByTestId('delete-role-btn').click();
        await expect(page.getByTestId('delete-role-popover')).toBeVisible();
      });

      await test.step('Confirm deletion and verify navigation back to list', async () => {
        const deletePromise = page.waitForResponse(
          (r) =>
            r.url().includes('/api/v1/roles') &&
            r.request().method() === 'DELETE'
        );
        await page.getByTestId('delete-role-popover-confirm').click();
        const deleteResponse = await deletePromise;
        expect(deleteResponse.status()).toBe(200);
        await page
          .getByTestId('roles-list-container')
          .waitFor({ state: 'visible' });
      });

      await afterAction();
    });
  }
);

test.describe(
  'Access Control Settings — Policies',
  ACCESS_CONTROL_MIGRATED_DETAILS,
  () => {
    test('should create a policy via the UI and verify via toast', async ({
      page,
    }) => {
      const policyName = `Aa PW-AC-Policy-${uuid()}`;
      const ruleName = `Aa PW-Rule-${uuid()}`;

      await openAccessControlSettings(page);
      await navigateToPoliciesPanel(page);

      const { apiContext, afterAction } = await getApiContext(page);

      await test.step('Click Add Policy button', async () => {
        const resourceRes = page.waitForResponse(
          (response) =>
            response.url().includes('api/v1/policies/resources') &&
            response.request().method() === 'GET'
        );
        const functionRes = page.waitForResponse(
          (response) =>
            response.url().includes('api/v1/policies/functions') &&
            response.request().method() === 'GET'
        );
        await page.getByTestId('add-policy').click();
        await page
          .getByTestId('add-policy-container')
          .waitFor({ state: 'visible' });
        await resourceRes;
        await functionRes;
      });

      await test.step('Fill policy name', async () => {
        await page
          .getByTestId('policy-name-input')
          .getByRole('textbox')
          .fill(policyName);
      });

      await test.step('Fill rule fields', async () => {
        await page.getByTestId('rule-name').getByRole('textbox').fill(ruleName);

        await expect
          .poll(async () => {
            const resourcesAutocomplete = page.getByTestId('resources');

            await resourcesAutocomplete.click();

            const option = page
              .getByRole('listbox')
              .getByRole('option', { name: 'All', exact: true });

            try {
              await option.click({ timeout: 3000 });

              const chip = resourcesAutocomplete.getByTestId(
                'autocomplete-selected-item'
              );
              await chip.waitFor({ state: 'visible', timeout: 2000 });

              return true;
            } catch {
              return false;
            }
          })
          .toBe(true);
        await expect
          .poll(async () => {
            const operationsAutocomplete = page.getByTestId('operations');

            await operationsAutocomplete.click();

            const option = page
              .getByRole('listbox')
              .getByRole('option', { name: 'All', exact: true });

            try {
              await option.click({ timeout: 3000 });

              const chip = operationsAutocomplete.getByTestId(
                'autocomplete-selected-item'
              );
              await chip.waitFor({ state: 'visible', timeout: 2000 });

              return true;
            } catch {
              return false;
            }
          })
          .toBe(true);
      });
      let createdPolicyId: string | undefined;

      try {
        await test.step('Submit and verify via toast', async () => {
          const responsePromise = page.waitForResponse(
            (r) =>
              r.url().includes('/api/v1/policies') &&
              r.request().method() === 'POST'
          );
          await page.getByTestId('submit-btn').click();
          const createResponse = await responsePromise;
          expect(createResponse.status()).toBe(201);
          createdPolicyId = (await createResponse.json()).id;

          // No search in the list — verify via success toast
          await toastNotification(page, /successfully/i);
        });

        await test.step('Lands on the new policy detail', async () => {
          await expect(
            page.getByTestId('policy-detail-container')
          ).toBeVisible();
          await expect(page.getByTestId(`rule-${ruleName}`)).toBeVisible();
        });
      } finally {
        if (createdPolicyId) {
          await apiContext.delete(
            `/api/v1/policies/${createdPolicyId}?hardDelete=true&recursive=true`
          );
        }
        await afterAction();
      }
    });

    test('should view policy detail and verify all 3 tabs', async ({
      page,
    }) => {
      const policyId = uuid();
      const policy = new PolicyClass({
        name: `AaPW%Policy-${policyId}`,
        displayName: `AaPW Policy ${policyId}`,
        description: 'playwright for policy description',
      });
      const roleId = uuid();
      const role = new RolesClass({
        name: `AaPW%Roles-${roleId}`,
        displayName: `AaPW Roles ${roleId}`,
        description: 'playwright for roles description',
      });

      await redirectToHomePage(page);
      const { apiContext, afterAction } = await getApiContext(page);

      await policy.create(apiContext, VIEW_ALL_RULE);
      await waitUntilAccessible(
        apiContext,
        `/api/v1/policies/name/${encodeURIComponent(policy.responseData.name)}`
      );
      await role.create(apiContext, [policy.responseData.name]);
      await waitUntilAccessible(
        apiContext,
        `/api/v1/roles/name/${encodeURIComponent(role.responseData.name)}`
      );

      const orgTeam = await apiContext
        .get(
          '/api/v1/teams/name/Organization?fields=id,name,displayName,policies'
        )
        .then((r) => r.json());

      // Link the policy to the Organization team by patching the team's policies list.
      // This is the canonical direction: teams own their policy list, so the derived
      // policy.teams field reflects which teams include this policy.
      const existingPolicies: { id: string; type: string; name: string }[] =
        orgTeam.policies ?? [];
      const teamPatchOp =
        existingPolicies.length === 0
          ? {
              op: 'add',
              path: '/policies',
              value: [
                {
                  id: policy.responseData.id,
                  type: 'policy',
                  name: policy.responseData.name,
                },
              ],
            }
          : {
              op: 'add',
              path: '/policies/-',
              value: {
                id: policy.responseData.id,
                type: 'policy',
                name: policy.responseData.name,
              },
            };
      await apiContext.patch(`/api/v1/teams/${orgTeam.id}`, {
        data: [teamPatchOp],
        headers: { 'Content-Type': 'application/json-patch+json' },
      });

      try {
        await openAccessControlSettings(page);
        await navigateToPoliciesPanel(page);
        await navigateToPolicyDetail(page, policy.responseData.displayName);

        await test.step('Rules tab (default) shows the rule row', async () => {
          await expect(
            page.getByTestId(`rule-${VIEW_ALL_RULE[0].name}`)
          ).toBeVisible();
        });

        await test.step('Roles tab shows pre-linked role', async () => {
          await clickDetailTab(page, 'roles');
          await expect(
            page.getByTestId(role.responseData.displayName)
          ).toBeVisible();
        });

        await test.step('Teams tab shows pre-linked team', async () => {
          await clickDetailTab(page, 'teams');
          await expect(page.getByTestId(orgTeam.name)).toBeVisible();
        });
      } finally {
        await role.delete(apiContext);
        await policy.delete(apiContext);
        await afterAction();
      }
    });

    test('should edit policy description', async ({ page }) => {
      const policyId = uuid();
      const policy = new PolicyClass({
        name: `AaPW%Policy-${policyId}`,
        displayName: `AaPW Policy ${policyId}`,
        description: 'playwright for policy description',
      });

      await redirectToHomePage(page);
      const { apiContext, afterAction } = await getApiContext(page);
      await policy.create(apiContext, VIEW_ALL_RULE);
      await waitUntilAccessible(
        apiContext,
        `/api/v1/policies/name/${encodeURIComponent(policy.responseData.name)}`
      );

      const updatedDescription = `Updated description ${uuid()}`;

      await openAccessControlSettings(page);
      await navigateToPoliciesPanel(page);
      await navigateToPolicyDetail(page, policy.responseData.displayName);

      try {
        await test.step('Click edit description and fill new value', async () => {
          await page.getByTestId('edit-description-btn').click();
          const editor = page.locator(
            '.om-block-editor[contenteditable="true"]'
          );
          await editor.waitFor({ state: 'visible' });
          await editor.clear();
          await editor.fill(updatedDescription);

          const patchPromise = page.waitForResponse(
            (r) =>
              r.url().includes('/api/v1/policies') &&
              r.request().method() === 'PATCH'
          );
          await page
            .getByTestId('policy-detail-container')
            .getByRole('button', { name: 'Save' })
            .click();
          const patchResponse = await patchPromise;
          expect(patchResponse.status()).toBe(200);
        });

        await test.step('Verify description updated', async () => {
          await expect(
            page.locator('.om-block-editor[contenteditable="true"]')
          ).not.toBeVisible();
          await expect(page.getByText(updatedDescription)).toBeVisible();
        });
      } finally {
        await policy.delete(apiContext);
        await afterAction();
      }
    });

    test('should rename a policy', async ({ page }) => {
      const policyId = uuid();
      const policy = new PolicyClass({
        name: `AaPW%Policy-${policyId}`,
        displayName: `AaPW Policy ${policyId}`,
        description: 'playwright for policy description',
      });

      await redirectToHomePage(page);
      const { apiContext, afterAction } = await getApiContext(page);
      await policy.create(apiContext, VIEW_ALL_RULE);
      await waitUntilAccessible(
        apiContext,
        `/api/v1/policies/name/${encodeURIComponent(policy.responseData.name)}`
      );

      const newDisplayName = `Renamed Policy ${uuid()}`;

      await openAccessControlSettings(page);
      await navigateToPoliciesPanel(page);
      await navigateToPolicyDetail(page, policy.responseData.displayName);

      try {
        await test.step('Click rename button and fill new name', async () => {
          await page.getByTestId('rename-policy-btn').click();
          await page.getByTestId('rename-input').waitFor({ state: 'visible' });
          const renameInput = page
            .getByTestId('rename-input')
            .getByRole('textbox');
          await renameInput.clear();
          await renameInput.fill(newDisplayName);

          const patchPromise = page.waitForResponse(
            (r) =>
              r.url().includes('/api/v1/policies') &&
              r.request().method() === 'PATCH'
          );
          await page
            .getByTestId('profile-content-header')
            .getByRole('button', { name: 'Save' })
            .click();
          const patchResponse = await patchPromise;
          expect(patchResponse.status()).toBe(200);
        });

        await test.step('Verify new display name is shown', async () => {
          await expect(page.getByTestId('rename-input')).not.toBeVisible();
          await expect(page.getByText(newDisplayName)).toHaveCount(2);
        });
      } finally {
        await policy.delete(apiContext);
        await afterAction();
      }
    });

    test('should add a rule to a policy', async ({ page }) => {
      const policyId = uuid();
      const policy = new PolicyClass({
        name: `AaPW%Policy-${policyId}`,
        displayName: `AaPW Policy ${policyId}`,
        description: 'playwright for policy description',
      });

      await redirectToHomePage(page);
      const { apiContext, afterAction } = await getApiContext(page);

      // Seed with a rule — the API requires at least one rule at creation time.
      await policy.create(apiContext, VIEW_ALL_RULE);
      await waitUntilAccessible(
        apiContext,
        `/api/v1/policies/name/${encodeURIComponent(policy.responseData.name)}`
      );

      const newRuleName = `Aa PW-Rule-${uuid()}`;

      await openAccessControlSettings(page);
      await navigateToPoliciesPanel(page);
      await navigateToPolicyDetail(page, policy.responseData.displayName);

      try {
        await test.step('Existing seeded rule row is visible', async () => {
          await expect(
            page.getByTestId(`rule-${VIEW_ALL_RULE[0].name}`)
          ).toBeVisible();
        });

        await test.step('Click Add Rule opens the rule page', async () => {
          await page.getByTestId('add-rule').click();
          await expect(page.getByTestId('rule-form-container')).toBeVisible();
          await expect(page.getByTestId('policy-detail-container')).toHaveCount(
            0
          );
          await expect(page.getByTestId('rule-name')).toBeVisible();
        });

        await test.step('Fill rule form', async () => {
          await page
            .getByTestId('rule-name')
            .getByRole('textbox')
            .fill(newRuleName);

          await expect
            .poll(async () => {
              const resourcesAutocomplete = page.getByTestId('resources');

              await resourcesAutocomplete.click();

              const option = page
                .getByRole('listbox')
                .getByRole('option', { name: 'All', exact: true });

              try {
                await option.click({ timeout: 3000 });

                const chip = resourcesAutocomplete.getByTestId(
                  'autocomplete-selected-item'
                );
                await chip.waitFor({ state: 'visible', timeout: 2000 });

                return true;
              } catch {
                return false;
              }
            })
            .toBe(true);
          await page.getByTestId('rule-name').click();
          await expect
            .poll(async () => {
              const operationsAutocomplete = page.getByTestId('operations');

              await operationsAutocomplete.click();

              const option = page
                .getByRole('listbox')
                .getByRole('option', { name: 'All', exact: true });

              try {
                await option.click({ timeout: 3000 });

                const chip = operationsAutocomplete.getByTestId(
                  'autocomplete-selected-item'
                );
                await chip.waitFor({ state: 'visible', timeout: 2000 });

                return true;
              } catch {
                return false;
              }
            })
            .toBe(true);
          await page.getByTestId('rule-name').click();
        });

        await test.step('Save rule and verify the new row appears', async () => {
          const patchPromise = page.waitForResponse(
            (r) =>
              r.url().includes('/api/v1/policies') &&
              r.request().method() === 'PATCH'
          );
          await page
            .getByTestId('rule-form-footer')
            .getByTestId('submit-btn')
            .click();
          const patchResponse = await patchPromise;
          expect(patchResponse.status()).toBe(200);
          await expect(
            page.getByTestId('policy-detail-container')
          ).toBeVisible();
          await expect(page.getByTestId(`rule-${newRuleName}`)).toBeVisible();
          // Original seeded rule is still present
          await expect(
            page.getByTestId(`rule-${VIEW_ALL_RULE[0].name}`)
          ).toBeVisible();
        });
      } finally {
        await policy.delete(apiContext);
        await afterAction();
      }
    });

    test('should edit a rule in a policy', async ({ page }) => {
      const policyId = uuid();
      const policy = new PolicyClass({
        name: `AaPW%Policy-${policyId}`,
        displayName: `AaPW Policy ${policyId}`,
        description: 'playwright for policy description',
      });

      await redirectToHomePage(page);
      const { apiContext, afterAction } = await getApiContext(page);
      await policy.create(apiContext, VIEW_ALL_RULE);
      await waitUntilAccessible(
        apiContext,
        `/api/v1/policies/name/${encodeURIComponent(policy.responseData.name)}`
      );

      const existingRuleName = VIEW_ALL_RULE[0].name;
      const updatedRuleName = `${existingRuleName}-Updated`;

      await openAccessControlSettings(page);
      await navigateToPoliciesPanel(page);
      await navigateToPolicyDetail(page, policy.responseData.displayName);

      try {
        await test.step('Click edit rule opens the rule page, prefilled', async () => {
          await page.getByTestId(`edit-rule-${existingRuleName}`).click();
          await expect(page.getByTestId('rule-form-container')).toBeVisible();
          await expect(
            page.getByTestId('rule-name').getByRole('textbox')
          ).toHaveValue(existingRuleName);
        });

        await test.step('Change the rule name', async () => {
          const ruleNameInput = page
            .getByTestId('rule-name')
            .getByRole('textbox');
          await ruleNameInput.clear();
          await ruleNameInput.fill(updatedRuleName);

          const patchPromise = page.waitForResponse(
            (r) =>
              r.url().includes('/api/v1/policies') &&
              r.request().method() === 'PATCH'
          );
          await page
            .getByTestId('rule-form-footer')
            .getByTestId('submit-btn')
            .click();
          const patchResponse = await patchPromise;
          expect(patchResponse.status()).toBe(200);
        });

        await test.step('Verify the updated rule row appears', async () => {
          await expect(
            page.getByTestId('policy-detail-container')
          ).toBeVisible();
          await expect(
            page.getByTestId(`rule-${updatedRuleName}`)
          ).toBeVisible();
          await expect(
            page.getByTestId(`rule-${existingRuleName}`)
          ).not.toBeVisible();
        });
      } finally {
        await policy.delete(apiContext);
        await afterAction();
      }
    });

    test('should delete a rule from a policy', async ({ page }) => {
      const extraRuleName = `Aa PW-Extra-Rule-${uuid()}`;
      const twoRules = [
        ...VIEW_ALL_RULE,
        {
          name: extraRuleName,
          resources: ['All'],
          operations: ['ViewAll'],
          effect: 'allow',
        },
      ];
      const policyId = uuid();
      const policy = new PolicyClass({
        name: `AaPW%Policy-${policyId}`,
        displayName: `AaPW Policy ${policyId}`,
        description: 'playwright for policy description',
      });

      await redirectToHomePage(page);
      const { apiContext, afterAction } = await getApiContext(page);
      await policy.create(apiContext, twoRules);
      await waitUntilAccessible(
        apiContext,
        `/api/v1/policies/name/${encodeURIComponent(policy.responseData.name)}`
      );

      await openAccessControlSettings(page);
      await navigateToPoliciesPanel(page);
      await navigateToPolicyDetail(page, policy.responseData.displayName);

      try {
        await test.step('Cancelling the confirmation keeps the rule', async () => {
          await page.getByTestId(`delete-rule-${extraRuleName}`).click();
          await expect(page.getByTestId('delete-rule-popover')).toBeVisible();
          await page.getByTestId('delete-rule-popover-cancel').click();
          await expect(page.getByTestId('delete-rule-popover')).toBeHidden();
          await expect(page.getByTestId(`rule-${extraRuleName}`)).toBeVisible();
        });

        await test.step('Click delete rule button and confirm', async () => {
          await page.getByTestId(`delete-rule-${extraRuleName}`).click();
          await expect(page.getByTestId('delete-rule-popover')).toBeVisible();
          const patchPromise = page.waitForResponse(
            (r) =>
              r.url().includes('/api/v1/policies') &&
              r.request().method() === 'PATCH'
          );
          await page.getByTestId('delete-rule-popover-confirm').click();
          const patchResponse = await patchPromise;
          expect(patchResponse.status()).toBe(200);
        });

        await test.step('Rule row is gone', async () => {
          await expect(
            page.getByTestId(`rule-${extraRuleName}`)
          ).not.toBeVisible();
        });
      } finally {
        await policy.delete(apiContext);
        await afterAction();
      }
    });

    test('should remove a role from a policy via Roles tab', async ({
      page,
    }) => {
      const policyId = uuid();
      const policy = new PolicyClass({
        name: `AaPW%Policy-${policyId}`,
        displayName: `AaPW Policy ${policyId}`,
        description: 'playwright for policy description',
      });
      const roleId = uuid();
      const role = new RolesClass({
        name: `AaPW%Roles-${roleId}`,
        displayName: `AaPW Roles ${roleId}`,
        description: 'playwright for roles description',
      });

      await redirectToHomePage(page);
      const { apiContext, afterAction } = await getApiContext(page);
      await policy.create(apiContext, VIEW_ALL_RULE);
      await waitUntilAccessible(
        apiContext,
        `/api/v1/policies/name/${encodeURIComponent(policy.responseData.name)}`
      );
      await role.create(apiContext, [
        policy.responseData.name,
        DEFAULT_POLICY_FQNS.dataConsumerPolicy,
      ]);
      await waitUntilAccessible(
        apiContext,
        `/api/v1/roles/name/${encodeURIComponent(role.responseData.name)}`
      );

      await openAccessControlSettings(page);
      await navigateToPoliciesPanel(page);
      await navigateToPolicyDetail(page, policy.responseData.displayName);
      await clickDetailTab(page, 'roles');

      try {
        await test.step('Role row is visible', async () => {
          await expect(
            page.getByTestId(role.responseData.displayName)
          ).toBeVisible();
        });

        await test.step('Click remove and confirm', async () => {
          await page
            .getByTestId(`remove-${role.responseData.displayName}`)
            .click();
          await expect(page.getByTestId('remove-entity-popover')).toBeVisible();
          const patchPromise = page.waitForResponse(
            (r) =>
              r.url().includes('/api/v1/roles') &&
              r.request().method() === 'PATCH'
          );
          await page.getByTestId('remove-entity-popover-confirm').click();
          const patchResponse = await patchPromise;
          expect(patchResponse.status()).toBe(200);
        });

        await test.step('Role row is gone', async () => {
          await expect(
            page.getByTestId(role.responseData.displayName)
          ).not.toBeVisible();
        });
      } finally {
        await role.delete(apiContext);
        await policy.delete(apiContext);
        await afterAction();
      }
    });

    test('should remove a team from a policy via Teams tab', async ({
      page,
    }) => {
      const policyId = uuid();
      const policy = new PolicyClass({
        name: `AaPW%Policy-${policyId}`,
        displayName: `AaPW Policy ${policyId}`,
        description: 'playwright for policy description',
      });

      await redirectToHomePage(page);
      const { apiContext, afterAction } = await getApiContext(page);
      await policy.create(apiContext, VIEW_ALL_RULE);
      await waitUntilAccessible(
        apiContext,
        `/api/v1/policies/name/${encodeURIComponent(policy.responseData.name)}`
      );

      const orgTeam = await apiContext
        .get(
          '/api/v1/teams/name/Organization?fields=id,name,displayName,policies'
        )
        .then((r) => r.json());

      // Link the policy to the Organization team by patching the team's policies.
      // The canonical direction: teams own their policy list so policy.teams is derived.
      const existingTeamPolicies: { id: string; type: string; name: string }[] =
        orgTeam.policies ?? [];
      const addPolicyOp =
        existingTeamPolicies.length === 0
          ? {
              op: 'add',
              path: '/policies',
              value: [
                {
                  id: policy.responseData.id,
                  type: 'policy',
                  name: policy.responseData.name,
                },
              ],
            }
          : {
              op: 'add',
              path: '/policies/-',
              value: {
                id: policy.responseData.id,
                type: 'policy',
                name: policy.responseData.name,
              },
            };
      await apiContext.patch(`/api/v1/teams/${orgTeam.id}`, {
        data: [addPolicyOp],
        headers: { 'Content-Type': 'application/json-patch+json' },
      });

      await openAccessControlSettings(page);
      await navigateToPoliciesPanel(page);
      await navigateToPolicyDetail(page, policy.responseData.displayName);
      await clickDetailTab(page, 'teams');

      try {
        await test.step('Team row is visible', async () => {
          await expect(page.getByTestId(orgTeam.name)).toBeVisible();
        });

        await test.step('Click remove and confirm', async () => {
          await page.getByTestId(`remove-${orgTeam.name}`).click();
          await expect(page.getByTestId('remove-entity-popover')).toBeVisible();
          const patchPromise = page.waitForResponse(
            (r) =>
              r.url().includes('/api/v1/teams') &&
              r.request().method() === 'PATCH'
          );
          await page.getByTestId('remove-entity-popover-confirm').click();
          const patchResponse = await patchPromise;
          expect(patchResponse.status()).toBe(200);
        });

        await test.step('Team row is gone', async () => {
          await expect(page.getByTestId(orgTeam.name)).not.toBeVisible();
        });
      } finally {
        await policy.delete(apiContext);
        await afterAction();
      }
    });

    test('should delete a policy from the policies list table', async ({
      page,
    }) => {
      const policyId = uuid();
      const policy = new PolicyClass({
        name: `AaPW%Policy-${policyId}`,
        displayName: `AaPW Policy ${policyId}`,
        description: 'playwright for policy description',
      });

      await redirectToHomePage(page);
      const { apiContext, afterAction } = await getApiContext(page);
      await policy.create(apiContext, VIEW_ALL_RULE);
      await waitUntilAccessible(
        apiContext,
        `/api/v1/policies/name/${encodeURIComponent(policy.responseData.name)}`
      );

      await openAccessControlSettings(page);
      await navigateToPoliciesPanel(page);

      const policyName = policy.responseData.displayName;
      const policiesContainer = page.getByTestId('policies-list-container');

      await test.step('Find policy row via pagination and click delete', async () => {
        const policyRow = policiesContainer.getByTestId(`policy-${policyName}`);
        await getElementWithPagination(
          page,
          policyRow,
          false,
          50,
          policiesContainer
        );
        await policyRow.getByTestId(`delete-action-${policyName}`).click();
        await expect(page.getByTestId('delete-policy-popover')).toBeVisible();
      });

      await test.step('Confirm deletion and verify toast', async () => {
        const deletePromise = page.waitForResponse(
          (r) =>
            r.url().includes('/api/v1/policies') &&
            r.request().method() === 'DELETE'
        );
        await page.getByTestId('delete-policy-popover-confirm').click();
        const deleteResponse = await deletePromise;
        expect(deleteResponse.status()).toBe(200);
        await toastNotification(page, /successfully/i);
      });

      await afterAction();
    });

    test('should delete a policy from the policy detail header', async ({
      page,
    }) => {
      const policyId = uuid();
      const policy = new PolicyClass({
        name: `AaPW%Policy-${policyId}`,
        displayName: `AaPW Policy ${policyId}`,
        description: 'playwright for policy description',
      });

      await redirectToHomePage(page);
      const { apiContext, afterAction } = await getApiContext(page);
      await policy.create(apiContext, VIEW_ALL_RULE);
      await waitUntilAccessible(
        apiContext,
        `/api/v1/policies/name/${encodeURIComponent(policy.responseData.name)}`
      );

      await openAccessControlSettings(page);
      await navigateToPoliciesPanel(page);
      await navigateToPolicyDetail(page, policy.responseData.displayName);

      await test.step('Click delete policy button in header', async () => {
        await page.getByTestId('delete-policy-btn').click();
        await expect(page.getByTestId('delete-policy-popover')).toBeVisible();
      });

      await test.step('Confirm deletion and verify navigation back to list', async () => {
        const deletePromise = page.waitForResponse(
          (r) =>
            r.url().includes('/api/v1/policies') &&
            r.request().method() === 'DELETE'
        );
        await page.getByTestId('delete-policy-popover-confirm').click();
        const deleteResponse = await deletePromise;
        expect(deleteResponse.status()).toBe(200);
        await page
          .getByTestId('policies-list-container')
          .waitFor({ state: 'visible' });
      });

      await afterAction();
    });
  }
);

test.describe(
  'Access Control Settings — Permission Debugger',
  ACCESS_CONTROL_MIGRATED_DETAILS,
  () => {
    test('should render debugger, load user permissions, evaluate and show result', async ({
      page,
    }) => {
      await openAccessControlSettings(page);
      await page.getByTestId('access-control-card-permission-debugger').click();
      await page
        .getByTestId('admin-permission-debugger')
        .waitFor({ state: 'visible' });

      await test.step('Evaluate button is hidden until a user is selected', async () => {
        await expect(
          page.getByTestId('evaluate-permission-button')
        ).not.toBeVisible();
      });

      await test.step('Select a user and wait for permissions to load', async () => {
        const permissionsPromise = page.waitForResponse((r) =>
          r.url().includes('/api/v1/permissions/debug')
        );
        // ComboBox has no data-testid — locate by placeholder text
        const userCombobox = page.getByPlaceholder(/search.*user/i);
        await userCombobox.fill('admin');
        await page.getByRole('option', { name: /admin/i }).click();
        await permissionsPromise;
      });

      await test.step('Evaluate button is now visible', async () => {
        await expect(
          page.getByTestId('evaluate-permission-button')
        ).toBeVisible();
      });

      await test.step('User permissions card is visible with the selected username', async () => {
        const debugger_ = page.getByTestId('admin-permission-debugger');
        await expect(debugger_).toContainText('admin');
      });

      await test.step('Select resource (table) and operation (ViewAll)', async () => {
        const debugger_ = page.getByTestId('admin-permission-debugger');
        // Resource Select — trigger identified by its placeholder label
        await debugger_
          .getByRole('button', { name: /select.*resource/i })
          .click();
        await page.getByRole('option', { name: 'table' }).click();

        // Operation Select
        await debugger_
          .getByRole('button', { name: /select.*operation/i })
          .click();
        await page.getByRole('option', { name: 'ViewAll' }).click();
      });

      await test.step('Click Evaluate and wait for API response', async () => {
        const evaluatePromise = page.waitForResponse((r) =>
          r.url().includes('/api/v1/permissions/debug/evaluate')
        );
        await page.getByTestId('evaluate-permission-button').click();
        await evaluatePromise;
      });

      await test.step('Evaluation result card is visible with decision', async () => {
        await expect(page.getByTestId('evaluation-result')).toBeVisible();
        await expect(page.getByTestId('evaluation-result')).toContainText(
          /allowed|denied/i
        );
      });

      await test.step('Summary stats are shown in the result card', async () => {
        const resultCard = page.getByTestId('evaluation-result');
        await expect(resultCard).toContainText(/policies.*evaluated/i);
        await expect(resultCard).toContainText(/rules.*evaluated/i);
      });

      await test.step('At least one evaluation step is listed', async () => {
        await expect(page.getByTestId('evaluation-result')).toContainText(
          /step 1/i
        );
      });
    });
  }
);

test.describe(
  'Access Control Settings — Audit Logs',
  ACCESS_CONTROL_MIGRATED_DETAILS,
  () => {
    test('should render audit logs with search, filters, and export', async ({
      page,
    }) => {
      // Hoist the initial-load listener before navigation so we don't miss it.
      const initialLoadPromise = page.waitForResponse(
        (r) =>
          r.url().includes('/api/v1/audit/logs') && !r.url().includes('/export')
      );
      await openAccessControlSettings(page);
      await page.getByTestId('access-control-card-audit-logs').click();
      await page.getByTestId('audit-logs-page').waitFor({ state: 'visible' });
      await initialLoadPromise;
      await waitForAllLoadersToDisappear(page);

      await test.step('Audit log search input accepts input and triggers API', async () => {
        const searchInput = page.getByTestId('audit-log-search');
        await expect(searchInput).toBeVisible();

        const searchPromise = page.waitForResponse(
          (r) =>
            r.url().includes('/api/v1/audit/logs') &&
            !r.url().includes('/export')
        );
        await searchInput.fill('admin');
        await searchPromise;
        await expect(searchInput).toHaveValue('admin');

        const clearPromise = page.waitForResponse(
          (r) =>
            r.url().includes('/api/v1/audit/logs') &&
            !r.url().includes('/export')
        );
        await searchInput.clear();
        await clearPromise;
        await expect(searchInput).toHaveValue('');
      });

      await test.step('Entity-type filter chips appear and API is called', async () => {
        const filterContainer = page.getByTestId('audit-log-filters');
        await expect(filterContainer).toBeVisible();

        // Open the Entity Type dropdown — SearchDropdown renders a button with the label
        const entityTypeFilterPromise = page.waitForResponse(
          (r) =>
            r.url().includes('/api/v1/audit/logs') &&
            r.url().includes('entityType=table')
        );
        await filterContainer
          .getByRole('button', { name: /entity.type/i })
          .click();
        await page.getByTestId('table').getByText('Table').click();
        await entityTypeFilterPromise;

        // Filter chip for entity type should now be visible
        await expect(page.getByTestId('filter-chip-entityType')).toBeVisible();

        // Remove the filter chip and verify it disappears
        const removeFilterPromise = page.waitForResponse(
          (r) =>
            r.url().includes('/api/v1/audit/logs') &&
            !r.url().includes('/export')
        );
        await page.getByTestId('remove-filter-entityType').click();
        await removeFilterPromise;
        await expect(
          page.getByTestId('filter-chip-entityType')
        ).not.toBeVisible();
      });

      await test.step('Clear-all filters button works and triggers API', async () => {
        // Apply a search term first so there is something to clear
        const applyPromise = page.waitForResponse(
          (r) =>
            r.url().includes('/api/v1/audit/logs') &&
            !r.url().includes('/export')
        );
        await page.getByTestId('audit-log-search').fill('test');
        await applyPromise;

        // Now clear everything
        const clearAllPromise = page.waitForResponse(
          (r) =>
            r.url().includes('/api/v1/audit/logs') &&
            !r.url().includes('/export')
        );
        await page.getByTestId('clear-filters').click();
        await clearAllPromise;

        await expect(
          page.getByTestId('filter-selection-container')
        ).not.toBeVisible();
      });

      await test.step('Export opens a popover with required elements', async () => {
        const exportBtn = page.getByTestId('export-audit-logs-button');
        await exportBtn.waitFor({ state: 'visible' });
        await exportBtn.click();
        await expect(
          page.getByTestId('export-audit-logs-popover')
        ).toBeVisible();

        // Date range picker must be present
        await expect(
          page.getByTestId('export-date-range-picker')
        ).toBeVisible();

        // Export (confirm) button must be disabled until a date range is selected
        await expect(
          page.getByTestId('export-audit-logs-popover-confirm')
        ).toBeDisabled();
      });

      await test.step('Selecting a date range enables the export button and triggers export API', async () => {
        // Open the calendar
        await page
          .getByTestId('export-date-range-picker')
          .getByRole('button', { name: 'Calendar Date range picker' })
          .click();

        // Pick Sep 1 (start) and Sep 5 (end) — both are in the past relative to
        // the test run date of 2026-09-11 so they will never be disabled.
        await page.getByRole('button', { name: 'Today', exact: true }).click();
        await page.getByRole('button', { name: 'Apply' }).click();

        // Export button should now be enabled
        const exportConfirm = page.getByTestId(
          'export-audit-logs-popover-confirm'
        );
        await expect(exportConfirm).toBeEnabled();

        // Click export and wait for the export-job creation API call
        const exportPromise = page.waitForResponse((r) =>
          r.url().includes('/api/v1/audit/logs/export')
        );
        await exportConfirm.click();
        await exportPromise;
      });
    });
  }
);
