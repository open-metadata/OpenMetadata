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
import { ACTION_TIMEOUT } from '../../constant/common';
import { migratedTo } from '../../constant/migration';
import { SidebarItem } from '../../constant/sidebar';
import { PolicyClass } from '../../support/access-control/PoliciesClass';
import { RolesClass } from '../../support/access-control/RolesClass';
import { Domain } from '../../support/domain/Domain';
import { EntityTypeEndpoint } from '../../support/entity/Entity.interface';
import { expect, test as base } from '../../support/fixtures/base';
import { ClassificationClass } from '../../support/tag/ClassificationClass';
import { TagClass } from '../../support/tag/TagClass';
import { TeamClass } from '../../support/team/TeamClass';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import { getApiContext, redirectToHomePage, uuid } from '../../utils/common';
import {
  addMultiOwner,
  removeOwner,
  waitForAllLoadersToDisappear,
} from '../../utils/entity';
import { sidebarClick } from '../../utils/sidebar';
import {
  addAssetsToTag,
  editTagPageDescription,
  fillTagForm,
  LIMITED_USER_RULES,
  NEW_TAG,
  removeAssetsFromTag,
  setupAssetsForTag,
  submitForm,
  validateForm,
  verifyCertificationTagPageUI,
  verifyEntityTypeFilterInTagAssets,
  verifyTagPageUI,
} from '../../utils/tag';
import { visitUserProfilePage } from '../../utils/user';
import { waitForResponseWithStatus } from '../../utils/waitHelpers';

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
  const classification = new ClassificationClass({
    provider: 'user',
    mutuallyExclusive: true,
  });
  const tag = new TagClass({
    classification: classification.data.name,
  });
  const classification1 = new ClassificationClass();
  const tag1 = new TagClass({
    classification: classification1.data.name,
  });
  const user1 = new UserClass();
  const domain = new Domain();

  test.beforeAll('Setup pre-requests', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    await classification.create(apiContext);
    await classification1.create(apiContext);
    await tag.create(apiContext);
    await tag1.create(apiContext);
    await user1.create(apiContext);
    await domain.create(apiContext);
    await afterAction();
  });

  test(
    'Verify Tag UI',
    migratedTo.browser('src/test/browser/tags/TagPage.browser.test.tsx'),
    async ({ adminPage }) => {
      await verifyTagPageUI(adminPage, classification.data.name, tag);
    }
  );

  test(
    'Certification Page should not have Asset button',
    migratedTo.browser('src/test/browser/tags/TagPage.browser.test.tsx'),
    async ({ adminPage }) => {
      await verifyCertificationTagPageUI(adminPage);
    }
  );

  test(
    'Rename Tag name',
    migratedTo.browser('src/test/browser/tags/TagPage.browser.test.tsx'),
    async ({ adminPage }) => {
      await redirectToHomePage(adminPage);
      await tag.visitPage(adminPage);

      await adminPage.getByTestId('manage-button').click();

      await expect(
        adminPage.getByTestId('manage-dropdown-list-container')
      ).toBeVisible();

      await adminPage.getByRole('menuitem', { name: 'Rename' }).click();

      await expect(adminPage.getByTestId('entity-name-modal')).toBeVisible();

      await adminPage
        .getByPlaceholder('Enter display name')
        .fill('TestDisplayName');

      const updateName = adminPage.waitForResponse(`/api/v1/tags/*`);
      await adminPage.getByTestId('save-button').click();
      await updateName;

      await expect(
        adminPage.getByTestId('entity-header-display-name')
      ).toHaveText('TestDisplayName');
    }
  );

  test(
    'Restyle Tag',
    migratedTo.browser('src/test/browser/tags/TagPage.browser.test.tsx'),
    async ({ adminPage }) => {
      await redirectToHomePage(adminPage);
      await tag.visitPage(adminPage);

      await adminPage.getByTestId('manage-button').click();

      await expect(
        adminPage.getByTestId('manage-dropdown-list-container')
      ).toBeVisible();

      await adminPage.getByRole('menuitem', { name: 'Style' }).click();

      await expect(adminPage.getByTestId('icon-color-modal')).toBeVisible();

      await adminPage.getByTestId('icon-picker-btn').click();
      await adminPage
        .getByRole('button', { name: 'Cube01', exact: true })
        .click();
      await adminPage
        .getByRole('button', { name: 'Select color #1470EF' })
        .click();

      const updateColor = adminPage.waitForResponse(`/api/v1/tags/*`);
      await adminPage.getByTestId('save-button').click();
      await updateColor;

      await expect(adminPage.getByText(tag.data.name)).toBeVisible();
    }
  );

  test(
    'Edit Tag Description',
    migratedTo.browser('src/test/browser/tags/TagPage.browser.test.tsx'),
    async ({ adminPage }) => {
      await editTagPageDescription(adminPage, tag);
    }
  );

  test(
    'Delete a Tag',
    migratedTo.browser('src/test/browser/tags/TagPage.browser.test.tsx'),
    async ({ adminPage }) => {
      await redirectToHomePage(adminPage);
      await tag.visitPage(adminPage);
      await adminPage.getByTestId('manage-button').click();

      await expect(
        adminPage.getByTestId('manage-dropdown-list-container')
      ).toBeVisible();

      await adminPage.getByRole('menuitem', { name: 'Delete' }).click();

      await expect(adminPage.getByTestId('delete-modal')).toBeVisible();

      const deleteTag = adminPage.waitForResponse(`/api/v1/tags/*`);
      await adminPage.getByTestId('confirm-button').click();
      await deleteTag;

      await expect(
        adminPage.getByText(classification.data.description)
      ).toBeVisible();
    }
  );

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

  test(
    'Create tag with domain',
    migratedTo.split(
      'src/test/browser/tags/ClassificationTags.browser.test.tsx',
      'TagResourceIT#post_tagWithDomain_keepsTheDomain'
    ),
    async ({ adminPage }) => {
      await redirectToHomePage(adminPage);
      await adminPage.goto(
        `/tags/${encodeURIComponent(
          classification.responseData.fullyQualifiedName ??
            classification.responseData.name
        )}`,
        { waitUntil: 'domcontentloaded' }
      );
      await waitForAllLoadersToDisappear(
        adminPage.getByTestId('tags-container')
      );

      await expect(adminPage.getByTestId('add-new-tag-button')).toBeVisible();

      await adminPage.getByTestId('add-new-tag-button').click();

      await expect(adminPage.getByTestId('tags-form')).toBeVisible();

      await validateForm(adminPage);

      await fillTagForm(adminPage, domain);

      const createTagResponse = waitForResponseWithStatus(
        adminPage,
        (response) =>
          response.url().includes('/api/v1/tags') &&
          response.request().method() === 'POST',
        'ok'
      );

      await submitForm(adminPage);

      const createdTagResponse = await createTagResponse;
      const createdTagData = await createdTagResponse.json();

      await adminPage.goto(
        `/tag/${encodeURIComponent(
          createdTagData.fullyQualifiedName ?? NEW_TAG.name
        )}`,
        { waitUntil: 'domcontentloaded' }
      );
      await waitForAllLoadersToDisappear(
        adminPage.getByTestId('tags-container')
      );

      await expect(adminPage.getByTestId('domain-link')).toContainText(
        domain.data.displayName
      );
    }
  );

  test(
    'Verify Owner Add Delete',
    migratedTo.split(
      'src/test/browser/tags/TagPage.browser.test.tsx',
      'TagResourceIT#patch_tagOwner_listsTheTagAmongTheOwnersAssets'
    ),
    async ({ adminPage }) => {
      await tag1.visitPage(adminPage);
      const OWNER1 = user1.getUserDisplayName();

      await addMultiOwner({
        page: adminPage,
        ownerNames: [OWNER1],
        activatorBtnDataTestId: 'add-owner',
        resultTestId: 'owner-link',
        endpoint: EntityTypeEndpoint.Tag,
        isSelectableInsideForm: false,
        type: 'Users',
      });

      // Verify in My Data page
      await visitUserProfilePage(adminPage, user1.responseData.name);

      const myDataRes = adminPage.waitForResponse(
        `/api/v1/search/query?q=*&index=all&*`
      );
      await adminPage.getByTestId('mydata').click();
      await myDataRes;

      await expect(
        adminPage.getByTestId(
          `table-data-card_${tag1?.responseData?.fullyQualifiedName}`
        )
      ).toBeVisible();

      await tag1.visitPage(adminPage);

      await removeOwner({
        page: adminPage,
        endpoint: EntityTypeEndpoint.Tag,
        ownerName: OWNER1,
        type: 'Users',
        dataTestId: 'owner-link',
      });
    }
  );

  test(
    'Verify tag enable/disable toggle',
    migratedTo.split(
      'src/test/browser/tags/ClassificationTags.browser.test.tsx',
      'TagResourceIT#patch_tagDisabledIndividually_survivesClassificationDisableCycle'
    ),
    async ({ adminPage }) => {
      await classification1.visitPage(adminPage);

      const tagToggle = adminPage.getByTestId(
        `tag-disable-toggle-${tag1.data.name}`
      );

      // Verify initial state using role locator separately
      const switchInput = tagToggle.getByRole('switch');

      await expect(switchInput).toBeVisible();
      await expect(switchInput).toBeChecked();

      // Disable
      await Promise.all([
        adminPage.waitForResponse(
          (response) =>
            response.request().method() === 'PATCH' &&
            response.url().includes('/api/v1/tags/')
        ),
        tagToggle.click(), // <-- click wrapper, NOT hidden input
      ]);

      await expect(switchInput).not.toBeChecked();

      // Enable
      await Promise.all([
        adminPage.waitForResponse(
          (response) =>
            response.request().method() === 'PATCH' &&
            response.url().includes('/api/v1/tags/')
        ),
        tagToggle.click(),
      ]);

      await expect(switchInput).toBeChecked();
    }
  );

  test(
    'Tag toggle should be disabled when classification is disabled',
    migratedTo.split(
      'src/test/browser/tags/ClassificationTags.browser.test.tsx',
      'TagResourceIT#test_disableClassification_disablesAllTags'
    ),
    async ({ adminPage }) => {
      const tagToggleTestId = `tag-disable-toggle-${tag1.data.name}`;

      const openClassification = async () => {
        await redirectToHomePage(adminPage);
        await sidebarClick(adminPage, SidebarItem.TAGS);
        await waitForAllLoadersToDisappear(
          adminPage.locator('[data-testid="tags-container"] .table-container')
        );

        const classificationEntry = adminPage
          .locator('[data-testid="side-panel-classification"]')
          .getByText(classification1.responseData.displayName, {
            exact: true,
          })
          .first();
        await expect(classificationEntry).toBeVisible({
          timeout: ACTION_TIMEOUT,
        });
        await classificationEntry.click();
        await expect(
          adminPage.locator(
            '[data-testid="tags-left-panel"] [aria-current="page"]'
          )
        ).toContainText(classification1.responseData.displayName);
      };

      await openClassification();

      const tagToggle = adminPage
        .getByTestId(tagToggleTestId)
        .getByRole('switch');

      // Verify toggle is enabled when classification is enabled
      await expect(tagToggle).toBeVisible({ timeout: 60000 });
      await expect(tagToggle).toBeEnabled();

      const { apiContext, afterAction } = await getApiContext(adminPage);
      try {
        await apiContext.patch(
          `/api/v1/classifications/${classification1.responseData.id}`,
          {
            data: [
              {
                op: 'replace',
                path: '/disabled',
                value: true,
              },
            ],
            headers: {
              'Content-Type': 'application/json-patch+json',
            },
          }
        );

        await adminPage.reload({ waitUntil: 'domcontentloaded' });
        await waitForAllLoadersToDisappear(
          adminPage.locator('[data-testid="tags-container"] .table-container')
        );
        await expect(tagToggle).toBeVisible({ timeout: 60000 });
        await expect(tagToggle).toBeDisabled();

        await apiContext.patch(
          `/api/v1/classifications/${classification1.responseData.id}`,
          {
            data: [
              {
                op: 'replace',
                path: '/disabled',
                value: false,
              },
            ],
            headers: {
              'Content-Type': 'application/json-patch+json',
            },
          }
        );

        await adminPage.reload({ waitUntil: 'domcontentloaded' });
        await waitForAllLoadersToDisappear(
          adminPage.locator('[data-testid="tags-container"] .table-container')
        );
        await expect(tagToggle).toBeVisible({ timeout: 60000 });
        await expect(tagToggle).toBeEnabled();
      } finally {
        await afterAction();
      }
    }
  );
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

  test(
    'Verify Tag UI for Data Consumer',
    migratedTo.browser('src/test/browser/tags/TagPage.browser.test.tsx'),
    async ({ dataConsumerPage }) => {
      await verifyTagPageUI(
        dataConsumerPage,
        classification.data.name,
        tag,
        true
      );
    }
  );

  test(
    'Certification Page should not have Asset button for Data Consumer',
    migratedTo.browser('src/test/browser/tags/TagPage.browser.test.tsx'),
    async ({ dataConsumerPage }) => {
      await verifyCertificationTagPageUI(dataConsumerPage);
    }
  );

  test(
    'Edit Tag Description for Data Consumer',
    migratedTo.browser('src/test/browser/tags/TagPage.browser.test.tsx'),
    async ({ dataConsumerPage }) => {
      await editTagPageDescription(dataConsumerPage, tag);
    }
  );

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

  test(
    'Tag toggle should be disabled for user without EditAll permission',
    migratedTo.browser(
      'src/test/browser/tags/ClassificationTags.browser.test.tsx'
    ),
    async ({ dataConsumerPage }) => {
      await classification.visitPage(dataConsumerPage);

      // Verify toggle is visible but disabled for data consumer user (no EditAll permission)
      const tagToggle = dataConsumerPage
        .getByTestId(`tag-disable-toggle-${tag.data.name}`)
        .getByRole('switch');

      await expect(tagToggle).toBeVisible();
      await expect(tagToggle).toBeDisabled();
    }
  );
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

  test(
    'Verify Tag UI for Data Steward',
    migratedTo.browser('src/test/browser/tags/TagPage.browser.test.tsx'),
    async ({ dataStewardPage }) => {
      await verifyTagPageUI(
        dataStewardPage,
        classification.data.name,
        tag,
        true
      );
    }
  );

  test(
    'Certification Page should not have Asset button for Data Steward',
    migratedTo.browser('src/test/browser/tags/TagPage.browser.test.tsx'),
    async ({ dataStewardPage }) => {
      await verifyCertificationTagPageUI(dataStewardPage);
    }
  );

  test(
    'Edit Tag Description for Data Steward',
    migratedTo.browser('src/test/browser/tags/TagPage.browser.test.tsx'),
    async ({ dataStewardPage }) => {
      await editTagPageDescription(dataStewardPage, tag);
    }
  );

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
