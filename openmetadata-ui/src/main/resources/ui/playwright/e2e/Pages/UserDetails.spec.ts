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
import { migratedTo } from '../../constant/migration';
import { Domain } from '../../support/domain/Domain';
import { SubDomain } from '../../support/domain/SubDomain';
import { TableClass } from '../../support/entity/TableClass';
import { expect, test as base } from '../../support/fixtures/base';
import { TeamClass } from '../../support/team/TeamClass';
import { AdminClass } from '../../support/user/AdminClass';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import { getApiContext, uuid } from '../../utils/common';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import { visitUserProfilePage } from '../../utils/user';
import {
  redirectToUserPage,
  selectTeamInPicker,
} from '../../utils/userDetails';

const user1 = new UserClass();
const user2 = new UserClass();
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
    await user2.create(apiContext);
    await user3.create(apiContext);

    await team.create(apiContext);
    await domain.create(apiContext);

    await afterAction();
  });

  test.afterAll(async ({ browser }) => {
    const { afterAction, apiContext } = await performAdminLogin(browser);

    await user1.delete(apiContext);
    await user2.delete(apiContext);
    await user3.delete(apiContext);
    await team.delete(apiContext);
    await domain.delete(apiContext);

    await afterAction();
  });

  test(
    'Admin user can edit teams from the user profile',
    migratedTo.split(
      'src/test/browser/users/UserDetails.browser.test.tsx',
      'UserResourceIT#test_updateUserTeams'
    ),
    async ({ adminPage }) => {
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
    }
  );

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

  test(
    'User can search for a domain',
    migratedTo.browser('src/test/browser/users/UserDetails.browser.test.tsx'),
    async ({ adminPage }) => {
      await redirectToUserPage(adminPage);

      await expect(adminPage.getByTestId('add-domain')).toBeVisible();

      await adminPage.getByTestId('add-domain').click();

      await adminPage
        .getByTestId('domain-selectable-tree-search')
        .waitFor({ state: 'visible' });

      const searchPromise = adminPage.waitForResponse(
        '/api/v1/search/query?q=*'
      );
      await adminPage
        .getByTestId('domain-selectable-tree-search')
        .fill(domain.responseData.displayName);

      await searchPromise;

      await expect(
        adminPage.getByTestId('domain-selectable-tree-popover')
      ).toContainText(domain.responseData.displayName);
    }
  );

  test(
    'Admin user can assign and remove domain from a user',
    migratedTo.split(
      'src/test/browser/users/UserDetails.browser.test.tsx',
      'UserResourceIT#test_removingOwnDomainAlsoGivenByTeamDropsIt'
    ),
    async ({ adminPage }) => {
      test.slow();

      await redirectToUserPage(adminPage);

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
    }
  );

  test(
    'Subdomain is visible when expanding parent domain in tree',
    migratedTo.browser('src/test/browser/users/UserDetails.browser.test.tsx'),
    async ({ adminPage }) => {
      const { apiContext } = await getApiContext(adminPage);

      // Create a subdomain for testing
      const subdomain = new SubDomain(domain);
      await subdomain.create(apiContext);

      await redirectToUserPage(adminPage);

      // Open the domain picker
      await adminPage.getByTestId('add-domain').click();

      // Wait for the picker search field to be ready
      await adminPage
        .getByTestId('domain-selectable-tree-search')
        .waitFor({ state: 'visible' });

      const popover = adminPage.getByTestId('domain-selectable-tree-popover');
      const parentNode = adminPage.getByTestId(
        `tree-node-${domain.responseData.fullyQualifiedName}`
      );
      const childNode = adminPage.getByTestId(
        `tree-node-${subdomain.responseData.fullyQualifiedName}`
      );

      // Expand the parent so its sub-domains lazy-load. This is the only test that
      // exercises node expansion, so it must not be replaced by a search.
      await parentNode.waitFor({ state: 'visible' });
      await expect(childNode).toHaveCount(0);

      const childrenPromise = adminPage.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/domains') &&
          response.request().method() === 'GET'
      );
      // The expand button is a sibling of the node's content div, not a child —
      // Tree.ItemContent renders [expand-btn][icon][tree-node-*] in one row.
      await parentNode
        .locator('xpath=..')
        .getByTestId('tree-expand-btn')
        .click();
      await childrenPromise;

      await expect(childNode).toBeVisible();
      await expect(childNode).toContainText(
        subdomain.responseData.displayName ?? subdomain.responseData.name
      );

      // The server-side domain search also returns sub-domains directly.
      const searchPromise2 = adminPage.waitForResponse(
        `/api/v1/search/query?q=*${encodeURIComponent(
          subdomain.responseData.displayName
        )}**`
      );
      await adminPage
        .getByTestId('domain-selectable-tree-search')
        .fill(subdomain.responseData.displayName);

      await searchPromise2;

      await expect(
        popover.getByText(subdomain.responseData.displayName)
      ).toBeVisible();

      // Close the dropdown
      await adminPage.keyboard.press('Escape');

      // Cleanup: delete the subdomain
      await subdomain.delete(apiContext);
    }
  );

  test(
    'Admin user can get all the roles hierarchy and edit roles',
    migratedTo.split(
      'src/test/browser/users/UserDetails.browser.test.tsx',
      'UserResourceIT#test_updateUserRoles'
    ),
    async ({ adminPage }) => {
      await redirectToUserPage(adminPage);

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
      await adminPage
        .getByTestId('user-profile-edit-roles-save-button')
        .click();
      await saveTeamsResponse;

      await expect(adminPage.getByTestId('user-profile-roles')).toContainText(
        'Application bot role'
      );
    }
  );

  test(
    'Non admin user should be able to edit display name and description on own profile',
    migratedTo.browser('src/test/browser/users/UserProfile.browser.test.tsx'),
    async ({ userPage }) => {
      await redirectToUserPage(userPage);

      // Check if the display name is present
      await expect(userPage.getByTestId('user-display-name')).toHaveText(
        user1.responseData.displayName
      );

      await userPage.click('[data-testid="user-profile-manage-btn"]');
      await userPage.click('[data-testid="edit-displayname"]');
      await userPage.getByTestId('profile-edit-modal').waitFor({
        state: 'visible',
      });
      await userPage.fill(
        '[data-testid="displayName-input"]',
        'New Display Name'
      );
      await userPage.getByText('Save').click();

      await expect(userPage.getByTestId('user-display-name')).toHaveText(
        'New Display Name'
      );
    }
  );

  test(
    'Non admin user should not be able to edit the persona or roles',
    migratedTo.split(
      'src/test/browser/users/UserDetails.browser.test.tsx',
      'UserResourceIT#test_selfPut_keepsStoredRolesAndCannotChangeThem'
    ),
    async ({ userPage }) => {
      await redirectToUserPage(userPage);

      await expect(userPage.getByTestId('persona-details-card')).toBeVisible();
      await expect(
        userPage.getByTestId('edit-user-persona').getByTestId('edit-persona')
      ).not.toBeVisible();
      await expect(userPage.getByTestId('user-profile-roles')).toBeVisible();
      await expect(
        userPage.getByTestId('user-profile-edit-roles-save-button')
      ).not.toBeVisible();
    }
  );

  test(
    'My Data Tab - AssetsTabs search functionality',
    migratedTo.browser('src/test/browser/users/UserDetails.browser.test.tsx'),
    async ({ adminPage }) => {
      const { apiContext } = await getApiContext(adminPage);
      const table = new TableClass();

      try {
        await table.create(apiContext);

        const adminUserResponse = await apiContext.get(
          '/api/v1/users/name/admin'
        );
        const adminUser = await adminUserResponse.json();

        await apiContext.patch(
          `/api/v1/tables/${table.entityResponseData?.id}`,
          {
            data: [
              {
                op: 'add',
                path: '/owners/0',
                value: {
                  id: adminUser.id,
                  type: 'user',
                },
              },
            ],
            headers: {
              'Content-Type': 'application/json-patch+json',
            },
          }
        );

        await redirectToUserPage(adminPage);

        await adminPage.getByTestId('mydata').click();

        const assetsSearchBox = adminPage
          .locator('#asset-tab')
          .getByTestId('searchbar');

        await expect(assetsSearchBox).toBeVisible();

        const searchPromise = adminPage.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/search/query') &&
            response.url().includes(encodeURIComponent(table.entity.name))
        );

        const assetCardText = table.entity.displayName ?? table.entity.name;

        await assetsSearchBox.fill(table.entity.name);

        const searchResponse = await searchPromise;
        expect(searchResponse.status()).toBe(200);

        const assetCard = adminPage.getByText(assetCardText).first();

        await expect(assetCard).toBeVisible();

        await assetsSearchBox.clear();

        const incorrectSearchTerm = 'nonexistent-asset-name-xyz-123';

        const incorrectSearchPromise = adminPage.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/search/query') &&
            response.url().includes(incorrectSearchTerm)
        );

        await assetsSearchBox.fill(incorrectSearchTerm);

        const incorrectSearchResponse = await incorrectSearchPromise;
        expect(incorrectSearchResponse.status()).toBe(200);

        await expect(assetsSearchBox).toBeVisible();

        const incorrectAssetCard = adminPage.getByText(assetCardText);

        await expect(incorrectAssetCard).not.toBeVisible();

        await expect(adminPage.getByText('No records found')).toBeVisible();

        const rightPanel = adminPage.getByTestId(
          'entity-summary-panel-container'
        );

        await expect(rightPanel).not.toBeVisible();
      } finally {
        await table.delete(apiContext);
      }
    }
  );
});
