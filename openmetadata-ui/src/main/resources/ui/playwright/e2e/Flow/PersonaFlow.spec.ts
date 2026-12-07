/*
 *  Copyright 2022 Collate.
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

import { migratedTo } from '../../constant/migration';
import { GlobalSettingOptions } from '../../constant/settings';
import { TableClass } from '../../support/entity/TableClass';
import { expect, test } from '../../support/fixtures/userPages';
import { PersonaClass } from '../../support/persona/PersonaClass';
import { TeamClass } from '../../support/team/TeamClass';
import { UserClass } from '../../support/user/UserClass';
import { selectOption } from '../../utils/advancedSearch';
import {
  createNewPage,
  descriptionBox,
  fillDescriptionBox,
  redirectToHomePage,
  uuid,
} from '../../utils/common';
import {
  addCuratedAssetPlaceholder,
  selectAssetTypes,
} from '../../utils/customizeLandingPage';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import { validateFormNameFieldInput } from '../../utils/form';
import {
  checkPersonaInProfile,
  navigateToPersonaSettings,
  navigateToPersonaWithPagination,
  removePersonaDefault,
  setPersonaAsDefault,
  updatePersonaDisplayName,
} from '../../utils/persona';
import { waitForSearchIndexed } from '../../utils/polling';
import { settingClick } from '../../utils/sidebar';
import { waitForResponseWithStatus } from '../../utils/waitHelpers';

const PERSONA_DETAILS = {
  name: `persona-with-%-${uuid()}`,
  displayName: `persona ${uuid()}`,
  description: `Persona description ${uuid()}.`,
};

const persona1 = new PersonaClass();
const persona2 = new PersonaClass();

// use the admin user to login
test.use({
  storageState: 'playwright/.auth/admin.json',
});

test.describe.serial('Persona operations', () => {
  const user = new UserClass();

  test.beforeAll('pre-requisites', async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);
    await user.create(apiContext);
    await afterAction();
  });

  test.afterAll('cleanup', async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);

    await user.delete(apiContext);
    await afterAction();
  });

  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
    const personaListResponse = page.waitForResponse(`/api/v1/personas?*`);
    await settingClick(page, GlobalSettingOptions.PERSONA);
    await personaListResponse;
    await waitForAllLoadersToDisappear(page);
  });

  // Stays in Playwright: cross-page journey: create in the persona list, find it on a later cursor page, then breadcrumb and tab navigation on the persona page
  test('Persona creation should work properly with breadcrumb navigation', async ({
    page,
  }) => {
    await page.getByTestId('add-persona-button').click();

    await validateFormNameFieldInput({
      page,
      value: PERSONA_DETAILS.name,
      fieldName: 'Name',
      fieldSelector: '[data-testid="name"]',
      errorDivSelector: '#name_help',
    });

    await page.getByTestId('displayName').fill(PERSONA_DETAILS.displayName);

    await fillDescriptionBox(page, PERSONA_DETAILS.description);

    const userListResponse = page.waitForResponse(
      '/api/v1/users?limit=*&isBot=false*'
    );
    await page.getByTestId('add-users').click();
    await userListResponse;

    await waitForAllLoadersToDisappear(page);

    await waitForAllLoadersToDisappear(page);

    const searchUser = page.waitForResponse(
      `/api/v1/search/query?q=*${encodeURIComponent(
        user.responseData.displayName
      )}*`
    );
    await page.getByTestId('searchbar').fill(user.responseData.displayName);
    await searchUser;

    await page
      .locator('[data-testid="owner-option"]')
      .filter({ hasText: user.responseData.displayName })
      .click();
    await page.getByTestId('selectable-list-update-btn').click();

    const createPersonaResponse = waitForResponseWithStatus(
      page,
      (response) =>
        response.request().method() === 'POST' &&
        new URL(response.url()).pathname.endsWith('/api/v1/personas'),
      201
    );
    await page.getByRole('button', { name: 'Create' }).click();
    await createPersonaResponse;

    await navigateToPersonaSettings(page);

    await waitForAllLoadersToDisappear(page, 'skeleton-card-loader');

    await navigateToPersonaWithPagination(page, PERSONA_DETAILS.name, true);

    await expect(page).toHaveURL(/.*#customize-ui/);

    // Click on Governance category
    await page.locator('.setting-card-item[data-testid="governance"]').click();

    // Check URL hash
    await expect(page).toHaveURL(/.*#customize-ui.governance/);
    await expect(page.getByTestId('inactive-link')).toHaveText('Governance');

    // Click Persona Name (2nd item)
    await page
      .getByRole('link', {
        name: PERSONA_DETAILS.displayName,
        exact: true,
      })
      .click();

    // Verify redirect
    await expect(page).toHaveURL(/.*#customize-ui/);
    await expect(page).not.toHaveURL(/.*.governance/);

    // Test from Users tab
    await page.getByRole('tab', { name: 'Users' }).click();
    await expect(page).toHaveURL(/.*#users/);

    await page
      .getByRole('link', {
        name: PERSONA_DETAILS.displayName,
        exact: true,
      })
      .click();
    await expect(page).toHaveURL(/.*#customize-ui/);

    await page.getByRole('tab', { name: 'Users' }).click();

    await page.getByTestId('entity-header-name').waitFor({
      state: 'visible',
    });

    await expect(page.getByTestId('entity-header-name')).toContainText(
      PERSONA_DETAILS.name
    );

    await expect(page.getByTestId('entity-header-display-name')).toContainText(
      PERSONA_DETAILS.displayName
    );

    await expect(
      page.locator(
        '[data-testid="viewer-container"] [data-testid="markdown-parser"]'
      )
    ).toContainText(PERSONA_DETAILS.description);

    await expect(page.getByTestId(user.responseData.name)).toContainText(
      user.getUserDisplayName()
    );
  });

  test(
    'Persona update description flow should work properly',
    migratedTo.browser(
      'src/test/browser/customize-page/PersonaDetailsPage.browser.test.tsx'
    ),
    async ({ page }) => {
      await navigateToPersonaWithPagination(page, PERSONA_DETAILS.name, true);

      await page.getByTestId('edit-description').click();

      await page
        .locator(`[data-testid="markdown-editor"] ${descriptionBox}`)
        .clear();

      await page
        .locator(`[data-testid="markdown-editor"] ${descriptionBox}`)
        .fill('Updated description.');

      await page
        .locator(`[data-testid="markdown-editor"] [data-testid="save"]`)
        .click();

      await expect(
        page.locator(
          `[data-testid="viewer-container"] [data-testid="markdown-parser"]`
        )
      ).toContainText('Updated description.');
    }
  );

  test(
    'Persona rename flow should work properly',
    migratedTo.browser(
      'src/test/browser/customize-page/PersonaDetailsPage.browser.test.tsx'
    ),
    async ({ page }) => {
      await navigateToPersonaWithPagination(page, PERSONA_DETAILS.name, true);

      await updatePersonaDisplayName({ page, displayName: 'Test Persona' });

      await expect(
        page.getByTestId('entity-header-display-name')
      ).toContainText('Test Persona');

      await updatePersonaDisplayName({
        page,
        displayName: PERSONA_DETAILS.displayName,
      });

      await expect(
        page.getByTestId('entity-header-display-name')
      ).toContainText(PERSONA_DETAILS.displayName);
    }
  );

  test(
    'Remove users in persona should work properly',
    migratedTo.browser(
      'src/test/browser/customize-page/PersonaDetailsPage.browser.test.tsx'
    ),
    async ({ page }) => {
      await navigateToPersonaWithPagination(page, PERSONA_DETAILS.name, true);

      await waitForAllLoadersToDisappear(page);
      await page.getByRole('tab', { name: 'Users' }).click();

      await page
        .locator(
          `[data-row-key="${user.responseData.name}"] [data-testid="remove-user-btn"]`
        )
        .click();

      await expect(
        page.locator('[data-testid="remove-confirmation-modal"]')
      ).toContainText(
        `Are you sure you want to remove ${user.responseData.name}?`
      );

      const updateResponse = page.waitForResponse(`/api/v1/personas/*`);

      await page
        .locator('[data-testid="remove-confirmation-modal"]')
        .getByText('Confirm')
        .click();

      await updateResponse;
    }
  );

  test(
    'Delete persona should work properly',
    migratedTo.browser(
      'src/test/browser/customize-page/PersonaDetailsPage.browser.test.tsx'
    ),
    async ({ page }) => {
      await navigateToPersonaWithPagination(page, PERSONA_DETAILS.name, true);

      await page.click('[data-testid="manage-button"]');

      await page.click('[data-testid="delete-button-title"]');

      const deleteResponse = page.waitForResponse(
        `/api/v1/personas/*?hardDelete=true&recursive=false`
      );

      await page.click('[data-testid="confirm-button"]');
      await deleteResponse;

      await page.waitForURL('**/settings/persona');
    }
  );
});

test.describe.serial('Default persona setting and removal flow', () => {
  const user1 = new UserClass();

  test.beforeAll('Setup user for default persona flow', async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);
    await user1.create(apiContext);
    const adminResponse = await apiContext.get('/api/v1/users/name/admin');
    const adminData = await adminResponse.json();

    await persona1.create(apiContext, [user1.responseData.id, adminData.id]);
    await persona2.create(apiContext, [user1.responseData.id]);
    await afterAction();
  });

  test.afterAll(
    'Teardown user for default persona flow',
    async ({ browser }) => {
      const { apiContext, afterAction } = await createNewPage(browser);
      await Promise.all([
        user1.delete(apiContext),
        persona1.delete(apiContext),
        persona2.delete(apiContext),
        apiContext.delete(
          `/api/v1/personas/name/${encodeURIComponent(
            PERSONA_DETAILS.name
          )}?hardDelete=true`
        ),
      ]);
      await afterAction();
    }
  );

  // Stays in Playwright: two signed-in users: the admin sets and removes a default persona while the user's own session picks it up on reload
  test('Set and remove default persona should work properly', async ({
    adminPage,
    browser,
  }) => {
    const userContext = await browser.newContext({ storageState: undefined });
    const userPage = await userContext.newPage();

    await user1.signIn(userPage);

    test.slow(true);

    try {
      await test.step('Admin creates a persona and sets the default persona', async () => {
        await navigateToPersonaSettings(adminPage);
        await adminPage.getByTestId('add-persona-button').click();

        await validateFormNameFieldInput({
          page: adminPage,
          value: PERSONA_DETAILS.name,
          fieldName: 'Name',
          fieldSelector: '[data-testid="name"]',
          errorDivSelector: '#name_help',
        });

        await adminPage
          .getByTestId('displayName')
          .fill(PERSONA_DETAILS.displayName);

        await adminPage
          .locator(descriptionBox)
          .fill(PERSONA_DETAILS.description);

        const userListResponse = adminPage.waitForResponse(
          '/api/v1/users?limit=*&isBot=false*'
        );
        await adminPage.getByTestId('add-users').click();
        await userListResponse;

        await waitForAllLoadersToDisappear(adminPage);

        const searchUser = adminPage.waitForResponse(
          `/api/v1/search/query?q=*${encodeURIComponent(
            user1.responseData.displayName
          )}*`
        );
        await adminPage
          .getByTestId('searchbar')
          .fill(user1.responseData.displayName);
        await searchUser;

        await adminPage
          .locator('[data-testid="owner-option"]')
          .filter({ hasText: user1.responseData.displayName })
          .click();
        await adminPage.getByTestId('selectable-list-update-btn').click();

        const createPersonaResponse = waitForResponseWithStatus(
          adminPage,
          (response) =>
            response.request().method() === 'POST' &&
            new URL(response.url()).pathname.endsWith('/api/v1/personas'),
          201
        );
        await adminPage.getByRole('button', { name: 'Create' }).click();
        await createPersonaResponse;

        await navigateToPersonaSettings(adminPage);

        await waitForAllLoadersToDisappear(adminPage, 'skeleton-card-loader');

        await navigateToPersonaWithPagination(
          adminPage,
          PERSONA_DETAILS.name,
          true
        );

        await adminPage.getByRole('tab', { name: 'Users' }).click();

        await adminPage.getByTestId('entity-header-name').waitFor({
          state: 'visible',
        });

        await expect(adminPage.getByTestId('entity-header-name')).toContainText(
          PERSONA_DETAILS.name
        );

        await expect(
          adminPage.getByTestId('entity-header-display-name')
        ).toContainText(PERSONA_DETAILS.displayName);

        await expect(
          adminPage.locator(
            '[data-testid="viewer-container"] [data-testid="markdown-parser"]'
          )
        ).toContainText(PERSONA_DETAILS.description);

        await expect(
          adminPage.getByTestId(user1.responseData.name)
        ).toContainText(user1.getUserDisplayName());

        await setPersonaAsDefault(adminPage);
      });

      await test.step('User refreshes and checks the default persona is applied', async () => {
        await userPage.reload();
        await waitForAllLoadersToDisappear(userPage);
        await checkPersonaInProfile(userPage, PERSONA_DETAILS.displayName);
        await redirectToHomePage(userPage);
      });

      await test.step('Changing default persona', async () => {
        const personaListResponse =
          adminPage.waitForResponse(`/api/v1/personas?*`);

        await settingClick(adminPage, GlobalSettingOptions.PERSONA);
        await personaListResponse;
        await navigateToPersonaWithPagination(
          adminPage,
          persona1.responseData.fullyQualifiedName ??
            persona1.responseData.name,
          true
        );

        await setPersonaAsDefault(adminPage);
      });

      await test.step('Verify changed default persona for new user', async () => {
        await userPage.reload();
        await waitForAllLoadersToDisappear(userPage);
        await checkPersonaInProfile(
          userPage,
          persona1.responseData.displayName
        );
      });

      await test.step('Admin removes the default persona', async () => {
        await navigateToPersonaSettings(adminPage);
        await removePersonaDefault(
          adminPage,
          persona1.responseData?.fullyQualifiedName
        );
      });

      await test.step('User refreshes and sees no default persona', async () => {
        await userPage.reload();
        await waitForAllLoadersToDisappear(userPage);
        await checkPersonaInProfile(userPage); // Expect no persona again
      });
    } finally {
      await userContext.close();
    }
  });
});

test.describe.serial('Team persona setting flow', () => {
  const teamPersona = new PersonaClass();
  const teamPersona2 = new PersonaClass();
  const teamUser = new UserClass();
  const testTeam = new TeamClass();

  test.beforeAll(
    'Setup user, team and persona for team persona flow',
    async ({ browser }) => {
      const { apiContext, afterAction } = await createNewPage(browser);

      await teamUser.create(apiContext);

      testTeam.data.users = [teamUser.responseData.id];
      await testTeam.create(apiContext);

      await teamPersona.create(apiContext);
      await teamPersona2.create(apiContext);
      await afterAction();
    }
  );

  test.afterAll('Cleanup', async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);
    await testTeam.delete(apiContext);
    await teamUser.delete(apiContext);
    await teamPersona.delete(apiContext);
    await teamPersona2.delete(apiContext);
    await afterAction();
  });

  test(
    'Set default persona for team should work properly',
    migratedTo.split(
      'src/test/browser/teams/TeamDetails.browser.test.tsx',
      'TeamDefaultPersonaIT#test_teamPersonaIsNotAppliedAsDefaultOfMemberWithoutOne'
    ),
    async ({ adminPage }) => {
      test.slow(true);

      await test.step('Admin sets default persona for a team', async () => {
        await redirectToHomePage(adminPage);

        await testTeam.visitTeamPage(adminPage);

        // Click to edit default persona
        const personasLoadResponse = adminPage.waitForResponse((response) =>
          response.url().includes('/api/v1/personas')
        );
        await adminPage.getByTestId('default-edit-user-persona').click();

        // Wait for dropdown to open and options to load
        await adminPage.getByTestId('default-persona-select-list').waitFor();
        await adminPage.getByRole('listbox').waitFor({ state: 'visible' });
        const personaResponse = await personasLoadResponse;
        expect(personaResponse.status()).toBe(200);

        const option = adminPage.getByRole('option', {
          name: teamPersona.responseData.displayName,
        });

        await expect(option).toBeVisible();
        await option.click();

        const selectedPersona = adminPage
          .getByTestId('default-persona-select-list')
          .getByTestId('autocomplete-selected-item');

        // Verify the selected option is correct
        await expect(selectedPersona).toContainText(
          teamPersona.responseData.displayName
        );

        const teamPatchResponse = adminPage.waitForResponse('/api/v1/teams/*');

        // Save the default persona for team
        await adminPage
          .getByTestId('user-profile-default-persona-edit-save')
          .click();
        await teamPatchResponse;

        // Ensure dropdown closed
        await expect(adminPage.getByRole('listbox')).not.toBeVisible();

        // Verify persona renders in team UI
        await expect(adminPage.getByTestId('team-persona')).toContainText(
          teamPersona.responseData.displayName
        );

        // Verify switching to a different persona in the single-select dropdown replaces the first one
        const personasLoadResponse2 = adminPage.waitForResponse((response) =>
          response.url().includes('/api/v1/personas')
        );
        await adminPage.getByTestId('default-edit-user-persona').click();
        await adminPage.getByTestId('default-persona-select-list').waitFor();
        const personaResponse2 = await personasLoadResponse2;
        expect(personaResponse2.status()).toBe(200);

        // Single select: the current default is removed before picking another.
        await selectedPersona.getByRole('button').click();

        // Typing filters via the server-side search endpoint, not client-side.
        const personaSearchResponse = adminPage.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/personas/search') &&
            response.request().method() === 'GET'
        );
        await adminPage
          .getByTestId('default-persona-select-list')
          .getByRole('combobox')
          .fill(teamPersona2.responseData.displayName);
        const searchResponse = await personaSearchResponse;
        expect(searchResponse.status()).toBe(200);

        // Click the new persona (teamPersona2)
        const userPersonaOption = adminPage.getByRole('option', {
          name: teamPersona2.responseData.displayName,
        });
        await expect(userPersonaOption).toBeVisible();
        await userPersonaOption.click();

        // Verify the new option replaces the old option in the selection display
        await expect(selectedPersona).toHaveCount(1);
        await expect(selectedPersona).toContainText(
          teamPersona2.responseData.displayName
        );

        // Save it and re-verify
        const teamPatchSwitchResponse =
          adminPage.waitForResponse('/api/v1/teams/*');
        await adminPage
          .getByTestId('user-profile-default-persona-edit-save')
          .click();
        await teamPatchSwitchResponse;

        await expect(adminPage.getByTestId('team-persona')).toContainText(
          teamPersona2.responseData.displayName
        );

        // Revert it back to teamPersona for the rest of the test
        const personasLoadResponse3 = adminPage.waitForResponse((response) =>
          response.url().includes('/api/v1/personas')
        );
        await adminPage.getByTestId('default-edit-user-persona').click();
        await personasLoadResponse3;
        await selectedPersona.getByRole('button').click();
        await adminPage
          .getByTestId('default-persona-select-list')
          .getByRole('combobox')
          .click();
        const revertOption = adminPage.getByRole('option', {
          name: teamPersona.responseData.displayName,
        });
        await expect(revertOption).toBeVisible();
        await revertOption.click();
        const teamPatchRevertResponse =
          adminPage.waitForResponse('/api/v1/teams/*');
        await adminPage
          .getByTestId('user-profile-default-persona-edit-save')
          .click();
        const teamPatchRevertResponseData = await teamPatchRevertResponse;
        expect(teamPatchRevertResponseData.status()).toBe(200);
      });

      await test.step('Team persona is not auto-applied as the user default persona', async () => {
        // Navigate to the Users tab in the Team page
        await adminPage.getByTestId('users').click();

        // Wait for list to load and click on the specific user
        const userProfileResponse = adminPage.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/users/name/') &&
            response.request().method() === 'GET' &&
            response.status() === 200
        );
        await adminPage.getByTestId(teamUser.responseData.name).click();
        await userProfileResponse;

        await adminPage.getByTestId('persona-details-card').waitFor();

        const defaultPersonaChip = adminPage.getByTestId(
          'default-persona-chip'
        );
        // Asserted so the negative check below cannot pass against a chip that
        // never rendered.
        await expect(defaultPersonaChip).toBeVisible();

        // The inherited team persona must NOT be shown as the user's default
        // persona.
        //
        // Deliberately not asserting the literal "No default persona"
        // placeholder: when a user has no default persona the backend resolves
        // the field to the *system* default persona, which is global state this
        // test does not own. The sibling describe in this file sets and clears a
        // system default, and the environment ships with one pre-seeded, so the
        // placeholder only appears when unrelated work happens to have cleared
        // it. The invariant under test is just that the team's persona is not
        // auto-applied.
        await expect(defaultPersonaChip).not.toContainText(
          teamPersona.responseData.displayName
        );

        // The misleading inherited icon must not be rendered on the default persona
        await expect(
          adminPage.locator(
            '[data-testid="default-persona-chip"] .inherit-icon'
          )
        ).toHaveCount(0);
      });
    }
  );

  test(
    'Admin can remove the default persona for a team',
    migratedTo.split(
      'src/test/browser/teams/TeamDetails.browser.test.tsx',
      'TeamDefaultPersonaIT#test_removeDefaultPersonaViaPatch'
    ),
    async ({ adminPage, browser }) => {
      await test.step('Admin removes the default persona for a team', async () => {
        // Ensure the team has a default persona set via API before attempting removal
        const { apiContext, afterAction } = await createNewPage(browser);
        await testTeam.patch(apiContext, [
          {
            op: 'add',
            path: '/defaultPersona',
            value: {
              id: teamPersona.responseData.id,
              type: 'persona',
            },
          },
        ]);
        await afterAction();

        await redirectToHomePage(adminPage);
        await testTeam.visitTeamPage(adminPage);

        // Verify persona is displayed before trying to remove
        await expect(adminPage.getByTestId('team-persona')).toContainText(
          teamPersona.responseData.displayName
        );

        await adminPage.getByTestId('default-edit-user-persona').click();

        await waitForAllLoadersToDisappear(adminPage);

        await adminPage.getByTestId('default-persona-select-list').waitFor();

        await adminPage
          .getByTestId('default-persona-select-list')
          .getByTestId('autocomplete-selected-item')
          .getByRole('button')
          .click();

        // Removing the chip refocuses the field, which reopens the list over Save.
        await adminPage
          .getByTestId('default-persona-select-list')
          .getByRole('combobox')
          .press('Escape');

        const defaultPersonaChangeResponse =
          adminPage.waitForResponse('/api/v1/teams/*');

        // Save the changes
        await adminPage
          .locator('[data-testid="user-profile-default-persona-edit-save"]')
          .click();

        // Wait for the API call to complete and verify no default persona is shown
        await defaultPersonaChangeResponse;
        await expect(adminPage.getByTestId('team-persona')).toContainText(
          'No persona assigned'
        );
      });
    }
  );

  test(
    'User without permissions cannot edit team persona',
    migratedTo.browser('src/test/browser/teams/TeamDetails.browser.test.tsx'),
    async ({ dataConsumerPage }) => {
      await test.step('User without permissions cannot edit team persona', async () => {
        await redirectToHomePage(dataConsumerPage);
        await testTeam.visitTeamPage(dataConsumerPage);

        await expect(
          dataConsumerPage.getByTestId('default-edit-user-persona')
        ).not.toBeVisible();
      });
    }
  );

  test(
    'Non-group team types do not have a default persona setting',
    migratedTo.split(
      'src/test/browser/teams/TeamDetails.browser.test.tsx',
      'TeamDefaultPersonaIT#test_defaultPersonaRejectedForDepartment'
    ),
    async ({ adminPage, browser }) => {
      await test.step('Verify non-group teams cannot set a persona', async () => {
        const { apiContext, afterAction } = await createNewPage(browser);
        const businessUnitTeam = new TeamClass();
        businessUnitTeam.setTeamType('BusinessUnit');
        await businessUnitTeam.create(apiContext);

        await redirectToHomePage(adminPage);
        await businessUnitTeam.visitTeamPage(adminPage);

        await expect(adminPage.getByTestId('team-persona')).not.toBeVisible();
        await expect(
          adminPage.getByTestId('default-edit-user-persona')
        ).not.toBeVisible();

        // Cleanup
        await businessUnitTeam.delete(apiContext);
        await afterAction();
      });
    }
  );
});

let CURATED_DESCRIPTION_TEXT: string;
let WORD_TO_SEARCH: string;
let curatedAdminUser: UserClass;
let curatedPersona: PersonaClass;
let curatedTable: TableClass;

test.describe('Curated Assets – Description filter', () => {
  test.beforeAll('Setup', async ({ browser }) => {
    curatedAdminUser = new UserClass();
    curatedPersona = new PersonaClass();
    curatedTable = new TableClass();

    const UNIQUE_WORD = `unique-word-${uuid()}`;
    WORD_TO_SEARCH = `table with a unique description ${UNIQUE_WORD}.`;
    CURATED_DESCRIPTION_TEXT = `This is a curated table with a unique description ${UNIQUE_WORD}. It is bioluminescent and not an oscilloscope.`;

    const { afterAction, apiContext } = await createNewPage(browser);

    await curatedAdminUser.create(apiContext);
    await curatedAdminUser.setAdminRole(apiContext);
    await curatedPersona.create(apiContext, [curatedAdminUser.responseData.id]);

    await curatedTable.create(apiContext);
    await curatedTable.patch({
      apiContext,
      patchData: [
        {
          op: 'replace',
          path: '/description',
          value: CURATED_DESCRIPTION_TEXT,
        },
      ],
    });
    await waitForSearchIndexed(
      apiContext,
      curatedTable.entityResponseData.fullyQualifiedName,
      'table_search_index',
      { minVersion: curatedTable.entityResponseData.version }
    );

    await afterAction();
  });

  test.afterAll('Cleanup', async ({ browser }) => {
    const { afterAction, apiContext } = await createNewPage(browser);

    await curatedTable.delete(apiContext);
    await curatedPersona.delete(apiContext);
    await curatedAdminUser.delete(apiContext);

    await afterAction();
  });

  // Stays in Playwright: needs the real search index: the curated assets widget lists the tables the Description filter matches
  test('Description Contains filter – table with matching description appears in widget', async ({
    adminPage,
  }) => {
    await test.step('Navigate to persona settings and add curated assets widget', async () => {
      await redirectToHomePage(adminPage);
      await addCuratedAssetPlaceholder({
        page: adminPage,
        personaName: curatedPersona.responseData.name,
      });
    });

    await test.step('Click Create in curated assets widget and fill Description Contains filter', async () => {
      await adminPage
        .getByTestId('KnowledgePanel.CuratedAssets')
        .getByRole('button', { name: 'Create', exact: true })
        .click();

      await adminPage.locator('[data-testid="title-input"]').clear();
      await adminPage
        .locator('[data-testid="title-input"]')
        .fill('Description Contains Filter');

      await selectAssetTypes(adminPage, ['Table']);

      const rule0 = adminPage.getByTestId('query-builder-rule-0');
      const fieldSelect = rule0.getByTestId('advanced-search-field-select');
      const operatorSelect = rule0.getByTestId(
        'advanced-search-operator-select'
      );

      await expect(async () => {
        await selectOption(adminPage, fieldSelect, 'Description', true);
        await expect(fieldSelect.getByRole('combobox')).toHaveValue(
          'Description',
          { timeout: 2_000 }
        );
      }).toPass({ timeout: 30_000 });
      await expect(async () => {
        await selectOption(adminPage, operatorSelect, 'Contains');
        await expect(operatorSelect.getByRole('combobox')).toHaveValue(
          'Contains',
          { timeout: 2_000 }
        );
      }).toPass({ timeout: 30_000 });
      await rule0
        .locator(
          '[data-testid=advanced-search-value] input[type="text"]:not([role="combobox"])'
        )
        .fill(WORD_TO_SEARCH.toLowerCase());
    });

    await test.step('Save and verify table appears in curated assets widget', async () => {
      await expect(
        adminPage.locator('[data-testid="saveButton"]')
      ).toBeEnabled();

      const queryResponse = adminPage.waitForResponse((response) =>
        response.url().includes('/api/v1/search/query')
      );

      await adminPage.locator('[data-testid="saveButton"]').click();
      await queryResponse;
      await waitForAllLoadersToDisappear(adminPage, 'entity-list-skeleton');

      const tableName =
        curatedTable.entityResponseData.displayName ||
        curatedTable.entityResponseData.name;

      await expect(
        adminPage
          .getByTestId('KnowledgePanel.CuratedAssets')
          .getByTestId(`curated-asset-${tableName}`)
      ).toBeVisible();
    });
  });
});
