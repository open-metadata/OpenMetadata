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
import { expect, test } from '../../support/fixtures/base';
import { createNewPage, redirectToHomePage, uuid } from '../../utils/common';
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

    test('Add teams in hierarchy', async ({ page }) => {
      test.slow(true);
      for (const teamDetails of DRAG_AND_DROP_TEAM_DETAILS) {
        await addTeamHierarchy(page, teamDetails);

        await expect(
          page.locator(`[data-row-key="${teamDetails.name}"]`)
        ).toContainText(teamDetails.description, { timeout: 60000 });
      }
    });

    for (const [index, droppableTeamName] of teams.entries()) {
      test(`Should drag and drop on ${TEAM_TYPE_BY_NAME[droppableTeamName]} team type`, async ({
        page,
      }) => {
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
      });
    }

    test(`Should drag and drop team on table level`, async ({ page }) => {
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

      // The refreshed root list already holds the team, but the open table keeps
      // rendering it at its old depth under the expanded Department, so check
      // the persisted move on a fresh load. TableV2 root rows are depth 0.
      await redirectToHomePage(page);
      await visitTeamsPage(page);

      const movedTeam = page.locator(
        `[data-level="0"][data-row-key="${teamNameGroup}"]`
      );
      await movedTeam.scrollIntoViewIfNeeded();

      await expect(movedTeam).toBeVisible();
    });
  }
);
