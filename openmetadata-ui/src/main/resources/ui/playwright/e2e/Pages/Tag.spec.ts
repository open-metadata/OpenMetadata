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
import { PolicyClass } from '../../support/access-control/PoliciesClass';
import { RolesClass } from '../../support/access-control/RolesClass';
import { test as base } from '../../support/fixtures/base';
import { ClassificationClass } from '../../support/tag/ClassificationClass';
import { TagClass } from '../../support/tag/TagClass';
import { TeamClass } from '../../support/team/TeamClass';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import { getApiContext, redirectToHomePage, uuid } from '../../utils/common';
import {
  addAssetsToTag,
  LIMITED_USER_RULES,
  removeAssetsFromTag,
  setupAssetsForTag,
  verifyEntityTypeFilterInTagAssets,
} from '../../utils/tag';

base.describe.configure({ mode: 'serial' });

const adminUser = new UserClass();
const dataConsumerUser = new UserClass();
const dataStewardUser = new UserClass();
const limitedAccessUser = new UserClass();

const test = base.extend<{
  adminPage: Page;
  dataConsumerPage: Page;
  dataStewardPage: Page;
  limitedAccessPage: Page;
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
  limitedAccessPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await limitedAccessUser.signIn(page);
    await use(page);
    await page.close();
  },
});

base.beforeAll('Setup pre-requests', async ({ browser }) => {
  const { apiContext, afterAction } = await performAdminLogin(browser);
  await adminUser.create(apiContext);
  await adminUser.setAdminRole(apiContext);
  await dataConsumerUser.create(apiContext);
  await dataStewardUser.create(apiContext);
  await dataStewardUser.setDataStewardRole(apiContext);
  await limitedAccessUser.create(apiContext);
  await afterAction();
});

test.describe('Tag Page with Admin Roles', () => {
  const classification1 = new ClassificationClass();
  const tag1 = new TagClass({
    classification: classification1.data.name,
  });

  test.beforeAll('Setup pre-requests', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    await classification1.create(apiContext);
    await tag1.create(apiContext);
    await afterAction();
  });

  // Stays in Playwright: added assets must come back from the real search index on the Assets tab and its entity-type filter.
  test('Add and Remove Assets', async ({ adminPage }) => {
    test.slow();
    await redirectToHomePage(adminPage);
    const { assets, assetCleanup } = await setupAssetsForTag(adminPage);

    await test.step('Add Asset ', async () => {
      await addAssetsToTag(adminPage, assets, tag1);
    });

    await test.step('Verify EntityType Filter', async () => {
      await verifyEntityTypeFilterInTagAssets(adminPage, assets);
    });

    await test.step('Delete Asset', async () => {
      await removeAssetsFromTag(adminPage, assets, tag1);
      await assetCleanup();
    });
  });
});

test.describe('Tag Page with Data Consumer Roles', () => {
  const classification = new ClassificationClass({
    provider: 'user',
    mutuallyExclusive: true,
  });
  const tag = new TagClass({
    classification: classification.data.name,
  });

  test.beforeAll('Setup pre-requests', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    await classification.create(apiContext);
    await tag.create(apiContext);
    await afterAction();
  });

  // Stays in Playwright: added assets must come back from the real search index on the Assets tab and its entity-type filter.
  test('Add and Remove Assets for Data Consumer', async ({
    adminPage,
    dataConsumerPage,
  }) => {
    // Three full navigation cycles (add, filter check, remove) overrun the
    // default budget on slow CI shards — the merge-queue ejection in #32629.
    test.slow();

    const { assets, assetCleanup } = await setupAssetsForTag(adminPage);
    await redirectToHomePage(dataConsumerPage);

    await test.step('Add Asset ', async () => {
      await addAssetsToTag(dataConsumerPage, assets, tag);
    });

    await test.step('Verify EntityType Filter', async () => {
      await verifyEntityTypeFilterInTagAssets(dataConsumerPage, assets);
    });

    await test.step('Delete Asset', async () => {
      await removeAssetsFromTag(dataConsumerPage, assets, tag);
      await assetCleanup();
    });
  });
});

test.describe('Tag Page with Data Steward Roles', () => {
  const classification = new ClassificationClass({
    provider: 'user',
    mutuallyExclusive: true,
  });
  const tag = new TagClass({
    classification: classification.data.name,
  });

  test.beforeAll('Setup pre-requests', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    await classification.create(apiContext);
    await tag.create(apiContext);
    await afterAction();
  });

  // Stays in Playwright: added assets must come back from the real search index on the Assets tab and its entity-type filter.
  test('Add and Remove Assets for Data Steward', async ({
    adminPage,
    dataStewardPage,
  }) => {
    test.slow();
    const { assets, assetCleanup } = await setupAssetsForTag(adminPage);
    await redirectToHomePage(dataStewardPage);

    await test.step('Add Asset ', async () => {
      await addAssetsToTag(dataStewardPage, assets, tag);
    });

    await test.step('Verify EntityType Filter', async () => {
      await verifyEntityTypeFilterInTagAssets(dataStewardPage, assets);
    });

    await test.step('Delete Asset', async () => {
      await removeAssetsFromTag(dataStewardPage, assets, tag);
      await assetCleanup();
    });
  });
});

test.describe('Tag Page with Limited EditTag Permission', () => {
  const classification = new ClassificationClass({
    provider: 'user',
    mutuallyExclusive: true,
  });
  const tag = new TagClass({
    classification: classification.data.name,
  });
  const id = uuid();
  const policy = new PolicyClass();
  const role = new RolesClass();
  let limitedAccessTeam: TeamClass | null = null;

  test.beforeAll('Setup pre-requests', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    await classification.create(apiContext);
    await tag.create(apiContext);
    await policy.create(apiContext, LIMITED_USER_RULES);
    await role.create(apiContext, [policy.responseData.name]);

    limitedAccessTeam = new TeamClass({
      name: `PW%limited_user_access_team-${id}`,
      displayName: `PW Limited User Access Team ${id}`,
      description: 'playwright data steward team description',
      teamType: 'Group',
      users: [limitedAccessUser.responseData.id],
      defaultRoles: role.responseData.id ? [role.responseData.id] : [],
    });
    await limitedAccessTeam.create(apiContext);
    await afterAction();
  });

  test.afterAll('Cleanup', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);

    await tag.delete(apiContext);
    await policy.delete(apiContext);
    await role.delete(apiContext);
    if (limitedAccessTeam) {
      await limitedAccessTeam.delete(apiContext);
    }
    await afterAction();
  });

  // Stays in Playwright: added assets must come back from the real search index on the Assets tab and its entity-type filter.
  test('Add and Remove Assets and Check Restricted Entity', async ({
    adminPage,
    limitedAccessPage,
  }) => {
    // Two authenticated contexts (admin + limitedAccess) plus asset setup,
    // add and remove flows on a separate user, and two full tag.visitPage
    // navigations. Empirically ~90 s on a fresh CI runner — the default 60 s
    // budget makes the second visitPage race with test teardown, leaving
    // removeAssetsFromTag's response wait dangling with a closed context on
    // retry. test.slow() extends the budget to what the flow actually needs.
    test.slow();

    const { afterAction } = await getApiContext(adminPage);
    const { assets, otherAsset, assetCleanup } = await setupAssetsForTag(
      adminPage
    );
    try {
      await redirectToHomePage(limitedAccessPage);

      await test.step('Add Asset ', async () => {
        await addAssetsToTag(limitedAccessPage, assets, tag, otherAsset);
      });

      await test.step('Delete Asset', async () => {
        await removeAssetsFromTag(limitedAccessPage, assets, tag);
      });
    } finally {
      await assetCleanup();
      await afterAction();
    }
  });
});
