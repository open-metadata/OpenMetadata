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
  addTeamHierarchy,
  getNewTeamDetails,
  hardDeleteTeamsByName,
  searchTeam,
  visitTeamsPage,
} from '../../utils/team';

// use the admin user to login
test.use({ storageState: 'playwright/.auth/admin.json' });

test.describe.configure({ mode: 'serial' });

const businessTeamName = `business-${uuid()}`;
const divisionTeamName = `division-${uuid()}`;
const departmentTeamName = `department-${uuid()}`;
const groupTeamName = `group-${uuid()}`;
const teamNames = [
  businessTeamName,
  divisionTeamName,
  departmentTeamName,
  groupTeamName,
];

test.describe(
  'Add Nested Teams and Test TeamsSelectable',
  PLAYWRIGHT_BASIC_TEST_TAG_OBJ,
  () => {
    test.beforeEach(async ({ page }) => {
      await redirectToHomePage(page);
      await visitTeamsPage(page);
    });

    // Delete Parent Team removes them all on success; this covers a failure.
    // Leaf first: a recursive hard delete of a parent whose descendants are
    // already partly gone returns 404 for the missing child.
    test.afterAll(async ({ browser }) => {
      const { apiContext, afterAction } = await createNewPage(browser);

      try {
        await hardDeleteTeamsByName(apiContext, [...teamNames].reverse());
      } finally {
        await afterAction();
      }
    });

    test('Add teams in hierarchy', async ({ page }) => {
      for (const [index, teamName] of teamNames.entries()) {
        const getOrganizationResponse = page.waitForResponse(
          '/api/v1/teams/name/*'
        );
        await addTeamHierarchy(page, getNewTeamDetails(teamName), index, true);
        await getOrganizationResponse;

        // Asserting the added values
        const permissionResponse = page.waitForResponse(
          '/api/v1/permissions/team/name/*'
        );
        await page.getByRole('link', { name: teamName }).click();
        await permissionResponse;

        await expect(page.getByTestId('team-heading')).toContainText(teamName);
      }
    });

    test('Delete Parent Team', async ({ page }) => {
      await page.getByRole('link', { name: businessTeamName }).click();

      await page.click('[data-testid="manage-button"]');

      await page.click('[data-testid="delete-button-title"]');

      await page.click(`[data-testid="hard-delete"]`);

      const deleteResponse = page.waitForResponse(
        `/api/v1/teams/*?hardDelete=true&recursive=true`
      );

      await page.click('[data-testid="confirm-button"]');

      expect((await deleteResponse).status()).toBe(200);

      await test.step('Deleted team is no longer searchable', async () => {
        await searchTeam(page, businessTeamName, {
          expectEmptyResults: true,
        });
      });
    });
  }
);
