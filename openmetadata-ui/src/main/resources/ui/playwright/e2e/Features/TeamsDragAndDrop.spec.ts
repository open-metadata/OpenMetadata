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
import { PLAYWRIGHT_BASIC_TEST_TAG_OBJ } from '../../constant/config';
import { migratedTo } from '../../constant/migration';
import { expect, test } from '../../support/fixtures/base';
import {
  createNewPage,
  redirectToHomePage,
  toastNotification,
  uuid,
} from '../../utils/common';
import {
  confirmationDragAndDropTeam,
  dragAndDropElement,
  openDragDropDropdown,
} from '../../utils/dragDrop';
import {
  addTeamHierarchy,
  hardDeleteTeamsByName,
  visitTeamsPage,
} from '../../utils/team';

// use the admin user to login
test.use({ storageState: 'playwright/.auth/admin.json' });

test.describe.configure({ mode: 'serial' });

const commonTeamDetails = {
  username: 'Aaron Johnson',
  userId: 'aaron_johnson0',
  assetname: 'dim_address',
  email: 'team1@gmail.com',
  updatedEmail: 'updatedemail@gmail.com',
};

const HIERARCHY_TEST = 'src/test/browser/teams/TeamsHierarchy.browser.test.tsx';
const BROWSER = migratedTo.browser(HIERARCHY_TEST);

const teamNameGroup = `team-ct-test-${uuid()}`;
const teamNameBusiness = `team-ct-test-${uuid()}`;
const teamNameDivision = `team-ct-test-${uuid()}`;
const teamNameDepartment = `team-ct-test-${uuid()}`;

const TEAM_TYPE_BY_NAME = {
  [teamNameBusiness]: 'BusinessUnit',
  [teamNameDivision]: 'Division',
  [teamNameDepartment]: 'Department',
  [teamNameGroup]: 'Group',
};

const teams = [teamNameBusiness, teamNameDivision, teamNameDepartment];

const DRAG_AND_DROP_TEAM_DETAILS = [
  {
    name: teamNameBusiness,
    updatedName: `${teamNameBusiness}-updated`,
    teamType: 'BusinessUnit',
    description: `This is ${teamNameBusiness} description`,
    ...commonTeamDetails,
  },
  {
    name: teamNameDivision,
    updatedName: `${teamNameDivision}-updated`,
    teamType: 'Division',
    description: `This is ${teamNameDivision} description`,
    ...commonTeamDetails,
  },
  {
    name: teamNameDepartment,
    updatedName: `${teamNameDepartment}-updated`,
    teamType: 'Department',
    description: `This is ${teamNameDepartment} description`,
    ...commonTeamDetails,
  },
  {
    name: teamNameGroup,
    updatedName: `${teamNameGroup}-updated`,
    teamType: 'Group',
    description: `This is ${teamNameGroup} description`,
    ...commonTeamDetails,
  },
];

test.describe(
  'Teams drag and drop should work properly',
  PLAYWRIGHT_BASIC_TEST_TAG_OBJ,
  () => {
    test.beforeEach(async ({ page }) => {
      await redirectToHomePage(page);
      await visitTeamsPage(page);
    });

    test.afterAll(async ({ browser }) => {
      const { apiContext, afterAction } = await createNewPage(browser);

      try {
        await hardDeleteTeamsByName(apiContext, [
          teamNameBusiness,
          teamNameDivision,
          teamNameDepartment,
          teamNameGroup,
        ]);
      } finally {
        await afterAction();
      }
    });

    test(
      'Add teams in hierarchy',
      migratedTo.browser('src/test/browser/teams/TeamDetails.browser.test.tsx'),
      async ({ page }) => {
        test.slow(true);
        for (const teamDetails of DRAG_AND_DROP_TEAM_DETAILS) {
          await addTeamHierarchy(page, teamDetails);

          await expect(
            page.locator(`[data-row-key="${teamDetails.name}"]`)
          ).toContainText(teamDetails.description, { timeout: 60000 });
        }
      }
    );

    test(
      'Should fail when drop team type is Group',
      BROWSER,
      async ({ page }) => {
        for (const team of teams) {
          await dragAndDropElement(page, team, teamNameGroup);
          await toastNotification(
            page,
            `You cannot move to this team as Team Type ${TEAM_TYPE_BY_NAME[team]} can't be Group children`
          );
        }
      }
    );

    test(
      'Should fail when droppable team type is Department',
      BROWSER,
      async ({ page }) => {
        const teams = [teamNameBusiness, teamNameDivision];

        for (const team of teams) {
          await dragAndDropElement(page, team, teamNameDepartment);
          await toastNotification(
            page,
            `You cannot move to this team as Team Type ${TEAM_TYPE_BY_NAME[team]} can't be Department children`
          );
        }
      }
    );

    test(
      'Should fail when draggable team type is BusinessUnit and droppable team type is Division',
      BROWSER,
      async ({ page }) => {
        await dragAndDropElement(page, teamNameBusiness, teamNameDivision);
        await toastNotification(
          page,
          "You cannot move to this team as Team Type BusinessUnit can't be Division children"
        );
      }
    );

    for (const [index, droppableTeamName] of teams.entries()) {
      test(
        `Should drag and drop on ${TEAM_TYPE_BY_NAME[droppableTeamName]} team type`,
        migratedTo.split(
          HIERARCHY_TEST,
          'TeamResourceIT#test_updateTeamParent'
        ),
        async ({ page }) => {
          test.slow(true);
          // Nested team will be shown once anything is moved under it
          if (index !== 0) {
            await openDragDropDropdown(page, teams[index - 1]);
          }

          await dragAndDropElement(page, teamNameGroup, droppableTeamName);
          await confirmationDragAndDropTeam(
            page,
            teamNameGroup,
            droppableTeamName
          );

          // Verify the team is moved under the business team
          await openDragDropDropdown(page, droppableTeamName);
          const movedTeam = page.locator(
            `[data-level="1"][data-row-key="${teamNameGroup}"]`
          );

          await expect(movedTeam).toBeVisible();
        }
      );
    }

    test(
      `Should drag and drop team on table level`,
      BROWSER,
      async ({ page }) => {
        test.slow(true);
        // Open department team dropdown as it is moved under it from last test
        await openDragDropDropdown(page, teamNameDepartment);

        await dragAndDropElement(
          page,
          teamNameGroup,
          '[data-testid="table-toolbar"]',
          true
        );
        await confirmationDragAndDropTeam(page, teamNameGroup, 'Organization');

        // Verify the team is moved to the table root. TableV2 numbers the first
        // visible level as 1 (AntD used 0), so a root team is data-level="1".
        const movedTeam = page.locator(
          `[data-level="1"][data-row-key="${teamNameGroup}"]`
        );
        await movedTeam.scrollIntoViewIfNeeded();

        await expect(movedTeam).toBeVisible();
      }
    );
  }
);
