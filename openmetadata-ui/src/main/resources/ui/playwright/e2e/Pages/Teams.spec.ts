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
import { Operation } from 'fast-json-patch';
import { migratedTo } from '../../constant/migration';
import {
  EDIT_USER_FOR_TEAM_RULES,
  OWNER_TEAM_RULES,
} from '../../constant/permission';
import { GlobalSettingOptions } from '../../constant/settings';
import { PolicyClass } from '../../support/access-control/PoliciesClass';
import { RolesClass } from '../../support/access-control/RolesClass';
import { DataProduct } from '../../support/domain/DataProduct';
import { Domain } from '../../support/domain/Domain';
import { EntityTypeEndpoint } from '../../support/entity/Entity.interface';
import { TableClass } from '../../support/entity/TableClass';
import { TopicClass } from '../../support/entity/TopicClass';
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
  visitOwnProfilePage,
} from '../../utils/common';
import {
  addMultiOwner,
  waitForAllLoadersToDisappear,
} from '../../utils/entity';
import { getCellByName, getRowByName } from '../../utils/scopedLocators';
import { settingClick } from '../../utils/sidebar';
import {
  addEmailTeam,
  addTeamHierarchy,
  addTeamOwnerToEntity,
  addUserInTeam,
  addUserTeam,
  applyEntityTypeFilterValue,
  checkTeamTabCount,
  createTeam,
  executionOnOwnerGroupTeam,
  executionOnOwnerTeam,
  getNewTeamDetails,
  hardDeleteTeam,
  openAddTeamModal,
  searchTeam,
  selectAssetsFilterFromDropdown,
  softDeleteTeam,
  verifyAssetsInTeamsPage,
  verifyTeamListingAssetCount,
  waitForTeamAssetsSearchResponse,
} from '../../utils/team';
import { selectTeamInPicker } from '../../utils/userDetails';
import { waitForResponseWithStatus } from '../../utils/waitHelpers';

base.describe.configure({ mode: 'serial' });

const TEAM_DETAILS_TEST = 'src/test/browser/teams/TeamDetails.browser.test.tsx';
const BROWSER = migratedTo.browser(TEAM_DETAILS_TEST);
const splitWith = (javaIT: string) =>
  migratedTo.split(TEAM_DETAILS_TEST, `TeamResourceIT#${javaIT}`);

const id = uuid();
const dataConsumerUser = new UserClass();
const editOnlyUser = new UserClass(); // this user will have only editUser permission in team
const ownerUser = new UserClass();

let team = new TeamClass();
let team2 = new TeamClass();
let team3 = new TeamClass();
let team4 = new TeamClass();
const policy = new PolicyClass();
const role = new RolesClass();
const user = new UserClass();
const user2 = new UserClass();
const userName = user.data.email.split('@')[0];
const domain = new Domain();
const dataProduct = new DataProduct([domain]);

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

  test(
    'Create a new public team',
    splitWith('test_createTeamIsJoinable'),
    async ({ page }) => {
      // Full UI create flow plus per-test admin login: nightly runs measured
      // 66-84s under load against the 60s default budget (all three attempts of
      // run 35066461002 timed out just past it).
      test.slow();

      await settingClick(page, GlobalSettingOptions.TEAMS);

      await openAddTeamModal(page);
      const { apiContext, afterAction } = await getApiContext(page);

      try {
        const publicTeam = await createTeam(page, true, {
          name: `pw-public-team-${uuid()}`,
          displayName: `PW Public ${uuid()}`,
          email: `pwpublic${uuid()}@example.com`,
        });
        const publicTeamFqn =
          publicTeam.fullyQualifiedName ?? `Organization.${publicTeam.name}`;
        const createdTeamResponse = await apiContext.get(
          `/api/v1/teams/name/${encodeURIComponent(publicTeamFqn)}?include=all`
        );
        const createdTeam = await createdTeamResponse.json();

        expect(createdTeam.isJoinable).toBe(true);

        await apiContext.delete(
          `/api/v1/teams/${createdTeam.id}?hardDelete=true&recursive=true`
        );
      } finally {
        await afterAction().catch(() => undefined);
      }
    }
  );

  test(
    'Create a new private team and check if its visible to admin in teams selection dropdown on user profile',
    migratedTo.browser('src/test/browser/users/UserDetails.browser.test.tsx'),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const privateTeam = new TeamClass({
        name: `pw-private-team-${uuid()}`,
        displayName: `PW Private ${uuid()}`,
        description: 'Private team for profile visibility validation',
        teamType: 'Group',
        isJoinable: false,
        users: [],
      });

      try {
        await privateTeam.create(apiContext);
        const teamName = privateTeam.responseData.name ?? privateTeam.data.name;
        const teamDisplayName =
          privateTeam.responseData.displayName ?? privateTeam.data.displayName;
        const privateTeamFqn =
          privateTeam.responseData.fullyQualifiedName ??
          `Organization.${teamName}`;
        const createdTeamResponse = await apiContext.get(
          `/api/v1/teams/name/${encodeURIComponent(privateTeamFqn)}?include=all`
        );
        const createdTeam = await createdTeamResponse.json();

        expect(createdTeam.isJoinable).toBe(false);

        await visitOwnProfilePage(page);

        await page.getByTestId('edit-teams-button').click();

        await expect(
          page.getByTestId('profile-teams-edit-popover')
        ).toBeVisible();

        await selectTeamInPicker(page, teamDisplayName);

        const patchUserPromise = page.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/users/') &&
            !response.url().includes('/api/v1/users/name/') &&
            response.request().method() === 'PATCH'
        );
        await page.getByTestId('teams-edit-save-btn').click();
        const patchResponse = await patchUserPromise;
        expect(patchResponse.status()).toBe(200);

        await expect(
          page.getByTestId('profile-teams-edit-popover')
        ).not.toBeVisible();

        await waitForAllLoadersToDisappear(page);

        // The teams chip only renders the first USER_DATA_SIZE entries; the rest
        // are not in the DOM until the "+N more" tag is expanded.
        const teamsCard = page.getByTestId('user-profile-teams');
        const showMoreTeams = teamsCard.getByTestId('plus-more-count');
        if (await showMoreTeams.isVisible()) {
          await showMoreTeams.click();
        }

        const teamChip = teamsCard.getByTestId(`${teamName}-link`);

        await expect(teamChip).toBeVisible();

        const teamPageResponse = page.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/teams/name/') &&
            response.request().method() === 'GET'
        );
        await teamChip.click();
        const teamPageResult = await teamPageResponse;

        expect(teamPageResult.status()).toBe(200);

        await waitForAllLoadersToDisappear(page);

        await expect(page.getByTestId('team-heading')).toContainText(
          teamDisplayName
        );
      } finally {
        await privateTeam.delete(apiContext).catch(() => undefined);
        await afterAction().catch(() => undefined);
      }
    }
  );

  test(
    'Permanently deleting a team without soft deleting should work properly',
    splitWith('test_deleteTeamRecursive'),
    async ({ page }) => {
      // Per-test admin login, a settings navigation that reloads the whole
      // Organization listing, and the two-step hard-delete flow: 20s on the
      // release lane, but run 35144854437 (main, both databases) measured every
      // attempt past the 60s default and timed out waiting for the team link.
      test.slow();

      const { apiContext, afterAction } = await getApiContext(page);
      const team = new TeamClass();
      await team.create(apiContext);
      await settingClick(page, GlobalSettingOptions.TEAMS);
      const getTeamResponse = page.waitForResponse(`/api/v1/teams/name/*?*`);
      await page
        .getByRole('link', { name: team.responseData?.['displayName'] })
        .click();
      await getTeamResponse;

      await expect(page.locator('[data-testid="team-heading"]')).toContainText(
        team.responseData?.['displayName']
      );

      await hardDeleteTeam(
        page,
        team.responseData?.['displayName'] ?? team.data.name
      );
      await afterAction();
    }
  );

  test('Team search should work properly', BROWSER, async ({ page }) => {
    const { apiContext, afterAction } = await getApiContext(page);
    const id = uuid();
    const team1 = new TeamClass();
    const team2 = new TeamClass({
      name: `pw team space-${id}`,
      displayName: `pw team space ${id}`,
      description: 'playwright team with space description',
      teamType: 'Group',
    });
    const team3 = new TeamClass({
      name: `pw.team.dot-${id}`,
      displayName: `pw.team.dot ${id}`,
      description: 'playwright team with dot description',
      teamType: 'Group',
    });

    await team1.create(apiContext);
    await team2.create(apiContext);
    await team3.create(apiContext);

    try {
      await settingClick(page, GlobalSettingOptions.TEAMS);

      for (const team of [team1, team2, team3]) {
        await searchTeam(page, team.responseData?.['displayName']);
      }

      // Should not find the organization team
      await searchTeam(page, 'Organization', { expectNotFound: true });
      await searchTeam(page, 'OrganizationSearchTest', {
        expectEmptyResults: true,
      });
    } finally {
      await team1.delete(apiContext);
      await team2.delete(apiContext);
      await team3.delete(apiContext);
      await afterAction();
    }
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

  test.describe('Team assets entity type filter', () => {
    let filterTable: TableClass;
    let filterTopic: TopicClass;
    let filterTeam: TeamClass;

    test.beforeAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      try {
        // Instantiate here so a retry regenerates entity names instead of
        // re-creating the same ones and hitting 409s
        filterTable = new TableClass();
        filterTopic = new TopicClass();
        filterTeam = new TeamClass();

        await filterTable.create(apiContext);
        await filterTopic.create(apiContext);
        await filterTeam.create(apiContext);

        const ownerPatch: Operation[] = [
          {
            op: 'add',
            path: '/owners/-',
            value: { id: filterTeam.responseData.id, type: 'team' },
          },
        ];
        await filterTable.patch({ apiContext, patchData: ownerPatch });
        await filterTopic.patch({ apiContext, patchData: ownerPatch });
      } finally {
        await afterAction();
      }
    });

    test.afterAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      try {
        await filterTable.delete(apiContext);
        await filterTopic.delete(apiContext);
        await filterTeam.delete(apiContext);
      } finally {
        await afterAction();
      }
    });

    test(
      'should apply, toggle off and clear the entity type filter',
      BROWSER,
      async ({ page }) => {
        const teamId = filterTeam.responseData.id ?? '';

        expect(teamId).not.toBe('');

        const tableCard = page.getByTestId(
          `table-data-card_${filterTable.entityResponseData?.['fullyQualifiedName']}`
        );
        const topicCard = page.getByTestId(
          `table-data-card_${filterTopic.entityResponseData?.['fullyQualifiedName']}`
        );
        const entityTypeFilterChip = page.getByRole('button', {
          name: 'Entity Type',
        });

        await test.step('Apply entity type filter', async () => {
          await filterTeam.visitTeamPage(page);

          const assetsResponse = waitForTeamAssetsSearchResponse(page, teamId);
          await page.getByTestId('assets').click();
          const assetsSearchResponse = await assetsResponse;

          expect(assetsSearchResponse.status()).toBe(200);
          await waitForAllLoadersToDisappear(page);

          await expect(tableCard).toBeVisible();
          await expect(topicCard).toBeVisible();

          await selectAssetsFilterFromDropdown(page, 'Entity Type');

          await expect(entityTypeFilterChip).toBeVisible();

          await applyEntityTypeFilterValue(page, teamId, 'table-checkbox');

          await expect(tableCard).toBeVisible();
          await expect(topicCard).not.toBeVisible();
        });

        await test.step('Toggle the filter off from the dropdown', async () => {
          const removeFilterResponse = waitForTeamAssetsSearchResponse(
            page,
            teamId
          );
          await selectAssetsFilterFromDropdown(page, 'Entity Type');
          const removeSearchResponse = await removeFilterResponse;

          expect(removeSearchResponse.status()).toBe(200);

          await waitForAllLoadersToDisappear(page);

          await expect(tableCard).toBeVisible();
          await expect(topicCard).toBeVisible();
          await expect(entityTypeFilterChip).not.toBeVisible();
        });

        await test.step('Clear removes the selected filter entirely', async () => {
          await selectAssetsFilterFromDropdown(page, 'Entity Type');
          await applyEntityTypeFilterValue(page, teamId, 'table-checkbox');

          await expect(tableCard).toBeVisible();
          await expect(topicCard).not.toBeVisible();

          const clearResponse = waitForTeamAssetsSearchResponse(page, teamId);
          await page.getByText('Clear').click();
          const clearSearchResponse = await clearResponse;

          expect(clearSearchResponse.status()).toBe(200);

          await waitForAllLoadersToDisappear(page);

          await expect(tableCard).toBeVisible();
          await expect(topicCard).toBeVisible();
          await expect(entityTypeFilterChip).not.toBeVisible();
        });
      }
    );
  });

  test(
    'Delete a user from the table',
    splitWith('test_groupCanRemoveUser'),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const id = uuid();

      const table1 = new TableClass();

      const team1 = new TeamClass({
        name: `pw%percent-${id}`,
        displayName: `pw team percent ${id}`,
        description: 'playwright team with percent description',
        teamType: 'Group',
      });

      await table1.create(apiContext);
      await team1.create(apiContext);

      await addTeamOwnerToEntity(page, table1, team1);
      await verifyAssetsInTeamsPage(page, table1, team1, 1);

      // Navigate to users tab and add new user
      await page.locator('[data-testid="users"]').click();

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

      // Search and select the user
      await page
        .locator('[data-testid="selectable-list"] [data-testid="searchbar"]')
        .fill(user.getUserDisplayName());

      await page
        .locator('[data-testid="selectable-list"]')
        .locator('[data-testid="owner-option"]')
        .filter({ hasText: user.getUserDisplayName() })
        .click();

      await expect(
        page
          .locator('[data-testid="selectable-list"]')
          .locator('[data-testid="owner-option"]')
          .filter({ hasText: user.getUserDisplayName() })
      ).toHaveClass(/active/);

      const updateTeamResponse = page.waitForResponse('/api/v1/users*');

      // Update the team with the new user
      await page.locator('[data-testid="selectable-list-update-btn"]').click();
      await updateTeamResponse;

      // Verify the user is added to the team
      await expect(
        page.locator(`[data-row-key="${userName.toLowerCase()}"]`)
      ).toBeVisible();

      await page
        .locator(`[data-row-key="${userName.toLowerCase()}"]`)
        .getByTestId('remove-user-btn')
        .click();

      const updatedTeamResponse = page.waitForResponse('api/v1/users*');

      await page.getByRole('button', { name: 'confirm' }).click();
      await updatedTeamResponse;

      await expect(
        page.locator(`[data-row-key="${userName.toLowerCase()}"]`)
      ).not.toBeVisible();

      await afterAction();
    }
  );

  test(
    'Verify breadcrumb navigation for a team with a dot in its name',
    BROWSER,
    async ({ page }) => {
      const team1Details = getNewTeamDetails(`test.department-${uuid()}`);
      const team2Details = getNewTeamDetails(`test.team-${uuid()}`);

      await settingClick(page, GlobalSettingOptions.TEAMS);
      await addTeamHierarchy(page, team1Details, 0);

      await page.getByRole('link', { name: team1Details.displayName }).click();
      await waitForAllLoadersToDisappear(page);
      await addTeamHierarchy(page, team2Details, 1, true);

      await page.getByRole('link', { name: team2Details.displayName }).click();
      await waitForAllLoadersToDisappear(page);

      await expect(page.getByTestId('team-heading')).toContainText(
        team2Details.displayName
      );

      await page.getByRole('link', { name: team1Details.displayName }).click();
      await waitForAllLoadersToDisappear(page);

      await expect(page.getByTestId('team-heading')).toContainText(
        team1Details.displayName
      );
      await expect(
        page.getByTestId('team-hierarchy-table').getByRole('link')
      ).toContainText(team2Details.displayName);

      await hardDeleteTeam(page, team1Details.name);
    }
  );

  test('Total User Count should be rendered', BROWSER, async ({ page }) => {
    const { apiContext, afterAction } = await getApiContext(page);
    const id = uuid();
    const user = new UserClass();
    const user2 = new UserClass();
    const user3 = new UserClass();

    await user.create(apiContext);
    await user2.create(apiContext);
    await user3.create(apiContext);

    const team = new TeamClass({
      name: `pw%percent-${id}`,
      displayName: `pw team percent ${id}`,
      description: 'playwright team with percent description',
      teamType: 'Group',
      users: [
        user.responseData.id,
        user2.responseData.id,
        user3.responseData.id,
      ],
    });
    await team.create(apiContext);

    await team.visitTeamPage(page);

    await expect(page.getByTestId('team-user-count')).toContainText('3');

    await afterAction();
  });

  test(
    'Total User Count should update after a member is deactivated',
    migratedTo.javaIT(
      'TeamResourceIT#test_userCountStaleAfterMemberSoftDeleted'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const id = uuid();
      const user = new UserClass();

      await user.create(apiContext);

      const team = new TeamClass({
        name: `pw-stale-count-${id}`,
        displayName: `pw stale count ${id}`,
        description: 'playwright team for userCount staleness',
        teamType: 'Group',
        users: [user.responseData.id],
      });
      await team.create(apiContext);

      await team.visitTeamPage(page);
      await expect(page.getByTestId('team-user-count')).toContainText('1');

      await user.delete(apiContext, false);

      await team.visitTeamPage(page);
      await expect(page.getByTestId('team-user-count')).toContainText('0');

      await afterAction();
    }
  );

  test.describe('Show Deleted toggle', () => {
    let deletedTeam: TeamClass;
    let activeTeam: TeamClass;
    let toggleApiContext: APIRequestContext;

    test.beforeAll(async ({ browser }) => {
      ({ apiContext: toggleApiContext } = await performAdminLogin(browser));
      const id = uuid();

      deletedTeam = new TeamClass({
        name: `pw-deleted-team-${id}`,
        displayName: `PW Deleted Team ${id}`,
        description: 'Team to be soft deleted',
        teamType: 'Department',
      });

      activeTeam = new TeamClass({
        name: `pw-active-team-${id}`,
        displayName: `PW Active Team ${id}`,
        description: 'Team that stays active',
        teamType: 'Department',
      });

      await deletedTeam.create(toggleApiContext);
      await activeTeam.create(toggleApiContext);

      await toggleApiContext.delete(
        `/api/v1/teams/${deletedTeam.responseData.id}?hardDelete=false&recursive=true`
      );
    });

    test(
      'should fetch teams with correct include parameter',
      BROWSER,
      async ({ page }) => {
        await test.step('Wait for teams table to be visible', async () => {
          await waitForAllLoadersToDisappear(page).catch(() => undefined);
          await expect(page.getByTestId('team-hierarchy-table')).toBeVisible();
        });

        await test.step('Toggle Show Deleted and verify include=deleted is sent', async () => {
          const deletedToggle = page.getByTestId('show-deleted');
          await expect(deletedToggle).toBeVisible();

          const teamsResponsePromise = page.waitForResponse(
            (res) =>
              res.url().includes('/api/v1/teams') &&
              new URL(res.url()).searchParams.get('include') === 'deleted'
          );

          await deletedToggle.click();
          await expect(deletedToggle.getByRole('switch')).toBeChecked();

          const teamsResponse = await teamsResponsePromise;
          expect(teamsResponse.status()).toBe(200);

          const body = await teamsResponse.json();
          const names: string[] = (body.data as { name?: string }[]).map(
            (t) => t.name ?? ''
          );
          expect(names).toContain(deletedTeam.data.name);
        });
      }
    );
  });
});

test.describe('Teams Page with EditUser Permission', () => {
  test.beforeAll('Setup pre-requests', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    await editOnlyUser.create(apiContext);

    const id = uuid();
    await policy.create(apiContext, EDIT_USER_FOR_TEAM_RULES);
    await role.create(apiContext, [policy.responseData.name]);

    team = new TeamClass({
      name: `PW%edit-user-team-${id}`,
      displayName: `PW Edit User Team ${id}`,
      description: 'playwright edit user team description',
      teamType: 'Group',
      users: [editOnlyUser.responseData.id],
      defaultRoles: role.responseData.id ? [role.responseData.id] : [],
    });
    await team.create(apiContext);
    await team2.create(apiContext);
    await user.create(apiContext);
    await user2.create(apiContext);
    await afterAction();
  });

  test.afterAll('Cleanup', async ({ browser }) => {
    const { apiContext, afterAction } = await getDefaultAdminAPIContext(
      browser
    );
    await user.delete(apiContext);
    await user2.delete(apiContext);
    await team2.delete(apiContext);
    await team.delete(apiContext);
    await role.delete(apiContext);
    await policy.delete(apiContext);
    await editOnlyUser.delete(apiContext);
    await afterAction();
  });

  test.beforeEach('Visit Home Page', async ({ editOnlyUserPage }) => {
    await redirectToHomePage(editOnlyUserPage);
    await team2.visitTeamPage(editOnlyUserPage);
  });

  test(
    'Add and Remove User for Team',
    splitWith('test_addUserToTeam'),
    async ({ editOnlyUserPage }) => {
      await test.step('Add user in Team from the placeholder', async () => {
        await addUserInTeam(editOnlyUserPage, user);
      });

      await test.step('Add user in Team for the header manage area', async () => {
        await addUserInTeam(editOnlyUserPage, user2);
      });

      await test.step('Remove user from Team', async () => {
        await getRowByName(editOnlyUserPage, userName)
          .getByTestId('remove-user-btn')
          .click();

        const userResponse = waitForResponseWithStatus(
          editOnlyUserPage,
          (response) =>
            response.url().includes('/api/v1/users?fields=') &&
            response.request().method() === 'GET',
          200
        );
        await editOnlyUserPage.getByRole('button', { name: 'Confirm' }).click();
        await userResponse;

        await expect(
          editOnlyUserPage.locator(`[data-testid="${userName.toLowerCase()}"]`)
        ).not.toBeVisible();
      });
    }
  );
});

test.describe('Teams Page with Data Consumer User', () => {
  test.beforeAll('Setup pre-requests', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    await dataConsumerUser.create(apiContext);
    await user.create(apiContext);
    await policy.create(apiContext, EDIT_USER_FOR_TEAM_RULES);
    await role.create(apiContext, [policy.responseData.name]);

    team = new TeamClass({
      name: `PW%-data-consumer-team-${id}`,
      displayName: `PW Data Consumer Team ${id}`,
      description: 'playwright data consumer team description',
      teamType: 'Group',
      users: [user.responseData.id],
      defaultRoles: role.responseData.id ? [role.responseData.id] : [],
    });
    await team.create(apiContext);
    await team2.create(apiContext);
    await afterAction();
  });

  test.beforeEach('Visit Home Page', async ({ dataConsumerPage }) => {
    await redirectToHomePage(dataConsumerPage);
  });

  test(
    'Should not have edit access on team page with no data available',
    BROWSER,
    async ({ dataConsumerPage }) => {
      await team2.visitTeamPage(dataConsumerPage);

      await expect(
        dataConsumerPage.getByTestId('edit-team-name')
      ).not.toBeVisible();
      await expect(
        dataConsumerPage.getByTestId('add-domain')
      ).not.toBeVisible();
      // Only data assets can be claimed, so an unowned team offers no owner edit.
      await expect(
        dataConsumerPage.getByTestId('edit-owner')
      ).not.toBeVisible();
      await expect(
        dataConsumerPage.getByTestId('edit-email')
      ).not.toBeVisible();
      await expect(
        dataConsumerPage.getByTestId('edit-team-subscription')
      ).not.toBeVisible();
      await expect(
        dataConsumerPage.getByTestId('manage-button')
      ).not.toBeVisible();

      await expect(dataConsumerPage.getByTestId('join-teams')).toBeVisible();

      // User Tab
      await expect(
        dataConsumerPage.getByTestId('add-new-user')
      ).not.toBeVisible();
      await expect(
        dataConsumerPage.getByTestId('permission-error-placeholder')
      ).toBeVisible();

      // Asset Tab
      const assetResponse = dataConsumerPage.waitForResponse(
        '/api/v1/search/query?**'
      );
      await dataConsumerPage.getByTestId('assets').click();
      await assetResponse;

      await expect(
        dataConsumerPage.getByTestId('add-placeholder-button')
      ).not.toBeVisible();
      await expect(
        dataConsumerPage.getByText('No assets linked yet')
      ).toBeVisible();

      // Role Tab
      await dataConsumerPage.getByTestId('roles').click();

      await expect(
        dataConsumerPage.getByTestId('add-placeholder-button')
      ).not.toBeVisible();
      await expect(
        dataConsumerPage.getByTestId('permission-error-placeholder')
      ).toBeVisible();

      // Policies Tab
      await dataConsumerPage.getByTestId('policies').click();

      await expect(
        dataConsumerPage.getByTestId('add-placeholder-button')
      ).not.toBeVisible();
      await expect(
        dataConsumerPage.getByTestId('permission-error-placeholder')
      ).toBeVisible();
    }
  );

  test(
    'Should not have edit access on team page with data available',
    BROWSER,
    async ({ dataConsumerPage }) => {
      await team.visitTeamPage(dataConsumerPage);

      // User Tab
      await expect(
        dataConsumerPage.getByTestId('add-new-user')
      ).not.toBeVisible();

      // Role Tab
      await dataConsumerPage.getByTestId('roles').click();

      await expect(dataConsumerPage.getByTestId('add-role')).not.toBeVisible();

      // Policies Tab
      await dataConsumerPage.getByTestId('policies').click();

      await expect(
        dataConsumerPage.getByTestId('add-policy')
      ).not.toBeVisible();
    }
  );

  test.afterAll('Cleanup', async ({ browser }) => {
    const { apiContext, afterAction } = await getDefaultAdminAPIContext(
      browser
    );
    await user.delete(apiContext);
    await team2.delete(apiContext);
    await team.delete(apiContext);
    await role.delete(apiContext);
    await policy.delete(apiContext);
    await dataConsumerUser.delete(apiContext);
    await afterAction();
  });
});

test.describe('Teams Page action as Owner of Team', () => {
  let teamNoOwner = new TeamClass();

  test.beforeAll('Setup pre-requests', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    await ownerUser.create(apiContext);
    await user.create(apiContext);
    await policy.create(apiContext, OWNER_TEAM_RULES);
    await role.create(apiContext, [policy.responseData.name]);

    const ownerDataEntityReference = {
      displayName: ownerUser.responseData.displayName,
      fullyQualifiedName: ownerUser.responseData.fullyQualifiedName,
      id: ownerUser.responseData.id,
      name: ownerUser.responseData.name,
      type: 'user',
    };

    const teamID = uuid();
    const team2ID = uuid();
    const team3ID = uuid();
    const team4ID = uuid();
    const teamNoOwnerId = uuid();

    team = new TeamClass({
      name: `PW%-data-owner-team-${teamID}`,
      displayName: `PW Data Owner Team ${teamID}`,
      description: 'playwright data consumer team description',
      teamType: 'BusinessUnit',
      owners: [ownerDataEntityReference],
      defaultRoles: role.responseData.id ? [role.responseData.id] : [],
    });
    team2 = new TeamClass({
      name: `PW%-data-owner-team-${team2ID}`,
      displayName: `PW Data Owner Team ${team2ID}`,
      description: 'playwright data consumer team description',
      teamType: 'Department',
      owners: [ownerDataEntityReference],
      defaultRoles: role.responseData.id ? [role.responseData.id] : [],
    });
    team3 = new TeamClass({
      name: `PW%-data-owner-team-${team3ID}`,
      displayName: `PW Data Owner Team ${team3ID}`,
      description: 'playwright data consumer team description',
      teamType: 'Division',
      owners: [ownerDataEntityReference],
      defaultRoles: role.responseData.id ? [role.responseData.id] : [],
    });
    team4 = new TeamClass({
      name: `PW%-data-owner-team-${team4ID}`,
      displayName: `PW Data Owner Team ${team4ID}`,
      description: 'playwright data consumer team description',
      teamType: 'Group',
      owners: [ownerDataEntityReference],
      defaultRoles: role.responseData.id ? [role.responseData.id] : [],
    });
    teamNoOwner = new TeamClass({
      name: `PW%-data-owner-team-${teamNoOwnerId}`,
      displayName: `PW Data Owner Team ${teamNoOwnerId}`,
      description: 'playwright data consumer team description',
      teamType: 'BusinessUnit',
    });

    await team.create(apiContext);
    await team2.create(apiContext);
    await team3.create(apiContext);
    await team4.create(apiContext);
    await teamNoOwner.create(apiContext);
    await domain.create(apiContext);
    await dataProduct.create(apiContext);
    await afterAction();
  });

  test.beforeEach('Visit Home Page', async ({ ownerUserPage }) => {
    await redirectToHomePage(ownerUserPage);
  });

  test(
    'User as not owner should not have edit/create permission on Team',
    BROWSER,
    async ({ ownerUserPage }) => {
      const teamListResponse = ownerUserPage.waitForResponse(
        '/api/v1/teams?parentTeam=**'
      );
      await teamNoOwner.visitTeamPage(ownerUserPage);
      await teamListResponse;

      await waitForAllLoadersToDisappear(ownerUserPage);

      // Only data assets can be claimed, so an unowned team offers no owner edit.
      await expect(ownerUserPage.getByTestId('edit-owner')).not.toBeVisible();

      await expect(
        ownerUserPage.getByTestId('manage-button')
      ).not.toBeVisible();

      await expect(ownerUserPage.getByTestId('add-domain')).not.toBeVisible();

      await expect(ownerUserPage.getByTestId('edit-email')).not.toBeVisible();

      await expect(
        ownerUserPage.getByTestId('add-placeholder-button')
      ).toBeDisabled();
    }
  );

  test(
    `Add New Team in BusinessUnit Team`,
    BROWSER,
    async ({ ownerUserPage }) => {
      await executionOnOwnerTeam(ownerUserPage, team, {
        domain: domain,
        email: teamDetails.updatedEmail,
        user: user.responseData.displayName,
      });
    }
  );

  test(
    `Add New Team in Department Team`,
    BROWSER,
    async ({ ownerUserPage }) => {
      await executionOnOwnerTeam(ownerUserPage, team2, {
        domain: domain,
        email: teamDetails.updatedEmail,
        user: user.responseData.displayName,
      });
    }
  );

  test(`Add New Team in Division Team`, BROWSER, async ({ ownerUserPage }) => {
    await executionOnOwnerTeam(ownerUserPage, team3, {
      domain: domain,
      email: teamDetails.updatedEmail,
      user: user.responseData.displayName,
    });
  });

  test(`Add New User in Group Team`, BROWSER, async ({ ownerUserPage }) => {
    await executionOnOwnerGroupTeam(ownerUserPage, team4, {
      domain: domain,
      email: teamDetails.updatedEmail,
      user,
      userName,
    });
  });

  test.afterAll('Cleanup', async ({ browser }) => {
    const { apiContext, afterAction } = await getDefaultAdminAPIContext(
      browser
    );
    await user.delete(apiContext);
    await dataProduct.delete(apiContext);
    await domain.delete(apiContext);
    await teamNoOwner.delete(apiContext);
    await team4.delete(apiContext);
    // The owner scenarios create child teams under these unique fixture roots.
    await team3.delete(apiContext, { recursive: true });
    await team2.delete(apiContext, { recursive: true });
    await team.delete(apiContext, { recursive: true });
    await role.delete(apiContext);
    await policy.delete(apiContext);
    await ownerUser.delete(apiContext);
    await afterAction();
  });
});
