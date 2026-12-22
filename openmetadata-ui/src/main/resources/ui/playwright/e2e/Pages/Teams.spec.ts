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
import { APIRequestContext, Page } from '@playwright/test';
import { GlobalSettingOptions } from '../../constant/settings';
import { EntityTypeEndpoint } from '../../support/entity/Entity.interface';
import { TableClass } from '../../support/entity/TableClass';
import { expect, test as base } from '../../support/fixtures/base';
import { TeamClass } from '../../support/team/TeamClass';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import {
  descriptionBox,
  descriptionBoxReadOnly,
  fetchCompletedCsvAsyncJobResult,
  getApiContext,
  getDefaultAdminAPIContext,
  redirectToHomePage,
  toastNotification,
  uuid,
} from '../../utils/common';
import {
  addMultiOwner,
  waitForAllLoadersToDisappear,
} from '../../utils/entity';
import { getCellByName } from '../../utils/scopedLocators';
import { settingClick } from '../../utils/sidebar';
import {
  addEmailTeam,
  addTeamOwnerToEntity,
  addUserTeam,
  checkTeamTabCount,
  createTeam,
  hardDeleteTeam,
  openAddTeamModal,
  searchTeam,
  softDeleteTeam,
  verifyTeamListingAssetCount,
} from '../../utils/team';
import { waitForResponseWithStatus } from '../../utils/waitHelpers';

base.describe.configure({ mode: 'serial' });

const dataConsumerUser = new UserClass();
const editOnlyUser = new UserClass(); // this user will have only editUser permission in team
const ownerUser = new UserClass();

const user = new UserClass();
const userName = user.data.email.split('@')[0];

type CsvExportResponse = {
  jobId: string;
};

let teamDetails: {
  name?: string;
  displayName?: string;
  email?: string;
  description?: string;
  updatedName: string;
  teamType: string;
  updatedEmail: string;
} = {
  updatedName: `updated-pw%team-${uuid()}`,
  teamType: 'Group',
  updatedEmail: `pwteamUpdated${uuid()}@example.com`,
};

const exportActiveTeamCsv = async (
  page: Page,
  apiContext: APIRequestContext
) => {
  const exportResponsePromise = page.waitForResponse(
    (response) =>
      response.url().includes('/api/v1/teams/name/') &&
      response.url().includes('/exportAsync') &&
      response.request().method() === 'GET'
  );

  await page.getByTestId('manage-button').click();
  await page.getByTestId('export-details-container').click();

  const exportResponse = await exportResponsePromise;
  expect(exportResponse.ok()).toBeTruthy();

  const { jobId } = (await exportResponse.json()) as CsvExportResponse;

  return fetchCompletedCsvAsyncJobResult(apiContext, jobId);
};

const test = base.extend<{
  editOnlyUserPage: Page;
  dataConsumerPage: Page;
  ownerUserPage: Page;
  scopedUserPage: Page;
}>({
  editOnlyUserPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await editOnlyUser.signIn(page);
    await use(page);
    await page.close();
  },
  dataConsumerPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await dataConsumerUser.signIn(page);
    await use(page);
    await page.close();
  },
  ownerUserPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await ownerUser.signIn(page);
    await use(page);
    await page.close();
  },
  scopedUserPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await user.signIn(page);
    await use(page);
    await page.close();
  },
  page: async ({ browser }, use) => {
    const { page, afterAction } = await performAdminLogin(browser, {
      navigate: true,
    });
    await use(page);
    await afterAction();
  },
});

test.describe('Teams Page', () => {
  test.beforeAll('Setup pre-requests', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    await user.create(apiContext);
    await afterAction();
  });

  test.afterAll('Cleanup', async ({ browser }) => {
    const { apiContext, afterAction } = await getDefaultAdminAPIContext(
      browser
    );
    await user.delete(apiContext);
    await afterAction();
  });

  test.beforeEach('Visit Home Page', async ({ page }) => {
    await redirectToHomePage(page);
    const fetchOrganizationResponse = page.waitForResponse(
      '/api/v1/teams?parentTeam=Organization&include=non-deleted&fields=**'
    );
    await settingClick(page, GlobalSettingOptions.TEAMS);
    await fetchOrganizationResponse;
  });

  test('Teams Page Flow', async ({ page, scopedUserPage }) => {
    test.slow();
    await test.step('Create a new team', async () => {
      await checkTeamTabCount(page);

      await openAddTeamModal(page);

      const newTeamData = await createTeam(page, true);

      teamDetails = {
        ...teamDetails,
        ...newTeamData,
      };
    });

    await test.step('Add owner to created team', async () => {
      expect(teamDetails.name).toBeTruthy();
      await page.goto(
        `/settings/members/teams/${encodeURIComponent(teamDetails.name ?? '')}`,
        { waitUntil: 'domcontentloaded' }
      );
      await waitForAllLoadersToDisappear(page);
      await expect(page.getByTestId('team-heading')).toContainText(
        teamDetails.displayName ?? ''
      );

      await addMultiOwner({
        page,
        ownerNames: [user.getUserDisplayName()],
        activatorBtnDataTestId: 'edit-owner',
        endpoint: EntityTypeEndpoint.Teams,
        type: 'Users',
      });
    });

    await test.step('Update email of created team', async () => {
      await addEmailTeam(page, teamDetails.updatedEmail);
    });

    await test.step('Add user to created team', async () => {
      await addUserTeam(page, user, userName);
    });

    await test.step('Remove added user from created team', async () => {
      await page.locator('[data-testid="users"]').click();

      // Click on add new user
      const fetchUsersResponse = waitForResponseWithStatus(
        page,
        (response) =>
          response.url().includes('/api/v1/users') &&
          response.url().includes('limit=25') &&
          response.request().method() === 'GET',
        200
      );
      await page.locator('[data-testid="add-new-user"]').click();
      await fetchUsersResponse;

      // UserSelectableList lives in an Ant Popover, which zooms in. Pressing a
      // row mid-animation puts mousedown on it and mouseup past it, so the
      // deselect never registers, the update below sends an unchanged member
      // list, and the row this step is trying to remove is still there.

      // Select the user to remove
      await page
        .locator('[data-testid="selectable-list"]')
        .locator('[data-testid="owner-option"]')
        .filter({ hasText: user.getUserDisplayName() })
        .click();

      const updateTeamResponse = page.waitForResponse('/api/v1/users*');
      await page.locator('[data-testid="selectable-list-update-btn"]').click();
      await updateTeamResponse;

      // Verify the user is removed from the team
      await expect(
        page.locator(`[data-testid="${userName.toLowerCase()}"]`)
      ).not.toBeVisible();
    });

    await test.step('Join team should work properly', async () => {
      const teamPageResponse = scopedUserPage.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/teams/name/') &&
          response.request().method() === 'GET'
      );
      await scopedUserPage.goto(
        `/settings/members/teams/${encodeURIComponent(teamDetails.name ?? '')}`,
        { waitUntil: 'domcontentloaded' }
      );
      await teamPageResponse;

      // join-teams is in the page header actions, not inside the users tab
      await expect(
        scopedUserPage.locator('[data-testid="join-teams"]')
      ).toBeVisible();
      await scopedUserPage.locator('[data-testid="join-teams"]').click();

      await toastNotification(scopedUserPage, 'Team joined successfully!');

      // Verify leave team button exists
      await expect(
        scopedUserPage.locator('[data-testid="leave-team-button"]')
      ).toBeVisible();
    });

    await test.step('Update display name for created team', async () => {
      // Click on edit display name
      await page.locator('[data-testid="edit-team-name"]').click();

      // Enter the updated team name
      await page
        .locator('[data-testid="team-name-input"]')
        .fill(teamDetails.updatedName);

      // Save the updated display name
      const patchTeamResponse = page.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/teams/') &&
          response.request().method() === 'PATCH'
      );
      await page.locator('[data-testid="saveAssociatedTag"]').click();
      await patchTeamResponse;

      await expect(page.getByTestId('team-heading')).toHaveText(
        teamDetails.updatedName
      );

      await expect(page.locator('[data-testid="inactive-link"]')).toContainText(
        teamDetails.updatedName
      );
    });

    await test.step('Update description for created team', async () => {
      // Validate the updated display name
      await expect(page.locator('[data-testid="team-heading"]')).toContainText(
        teamDetails.updatedName
      );

      await expect(page.locator('[data-testid="inactive-link"]')).toContainText(
        teamDetails.updatedName
      );

      // Click on edit description button
      await page.locator('[data-testid="edit-description"]').click();
      await page.waitForLoadState('domcontentloaded');

      // Entering updated description
      const updatedDescription = 'This is an updated team description';

      await page.click(descriptionBox);
      await page.keyboard.type(updatedDescription);

      const patchDescriptionResponse = page.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/teams/') &&
          response.request().method() === 'PATCH'
      );
      await page.locator('[data-testid="save"]').click();
      await patchDescriptionResponse;

      // Validating the updated description
      await expect(
        page.locator(
          `[data-testid="asset-description-container"] ${descriptionBoxReadOnly}`
        )
      ).toContainText(updatedDescription);
    });

    await test.step('Leave team flow should work properly', async () => {
      await scopedUserPage.goto(
        `/settings/members/teams/${encodeURIComponent(teamDetails.name ?? '')}`,
        { waitUntil: 'domcontentloaded' }
      );
      await waitForAllLoadersToDisappear(scopedUserPage);

      await expect(
        scopedUserPage.locator('[data-testid="team-heading"]')
      ).toContainText(teamDetails?.updatedName ?? '');

      const leaveTeamResponse = scopedUserPage.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/users/') &&
          response.request().method() === 'PATCH'
      );
      // Click on Leave team
      await scopedUserPage.locator('[data-testid="leave-team-button"]').click();
      // Click on confirm button
      await scopedUserPage
        .getByTestId('remove-team-user-modal')
        .getByRole('button', { name: 'Confirm' })
        .click();

      await leaveTeamResponse;

      // Verify that the "Join Teams" button is now visible
      await expect(
        scopedUserPage.locator('[data-testid="join-teams"]')
      ).toBeVisible();
    });

    await test.step('Soft Delete Team', async () => {
      await softDeleteTeam(page);

      await page.goto('/settings/members/teams', {
        waitUntil: 'domcontentloaded',
      });
      await expect(page).toHaveURL(/\/settings\/members\/teams/);
      await waitForAllLoadersToDisappear(page).catch(() => undefined);

      // Deleted teams should disappear from the active listing immediately.
      await expect
        .poll(
          async () =>
            getCellByName(page, teamDetails?.displayName ?? '').count(),
          { timeout: 60000, intervals: [500, 1000, 2000] }
        )
        .toBe(0);
    });

    await test.step('Hard Delete Team', async () => {
      await page.goto(
        `/settings/members/teams/${encodeURIComponent(teamDetails.name ?? '')}`,
        { waitUntil: 'domcontentloaded' }
      );
      await waitForAllLoadersToDisappear(page);

      // Verify the team heading contains the updated name
      await expect(page.locator('[data-testid="team-heading"]')).toContainText(
        teamDetails?.updatedName ?? ''
      );

      await hardDeleteTeam(
        page,
        teamDetails?.updatedName ?? teamDetails.name,
        true
      );
    });
  });

  test('Export team', async ({ page }) => {
    const { apiContext, afterAction } = await getApiContext(page);
    const id = uuid();
    const team = new TeamClass({
      name: `pw%team.export-${id}`,
      displayName: `pw team export ${id}`,
      description: 'playwright team export description',
      teamType: 'Department',
    });

    await team.create(apiContext);

    try {
      await settingClick(page, GlobalSettingOptions.TEAMS);

      await searchTeam(page, team.responseData?.['displayName']);

      await page
        .locator(`[data-row-key="${team.data.name}"]`)
        .getByRole('link')
        .click();

      await expect(page.getByTestId('team-heading')).toHaveText(
        team.data.displayName
      );

      const csvContent = await exportActiveTeamCsv(page, apiContext);

      expect(csvContent).toContain(
        'name*,displayName,description,teamType*,parents*,Owner,isJoinable,defaultRoles,policies'
      );
    } finally {
      await team.delete(apiContext);
      await afterAction();
    }
  });

  test('Team assets should', async ({ page }) => {
    test.slow();
    const { apiContext, afterAction } = await getApiContext(page);
    const id = uuid();

    const table1 = new TableClass();
    const table2 = new TableClass();
    const table3 = new TableClass();
    const table4 = new TableClass();

    const team1 = new TeamClass({
      name: `pw%percent-${id}`,
      displayName: `pw team percent ${id}`,
      description: 'playwright team with percent description',
      teamType: 'Group',
    });
    const team2 = new TeamClass({
      name: `pw&amp-${id}`,
      displayName: `pw team ampersand ${id}`,
      description: 'playwright team with ampersand description',
      teamType: 'Group',
    });
    const team3 = new TeamClass({
      name: `pw.team.dot-${id}`,
      displayName: `pw.team.dot ${id}`,
      description: 'playwright team with dot description',
      teamType: 'Group',
    });
    const team4 = new TeamClass({
      name: `pw team space-${id}`,
      displayName: `pw team space ${id}`,
      description: 'playwright team with space description',
      teamType: 'Group',
    });

    await table1.create(apiContext);
    await table2.create(apiContext);
    await table3.create(apiContext);
    await table4.create(apiContext);
    await team1.create(apiContext);
    await team2.create(apiContext);
    await team3.create(apiContext);
    await team4.create(apiContext);

    try {
      await addTeamOwnerToEntity(page, table1, team1);
      await addTeamOwnerToEntity(page, table2, team2);
      await addTeamOwnerToEntity(page, table3, team3);
      await addTeamOwnerToEntity(page, table4, team4);

      // Columns are excluded from team asset counts, so only count the table itself
      const assetCount1 = 1;
      const assetCount2 = 1;
      const assetCount3 = 1;
      const assetCount4 = 1;

      await verifyTeamListingAssetCount(page, team1, assetCount1);
      await verifyTeamListingAssetCount(page, team2, assetCount2);
      await verifyTeamListingAssetCount(page, team3, assetCount3);
      await verifyTeamListingAssetCount(page, team4, assetCount4);
    } finally {
      await table1.delete(apiContext);
      await table2.delete(apiContext);
      await table3.delete(apiContext);
      await table4.delete(apiContext);
      await team1.delete(apiContext);
      await team2.delete(apiContext);
      await team3.delete(apiContext);
      await team4.delete(apiContext);
      await afterAction();
    }
  });
});
