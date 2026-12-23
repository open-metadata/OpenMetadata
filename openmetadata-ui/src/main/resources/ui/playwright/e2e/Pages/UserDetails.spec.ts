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
import { Domain } from '../../support/domain/Domain';
import { expect, test as base } from '../../support/fixtures/base';
import { TeamClass } from '../../support/team/TeamClass';
import { AdminClass } from '../../support/user/AdminClass';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import { uuid } from '../../utils/common';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import { visitUserProfilePage } from '../../utils/user';
import {
  redirectToUserPage,
  selectTeamInPicker,
} from '../../utils/userDetails';

const user1 = new UserClass();
const user3 = new UserClass();
const admin = new AdminClass();
const domain = new Domain();
const team = new TeamClass({
  name: `a-new-team-${uuid()}`,
  displayName: `A New Team ${uuid()}`,
  description: 'playwright team description',
  teamType: 'Group',
});

// Create 2 page and authenticate 1 with admin and another with normal user
const test = base.extend<{
  adminPage: Page;
  userPage: Page;
}>({
  adminPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await admin.signIn(page);
    await use(page);
    await page.close();
  },
  userPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await user1.signIn(page);
    await use(page);
    await page.close();
  },
});

test.describe('User with different Roles', () => {
  test.beforeAll('Setup pre-requests', async ({ browser }) => {
    const { afterAction, apiContext } = await performAdminLogin(browser);

    await user1.create(apiContext);
    await user3.create(apiContext);

    await team.create(apiContext);
    await domain.create(apiContext);

    await afterAction();
  });

  test.afterAll(async ({ browser }) => {
    const { afterAction, apiContext } = await performAdminLogin(browser);

    await user1.delete(apiContext);
    await user3.delete(apiContext);
    await team.delete(apiContext);
    await domain.delete(apiContext);

    await afterAction();
  });

  test('Admin user can edit teams from the user profile', async ({
    adminPage,
  }) => {
    test.slow();
    await visitUserProfilePage(adminPage, user1.getUserName());

    // Check if the avatar is visible
    await expect(adminPage.getByTestId('user-profile-teams')).toBeVisible();

    const teamsListResponse = adminPage.waitForResponse(
      (response) =>
        response.url().includes('/api/v1/teams/hierarchy') &&
        response.request().method() === 'GET'
    );

    await adminPage.getByTestId('edit-teams-button').click();
    await teamsListResponse;

    await selectTeamInPicker(adminPage, team.responseData.displayName);

    const saveTeamsResponse = adminPage.waitForResponse(
      (response) =>
        response.url().includes('/api/v1/users/') &&
        response.request().method() === 'PATCH'
    );

    await adminPage.getByTestId('teams-edit-save-btn').click();
    await saveTeamsResponse;
    await expect(adminPage.getByTestId('user-profile-teams')).toContainText(
      team.responseData.displayName ?? team.data.displayName
    );
  });

  test('Create team with domain and verify visibility of inherited domain in user profile after team removal', async ({
    adminPage,
  }) => {
    test.slow();

    await visitUserProfilePage(adminPage, user3.getUserName());

    await expect(adminPage.getByTestId('user-profile-teams')).toBeVisible();

    await adminPage.getByTestId('edit-teams-button').click();

    await expect(adminPage.getByTestId('team-select')).toBeVisible();

    await selectTeamInPicker(adminPage, team.responseData.displayName);

    const updateTeamsResponse = adminPage.waitForResponse(
      (response) =>
        response.url().includes('/api/v1/users/') &&
        response.request().method() === 'PATCH'
    );

    await adminPage.getByTestId('teams-edit-save-btn').click();

    await updateTeamsResponse;

    await expect(adminPage.getByTestId('user-profile-teams')).toContainText(
      team.responseData.displayName
    );

    await adminPage.getByText(team.responseData.displayName).first().click();

    const domainResponse = adminPage.waitForResponse((response) =>
      response.url().includes('/api/v1/domains/hierarchy')
    );

    await adminPage.getByTestId('add-domain').click();

    await domainResponse;
    await adminPage
      .getByTestId('domain-selectable-tree-search')
      .waitFor({ state: 'visible' });

    const searchDomain = adminPage.waitForResponse(
      `/api/v1/search/query?q=*${encodeURIComponent(
        domain.responseData.displayName
      )}**`
    );

    await adminPage
      .getByTestId('domain-selectable-tree-search')
      .fill(domain.responseData.displayName);
    await searchDomain;
    await adminPage
      .getByTestId('domain-selectable-tree-popover')
      .getByText(domain.responseData.displayName)
      .click();

    const teamsResponse = adminPage.waitForResponse(
      (response) =>
        response.url().includes('/api/v1/teams/') &&
        response.request().method() === 'PATCH'
    );

    await adminPage.getByTestId('update-btn').click();

    await teamsResponse;

    await visitUserProfilePage(adminPage, user3.getUserName());

    // Wait for the team to be visible in the teams section
    await waitForAllLoadersToDisappear(adminPage);

    await adminPage
      .getByTestId('user-profile-teams')
      .getByText(team.responseData.displayName)
      .waitFor({ state: 'visible' });

    await expect(adminPage.getByTestId('user-profile-teams')).toContainText(
      team.responseData.displayName
    );

    await expect(
      adminPage.locator('[data-testid="header-domain-container"]')
    ).toContainText(domain.responseData.displayName);

    const teamsListResponse = adminPage.waitForResponse(
      (response) =>
        response.url().includes('/api/v1/teams/hierarchy') &&
        response.request().method() === 'GET'
    );

    await adminPage.getByTestId('edit-teams-button').click();

    await teamsListResponse;

    await selectTeamInPicker(adminPage, team.responseData.displayName);

    const userProfileResponse = adminPage.waitForResponse((response) =>
      response.url().includes('/api/v1/users/')
    );

    // eslint-disable-next-line playwright/no-force-option -- element obscured by overlay
    await adminPage.getByTestId('teams-edit-save-btn').click({ force: true });

    await userProfileResponse;

    await expect(
      adminPage.locator('[data-testid="header-domain-container"]')
    ).not.toContainText(domain.responseData.displayName);
  });

  test('Admin user can assign and remove domain from a user', async ({
    adminPage,
  }) => {
    test.slow();

    await visitUserProfilePage(adminPage, user3.getUserName());

    // Step 1: Assign domain to user
    // Verify the domain edit trigger is visible
    await expect(adminPage.getByTestId('add-domain')).toBeVisible();

    // Open the domain picker
    await adminPage.getByTestId('add-domain').click();

    // Wait for the picker search field to be ready
    await adminPage
      .getByTestId('domain-selectable-tree-search')
      .waitFor({ state: 'visible' });

    // Search for the domain
    const searchPromise = adminPage.waitForResponse(
      `/api/v1/search/query?q=*${encodeURIComponent(
        domain.responseData.displayName
      )}**`
    );
    await adminPage
      .getByTestId('domain-selectable-tree-search')
      .fill(domain.responseData.displayName);

    await searchPromise;

    // Click on the domain in the tree
    await adminPage
      .getByTestId('domain-selectable-tree-popover')
      .getByText(domain.responseData.displayName)
      .click();

    // Apply the staged selection to assign the domain
    const assignDomainResponse = adminPage.waitForResponse(
      (response) =>
        response.url().includes('/api/v1/users/') &&
        response.request().method() === 'PATCH'
    );

    await adminPage.getByTestId('update-btn').click();

    await assignDomainResponse;

    // Verify domain is assigned and visible in user profile
    await expect(
      adminPage.locator('[data-testid="header-domain-container"]')
    ).toContainText(domain.responseData.displayName);

    // Verify domain link is clickable
    await expect(
      adminPage
        .getByTestId('header-domain-container')
        .getByRole('link', { name: domain.responseData.displayName })
    ).toBeVisible();

    // Step 2: Remove domain from user
    // Open the domain picker
    await adminPage.getByTestId('add-domain').click();

    // Wait for the picker search field to be ready
    await adminPage
      .getByTestId('domain-selectable-tree-search')
      .waitFor({ state: 'visible' });

    // Search for the domain
    const searchPromise2 = adminPage.waitForResponse(
      `/api/v1/search/query?q=*${encodeURIComponent(
        domain.responseData.displayName
      )}**`
    );
    await adminPage
      .getByTestId('domain-selectable-tree-search')
      .fill(domain.responseData.displayName);

    await searchPromise2;

    // Click on the domain in the tree to deselect it
    await adminPage
      .getByTestId('domain-selectable-tree-popover')
      .getByText(domain.responseData.displayName)
      .click();

    // Apply the staged (now empty) selection to remove the domain
    const removeDomainResponse = adminPage.waitForResponse(
      (response) =>
        response.url().includes('/api/v1/users/') &&
        response.request().method() === 'PATCH'
    );

    await adminPage.getByTestId('update-btn').click();

    await removeDomainResponse;

    // Verify domain is removed
    await expect(
      adminPage
        .getByTestId('header-domain-container')
        .getByRole('link', { name: domain.responseData.displayName })
    ).not.toBeVisible();
  });

  test('Admin user can get all the roles hierarchy and edit roles', async ({
    adminPage,
  }) => {
    await visitUserProfilePage(adminPage, user3.getUserName());

    await expect(adminPage.getByTestId('user-profile-roles')).toBeVisible();

    const initialRolesResponse = adminPage.waitForResponse(
      '/api/v1/roles/search?*'
    );
    await adminPage.getByTestId('edit-roles-button').click();
    await initialRolesResponse;

    await expect(
      adminPage.getByTestId('profile-edit-roles-select')
    ).toBeVisible();

    await adminPage.getByRole('listbox').waitFor({ state: 'visible' });

    const applicationRolesResponse = adminPage.waitForResponse(
      '/api/v1/roles/search?*'
    );
    await adminPage
      .getByTestId('profile-edit-roles-select')
      .getByRole('combobox')
      .fill('Application');
    await applicationRolesResponse;
    await adminPage
      .getByRole('option', { name: 'Application bot role', exact: true })
      .click();

    await adminPage.keyboard.press('Escape');

    await adminPage.getByRole('listbox').waitFor({ state: 'hidden' });

    const saveTeamsResponse = adminPage.waitForResponse(
      (response) =>
        response.url().includes('/api/v1/users/') &&
        response.request().method() === 'PATCH'
    );
    await adminPage.getByTestId('user-profile-edit-roles-save-button').click();
    await saveTeamsResponse;

    await expect(adminPage.getByTestId('user-profile-roles')).toContainText(
      'Application bot role'
    );
  });

  test('Non admin user should not be able to edit the persona or roles', async ({
    userPage,
  }) => {
    await redirectToUserPage(userPage);

    await expect(userPage.getByTestId('persona-details-card')).toBeVisible();
    await expect(
      userPage
        .getByTestId('persona-details-card')
        .getByTestId('edit-user-persona')
    ).not.toBeVisible();
    await expect(userPage.getByTestId('user-profile-roles')).toBeVisible();
    await expect(userPage.getByTestId('edit-roles-button')).not.toBeVisible();
  });
});
