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
import { GlobalSettingOptions } from '../../constant/settings';
import { TableClass } from '../../support/entity/TableClass';
import { expect, test } from '../../support/fixtures/userPages';
import { PersonaClass } from '../../support/persona/PersonaClass';
import { UserClass } from '../../support/user/UserClass';
import { selectOption } from '../../utils/advancedSearch';
import { deleteFixtureEntity } from '../../utils/apiResponse';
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
} from '../../utils/persona';
import { waitForSearchIndexed } from '../../utils/polling';
import { settingClick } from '../../utils/sidebar';
import { waitForResponseWithStatus } from '../../utils/waitHelpers';

const PERSONA_DETAILS = {
  name: `persona-with-%-${uuid()}`,
  displayName: `persona ${uuid()}`,
  description: `Persona description ${uuid()}.`,
};

// Its own name: both serial groups can run in one worker, where a shared name is created twice (409).
const DEFAULT_PERSONA_DETAILS = {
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

    await Promise.all([
      user.delete(apiContext),
      deleteFixtureEntity(
        apiContext,
        `/api/v1/personas/name/${encodeURIComponent(
          PERSONA_DETAILS.name
        )}?hardDelete=true`
      ),
    ]);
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
        deleteFixtureEntity(
          apiContext,
          `/api/v1/personas/name/${encodeURIComponent(
            DEFAULT_PERSONA_DETAILS.name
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
          value: DEFAULT_PERSONA_DETAILS.name,
          fieldName: 'Name',
          fieldSelector: '[data-testid="name"]',
          errorDivSelector: '#name_help',
        });

        await adminPage
          .getByTestId('displayName')
          .fill(DEFAULT_PERSONA_DETAILS.displayName);

        await adminPage
          .locator(descriptionBox)
          .fill(DEFAULT_PERSONA_DETAILS.description);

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
          DEFAULT_PERSONA_DETAILS.name,
          true
        );

        await adminPage.getByRole('tab', { name: 'Users' }).click();

        await adminPage.getByTestId('entity-header-name').waitFor({
          state: 'visible',
        });

        await expect(adminPage.getByTestId('entity-header-name')).toContainText(
          DEFAULT_PERSONA_DETAILS.name
        );

        await expect(
          adminPage.getByTestId('entity-header-display-name')
        ).toContainText(DEFAULT_PERSONA_DETAILS.displayName);

        await expect(
          adminPage.locator(
            '[data-testid="viewer-container"] [data-testid="markdown-parser"]'
          )
        ).toContainText(DEFAULT_PERSONA_DETAILS.description);

        await expect(
          adminPage.getByTestId(user1.responseData.name)
        ).toContainText(user1.getUserDisplayName());

        await setPersonaAsDefault(adminPage);
      });

      await test.step('User refreshes and checks the default persona is applied', async () => {
        await userPage.reload();
        await waitForAllLoadersToDisappear(userPage);
        await checkPersonaInProfile(
          userPage,
          DEFAULT_PERSONA_DETAILS.displayName
        );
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
