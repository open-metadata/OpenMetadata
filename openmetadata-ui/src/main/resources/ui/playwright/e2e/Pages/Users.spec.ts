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
import { Page } from '@playwright/test';
import { migratedTo } from '../../constant/migration';
import {
  DATA_CONSUMER_RULES,
  DATA_STEWARD_RULES,
  EDIT_DESCRIPTION_RULE,
  EDIT_GLOSSARY_TERM_RULE,
  EDIT_TAGS_RULE,
  EDIT_USER_FOR_TEAM_RULES,
  OWNER_TEAM_RULES,
  VIEW_ALL_RULE,
  VIEW_ALL_WITH_MATCH_TAG_CONDITION,
} from '../../constant/permission';
import { GlobalSettingOptions } from '../../constant/settings';
import { SidebarItem } from '../../constant/sidebar';
import { PolicyClass } from '../../support/access-control/PoliciesClass';
import { RolesClass } from '../../support/access-control/RolesClass';
import { ChartClass } from '../../support/entity/ChartClass';
import { EntityDataClass } from '../../support/entity/EntityDataClass';
import { TableClass } from '../../support/entity/TableClass';
import { expect, test as base } from '../../support/fixtures/base';
import { PersonaClass } from '../../support/persona/PersonaClass';
import { ClassificationClass } from '../../support/tag/ClassificationClass';
import { TeamClass } from '../../support/team/TeamClass';
import { UserClass } from '../../support/user/UserClass';
import { createAdminApiContext, performAdminLogin } from '../../utils/admin';
import {
  redirectToHomePage,
  toastNotification,
  uuid,
  visitOwnProfilePage,
} from '../../utils/common';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import { pickEntityMatrix } from '../../utils/entityMatrix';
import { settingClick, sidebarClick } from '../../utils/sidebar';
import { visitClassificationPage } from '../../utils/tag';
import {
  addUser,
  checkDataConsumerPermissions,
  checkEditOwnerButtonPermission,
  checkForUserExistError,
  checkStewardPermissions,
  checkStewardServicesPermissions,
  generateToken,
  hardDeleteUserProfilePage,
  performUserLogin,
  permanentDeleteUser,
  resetPassword,
  restoreUser,
  restoreUserProfilePage,
  revokeToken,
  searchUserByEmail,
  settingPageOperationPermissionCheck,
  softDeleteUser,
  softDeleteUserProfilePage,
  updateExpiration,
  updateUserDetails,
  visitUserListPage,
  visitUserProfilePage,
} from '../../utils/user';

const BROWSER_TESTS = 'src/test/browser/users';
const PROFILE = migratedTo.browser(
  `${BROWSER_TESTS}/UserProfile.browser.test.tsx`
);
const SETTINGS = migratedTo.browser(
  `${BROWSER_TESTS}/SettingsPermissions.browser.test.tsx`
);

// The UI part in a browser test; soft delete with restore, and hard delete,
// each in their own Java IT (one `Class#method` per marker).
const deleteAndRestore = (browserTest: string) => {
  const split = migratedTo.split(
    browserTest,
    'UserResourceIT#test_softDeleteAndRestoreUser'
  );

  return {
    tag: split.tag,
    annotation: [
      ...split.annotation,
      migratedTo.javaIT('UserResourceIT#test_hardDeleteUser').annotation,
    ],
  };
};

const userName = `pw-user-${uuid()}`;
const expirationTime = [1, 7, 30, 60, 90];

const updatedUserDetails = {
  name: userName,
  email: `${userName}@gmail.com`,
  updatedDisplayName: `Edited${uuid()}`,
  teamName: 'Applications',
  updatedDescription: `This is updated description ${uuid()}`,
  password: `User@${uuid()}`,
  newPassword: `NewUser@${uuid()}`,
};

let adminUser: UserClass;
let dataConsumerUser: UserClass;
let dataStewardUser: UserClass;
let user: UserClass;
let user2: UserClass;
let user3: UserClass;
let tableEntity: TableClass;
let tableEntity2: TableClass;
let dataStewardPermissionTableUrl: string;
let policy: PolicyClass;
let role: RolesClass;
let persona1: PersonaClass;
let persona2: PersonaClass;

const entities = [
  EntityDataClass.table1,
  EntityDataClass.topic1,
  EntityDataClass.dashboard1,
  EntityDataClass.pipeline1,
  EntityDataClass.mlModel1,
  EntityDataClass.metric1,
  EntityDataClass.chart1,
  EntityDataClass.storedProcedure1,
  EntityDataClass.apiEndpoint1,
  EntityDataClass.container1,
  EntityDataClass.searchIndex1,
  EntityDataClass.dashboardDataModel1,
  EntityDataClass.directory1,
  EntityDataClass.file1,
  EntityDataClass.spreadsheet1,
  EntityDataClass.worksheet1,
];

const test = base.extend<{
  adminPage: Page;
  dataConsumerPage: Page;
  dataStewardPage: Page;
}>({
  adminPage: async ({ browser }, use) => {
    const adminPage = await browser.newPage();
    await adminUser.signIn(adminPage);
    await use(adminPage);
    await adminPage.close();
  },
  dataConsumerPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await dataConsumerUser.signIn(page);
    await use(page);
    await page.close();
  },
  dataStewardPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await dataStewardUser.signIn(page);
    await use(page);
    await page.close();
  },
});

test.beforeAll('Setup pre-requests', async ({ browser }) => {
  test.setTimeout(test.info().timeout * 3);

  adminUser = new UserClass();
  dataConsumerUser = new UserClass();
  dataStewardUser = new UserClass();
  user = new UserClass();
  user2 = new UserClass();
  user3 = new UserClass();
  tableEntity = new TableClass();
  tableEntity2 = new TableClass();
  policy = new PolicyClass();
  role = new RolesClass();
  persona1 = new PersonaClass();
  persona2 = new PersonaClass();

  const { apiContext, afterAction } = await performAdminLogin(browser);

  await adminUser.create(apiContext);
  await adminUser.setAdminRole(apiContext);
  await dataConsumerUser.create(apiContext);
  await dataStewardUser.create(apiContext);
  await dataStewardUser.setDataStewardRole(apiContext);
  await user.create(apiContext);
  await user2.create(apiContext);
  await user3.create(apiContext);
  await user3.setAdminRole(apiContext);
  await tableEntity.create(apiContext);
  const { entity: dataStewardPermissionTable } = await tableEntity2.create(
    apiContext
  );
  await tableEntity2.setOwner(apiContext, {
    id: user3.responseData.id,
    type: 'user',
  });
  dataStewardPermissionTableUrl = `/table/${encodeURIComponent(
    dataStewardPermissionTable.fullyQualifiedName
  )}`;
  await policy.create(apiContext, DATA_STEWARD_RULES);
  await role.create(apiContext, [policy.responseData.name]);
  await persona1.create(apiContext, [adminUser.responseData.id]);
  await persona2.create(apiContext, [adminUser.responseData.id]);

  await afterAction();
});

test.describe('User with Admin Roles', () => {
  test('Update own admin details', PROFILE, async ({ adminPage }) => {
    await redirectToHomePage(adminPage);

    await updateUserDetails(
      adminPage,
      updatedUserDetails.updatedDisplayName,
      true
    );
  });

  test('Create and Delete user', async ({ adminPage }) => {
    await redirectToHomePage(adminPage);
    await visitUserListPage(adminPage);

    await addUser(adminPage, {
      ...updatedUserDetails,
      role: 'Data Consumer',
    });

    await visitUserProfilePage(adminPage, updatedUserDetails.name);

    await visitUserListPage(adminPage);

    await test.step('User is searchable by email', async () => {
      await searchUserByEmail(
        adminPage,
        updatedUserDetails.email,
        updatedUserDetails.name
      );
    });

    await test.step("User shouldn't be allowed to create User with same Email", async () => {
      await checkForUserExistError(adminPage, {
        name: updatedUserDetails.name,
        email: updatedUserDetails.email,
        password: updatedUserDetails.password,
      });
    });

    await permanentDeleteUser(
      adminPage,
      updatedUserDetails.name,
      updatedUserDetails.name,
      false
    );
  });

  test('Admin is searchable by email', async ({ adminPage }) => {
    await redirectToHomePage(adminPage);
    await settingClick(adminPage, GlobalSettingOptions.ADMINS);
    await searchUserByEmail(
      adminPage,
      adminUser.data.email,
      adminUser.responseData.name
    );
  });

  test(
    'Admin soft & hard delete and restore user',
    deleteAndRestore(`${BROWSER_TESTS}/UserListActions.browser.test.tsx`),
    async ({ adminPage }) => {
      await redirectToHomePage(adminPage);
      await visitUserListPage(adminPage);
      await softDeleteUser(
        adminPage,
        user2.responseData.name,
        user2.responseData.displayName
      );

      const fetchUsers = adminPage.waitForResponse(
        '/api/v1/users?**include=non-deleted'
      );
      await adminPage.fill('[data-testid="searchbar"]', '');
      await fetchUsers;

      await restoreUser(
        adminPage,
        user2.responseData.name,
        user2.responseData.displayName
      );

      await permanentDeleteUser(
        adminPage,
        user2.responseData.name,
        user2.responseData.displayName
      );
    }
  );

  test(
    'Admin soft & hard delete and restore user from profile page',
    deleteAndRestore(`${BROWSER_TESTS}/UserProfile.browser.test.tsx`),
    async ({ adminPage }) => {
      await redirectToHomePage(adminPage);
      await settingClick(adminPage, GlobalSettingOptions.USERS);
      await waitForAllLoadersToDisappear(adminPage.locator('.user-list-table'));
      await softDeleteUserProfilePage(
        adminPage,
        user.responseData.name,
        user.responseData.displayName
      );

      await restoreUserProfilePage(adminPage, user.responseData.displayName);
      await hardDeleteUserProfilePage(adminPage, user.responseData.displayName);
    }
  );
});

test.describe('User with Data Consumer Roles', () => {
  test('Token generation & revocation for Data Consumer', async ({
    dataConsumerPage,
  }) => {
    await redirectToHomePage(dataConsumerPage);
    await visitOwnProfilePage(dataConsumerPage);

    await dataConsumerPage.getByTestId('access-token').click();
    await generateToken(dataConsumerPage);
    await revokeToken(dataConsumerPage);
  });

  test(
    'Update token expiration for Data Consumer',
    PROFILE,
    async ({ dataConsumerPage }) => {
      await redirectToHomePage(dataConsumerPage);
      await visitOwnProfilePage(dataConsumerPage);

      await dataConsumerPage.getByTestId('access-token').click();

      await expect(
        dataConsumerPage.locator('[data-testid="no-token"]')
      ).toBeVisible();

      await dataConsumerPage.click('[data-testid="auth-mechanism"] > span');

      for (const expiry of expirationTime) {
        await updateExpiration(dataConsumerPage, expiry);
      }
    }
  );

  test(
    'User should have only view permission for glossary and tags for Data Consumer',
    migratedTo.browser(`${BROWSER_TESTS}/GovernanceReadOnly.browser.test.tsx`),
    async ({ dataConsumerPage }) => {
      const { apiContext, afterAction } = await createAdminApiContext();
      const userClassification = new ClassificationClass();

      try {
        await userClassification.create(apiContext);
        await redirectToHomePage(dataConsumerPage);

        // Check CRUD for Glossary
        await sidebarClick(dataConsumerPage, SidebarItem.GLOSSARY);

        await waitForAllLoadersToDisappear(dataConsumerPage);

        // Confirm the glossary page has rendered before asserting button absence
        await expect(
          dataConsumerPage.getByTestId('glossary-details')
        ).toBeVisible();

        await expect(
          dataConsumerPage.locator('[data-testid="add-glossary"]')
        ).not.toBeVisible();

        await expect(
          dataConsumerPage.locator('[data-testid="add-new-tag-button-header"]')
        ).not.toBeVisible();

        await expect(
          dataConsumerPage.locator('[data-testid="manage-button"]')
        ).not.toBeVisible();

        // Glossary Term Table Action column
        await expect(dataConsumerPage.getByText('Actions')).not.toBeVisible();

        // right panel
        await expect(
          dataConsumerPage.locator('[data-testid="add-domain"]')
        ).not.toBeVisible();
        await expect(
          dataConsumerPage.locator('[data-testid="edit-review-button"]')
        ).not.toBeVisible();

        const hasAddOwnerButton = dataConsumerPage.locator(
          '[data-testid="add-owner"]'
        );

        if (!hasAddOwnerButton) {
          await checkEditOwnerButtonPermission(dataConsumerPage);
        }

        // Check CRUD for Tags — navigate to Tags sidebar to verify create permission is absent
        await sidebarClick(dataConsumerPage, SidebarItem.TAGS);

        // Confirm the left panel has rendered before asserting button absence
        await expect(
          dataConsumerPage.getByTestId('tags-left-panel')
        ).toBeVisible();

        await expect(
          dataConsumerPage.locator('[data-testid="add-classification"]')
        ).not.toBeVisible();

        // System classification (e.g. Certification): manage button must NOT be visible
        await visitClassificationPage(
          dataConsumerPage,
          'Certification',
          'Certification'
        );

        // Confirm the header has rendered before asserting button absence
        await expect(dataConsumerPage.getByTestId('header')).toBeVisible();

        await expect(
          dataConsumerPage.locator('[data-testid="add-new-tag-button"]')
        ).not.toBeVisible();
        await expect(
          dataConsumerPage.locator('[data-testid="manage-button"]')
        ).not.toBeVisible();

        // User-created classification: manage button MUST be visible but show only Export
        await userClassification.visitPage(dataConsumerPage);

        // Confirm the header has rendered before asserting button presence/absence
        await expect(
          dataConsumerPage.getByTestId('entity-header-display-name')
        ).toContainText(userClassification.data.displayName);

        await expect(
          dataConsumerPage.locator('[data-testid="add-new-tag-button"]')
        ).not.toBeVisible();

        const manageButton = dataConsumerPage.getByTestId('manage-button');

        await expect(manageButton).toBeVisible();
        await manageButton.click();

        await expect(
          dataConsumerPage.getByTestId('export-button')
        ).toBeVisible();
        await expect(
          dataConsumerPage.getByTestId('import-button')
        ).not.toBeVisible();
      } finally {
        await userClassification.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'Operations for settings page for Data Consumer',
    SETTINGS,
    async ({ dataConsumerPage }) => {
      await settingPageOperationPermissionCheck(dataConsumerPage);
    }
  );

  test('Permissions for table details page for Data Consumer', async ({
    dataConsumerPage,
  }) => {
    test.slow(true);
    const permissionTable = new TableClass();
    const { apiContext, afterAction } = await createAdminApiContext();
    try {
      const { entity } = await permissionTable.create(apiContext);
      const tableFqn = entity.fullyQualifiedName;
      const tableId = entity.id;
      const tablePageUrl = `/table/${encodeURIComponent(tableFqn)}`;

      const ownerPatchResponse = await apiContext.patch(
        `/api/v1/tables/${tableId}`,
        {
          data: [
            {
              op: 'add',
              path: '/owners',
              value: [{ id: user3.responseData.id, type: 'user' }],
            },
          ],
          headers: {
            'Content-Type': 'application/json-patch+json',
          },
        }
      );

      expect(
        ownerPatchResponse.ok(),
        `Failed to patch table ${tableId}: ${await ownerPatchResponse.text()}`
      ).toBeTruthy();

      await dataConsumerPage.goto(tablePageUrl, {
        waitUntil: 'domcontentloaded',
      });
      await waitForAllLoadersToDisappear(dataConsumerPage);

      await checkDataConsumerPermissions(dataConsumerPage);
    } finally {
      await permissionTable.delete(apiContext).catch(() => undefined);
      await afterAction();
    }
  });

  test(
    'Update user details for Data Consumer',
    PROFILE,
    async ({ dataConsumerPage }) => {
      await redirectToHomePage(dataConsumerPage);

      await updateUserDetails(
        dataConsumerPage,
        updatedUserDetails.updatedDisplayName
      );
    }
  );

  test('Reset Password for Data Consumer', async ({ dataConsumerPage }) => {
    await redirectToHomePage(dataConsumerPage);

    await resetPassword(
      dataConsumerPage,
      dataConsumerUser.data.password,
      updatedUserDetails.password,
      updatedUserDetails.newPassword
    );

    await dataConsumerUser.logout(dataConsumerPage);

    await dataConsumerUser.signIn(
      dataConsumerPage,
      dataConsumerUser.data.email,
      updatedUserDetails.newPassword
    );

    await dataConsumerPage.goto(
      `/users/${encodeURIComponent(dataConsumerUser.responseData.name)}`,
      { waitUntil: 'domcontentloaded' }
    );

    await expect(
      dataConsumerPage.getByTestId('user-profile-manage-btn')
    ).toBeVisible();
  });
});

test.describe('User with Data Steward Roles', () => {
  test(
    'Update user details for Data Steward',
    PROFILE,
    async ({ dataStewardPage }) => {
      await redirectToHomePage(dataStewardPage);

      await updateUserDetails(
        dataStewardPage,
        updatedUserDetails.updatedDisplayName
      );
    }
  );

  test('Token generation & revocation for Data Steward', async ({
    dataStewardPage,
  }) => {
    await redirectToHomePage(dataStewardPage);
    await visitOwnProfilePage(dataStewardPage);

    await dataStewardPage.getByTestId('access-token').click();
    await generateToken(dataStewardPage);
    await revokeToken(dataStewardPage);
  });

  test(
    'Update token expiration for Data Steward',
    PROFILE,
    async ({ dataStewardPage }) => {
      await redirectToHomePage(dataStewardPage);
      await visitOwnProfilePage(dataStewardPage);

      await dataStewardPage.getByTestId('access-token').click();

      await expect(
        dataStewardPage.locator('[data-testid="no-token"]')
      ).toBeVisible();

      await dataStewardPage.click('[data-testid="auth-mechanism"] > span');

      for (const expiry of expirationTime) {
        await updateExpiration(dataStewardPage, expiry);
      }
    }
  );

  test(
    'Operations for settings page for Data Steward',
    SETTINGS,
    async ({ dataStewardPage }) => {
      await settingPageOperationPermissionCheck(dataStewardPage);
    }
  );

  test('Check permissions for Data Steward', async ({ dataStewardPage }) => {
    test.slow();

    await checkStewardServicesPermissions(dataStewardPage);

    await dataStewardPage.goto(dataStewardPermissionTableUrl, {
      waitUntil: 'domcontentloaded',
    });
    await waitForAllLoadersToDisappear(dataStewardPage);

    await checkStewardPermissions(dataStewardPage);
  });

  test('Reset Password for Data Steward', async ({ dataStewardPage }) => {
    await redirectToHomePage(dataStewardPage);

    await resetPassword(
      dataStewardPage,
      dataStewardUser.data.password,
      updatedUserDetails.password,
      updatedUserDetails.newPassword
    );

    await dataStewardUser.logout(dataStewardPage);

    await dataStewardUser.signIn(
      dataStewardPage,
      dataStewardUser.data.email,
      updatedUserDetails.newPassword
    );

    await dataStewardPage.goto(
      `/users/${encodeURIComponent(dataStewardUser.responseData.name)}`,
      { waitUntil: 'domcontentloaded' }
    );

    await expect(
      dataStewardPage.getByTestId('user-profile-manage-btn')
    ).toBeVisible();
  });
});

test.describe('User Profile Feed Interactions', () => {
  test.beforeAll(async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    const testMessage = 'Initial conversation thread for mention test';
    const entityLink = `<#E::table::${tableEntity.entityResponseData.fullyQualifiedName}>`;

    // user3 follows the table so the admin-authored conversation surfaces in
    // user3's OwnerOrFollows profile feed, while the feed-card avatar stays a
    // different user for the navigation assertion below.
    await tableEntity.followTable(apiContext, user3.responseData.id);

    await apiContext.post('/api/v1/conversations', {
      data: {
        message: testMessage,
        about: entityLink,
      },
    });

    const feedUrl = `/api/v1/conversations?entityLink=${encodeURIComponent(
      entityLink
    )}&limit=25`;

    await expect
      .poll(
        async () => {
          const response = await apiContext.get(feedUrl);
          const data = await response.json();

          return (data.data ?? []).some((thread: { message?: string }) =>
            thread.message?.includes(testMessage)
          );
        },
        { timeout: 60_000, intervals: [2_000] }
      )
      .toBe(true);

    await afterAction();
  });

  test(
    'Should navigate to user profile from feed card avatar click',
    PROFILE,
    async ({ browser }) => {
      const { page, afterAction } = await performUserLogin(browser, user3);

      await redirectToHomePage(page);
      const conversationsResponse = page.waitForResponse(
        (response) =>
          new URL(response.url()).pathname === '/api/v1/conversations' &&
          response.request().method() === 'GET'
      );
      await visitOwnProfilePage(page);
      await conversationsResponse;

      await page
        .getByTestId('message-container')
        .first()
        .waitFor({ state: 'visible' });

      const avatar = page
        .locator('#feedData [data-testid="message-container"]')
        .first()
        .locator('[data-testid="profile-avatar"]')
        .first();

      await avatar.hover();
      const popover = page.getByTestId('user-popover-card');
      await popover.waitFor({ state: 'visible' });

      // Get the expected username from the popover BEFORE clicking. The popover
      // renders an empty name until its user request resolves, so wait for the
      // resolved text instead of capturing an empty string.
      const userNameElement = popover.getByTestId('user-name');

      await expect(userNameElement).not.toBeEmpty();

      const expectedUserName = await userNameElement.textContent();

      // Set up response listener AFTER getting expected name and BEFORE clicking
      const userDetailsResponse = page.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/users/name/') &&
          response.request().method() === 'GET'
      );

      await userNameElement.click();
      const userData = await userDetailsResponse;
      expect(userData.status()).toBe(200);
      // redirecting on new page

      // Verify we navigated to the correct user's profile
      await expect(
        page.locator('[data-testid="user-display-name"]')
      ).toHaveText(expectedUserName ?? '');

      await afterAction();
    }
  );

  test(
    'Close the profile dropdown after redirecting to user profile page',
    PROFILE,
    async ({ adminPage }) => {
      await redirectToHomePage(adminPage);
      await adminPage.locator('[data-testid="dropdown-profile"] svg').click();
      await adminPage.locator('[role="menu"].profile-dropdown').waitFor({
        state: 'visible',
      });
      const userResponse = adminPage.waitForResponse(
        '/api/v1/users/name/*?fields=*&include=all'
      );
      await adminPage.getByTestId('user-name').click();
      await userResponse;

      await expect(
        adminPage.locator('.user-profile-dropdown-overlay')
      ).not.toBeVisible();
    }
  );
});

test.describe('User Profile Dropdown Persona Interactions', () => {
  test.beforeAll('Prerequisites', async ({ browser }) => {
    const { apiContext, afterAction } = await performUserLogin(
      browser,
      adminUser
    );

    await adminUser.patch({
      apiContext,
      patchData: [
        {
          op: 'add',
          path: '/personas',
          value: [
            {
              id: persona1.responseData.id,
              type: 'persona',
              name: persona1.responseData.name,
              fullyQualifiedName: persona1.responseData.fullyQualifiedName,
            },
            {
              id: persona2.responseData.id,
              type: 'persona',
              name: persona2.responseData.name,
              fullyQualifiedName: persona2.responseData.fullyQualifiedName,
            },
          ],
        },
        {
          op: 'add',
          path: '/defaultPersona',
          value: {
            id: persona1.responseData.id,
            name: persona1.responseData.name,
            displayName: persona1.responseData.displayName,
            fullyQualifiedName: persona1.responseData.fullyQualifiedName,
            type: 'persona',
          },
        },
      ],
    });

    await afterAction();
  });

  test(
    'Should display persona dropdown with pagination',
    PROFILE,
    async ({ adminPage }) => {
      // Open user profile dropdown
      await adminPage.locator('[data-testid="dropdown-profile"]').click();
      await adminPage.locator('[role="menu"].profile-dropdown').waitFor({
        state: 'visible',
      });

      // Verify personas section is visible
      await expect(adminPage.getByText('Switch Persona')).toBeVisible();

      // Initially should show limited personas (2 by default)
      const initialPersonaLabels = adminPage.locator(
        '[data-testid="persona-label"]'
      );
      const initialCount = await initialPersonaLabels.count();

      expect(initialCount).toBeLessThanOrEqual(2);

      // Check if "more" button exists and click it
      const moreButton = adminPage.getByText(/\d+ More/);
      if (await moreButton.isVisible()) {
        await moreButton.click();

        // Verify all personas are now visible
        const expandedPersonaLabels = adminPage.locator(
          '[data-testid="persona-label"]'
        );
        const expandedCount = await expandedPersonaLabels.count();

        expect(expandedCount).toBeGreaterThan(initialCount);
      }
    }
  );

  test(
    'Should display default persona tag correctly',
    PROFILE,
    async ({ adminPage }) => {
      // Open user profile dropdown
      await adminPage.locator('[data-testid="dropdown-profile"]').click();
      await adminPage.locator('[role="menu"].profile-dropdown').waitFor({
        state: 'visible',
      });

      // Expand personas if needed
      const moreButton = adminPage.getByText(/\d+ More/);
      if (await moreButton.isVisible()) {
        await moreButton.click();
      }

      const removedDefaultPersonaLabel = adminPage
        .locator('[data-testid="persona-label"]')
        .filter({ hasText: persona2.responseData.displayName });

      await expect(
        removedDefaultPersonaLabel.locator(
          '[data-testid="default-persona-tag"]'
        )
      ).not.toBeVisible();

      await expect(
        removedDefaultPersonaLabel.getByText('Selected', { exact: true })
      ).toHaveCount(0);
    }
  );

  test('Should switch personas correctly', PROFILE, async ({ adminPage }) => {
    // Open user profile dropdown
    await adminPage.locator('[data-testid="dropdown-profile"]').click();
    await adminPage.locator('[role="menu"].profile-dropdown').waitFor({
      state: 'visible',
    });

    // Expand personas if needed
    const moreButton = adminPage.getByText(/\d+ More/);
    if (await moreButton.isVisible()) {
      await moreButton.click();
    }

    // Find a non-default persona to select
    const personaLabels = adminPage.locator('[data-testid="persona-label"]');
    const personaCount = await personaLabels.count();

    if (personaCount > 1) {
      // Get the second persona (not the default one)
      const secondPersona = personaLabels.nth(1);

      // Click on the second persona
      const personaChangeResponse = adminPage.waitForResponse(
        '/api/v1/docStore/name/persona.*'
      );

      await secondPersona.click();

      // Wait for persona change API call
      await personaChangeResponse;

      // Close dropdown to see updated persona
      await adminPage.keyboard.press('Escape');

      // Reopen dropdown to verify the change
      await adminPage.locator('[data-testid="dropdown-profile"]').click();
      await adminPage.locator('[role="menu"].profile-dropdown').waitFor({
        state: 'visible',
      });

      // Verify the selected persona is marked as selected
      await expect(
        adminPage
          .getByTestId('persona-label')
          .getByText('Selected', { exact: true })
      ).toHaveCount(1);
    }
  });

  test(
    'Should handle persona sorting correctly',
    PROFILE,
    async ({ adminPage }) => {
      // Open user profile dropdown
      await adminPage.locator('[data-testid="dropdown-profile"]').click();
      await adminPage.locator('[role="menu"].profile-dropdown').waitFor({
        state: 'visible',
      });

      // Expand personas if needed
      const moreButton = adminPage.getByText(/\d+ More/);
      if (await moreButton.isVisible()) {
        await moreButton.click();
      }

      const personaLabels = adminPage.locator('[data-testid="persona-label"]');
      const personaCount = await personaLabels.count();

      if (personaCount > 1) {
        // First persona should have the default tag
        const firstPersona = personaLabels.first();

        await expect(
          firstPersona.locator('[data-testid="default-persona-tag"]')
        ).toBeVisible();

        // Get text of all personas to verify sorting
        const personaTexts = await personaLabels
          .locator('.default-persona-container .prose')
          .allTextContents();

        // Verify first one contains the default persona name
        expect(personaTexts[0]).toContain(
          persona1.responseData.displayName ?? persona1.responseData.name
        );
      }
    }
  );

  test(
    'Should handle default persona change and removal correctly',
    PROFILE,
    async ({ adminPage }) => {
      // Step 1: Verify default persona is initially selected
      await adminPage.locator('[data-testid="dropdown-profile"]').click();
      await adminPage.locator('[role="menu"].profile-dropdown').waitFor({
        state: 'visible',
      });

      // Expand personas if needed
      let moreButton = adminPage.getByText(/\d+ More/);
      if (await moreButton.isVisible()) {
        await moreButton.click();
      }

      // Verify first persona has default tag and is selected
      const personaLabels = adminPage.locator('[data-testid="persona-label"]');

      await expect(
        personaLabels.first().locator('[data-testid="default-persona-tag"]')
      ).toBeVisible();
      await expect(
        personaLabels.first().getByText('Selected', { exact: true })
      ).toHaveCount(1);

      // Get the current default persona name for later verification
      const originalDefaultPersonaText = await personaLabels
        .first()
        .locator('.default-persona-container .prose')
        .textContent();

      // Close dropdown
      await adminPage.keyboard.press('Escape');

      // Step 2: Go to profile page and change default persona
      await visitOwnProfilePage(adminPage);
      await adminPage.getByTestId('persona-details-card').waitFor();

      // Change default persona to the second persona
      await adminPage
        .locator('[data-testid="default-edit-user-persona"]')
        .click();
      await adminPage.getByTestId('default-persona-select-list').waitFor();

      await adminPage
        .getByTestId('default-persona-select-list')
        .getByTestId('autocomplete-selected-item')
        .getByRole('button')
        .click();
      await adminPage
        .getByTestId('default-persona-select-list')
        .getByRole('combobox')
        .click();
      await adminPage.getByRole('listbox').waitFor({ state: 'visible' });

      // Select the second persona as default
      await adminPage
        .getByRole('option', { name: persona2.data.displayName })
        .click();

      const defaultPersonaChangeResponse =
        adminPage.waitForResponse('/api/v1/users/*');

      await adminPage
        .locator('[data-testid="user-profile-default-persona-edit-save"]')
        .click();
      await defaultPersonaChangeResponse;

      // Step 3: Go back to home page and verify new default persona is selected
      await redirectToHomePage(adminPage);

      await adminPage.locator('[data-testid="dropdown-profile"]').click();
      await adminPage.locator('[role="menu"].profile-dropdown').waitFor({
        state: 'visible',
      });

      // Expand personas if needed
      moreButton = adminPage.getByText(/\d+ More/);
      if (await moreButton.isVisible()) {
        await moreButton.click();
      }

      // Verify the new default persona (persona2) is now first and selected
      const updatedPersonaLabels = adminPage.locator(
        '[data-testid="persona-label"]'
      );
      const newDefaultPersonaLocator = updatedPersonaLabels
        .first()
        .locator('.default-persona-container .prose');

      await expect(newDefaultPersonaLocator).toContainText(
        persona2.responseData.displayName
      );
      await expect(newDefaultPersonaLocator).not.toHaveText(
        originalDefaultPersonaText ?? ''
      );

      await expect(
        updatedPersonaLabels
          .first()
          .locator('[data-testid="default-persona-tag"]')
      ).toBeVisible();
      await expect(
        updatedPersonaLabels.first().getByText('Selected', { exact: true })
      ).toHaveCount(1);

      // Close dropdown
      await adminPage.keyboard.press('Escape');

      // Step 4: Go back to profile and remove default persona
      await visitOwnProfilePage(adminPage);
      await adminPage.getByTestId('persona-details-card').waitFor();

      // Remove default persona
      await adminPage
        .locator('[data-testid="default-edit-user-persona"]')
        .click();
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

      const removePersonaResponse =
        adminPage.waitForResponse('/api/v1/users/*');
      await adminPage
        .locator('[data-testid="user-profile-default-persona-edit-save"]')
        .click();
      await removePersonaResponse;

      // Verify NO notification appears when removing default persona
      await expect(adminPage.getByTestId('alert-bar')).not.toBeVisible();

      // Verify "No default persona" message appears
      await expect(adminPage.getByText('No default persona')).toBeVisible();

      // Step 5: Go back to home page and verify no default persona in dropdown
      await redirectToHomePage(adminPage);

      await adminPage.locator('[data-testid="dropdown-profile"]').click();
      await adminPage.locator('[role="menu"].profile-dropdown').waitFor({
        state: 'visible',
      });

      // Expand personas if needed
      moreButton = adminPage.getByText(/\d+ More/);
      if (await moreButton.isVisible()) {
        await moreButton.click();
      }

      // A system-wide default persona may still appear as a fallback, so scope the
      // assertions to the user's own personas instead of the whole dropdown list.
      const finalPersonaLabels = adminPage.locator(
        '[data-testid="persona-label"]'
      );

      for (const personaName of [
        persona1.responseData.displayName,
        persona2.responseData.displayName,
      ]) {
        const userPersonaLabel = finalPersonaLabels.filter({
          hasText: personaName,
        });

        await expect(
          userPersonaLabel.locator('[data-testid="default-persona-tag"]')
        ).not.toBeVisible();

        await expect(
          userPersonaLabel.getByText('Selected', { exact: true })
        ).toHaveCount(0);
      }
    }
  );
});

test.describe('User Profile Persona Interactions', () => {
  test.beforeEach(async ({ browser }) => {
    const { apiContext, afterAction } = await performUserLogin(
      browser,
      adminUser
    );

    // Patch admin user to add personas
    await adminUser.patch({
      apiContext,
      patchData: [
        {
          op: 'add',
          path: '/personas',
          value: [
            {
              id: persona1.responseData.id,
              type: 'persona',
              name: persona1.responseData.name,
              fullyQualifiedName: persona1.responseData.fullyQualifiedName,
            },
            {
              id: persona2.responseData.id,
              type: 'persona',
              name: persona2.responseData.name,
              fullyQualifiedName: persona2.responseData.fullyQualifiedName,
            },
          ],
        },
      ],
    });

    await afterAction();
  });

  test(
    'Should add, remove, and navigate to persona pages for Personas section',
    PROFILE,
    async ({ adminPage }) => {
      test.slow(true);

      await redirectToHomePage(adminPage);
      await visitOwnProfilePage(adminPage);

      // Wait for the persona card to be visible
      await adminPage.getByTestId('persona-details-card').waitFor();

      // Test clicking on persona chip to navigate to persona page
      await test.step('Navigate to persona page by clicking on persona chip', async () => {
        const personaCard = adminPage.locator(
          '[data-testid="persona-details-card"]'
        );
        const personaChip = personaCard
          .locator('[data-testid="chip-container"] [data-testid="tag-chip"]')
          .first();
        const personaLink = personaChip.locator('a').first();

        // Verify the persona link has text content
        await expect(personaLink).not.toHaveText('');

        // Click the persona link to navigate
        await personaLink.click();

        // Verify we're on the persona page
        expect(adminPage.url()).toContain('/persona/');
      });

      // Navigate back to user profile for removal test
      await test.step('Navigate back to user profile', async () => {
        await visitOwnProfilePage(adminPage);
        await adminPage.getByTestId('persona-details-card').waitFor();
      });

      // Test removing personas
      await test.step('Remove personas from user profile', async () => {
        // Click edit button for Personas section
        await adminPage
          .locator('[data-testid="edit-user-persona"]')
          .first()
          .click();

        // Wait for persona popover to be visible
        await adminPage.getByTestId('persona-select-list').waitFor();

        // Clear all selected personas
        const personaSelect = adminPage.getByTestId('persona-select-list');
        const selectedPersonaChips = personaSelect.getByTestId(
          'autocomplete-selected-item'
        );
        // The open list hides the chips from the accessibility tree, and each
        // removal refocuses the field and reopens it.
        const closePersonaList = () =>
          personaSelect.getByRole('combobox').press('Escape');
        await closePersonaList();
        // Only the first few chips render at once, so re-read after each removal.
        let [chipName] = await selectedPersonaChips.allTextContents();
        while (chipName) {
          await selectedPersonaChips
            .filter({ hasText: chipName })
            .getByRole('button')
            .click();
          await closePersonaList();
          [chipName] = await selectedPersonaChips.allTextContents();
        }

        const updateUserPromise = adminPage.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/users/') &&
            response.request().method() === 'PATCH'
        );

        // Save the changes
        await adminPage
          .locator('[data-testid="user-profile-persona-edit-save"]')
          .click();

        // Wait for the API call to complete and verify no personas are shown
        const updateUserResponse = await updateUserPromise;
        expect(updateUserResponse.status()).toBe(200);
        await expect(
          adminPage
            .getByTestId('persona-details-card')
            .getByText('No persona assigned')
        ).toBeVisible();
      });
    }
  );

  test(
    'Should add, remove, and navigate to persona pages for Default Persona section',
    PROFILE,
    async ({ adminPage }) => {
      test.slow(true);

      await redirectToHomePage(adminPage);
      await visitOwnProfilePage(adminPage);

      // Wait for the persona card to be visible
      await adminPage.getByTestId('persona-details-card').waitFor();

      // Test adding default persona
      await test.step('Add default persona to user profile', async () => {
        // Click edit button for Default Persona section using specific test ID
        await adminPage
          .locator('[data-testid="default-edit-user-persona"]')
          .click();

        // Wait for persona popover to be visible
        await adminPage.getByTestId('default-persona-select-list').waitFor();

        // Wait for dropdown to open and options to load
        await adminPage.getByRole('listbox').waitFor({ state: 'visible' });

        await adminPage
          .getByRole('option', { name: persona1.responseData.displayName })
          .click();

        // Save the changes
        const savePersonaResponse =
          adminPage.waitForResponse('/api/v1/users/*');
        await adminPage
          .locator('[data-testid="user-profile-default-persona-edit-save"]')
          .click();

        // Wait for the API call to complete and default persona to appear
        await savePersonaResponse;

        // Check that success notification appears with correct message
        await toastNotification(
          adminPage,
          `Your Default Persona changed to ${persona1.responseData.displayName}`
        );

        await adminPage
          .getByTestId('default-persona-chip')
          .getByTestId('tag-chip')
          .waitFor();
      });

      // Test clicking on default persona chip to navigate to persona page
      await test.step('Navigate to persona page by clicking on default persona chip', async () => {
        const defaultPersonaChip = adminPage
          .getByTestId('default-persona-chip')
          .getByTestId('tag-chip');
        const personaLink = defaultPersonaChip.locator('a').first();

        // Verify the persona link has text content
        await expect(personaLink).not.toHaveText('');

        // Click the persona link to navigate
        await personaLink.click();

        // Verify we're on the persona page
        expect(adminPage.url()).toContain('/persona/');
      });

      // Navigate back to user profile for removal test
      await test.step('Navigate back to user profile', async () => {
        await visitOwnProfilePage(adminPage);
        await adminPage.getByTestId('persona-details-card').waitFor();

        // The "Default Persona changed to …" success toast from the add step is a
        // success variant with no close button, and its react-aria auto-dismiss
        // timer can be starved by the intervening navigation churn. The toast
        // region lives at the app root and survives SPA navigation, so the stale
        // toast can still be on screen — which would make the removal step's
        // "no notification appears" assertion resolve to it. Reload to guarantee a
        // clean toast region before asserting the removal shows no notification.
        await adminPage.reload({ waitUntil: 'domcontentloaded' });
        await adminPage.getByTestId('persona-details-card').waitFor();
      });

      // Test removing default persona
      await test.step('Remove default persona from user profile', async () => {
        // Click edit button for Default Persona section using specific test ID
        await adminPage
          .locator('[data-testid="default-edit-user-persona"]')
          .click();

        await waitForAllLoadersToDisappear(adminPage);

        // Wait for persona popover to be visible
        await adminPage.getByTestId('default-persona-select-list').waitFor();

        // Clear the selected default persona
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
          adminPage.waitForResponse('/api/v1/users/*');

        // Save the changes
        await adminPage
          .locator('[data-testid="user-profile-default-persona-edit-save"]')
          .click();

        // Wait for the API call to complete and verify no default persona is shown
        await defaultPersonaChangeResponse;

        // Verify NO notification appears when removing default persona
        await expect(adminPage.getByTestId('alert-bar')).not.toBeVisible();

        await expect(adminPage.getByText('No default persona')).toBeVisible();
      });
    }
  );
});

base.describe(
  'Users Performance around application with multiple team inheriting roles and policy',
  () => {
    const policy = new PolicyClass();
    const policy2 = new PolicyClass();
    const policy3 = new PolicyClass();
    const policy4 = new PolicyClass();
    const policy5 = new PolicyClass();
    const role = new RolesClass();
    const role2 = new RolesClass();
    const role3 = new RolesClass();
    const role4 = new RolesClass();
    const role5 = new RolesClass();

    const user = new UserClass();
    const chart = new ChartClass();
    const userPerformanceEntities = entities.map((entity) =>
      entity === EntityDataClass.chart1 ? chart : entity
    );

    base.beforeAll('Setup pre-requests', async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);

      await user.create(apiContext);

      await Promise.all([
        policy.create(apiContext, DATA_STEWARD_RULES),
        policy2.create(apiContext, DATA_CONSUMER_RULES),
        policy3.create(apiContext, VIEW_ALL_RULE),
        policy4.create(apiContext, VIEW_ALL_WITH_MATCH_TAG_CONDITION),
        policy5.create(apiContext, [
          ...OWNER_TEAM_RULES,
          ...EDIT_TAGS_RULE,
          ...EDIT_USER_FOR_TEAM_RULES,
          ...EDIT_DESCRIPTION_RULE,
          ...EDIT_GLOSSARY_TERM_RULE,
        ]),
      ]);

      await Promise.all([
        role.create(apiContext, [policy.responseData.name]),
        role2.create(apiContext, [policy2.responseData.name]),
        role3.create(apiContext, [policy3.responseData.name]),
        role4.create(apiContext, [policy4.responseData.name]),
        role5.create(apiContext, [policy5.responseData.name]),
      ]);

      const createTeam = (roleId: string) =>
        new TeamClass({
          name: `PW%data_consumer_team-${uuid()}`,
          displayName: `PW Data Consumer Team ${uuid()}`,
          description: 'playwright data consumer team description',
          teamType: 'Group',
          users: [user.responseData.id],
          defaultRoles: [roleId],
        });

      const team = createTeam(role.responseData.id ?? '');
      const team2 = createTeam(role2.responseData.id ?? '');
      const team3 = createTeam(role3.responseData.id ?? '');
      const team4 = createTeam(role4.responseData.id ?? '');
      const team5 = createTeam(role5.responseData.id ?? '');

      await Promise.all([
        team.create(apiContext),
        team2.create(apiContext),
        team3.create(apiContext),
        team4.create(apiContext),
        team5.create(apiContext),
        chart.create(apiContext),
      ]);

      await afterAction();
    });

    base.afterAll('Cleanup user performance chart', async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);

      await chart.delete(apiContext);
      await afterAction();
    });

    for (const entity of pickEntityMatrix(__filename, userPerformanceEntities, [
      EntityDataClass.table1,
    ])) {
      base(
        `User Performance across different entities pages - ${entity.getType()}`,
        async ({ browser }) => {
          const { page, afterAction } = await performUserLogin(browser, user);

          try {
            await entity.visitEntityPage(page);
            await waitForAllLoadersToDisappear(page);

            await expect(page.getByTestId('entity-header-name')).toHaveText(
              entity.entityResponseData.name
            );

            const activityResponse = page.waitForResponse(
              (response) =>
                new URL(response.url()).pathname.startsWith(
                  '/api/v1/activity/entity/'
                ) && response.request().method() === 'GET'
            );

            await page.getByTestId('activity_feed').click();
            await activityResponse;

            await waitForAllLoadersToDisappear(page);

            await expect(
              page.getByTestId('global-setting-left-panel').getByText('All')
            ).toBeVisible();

            await expect(
              page.getByTestId('global-setting-left-panel').getByText('Tasks')
            ).toBeVisible();

            const lineageResponse = page.waitForResponse(
              `/api/v1/lineage/getLineage?fqn=${entity.entityResponseData.fullyQualifiedName}&type=**`
            );

            await page.getByTestId('lineage').click();
            await lineageResponse;

            await waitForAllLoadersToDisappear(page);

            await expect(
              page.getByTestId(
                `lineage-node-${entity.entityResponseData.fullyQualifiedName}`
              )
            ).toBeVisible();
          } finally {
            await afterAction();
          }
        }
      );
    }
  }
);
