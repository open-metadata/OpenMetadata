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
import { PolicyClass } from '../../support/access-control/PoliciesClass';
import { RolesClass } from '../../support/access-control/RolesClass';
import { ChartClass } from '../../support/entity/ChartClass';
import { EntityDataClass } from '../../support/entity/EntityDataClass';
import { TableClass } from '../../support/entity/TableClass';
import { expect, test as base } from '../../support/fixtures/base';
import { TeamClass } from '../../support/team/TeamClass';
import { UserClass } from '../../support/user/UserClass';
import { createAdminApiContext, performAdminLogin } from '../../utils/admin';
import {
  redirectToHomePage,
  uuid,
  visitOwnProfilePage,
} from '../../utils/common';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import { pickEntityMatrix } from '../../utils/entityMatrix';
import { settingClick } from '../../utils/sidebar';
import {
  addUser,
  checkDataConsumerPermissions,
  checkForUserExistError,
  checkStewardPermissions,
  checkStewardServicesPermissions,
  generateToken,
  performUserLogin,
  permanentDeleteUser,
  resetPassword,
  revokeToken,
  searchUserByEmail,
  visitUserListPage,
  visitUserProfilePage,
} from '../../utils/user';

const userName = `pw-user-${uuid()}`;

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
let user3: UserClass;
let tableEntity: TableClass;
let tableEntity2: TableClass;
let dataStewardPermissionTableUrl: string;
let policy: PolicyClass;
let role: RolesClass;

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
  user3 = new UserClass();
  tableEntity = new TableClass();
  tableEntity2 = new TableClass();
  policy = new PolicyClass();
  role = new RolesClass();

  const { apiContext, afterAction } = await performAdminLogin(browser);

  await adminUser.create(apiContext);
  await adminUser.setAdminRole(apiContext);
  await dataConsumerUser.create(apiContext);
  await dataStewardUser.create(apiContext);
  await dataStewardUser.setDataStewardRole(apiContext);
  await user.create(apiContext);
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

  await afterAction();
});

test.describe('User with Admin Roles', () => {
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
  test('Token generation & revocation for Data Steward', async ({
    dataStewardPage,
  }) => {
    await redirectToHomePage(dataStewardPage);
    await visitOwnProfilePage(dataStewardPage);

    await dataStewardPage.getByTestId('access-token').click();
    await generateToken(dataStewardPage);
    await revokeToken(dataStewardPage);
  });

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
