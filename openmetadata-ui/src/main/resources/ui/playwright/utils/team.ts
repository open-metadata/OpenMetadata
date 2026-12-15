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
import { APIRequestContext, expect, Page } from '@playwright/test';
import { GlobalSettingOptions } from '../constant/settings';
import { TableClass } from '../support/entity/TableClass';
import { TeamClass } from '../support/team/TeamClass';
import { UserClass } from '../support/user/UserClass';
import {
  fillDescriptionBox,
  getApiContext,
  redirectToHomePage,
  uuid,
} from './common';
import { addOwner, waitForAllLoadersToDisappear } from './entity';
import { waitForOwnedAssetCount } from './polling';
import { getCellByName } from './scopedLocators';
import { settingClick } from './sidebar';
import { waitForResponseWithStatus } from './waitHelpers';

// A success toast self-dismisses after 3.5s; give it a beat past that.
const TOAST_DISMISS_TIMEOUT = 6_000;
const MODAL_OPEN_TIMEOUT = 10_000;

type AddTeamTrigger = 'add-team' | 'add-placeholder-button';

export const openAddTeamModal = async (
  page: Page,
  trigger: AddTeamTrigger = 'add-team'
) => {
  const addButton = page.getByTestId(trigger);
  const addTeamModal = page.getByTestId('add-team-modal');

  await expect(page.getByTestId('alert-bar')).toHaveCount(0, {
    timeout: TOAST_DISMISS_TIMEOUT,
  });
  await addButton.click();
  await expect(addTeamModal).toBeVisible({ timeout: MODAL_OPEN_TIMEOUT });

  return addTeamModal;
};

interface SearchTeamOptions {
  expectEmptyResults?: boolean;
  expectNotFound?: boolean;
}

export const openTeamsPage = async (page: Page) => {
  const searchBar = page.getByTestId('searchbar');
  if (await searchBar.isVisible().catch(() => false)) {
    return searchBar;
  }

  await page.goto('/settings/members/teams', { waitUntil: 'domcontentloaded' });

  if (!(await searchBar.isVisible().catch(() => false))) {
    await redirectToHomePage(page);
    await settingClick(page, GlobalSettingOptions.TEAMS);
  }

  await expect(searchBar).toBeVisible({ timeout: 60000 });

  return searchBar;
};

export const createTeam = async (
  page: Page,
  isPublic?: boolean,
  overrides?: Partial<{
    name: string;
    displayName: string;
    email: string;
    description: string;
    fullyQualifiedName: string;
  }>
) => {
  const teamData = {
    name: `pw%team-${uuid()}`,
    displayName: `PW ${uuid()}`,
    email: `pwteam${uuid()}@example.com`,
    description: 'This is a PW team',
    ...overrides,
  };

  const teamModal = page.getByTestId('add-team-modal');

  await teamModal.waitFor();

  await expect(teamModal).toBeVisible();

  await page.fill('[data-testid="name"]', teamData.name);
  await page.fill('[data-testid="display-name"]', teamData.displayName);
  await page.fill('[data-testid="email"]', teamData.email);

  if (isPublic) {
    await page.getByTestId('isJoinable-switch-button').click();
  }

  await fillDescriptionBox(teamModal, teamData.description);

  const createTeamResponse = page.waitForResponse(
    (response) =>
      response.url().includes('/api/v1/teams') &&
      response.request().method() === 'POST'
  );

  await teamModal.getByRole('button', { name: 'Save' }).click();

  const response = await createTeamResponse;
  const createdTeam = await response.json();

  await waitForAllLoadersToDisappear(page);

  return {
    ...teamData,
    name: createdTeam.name ?? teamData.name,
    displayName: createdTeam.displayName ?? teamData.displayName,
    fullyQualifiedName:
      createdTeam.fullyQualifiedName ?? overrides?.fullyQualifiedName,
  };
};

export const softDeleteTeam = async (page: Page) => {
  await page
    .getByTestId('team-details-collapse')
    .getByTestId('manage-button')
    .click();
  await page.getByTestId('delete-button').click();

  await page.getByTestId('delete-modal').waitFor();

  const deleteResponse = page.waitForResponse(
    '/api/v1/teams/*?hardDelete=false&recursive=true'
  );

  await page.click('[data-testid="confirm-button"]');

  const response = await deleteResponse;
  expect(response.status()).toBe(200);
};

export const hardDeleteTeam = async (
  page: Page,
  teamName: string,
  isSoftDeleted = false
) => {
  await page
    .getByTestId('team-details-collapse')
    .getByTestId('manage-button')
    .click();
  await page.getByTestId('delete-button').click();

  await page.getByTestId('delete-modal').waitFor();

  // A live team shows the radio-based modal (defaults to soft delete), so the
  // hard-delete option must be selected. An already soft-deleted team shows the
  // hard-delete-only modal where the radio is absent.
  if (!isSoftDeleted) {
    await page.click('[data-testid="hard-delete"]');
  }

  const deleteResponse = page.waitForResponse(
    '/api/v1/teams/*?hardDelete=true&recursive=true'
  );

  await page.click('[data-testid="confirm-button"]');

  const response = await deleteResponse;
  expect(response.status()).toBe(200);

  await searchTeam(page, teamName, { expectEmptyResults: true });
};

export const removeOrganizationPolicyAndRole = async (
  apiContext: APIRequestContext
) => {
  const organizationTeamResponse = await apiContext
    .get(`/api/v1/teams/name/Organization`)
    .then((res) => res.json());

  await apiContext.patch(`/api/v1/teams/${organizationTeamResponse.id}`, {
    data: [
      {
        op: 'replace',
        path: '/defaultRoles',
        value: [],
      },
    ],
    headers: {
      'Content-Type': 'application/json-patch+json',
    },
  });
};

export const searchTeam = async (
  page: Page,
  teamName: string,
  options?: SearchTeamOptions
) => {
  await openTeamsPage(page);
  await page.fill('[data-testid="searchbar"]', teamName);

  const teamNameLinks = page.locator('[data-testid^="team-name-"]');

  if (options?.expectEmptyResults) {
    await expect
      .poll(
        async () => {
          const hasPlaceholder = await page
            .getByTestId('search-error-placeholder')
            .isVisible()
            .catch(() => false);
          const matchingCount = await teamNameLinks
            .filter({ hasText: teamName })
            .count();

          return hasPlaceholder || matchingCount === 0;
        },
        { timeout: 30000, intervals: [500, 1000, 2000] }
      )
      .toBe(true);
  } else if (options?.expectNotFound) {
    await expect
      .poll(async () => teamNameLinks.filter({ hasText: teamName }).count(), {
        timeout: 30000,
        intervals: [500, 1000, 2000],
      })
      .toBe(0);
  } else {
    await expect
      .poll(
        async () => {
          const matchingCells = getCellByName(page, teamName);
          const count = await matchingCells.count();

          return (
            count > 0 &&
            (await matchingCells
              .first()
              .isVisible()
              .catch(() => false))
          );
        },
        { timeout: 30000, intervals: [500, 1000, 2000] }
      )
      .toBe(true);
  }
};

export const addTeamOwnerToEntity = async (
  page: Page,
  table: TableClass,
  team: TeamClass
) => {
  await table.visitEntityPage(page);
  await addOwner({
    page,
    owner: team.data.displayName,
    type: 'Teams',
    endpoint: table.endpoint,
    dataTestId: 'data-assets-header',
  });
};

export const verifyTeamListingAssetCount = async (
  page: Page,
  team: TeamClass,
  expectedCount: number
) => {
  // The team page reads its asset count once while loading and never refreshes
  // it, so an ownership PATCH that has not been indexed yet pins the badge at 0
  // for the life of the page. Settle the index before the page is opened.
  const { apiContext, afterAction } = await getApiContext(page);
  try {
    await waitForOwnedAssetCount(
      apiContext,
      team.responseData.id,
      expectedCount
    );
  } finally {
    await afterAction();
  }

  await page
    .goto(`/settings/members/teams/${encodeURIComponent(team.data.name)}`, {
      waitUntil: 'commit',
    })
    .catch(() => undefined);
  await expect(page).toHaveURL(
    new RegExp(
      `/settings/members/teams/${encodeURIComponent(team.data.name).replace(
        /[.*+?^${}()|[\]\\]/g,
        '\\$&'
      )}$`
    )
  );

  const res = page.waitForResponse('/api/v1/search/query?*size=15*');
  await page.getByTestId('assets').click();
  await res;

  await expect(
    page.getByTestId('assets').getByTestId('filter-count')
  ).toHaveText(expectedCount.toString());
};

export const checkTeamTabCount = async (page: Page) => {
  const fetchResponse = page.waitForResponse(
    '/api/v1/teams?parentTeam=Organization&include=non-deleted&fields=**'
  );

  await settingClick(page, GlobalSettingOptions.TEAMS);

  const response = await fetchResponse;
  const jsonRes = await response.json();

  const childrenCount = jsonRes.data?.length ?? 0;

  await expect(
    page.locator(
      '[data-testid="teams"] [data-testid="count"] [data-testid="filter-count"]'
    )
  ).toContainText(childrenCount.toString());
};

export const addEmailTeam = async (page: Page, email: string) => {
  // Edit email
  await page.locator('[data-testid="edit-email"]').click();
  await page.locator('[data-testid="email-input"]').fill(email);

  const saveEditEmailResponse = page.waitForResponse('/api/v1/teams/*');
  await page.locator('[data-testid="save-edit-email"]').click();
  await saveEditEmailResponse;

  // Reload the page
  await page.reload({ waitUntil: 'domcontentloaded' });

  await waitForAllLoadersToDisappear(page);

  // Check for updated email
  await expect(page.locator('[data-testid="email-value"]')).toContainText(
    email
  );
};

export const addUserTeam = async (
  page: Page,
  user: UserClass,
  userName: string
) => {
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
    .locator(
      `[data-testid="selectable-list"] .selectable-list-item:has-text("${user.getUserDisplayName()}")`
    )
    .click();

  await expect(
    page.locator(
      `[data-testid="selectable-list"] .selectable-list-item:has-text("${user.getUserDisplayName()}")`
    )
  ).toHaveClass(/active/);

  const updateTeamResponse = page.waitForResponse('/api/v1/users*');

  // Update the team with the new user
  await page.locator('[data-testid="selectable-list-update-btn"]').click();
  await updateTeamResponse;

  // Verify the user is added to the team

  await expect(
    page.locator(`[data-testid="${userName.toLowerCase()}"]`)
  ).toBeVisible();
};
