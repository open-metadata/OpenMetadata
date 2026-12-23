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
import {
  DEFAULT_POLICIES,
  DEFAULT_POLICY_FQNS,
  VIEW_ALL_RULE,
} from '../../constant/permission';
import { PolicyClass } from '../../support/access-control/PoliciesClass';
import { RolesClass } from '../../support/access-control/RolesClass';
import { expect, test } from '../../support/fixtures/base';
import { TeamClass } from '../../support/team/TeamClass';
import { UserClass } from '../../support/user/UserClass';
import {
  clickDetailTab,
  navigateToPoliciesPanel,
  navigateToPolicyDetail,
  navigateToRoleDetail,
  navigateToRolesPanel,
  openAccessControlSettings,
  waitUntilAccessible,
} from '../../utils/accessControl';
import {
  getApiContext,
  redirectToHomePage,
  toastNotification,
  uuid,
} from '../../utils/common';
import { getElementWithPagination } from '../../utils/roles';

test.use({ storageState: 'playwright/.auth/admin.json' });

test.describe(
  'Access Control Settings — Roles',
  PLAYWRIGHT_BASIC_TEST_TAG_OBJ,
  () => {
    test('should create a role via the UI and verify via toast', async ({
      page,
    }) => {
      const roleName = `Aa PW-AC-Role-${uuid()}`;

      // Navigate first so IndexedDB is populated before getApiContext
      await openAccessControlSettings(page);
      await navigateToRolesPanel(page);

      const { apiContext, afterAction } = await getApiContext(page);
      let roleId: string | undefined;

      try {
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
          await apiContext
            .delete(`/api/v1/roles/${roleId}?hardDelete=true&recursive=true`)
            .catch(() => undefined);
        }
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
      try {
        await role.create(apiContext, [DEFAULT_POLICY_FQNS.dataConsumerPolicy]);
        await waitUntilAccessible(
          apiContext,
          `/api/v1/roles/name/${encodeURIComponent(role.responseData.name)}`
        );

        await openAccessControlSettings(page);
        await navigateToRolesPanel(page);
        await navigateToRoleDetail(page, role.responseData.displayName);

        const updatedDescription = `Updated description ${uuid()}`;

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
        await role.delete(apiContext).catch(() => undefined);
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
      try {
        await role.create(apiContext, [DEFAULT_POLICY_FQNS.dataConsumerPolicy]);
        await waitUntilAccessible(
          apiContext,
          `/api/v1/roles/name/${encodeURIComponent(role.responseData.name)}`
        );

        const newDisplayName = `Renamed Role ${uuid()}`;

        await openAccessControlSettings(page);
        await navigateToRolesPanel(page);
        await navigateToRoleDetail(page, role.responseData.displayName);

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
        await role.delete(apiContext).catch(() => undefined);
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
      try {
        await role.create(apiContext, [DEFAULT_POLICY_FQNS.dataConsumerPolicy]);
        await waitUntilAccessible(
          apiContext,
          `/api/v1/roles/name/${encodeURIComponent(role.responseData.name)}`
        );

        await openAccessControlSettings(page);
        await navigateToRolesPanel(page);
        await navigateToRoleDetail(page, role.responseData.displayName);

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
        await role.delete(apiContext).catch(() => undefined);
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
      try {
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
        await role.delete(apiContext).catch(() => undefined);
        await policyToRemove.delete(apiContext).catch(() => undefined);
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
      // Use a dedicated test user instead of admin to avoid mutating the shared
      // admin account while other specs run in parallel.
      const testUser = new UserClass();

      try {
        await role.create(apiContext, [DEFAULT_POLICY_FQNS.dataConsumerPolicy]);
        await waitUntilAccessible(
          apiContext,
          `/api/v1/roles/name/${encodeURIComponent(role.responseData.name)}`
        );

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
        await testUser.delete(apiContext).catch(() => undefined);
        await role.delete(apiContext).catch(() => undefined);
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
      try {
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
      } finally {
        // Already gone when the UI delete worked; a 404 is tolerated.
        await role.delete(apiContext).catch(() => undefined);
        await afterAction();
      }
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
      try {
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
      } finally {
        // Already gone when the UI delete worked; a 404 is tolerated.
        await role.delete(apiContext).catch(() => undefined);
        await afterAction();
      }
    });
  }
);

test.describe(
  'Access Control Settings — Policies',
  PLAYWRIGHT_BASIC_TEST_TAG_OBJ,
  () => {
    test('should create a policy via the UI and verify via toast', async ({
      page,
    }) => {
      const policyName = `Aa PW-AC-Policy-${uuid()}`;
      const ruleName = `Aa PW-Rule-${uuid()}`;

      await openAccessControlSettings(page);
      await navigateToPoliciesPanel(page);

      const { apiContext, afterAction } = await getApiContext(page);
      let createdPolicyId: string | undefined;

      try {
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
          await page
            .getByTestId('rule-name')
            .getByRole('textbox')
            .fill(ruleName);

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
          await apiContext
            .delete(
              `/api/v1/policies/${createdPolicyId}?hardDelete=true&recursive=true`
            )
            .catch(() => undefined);
        }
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
      try {
        await policy.create(apiContext, VIEW_ALL_RULE);
        await waitUntilAccessible(
          apiContext,
          `/api/v1/policies/name/${encodeURIComponent(
            policy.responseData.name
          )}`
        );

        const updatedDescription = `Updated description ${uuid()}`;

        await openAccessControlSettings(page);
        await navigateToPoliciesPanel(page);
        await navigateToPolicyDetail(page, policy.responseData.displayName);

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
        await policy.delete(apiContext).catch(() => undefined);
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
      try {
        await policy.create(apiContext, VIEW_ALL_RULE);
        await waitUntilAccessible(
          apiContext,
          `/api/v1/policies/name/${encodeURIComponent(
            policy.responseData.name
          )}`
        );

        const newDisplayName = `Renamed Policy ${uuid()}`;

        await openAccessControlSettings(page);
        await navigateToPoliciesPanel(page);
        await navigateToPolicyDetail(page, policy.responseData.displayName);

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
        await policy.delete(apiContext).catch(() => undefined);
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
      try {
        // Seed with a rule — the API requires at least one rule at creation time.
        await policy.create(apiContext, VIEW_ALL_RULE);
        await waitUntilAccessible(
          apiContext,
          `/api/v1/policies/name/${encodeURIComponent(
            policy.responseData.name
          )}`
        );

        const newRuleName = `Aa PW-Rule-${uuid()}`;

        await openAccessControlSettings(page);
        await navigateToPoliciesPanel(page);
        await navigateToPolicyDetail(page, policy.responseData.displayName);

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
        await policy.delete(apiContext).catch(() => undefined);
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
      try {
        await policy.create(apiContext, VIEW_ALL_RULE);
        await waitUntilAccessible(
          apiContext,
          `/api/v1/policies/name/${encodeURIComponent(
            policy.responseData.name
          )}`
        );

        const existingRuleName = VIEW_ALL_RULE[0].name;
        const updatedRuleName = `${existingRuleName}-Updated`;

        await openAccessControlSettings(page);
        await navigateToPoliciesPanel(page);
        await navigateToPolicyDetail(page, policy.responseData.displayName);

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
        await policy.delete(apiContext).catch(() => undefined);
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
      try {
        await policy.create(apiContext, twoRules);
        await waitUntilAccessible(
          apiContext,
          `/api/v1/policies/name/${encodeURIComponent(
            policy.responseData.name
          )}`
        );

        await openAccessControlSettings(page);
        await navigateToPoliciesPanel(page);
        await navigateToPolicyDetail(page, policy.responseData.displayName);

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
        await policy.delete(apiContext).catch(() => undefined);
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
      try {
        await policy.create(apiContext, VIEW_ALL_RULE);
        await waitUntilAccessible(
          apiContext,
          `/api/v1/policies/name/${encodeURIComponent(
            policy.responseData.name
          )}`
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
        await role.delete(apiContext).catch(() => undefined);
        await policy.delete(apiContext).catch(() => undefined);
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
      const team = new TeamClass();

      await redirectToHomePage(page);
      const { apiContext, afterAction } = await getApiContext(page);
      try {
        await policy.create(apiContext, VIEW_ALL_RULE);
        await waitUntilAccessible(
          apiContext,
          `/api/v1/policies/name/${encodeURIComponent(
            policy.responseData.name
          )}`
        );

        // A throwaway team, not Organization: a ViewAll policy on Organization
        // would reach every user on the server while the test runs.
        team.data.policies = [policy.responseData.id].filter(
          Boolean
        ) as string[];
        await team.create(apiContext);

        await openAccessControlSettings(page);
        await navigateToPoliciesPanel(page);
        await navigateToPolicyDetail(page, policy.responseData.displayName);
        await clickDetailTab(page, 'teams');

        await test.step('Team row is visible', async () => {
          await expect(
            page.getByTestId(team.responseData.displayName)
          ).toBeVisible();
        });

        await test.step('Click remove and confirm', async () => {
          await page
            .getByTestId(`remove-${team.responseData.displayName}`)
            .click();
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
          await expect(
            page.getByTestId(team.responseData.displayName)
          ).not.toBeVisible();
        });
      } finally {
        await team.delete(apiContext).catch(() => undefined);
        await policy.delete(apiContext).catch(() => undefined);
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
      try {
        await policy.create(apiContext, VIEW_ALL_RULE);
        await waitUntilAccessible(
          apiContext,
          `/api/v1/policies/name/${encodeURIComponent(
            policy.responseData.name
          )}`
        );

        await openAccessControlSettings(page);
        await navigateToPoliciesPanel(page);

        const policyName = policy.responseData.displayName;
        const policiesContainer = page.getByTestId('policies-list-container');

        await test.step('Find policy row via pagination and click delete', async () => {
          const policyRow = policiesContainer.getByTestId(
            `policy-${policyName}`
          );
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
      } finally {
        // Already gone when the UI delete worked; a 404 is tolerated.
        await policy.delete(apiContext).catch(() => undefined);
        await afterAction();
      }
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
      try {
        await policy.create(apiContext, VIEW_ALL_RULE);
        await waitUntilAccessible(
          apiContext,
          `/api/v1/policies/name/${encodeURIComponent(
            policy.responseData.name
          )}`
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
      } finally {
        // Already gone when the UI delete worked; a 404 is tolerated.
        await policy.delete(apiContext).catch(() => undefined);
        await afterAction();
      }
    });
  }
);
