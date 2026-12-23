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
import { TeamClass } from '../../support/team/TeamClass';
import {
  createNewPage,
  getApiContext,
  redirectToHomePage,
  uuid,
} from '../../utils/common';
import {
  confirmationDragAndDropTeam,
  dragAndDropElement,
  openDragDropDropdown,
} from '../../utils/dragDrop';
import { hardDeleteTeamsByName, visitTeamsPage } from '../../utils/team';

// use the admin user to login
test.use({ storageState: 'playwright/.auth/admin.json' });

test.describe.configure({ mode: 'serial' });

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

test.describe(
  'Teams drag and drop should work properly',
  PLAYWRIGHT_BASIC_TEST_TAG_OBJ,
  () => {
    test.beforeEach(async ({ page }) => {
      await redirectToHomePage(page);
      await visitTeamsPage(page);
    });

    // The teams are set-up data: the Add Team form is covered by Teams.spec.ts and TeamsHierarchy.spec.ts.
    test.beforeAll(async ({ browser }) => {
      const { apiContext, afterAction } = await createNewPage(browser);

      try {
        for (const [name, teamType] of Object.entries(TEAM_TYPE_BY_NAME)) {
          await new TeamClass({
            name,
            displayName: name,
            description: `This is ${name} description`,
            teamType,
          }).create(apiContext);
        }
      } finally {
        await afterAction();
      }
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

      // The root list is paginated and shared with every other spec's teams, so the
      // persisted move is read back from the server rather than searched for in the table.
      const { apiContext, afterAction } = await getApiContext(page);
      try {
        const movedTeam = await apiContext.get(
          `/api/v1/teams/name/${encodeURIComponent(
            teamNameGroup
          )}?fields=parents`
        );

        expect(movedTeam.status()).toBe(200);
        expect(
          (await movedTeam.json()).parents.map(
            (parent: { name: string }) => parent.name
          )
        ).toEqual(['Organization']);
      } finally {
        await afterAction();
      }
    });
  }
);
