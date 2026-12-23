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
import { Domain } from '../support/domain/Domain';
import { EntityTypeEndpoint } from '../support/entity/Entity.interface';
import { TableClass } from '../support/entity/TableClass';
import { TeamClass } from '../support/team/TeamClass';
import { UserClass } from '../support/user/UserClass';
import {
  fillDescriptionBox,
  getApiContext,
  getDescriptionBox,
  redirectToHomePage,
  scrollIntoViewAndSettle,
  selectOptionWithRetry,
  uuid,
} from './common';
import { setDomain } from './domainPicker';
import {
  addMultiOwner,
  addOwner,
  waitForAllLoadersToDisappear,
} from './entity';
import { validateFormNameFieldInput } from './form';
import { waitForOwnedAssetCount } from './polling';
import { getCellByName } from './scopedLocators';
import { settingClick } from './sidebar';
import { waitForResponseWithStatus } from './waitHelpers';

const TEAM_TYPES = ['Department', 'Division', 'Group'];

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

/**
 * Land on Settings > Teams with the hierarchy table settled.
 *
 * The table spins on its own child-teams fetch plus the per-team asset-count
 * aggregation, so navigation alone is not enough — a caller that acts right
 * after the click drags rows that are still being repainted. Wait on the two
 * calls that gate the first paint, then on the table itself.
 */
export const visitTeamsPage = async (page: Page) => {
  const organizationResponse = waitForResponseWithStatus(
    page,
    (response) =>
      response.request().method() === 'GET' &&
      response.url().includes('/api/v1/teams/name/'),
    'ok'
  );
  const permissionResponse = waitForResponseWithStatus(
    page,
    (response) =>
      response.request().method() === 'GET' &&
      response.url().includes('/api/v1/permissions/team/name/'),
    'ok'
  );

  await settingClick(page, GlobalSettingOptions.TEAMS);
  await Promise.all([permissionResponse, organizationResponse]);

  await expect(page.getByTestId('team-hierarchy-table')).toBeVisible();
  await waitForAllLoadersToDisappear(page);
};

interface TeamCleanupFailure {
  teamName: string;
  reason: string;
}

/**
 * Hard-delete one team created through the UI, children included.
 *
 * Reports a failure rather than throwing so a caller cleaning up several teams
 * still attempts the rest — a throw here would leave the remaining teams behind
 * and recreate the accumulation this cleanup exists to prevent.
 *
 * Specs that build teams through the UI have no entity handle to call
 * `TeamClass.delete` on, so the id is resolved by name first. Delete-by-name is
 * not an option: `TeamResource` pins that route to `recursive=false`, and these
 * teams are nested by the time cleanup runs.
 *
 * 404 on the lookup is the one tolerated outcome — the spec may have deleted
 * the team as part of what it asserts, and a recursive delete of its parent
 * takes its children with it.
 */
const hardDeleteTeamByName = async (
  apiContext: APIRequestContext,
  teamName: string
): Promise<TeamCleanupFailure | undefined> => {
  let failure: TeamCleanupFailure | undefined;

  try {
    const teamResponse = await apiContext.get(
      `/api/v1/teams/name/${encodeURIComponent(teamName)}`
    );

    if (!teamResponse.ok()) {
      if (teamResponse.status() !== 404) {
        failure = {
          teamName,
          reason: `lookup returned ${teamResponse.status()} ${await teamResponse.text()}`,
        };
      }
    } else {
      const { id } = await teamResponse.json();
      const deleteResponse = await apiContext.delete(
        `/api/v1/teams/${id}?hardDelete=true&recursive=true`
      );

      if (!deleteResponse.ok()) {
        failure = {
          teamName,
          reason: `delete returned ${deleteResponse.status()} ${await deleteResponse.text()}`,
        };
      }
    }
  } catch (error) {
    failure = { teamName, reason: (error as Error).message };
  }

  return failure;
};

/**
 * Hard-delete teams created through the UI, children included.
 *
 * Deletes are sequential: a recursive delete takes a team's children with it,
 * so issuing them in parallel would race the ones already removed. Every name
 * is attempted before anything is asserted, and the assertion then names every
 * team that survived — cleanup that fails quietly is what lets teams pile up on
 * a long-lived deployment in the first place.
 */
export const hardDeleteTeamsByName = async (
  apiContext: APIRequestContext,
  teamNames: string[]
) => {
  const failures: TeamCleanupFailure[] = [];

  for (const teamName of teamNames) {
    const failure = await hardDeleteTeamByName(apiContext, teamName);

    if (failure) {
      failures.push(failure);
    }
  }

  expect(
    failures,
    `Failed to clean up teams: ${failures
      .map(({ teamName, reason }) => `"${teamName}" (${reason})`)
      .join(', ')}`
  ).toEqual([]);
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

export const getNewTeamDetails = (teamName: string) => {
  return {
    name: teamName,
    displayName: teamName,
    teamType: 'BusinessUnit',
    description: `Team ${teamName} Description`,
    ownername: 'admin',
    email: 'team@gmail.com',
  };
};

const getTeamType = (
  currentTeam: string
): {
  childTeamType: string;
  teamTypeOptions: typeof TEAM_TYPES;
} => {
  switch (currentTeam) {
    case 'BusinessUnit':
      return {
        childTeamType: 'Division',
        teamTypeOptions: TEAM_TYPES,
      };

    case 'Division':
      return {
        childTeamType: 'Department',
        teamTypeOptions: TEAM_TYPES,
      };

    case 'Department':
      return {
        childTeamType: 'Group',
        teamTypeOptions: ['Department', 'Group'],
      };
  }

  return {
    childTeamType: '',
    teamTypeOptions: [],
  };
};

const checkTeamTypeOptions = async (page: Page, type: string) => {
  const teamTypeOptions = getTeamType(type)?.teamTypeOptions;
  if (teamTypeOptions) {
    for (const teamType of teamTypeOptions) {
      const teamTypeElement = page.getByRole('option', {
        name: teamType,
        exact: true,
      });

      await expect(teamTypeElement).toBeVisible();
    }
  }
};

const getHierarchyTeamType = async (page: Page, index: number) => {
  const parentTeamType =
    index > 0
      ? await page.getByTestId('team-type').innerText()
      : 'BusinessUnit';
  await checkTeamTypeOptions(page, parentTeamType);

  return index > 0 ? getTeamType(parentTeamType).childTeamType : 'BusinessUnit';
};

export const addTeamHierarchy = async (
  page: Page,
  teamDetails: {
    name: string;
    displayName?: string;
    teamType: string;
    description: string;
    ownername?: string;
    email: string;
    updatedName?: string;
    username?: string;
    userId?: string;
    assetname?: string;
    updatedEmail?: string;
  },
  index?: number,
  isHierarchy = false
) => {
  const addTeamModal = await openAddTeamModal(
    page,
    index && index > 0 ? 'add-placeholder-button' : 'add-team'
  );

  await expect(page.locator('[data-testid="name"]')).toBeVisible();

  // Entering team details
  await validateFormNameFieldInput({
    page,
    value: teamDetails.name,
    fieldName: 'Name',
    fieldSelector: '[data-testid="name"]',
    errorDivSelector: '#add-team-nest-messages_name_help',
  });

  await page.fill('[data-testid="display-name"]', teamDetails.name);
  await page.fill('[data-testid="email"]', teamDetails.email);

  const teamTypeTrigger = page
    .getByTestId('team-selector')
    .locator('button[aria-haspopup="listbox"]');
  await scrollIntoViewAndSettle(teamTypeTrigger);
  await teamTypeTrigger.click();
  const teamType = isHierarchy
    ? await getHierarchyTeamType(page, index ?? 0)
    : teamDetails.teamType;
  await selectOptionWithRetry(
    teamTypeTrigger,
    page.getByRole('option', { name: teamType, exact: true })
  );
  await expect(teamTypeTrigger).toContainText(teamType);

  // Under load ProseMirror can drop a fill, and the team is then created with
  // "No description". Re-fill until the editor holds the text.
  const descriptionEditor = getDescriptionBox(addTeamModal);
  await expect(async () => {
    await descriptionEditor.fill(teamDetails.description, { timeout: 5_000 });
    await expect(descriptionEditor).toHaveText(teamDetails.description, {
      timeout: 2_000,
    });
  }).toPass({ timeout: 20_000 });

  // Saving the created team
  const saveTeamResponse = waitForResponseWithStatus(
    page,
    (response) =>
      response.url().includes('/api/v1/teams') &&
      response.request().method() === 'POST',
    'ok'
  );
  const teamsListResponse = page.waitForResponse(
    (response) =>
      response.url().includes('/api/v1/teams?parentTeam=') &&
      response.url().includes('fields=') &&
      response.request().method() === 'GET'
  );
  await page
    .getByTestId('add-team-modal')
    .getByRole('button', { name: 'Save' })
    .click();
  const savedTeam = await saveTeamResponse;
  expect(savedTeam.request().postDataJSON().description).toContain(
    teamDetails.description
  );
  const teamsListResponseResult = await teamsListResponse;

  expect(teamsListResponseResult.status()).toBe(200);
  await expect(addTeamModal).toBeHidden({ timeout: 60000 });
  await waitForAllLoadersToDisappear(page);
  await expect(
    page.locator(`[data-row-key="${teamDetails.name}"]`)
  ).toBeVisible({
    timeout: 60000,
  });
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

export const verifyAssetsInTeamsPage = async (
  page: Page,
  table: TableClass,
  team: TeamClass,
  assetCount: number
) => {
  const fullyQualifiedName = table.entityResponseData?.['fullyQualifiedName'];

  // Same one-shot count fetch as verifyTeamListingAssetCount: the badge is read
  // while the team page loads, so the ownership PATCH must already be indexed.
  const { apiContext, afterAction } = await getApiContext(page);
  try {
    await waitForOwnedAssetCount(apiContext, team.responseData.id, assetCount);
  } finally {
    await afterAction();
  }

  await table.visitEntityPage(page);

  await expect(
    page.getByTestId('data-assets-header').getByTestId('owner-link')
  ).toContainText(team.data.displayName);

  await page
    .getByTestId('data-assets-header')
    .locator(`a:has-text("${team.data.displayName}")`)
    .click();

  const res = page.waitForResponse('/api/v1/search/query?*size=15*');
  await page.getByTestId('assets').click();
  await res;

  await expect(
    page.locator(`[data-testid="table-data-card_${fullyQualifiedName}"]`)
  ).toBeVisible();

  await expect(
    page.getByTestId('assets').getByTestId('filter-count')
  ).toContainText(assetCount.toString());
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

export const addUserInTeam = async (page: Page, user: UserClass) => {
  const userName = user.data.email.split('@')[0];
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

  const updateTeamResponse = page.waitForResponse(
    (response) =>
      /\/api\/v1\/teams\/[^/]+\/users$/.test(
        new URL(response.url()).pathname
      ) && response.request().method() === 'PUT'
  );

  // Update the team with the new user
  await page.locator('[data-testid="selectable-list-update-btn"]').click();
  expect((await updateTeamResponse).status()).toBe(200);

  // Verify the user is added to the team

  await expect(
    page.locator(`[data-testid="${userName.toLowerCase()}"]`)
  ).toBeVisible();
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

  const updateTeamResponse = page.waitForResponse(
    (response) =>
      /\/api\/v1\/teams\/[^/]+\/users$/.test(
        new URL(response.url()).pathname
      ) && response.request().method() === 'PUT'
  );

  // Update the team with the new user
  await page.locator('[data-testid="selectable-list-update-btn"]').click();
  expect((await updateTeamResponse).status()).toBe(200);

  // Verify the user is added to the team

  await expect(
    page.locator(`[data-testid="${userName.toLowerCase()}"]`)
  ).toBeVisible();
};

export const executionOnOwnerTeam = async (
  page: Page,
  team: TeamClass,
  data: {
    domain: Domain;
    email: string;
    user: string;
  }
) => {
  await team.visitTeamPage(page);

  await expect(page.getByTestId('manage-button')).toBeVisible();

  await expect(page.getByTestId('edit-team-subscription')).toBeVisible();
  await expect(page.getByTestId('edit-team-type-icon')).toBeVisible();

  await setDomain(page, data.domain.responseData);

  await addMultiOwner({
    page,
    ownerNames: [data.user],
    activatorBtnDataTestId: 'edit-owner',
    resultTestId: 'teams-info-header',
    endpoint: EntityTypeEndpoint.Teams,
    type: 'Users',
    clearAll: false,
  });

  await addEmailTeam(page, data.email);

  await openAddTeamModal(page, 'add-placeholder-button');

  const newTeamData = await createTeam(page);

  await waitForAllLoadersToDisappear(page);

  await expect(getCellByName(page, newTeamData.displayName)).toBeVisible();
};

export const executionOnOwnerGroupTeam = async (
  page: Page,
  team: TeamClass,
  data: {
    domain: Domain;
    email: string;
    user: UserClass;
    userName: string;
  }
) => {
  await team.visitTeamPage(page);

  await expect(
    page.getByTestId('team-details-collapse').getByTestId('manage-button')
  ).toBeVisible();

  await expect(page.getByTestId('edit-team-subscription')).toBeVisible();
  await expect(page.getByTestId('edit-team-type-icon')).not.toBeVisible();

  await setDomain(page, data.domain.responseData);

  await addEmailTeam(page, data.email);

  await addUserTeam(page, data.user, data.userName);
};

/**
 * Wait for the team assets listing search call. The team id appears in the
 * encoded query_filter (owners.id term), so the match cannot collide with
 * other search/query requests on the page.
 */
export const waitForTeamAssetsSearchResponse = (page: Page, teamId: string) =>
  page.waitForResponse(
    (response) =>
      response.url().includes('/api/v1/search/query') &&
      response.url().includes('index=all') &&
      response.url().includes(teamId)
  );

export const selectAssetsFilterFromDropdown = async (
  page: Page,
  filterLabel: string
) => {
  await page.getByTestId('asset-filter-button').click();
  const menuItem = page.getByRole('menuitemcheckbox', { name: filterLabel });
  await expect(menuItem).toBeVisible();
  await menuItem.click();
};

export const applyEntityTypeFilterValue = async (
  page: Page,
  teamId: string,
  entityTypeCheckboxTestId: string
) => {
  await page.getByRole('button', { name: 'Entity Type' }).click();
  await page
    .getByTestId('drop-down-menu')
    .getByTestId(entityTypeCheckboxTestId.replace(/-(checkbox|radio)$/, ''))
    .click();
  const filterResponse = waitForTeamAssetsSearchResponse(page, teamId);
  await page.getByTestId('update-btn').click();
  const response = await filterResponse;

  expect(response.status()).toBe(200);
  await waitForAllLoadersToDisappear(page);
};
