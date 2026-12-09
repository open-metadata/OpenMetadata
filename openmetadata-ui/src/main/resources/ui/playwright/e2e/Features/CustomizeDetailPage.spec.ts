/*
 *  Copyright 2025 Collate.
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
import { APIRequestContext, Page } from '@playwright/test';
import { PLAYWRIGHT_BASIC_TEST_TAG_OBJ } from '../../constant/config';
import {
  ECustomizedDataAssets,
  ECustomizedGovernance,
  EntityTabs,
} from '../../constant/customizeDetail';
import { migratedTo } from '../../constant/migration';
import { GlobalSettingOptions } from '../../constant/settings';
import { SidebarItem } from '../../constant/sidebar';
import { expect, test as base } from '../../support/fixtures/isolatedUser';
import { PersonaClass } from '../../support/persona/PersonaClass';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import {
  clickOutside,
  getApiContext,
  redirectToHomePage,
  toastNotification,
} from '../../utils/common';
import {
  getCustomizeDetailsDefaultTabs,
  getCustomizeDetailsEntity,
  openPlaceholderWidgetPicker,
} from '../../utils/customizeDetails';
import {
  checkDefaultStateForNavigationTree,
  validateLeftSidebarWithHiddenItems,
} from '../../utils/customizeNavigation';
import {
  getEncodedFqn,
  waitForAllLoadersToDisappear,
} from '../../utils/entity';
import { navigateToPersonaWithPagination } from '../../utils/persona';
import { settingClick } from '../../utils/sidebar';
import { waitForResponseWithStatus } from '../../utils/waitHelpers';

const persona = new PersonaClass();
// Keeping it separate so that it won't affect other tests
const navigationPersona = new PersonaClass();
// "Glossary Term - customization should work" saves `persona`'s Glossary Term
// layout, so the tab-order test gets its own persona and user; otherwise it
// inherits that layout whenever both tests run in the same worker.
const glossaryTermPersona = new PersonaClass();
const user = new UserClass();
const glossaryTermUser = new UserClass();

const test = base.extend<{
  adminPage: Page;
  userPage: Page;
  glossaryTermUserPage: Page;
}>({
  // The admin needs no persona of its own, so the worker's isolated admin
  // (signed in once by the fixture) stands in for a per-file account.
  adminPage: async ({ isolatedUserPage }, use) => {
    // The fixture page starts blank; land on the app as signIn() used to, so
    // helpers that read the session from the page find the token.
    await redirectToHomePage(isolatedUserPage);
    await use(isolatedUserPage);
  },
  userPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await user.signIn(page);
    await use(page);
    await page.close();
  },
  glossaryTermUserPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    await glossaryTermUser.signIn(page);
    await use(page);
    await page.close();
  },
});

test.use({ isolatedUserOptions: { isAdmin: true } });

test.beforeAll('Setup Customize tests', async ({ browser }) => {
  const { apiContext, afterAction } = await performAdminLogin(browser);

  await user.create(apiContext);
  await user.setAdminRole(apiContext);
  await glossaryTermUser.create(apiContext);
  await glossaryTermUser.setAdminRole(apiContext);

  await persona.create(apiContext);
  await navigationPersona.create(apiContext);
  await glossaryTermPersona.create(apiContext);

  // Assign persona to user to validate page changes
  await user.patch({
    apiContext,
    patchData: [
      {
        op: 'add',
        path: '/personas/0',
        value: {
          id: persona.responseData.id,
          name: persona.responseData.name,
          displayName: persona.responseData.displayName,
          fullyQualifiedName: persona.responseData.fullyQualifiedName,
          type: 'persona',
        },
      },
      {
        op: 'add',
        path: '/personas/1',
        value: {
          id: navigationPersona.responseData.id,
          name: navigationPersona.responseData.name,
          displayName: navigationPersona.responseData.displayName,
          fullyQualifiedName: navigationPersona.responseData.fullyQualifiedName,
          type: 'persona',
        },
      },
      {
        op: 'add',
        path: '/defaultPersona',
        value: {
          id: persona.responseData.id,
          name: persona.responseData.name,
          displayName: persona.responseData.displayName,
          fullyQualifiedName: persona.responseData.fullyQualifiedName,
          type: 'persona',
        },
      },
    ],
  });

  const glossaryTermPersonaReference = {
    id: glossaryTermPersona.responseData.id,
    name: glossaryTermPersona.responseData.name,
    displayName: glossaryTermPersona.responseData.displayName,
    fullyQualifiedName: glossaryTermPersona.responseData.fullyQualifiedName,
    type: 'persona',
  };
  await glossaryTermUser.patch({
    apiContext,
    patchData: [
      { op: 'add', path: '/personas/0', value: glossaryTermPersonaReference },
      {
        op: 'add',
        path: '/defaultPersona',
        value: glossaryTermPersonaReference,
      },
    ],
  });

  await afterAction();
});

test.afterAll('Cleanup Customize tests', async ({ browser }) => {
  const { apiContext, afterAction } = await performAdminLogin(browser);
  await user.delete(apiContext);
  await glossaryTermUser.delete(apiContext);
  await persona.delete(apiContext);
  await navigationPersona.delete(apiContext);
  await glossaryTermPersona.delete(apiContext);
  await afterAction();
});

test.describe(
  'Persona customize UI tab',
  PLAYWRIGHT_BASIC_TEST_TAG_OBJ,
  async () => {
    test.beforeEach(async ({ adminPage }) => {
      await redirectToHomePage(adminPage);

      // Navigate to persona page
      const personaListResponse =
        adminPage.waitForResponse(`/api/v1/personas?*`);
      await settingClick(adminPage, GlobalSettingOptions.PERSONA);
      await personaListResponse;

      // Need to find persona card and click as the list might get paginated
      await navigateToPersonaWithPagination(adminPage, persona.data.name, true);
      await adminPage.getByRole('tab', { name: 'Customize UI' }).click();
    });

    test(
      'should show all the customize options',
      migratedTo.browser(
        'src/test/browser/customize-page/CustomizeUI.browser.test.tsx'
      ),
      async ({ adminPage }) => {
        await expect(
          adminPage.getByText('Navigation', { exact: true })
        ).toBeVisible();
        await expect(adminPage.getByText('Home Page')).toBeVisible();
        await expect(adminPage.getByText('Governance')).toBeVisible();
        await expect(adminPage.getByText('Data Assets')).toBeVisible();
      }
    );

    test(
      'should show all the data assets customize options',
      migratedTo.browser(
        'src/test/browser/customize-page/CustomizeUI.browser.test.tsx'
      ),
      async ({ adminPage }) => {
        await adminPage.getByText('Data Assets').click();

        for (const type of Object.values(ECustomizedDataAssets)) {
          await expect(
            adminPage
              .getByTestId('customize-ui-options')
              .getByText(type, { exact: true })
          ).toBeVisible();
        }
      }
    );

    test(
      'should show all the governance customize options',
      migratedTo.browser(
        'src/test/browser/customize-page/CustomizeUI.browser.test.tsx'
      ),
      async ({ adminPage }) => {
        await adminPage.getByText('Governance').click();

        for (const type of Object.values(ECustomizedGovernance)) {
          await expect(
            adminPage
              .getByTestId('customize-ui-options')
              .getByText(type, { exact: true })
          ).toBeVisible();
        }
      }
    );

    test(
      'Navigation check default state',
      migratedTo.browser(
        'src/test/browser/customize-page/CustomizeUI.browser.test.tsx'
      ),
      async ({ adminPage }) => {
        await adminPage.getByText('Navigation', { exact: true }).click();
        await checkDefaultStateForNavigationTree(adminPage);
      }
    );

    test(
      'customize navigation should work',
      migratedTo.split(
        'src/test/browser/customize-page/CustomizeUI.browser.test.tsx',
        'DocStoreResourceIT#personaLayoutIsReadableThroughPersonaAssignment'
      ),
      async ({ adminPage, userPage }) => {
        test.slow();

        const personaListResponse =
          adminPage.waitForResponse(`/api/v1/personas?*`);
        await settingClick(adminPage, GlobalSettingOptions.PERSONA);
        await personaListResponse;
        await navigateToPersonaWithPagination(
          adminPage,
          navigationPersona.data.name,
          true
        );
        await adminPage.getByText('Navigation', { exact: true }).click();

        await test.step('hide navigation items and validate with persona', async () => {
          // Hide Explore
          await adminPage
            .getByTestId('page-layout-v1')
            .getByRole('row', { name: 'Explore', exact: true })
            .locator('[data-testid^="navigation-switch-"]')
            .click();

          await expect(
            adminPage
              .getByTestId('page-layout-v1')
              .getByRole('row', { name: 'Explore', exact: true })
              .getByRole('switch')
          ).not.toBeChecked();

          // Hide Metrics
          await adminPage
            .getByTestId('page-layout-v1')
            .getByRole('row', { name: 'Metrics', exact: true })
            .locator('[data-testid^="navigation-switch-"]')
            .click();

          await expect(
            adminPage
              .getByTestId('page-layout-v1')
              .getByRole('row', { name: 'Metrics', exact: true })
              .getByRole('switch')
          ).not.toBeChecked();

          await adminPage.getByTestId('save-button').click();

          await toastNotification(
            adminPage,
            /^Page layout (created|updated) successfully\.$/
          );

          // Select navigation persona
          await userPage.getByTestId('dropdown-profile').click();

          const personaMenuItem = userPage.getByRole('menuitem', {
            name: navigationPersona.responseData.displayName,
          });

          await expect(personaMenuItem).toBeVisible();

          const personaDocsStore = userPage.waitForResponse(
            `/api/v1/docStore/name/persona.${getEncodedFqn(
              navigationPersona.responseData.fullyQualifiedName ?? ''
            )}*`
          );
          await personaMenuItem.click();
          await personaDocsStore;
          await waitForAllLoadersToDisappear(userPage);
          await clickOutside(userPage);

          // Validate changes in navigation tree
          await validateLeftSidebarWithHiddenItems(userPage, [
            SidebarItem.EXPLORE,
            SidebarItem.METRICS,
          ]);
        });

        await test.step('show navigation items and validate with persona', async () => {
          // Show Explore
          await adminPage
            .getByTestId('page-layout-v1')
            .getByRole('row', { name: 'Explore', exact: true })
            .locator('[data-testid^="navigation-switch-"]')
            .click();

          await expect(
            adminPage
              .getByTestId('page-layout-v1')
              .getByRole('row', { name: 'Explore', exact: true })
              .getByRole('switch')
          ).toBeChecked();

          // Show Metrics
          await adminPage
            .getByTestId('page-layout-v1')
            .getByRole('row', { name: 'Metrics', exact: true })
            .locator('[data-testid^="navigation-switch-"]')
            .click();

          await expect(
            adminPage
              .getByTestId('page-layout-v1')
              .getByRole('row', { name: 'Metrics', exact: true })
              .getByRole('switch')
          ).toBeChecked();

          // Hide Glossary
          await adminPage
            .getByTestId('page-layout-v1')
            .getByRole('row', { name: 'Glossary', exact: true })
            .locator('[data-testid^="navigation-switch-"]')
            .click();

          await expect(
            adminPage
              .getByTestId('page-layout-v1')
              .getByRole('row', { name: 'Glossary', exact: true })
              .getByRole('switch')
          ).not.toBeChecked();

          // Hide Incident Manager
          await adminPage
            .getByTestId('page-layout-v1')
            .getByRole('row', { name: 'Incident Manager', exact: true })
            .locator('[data-testid^="navigation-switch-"]')
            .click();
          await adminPage.getByTestId('save-button').click();

          await toastNotification(
            adminPage,
            /^Page layout (created|updated) successfully\.$/
          );

          // Select navigation persona
          await redirectToHomePage(userPage);
          await userPage.getByTestId('dropdown-profile').click();

          const personaMenuItem = userPage.getByRole('menuitem', {
            name: navigationPersona.responseData.displayName,
          });

          await expect(personaMenuItem).toBeVisible();

          await personaMenuItem.click();
          await clickOutside(userPage);
          await waitForAllLoadersToDisappear(userPage);

          // Validate changes in navigation tree
          await validateLeftSidebarWithHiddenItems(userPage, [
            SidebarItem.GLOSSARY,
            SidebarItem.INCIDENT_MANAGER,
          ]);
        });
      }
    );
  }
);

test.describe('Persona customization', PLAYWRIGHT_BASIC_TEST_TAG_OBJ, () => {
  Object.values(ECustomizedDataAssets).forEach(async (type) => {
    test(
      `${type} - customization should work`,
      migratedTo.split(
        'src/test/browser/customize-page/CustomizeDetailPage.browser.test.tsx',
        'DocStoreResourceIT#personaLayoutIsReadableThroughPersonaAssignment'
      ),
      async ({ adminPage, userPage }) => {
        test.slow();

        let entity:
          | {
              create: (context: APIRequestContext) => Promise<unknown>;
              visitEntityPage: (page: Page) => Promise<unknown>;
            }
          | undefined = undefined;

        await test.step('pre-requisite', async () => {
          entity = getCustomizeDetailsEntity(type);
          const { apiContext } = await getApiContext(adminPage);
          // Ensure entity is created
          await entity.create(apiContext);
        });

        await test.step(`should show all the tabs & widget as default when no customization is done`, async () => {
          const personaListResponse = waitForResponseWithStatus(
            adminPage,
            (response) => response.url().includes('/api/v1/personas?'),
            200
          );
          await settingClick(adminPage, GlobalSettingOptions.PERSONA);
          await personaListResponse;

          // Need to find persona card and click as the list might get paginated
          await navigateToPersonaWithPagination(
            adminPage,
            persona.data.name,
            true
          );

          await adminPage.getByRole('tab', { name: 'Customize UI' }).click();
          await adminPage.getByText('Data Assets').click();
          await adminPage
            .getByTestId('customize-ui-options')
            .getByText(type, { exact: true })
            .click();

          await waitForAllLoadersToDisappear(adminPage);

          const expectedTabs = getCustomizeDetailsDefaultTabs(type);

          for (const tabName of expectedTabs) {
            await expect(
              adminPage
                .getByTestId('customize-tab-card')
                .getByTestId(`tab-${tabName}`)
            ).toBeVisible();
          }

          const tabs = adminPage
            .getByTestId('customize-tab-card')
            .getByRole('button')
            .filter({ hasNotText: 'Add Tab' });

          // The tab card has rendered (asserted above), so this one-shot count
          // reads the final state rather than a still-mounting card.
          const knowledgeGraphTab = adminPage
            .getByTestId('customize-tab-card')
            .getByTestId(`tab-${EntityTabs.KNOWLEDGE_GRAPH}`);
          const hasKnowledgeGraphTab = (await knowledgeGraphTab.count()) > 0;
          const expectedTabCount =
            expectedTabs.length +
            (hasKnowledgeGraphTab &&
            !expectedTabs.includes(EntityTabs.KNOWLEDGE_GRAPH)
              ? 1
              : 0);

          await expect(tabs).toHaveCount(expectedTabCount);
        });

        await test.step('apply customization', async () => {
          await expect(
            adminPage.locator('#KnowledgePanel\\.Description')
          ).toBeVisible();

          await adminPage
            .locator('#KnowledgePanel\\.Description')
            .getByTestId('remove-widget-button')
            .click();

          await adminPage.getByTestId('tab-custom_properties').click();
          await adminPage.getByText('Hide', { exact: true }).click();

          await adminPage.getByRole('button', { name: 'Add tab' }).click();

          await expect(adminPage.getByRole('dialog')).toBeVisible();

          const dialogTextbox = adminPage.getByTestId('add-tab-input');
          await dialogTextbox.fill('Custom Tab');

          const addButton = adminPage
            .getByRole('dialog')
            .getByRole('button', { name: 'Add' });

          await expect(addButton).toBeEnabled();
          await addButton.click();

          await expect(adminPage.getByTestId('tab-Custom Tab')).toBeVisible();
          await expect(
            adminPage.getByText('Customize Custom Tab Widgets')
          ).toBeVisible();

          await openPlaceholderWidgetPicker(adminPage);

          await adminPage
            .getByTestId('add-widget-modal')
            .getByTestId('Description-widget')
            .click();
          await adminPage
            .getByTestId('add-widget-modal')
            .getByTestId('add-widget-button')
            .click();

          await expect(adminPage.getByTestId('widget-info-tabs')).toBeHidden();
          await adminPage.getByTestId('save-button').click();

          await toastNotification(
            adminPage,
            /^Page layout (created|updated) successfully\.$/
          );
        });

        await test.step('Validate customization', async () => {
          await redirectToHomePage(userPage);

          await entity?.visitEntityPage(userPage);
          await waitForAllLoadersToDisappear(userPage);

          await expect(
            userPage.getByRole('tab', { name: 'Custom Tab' })
          ).toBeVisible();

          const customTab = userPage
            .locator('main [role="tablist"]')
            .last()
            .getByRole('tab', { name: 'Custom Tab' });

          await customTab.focus();
          await userPage.keyboard.press('Enter');

          await expect
            .poll(async () =>
              userPage.getByTestId(/KnowledgePanel.Description-/).count()
            )
            .toBeGreaterThan(0);

          const visibleDescriptionWidget = userPage.locator(
            '[data-testid^="KnowledgePanel.Description-"]:visible'
          );
          await expect(
            visibleDescriptionWidget.filter({ visible: true })
          ).not.toHaveCount(0);
        });
      }
    );
  });

  Object.values(ECustomizedGovernance).forEach(async (type) => {
    test(
      `${type} - customization should work`,
      migratedTo.split(
        'src/test/browser/customize-page/CustomizeDetailPage.browser.test.tsx',
        'DocStoreResourceIT#personaLayoutIsReadableThroughPersonaAssignment'
      ),
      async ({ adminPage, userPage }) => {
        test.slow();

        let entity:
          | {
              create: (context: APIRequestContext) => Promise<unknown>;
              visitEntityPage: (page: Page) => Promise<unknown>;
            }
          | undefined = undefined;

        await test.step('pre-requisite', async () => {
          entity = getCustomizeDetailsEntity(type);
          const { apiContext } = await getApiContext(adminPage);
          // Ensure entity is created
          await entity.create(apiContext);
        });

        await test.step(`should show all the tabs & widget as default when no customization is done`, async () => {
          const personaListResponse =
            adminPage.waitForResponse(`/api/v1/personas?*`);
          await settingClick(adminPage, GlobalSettingOptions.PERSONA);
          await personaListResponse;

          // Need to find persona card and click as the list might get paginated
          await navigateToPersonaWithPagination(
            adminPage,
            persona.data.name,
            true
          );
          await adminPage.getByRole('tab', { name: 'Customize UI' }).click();
          await adminPage.getByText('Governance').click();
          await adminPage
            .getByTestId('customize-ui-options')
            .getByText(type, { exact: true })
            .click();

          await waitForAllLoadersToDisappear(adminPage);

          const expectedTabs = getCustomizeDetailsDefaultTabs(type);

          for (const tabName of expectedTabs) {
            await expect(
              adminPage
                .getByTestId('customize-tab-card')
                .getByTestId(`tab-${tabName}`)
            ).toBeVisible();
          }
        });

        await test.step('apply customization', async () => {
          await expect(
            adminPage.locator('#KnowledgePanel\\.Description')
          ).toBeVisible();

          await adminPage
            .locator('#KnowledgePanel\\.Description')
            .getByTestId('remove-widget-button')
            .click();

          await adminPage.getByRole('button', { name: 'Add tab' }).click();

          await expect(adminPage.getByRole('dialog')).toBeVisible();

          const dialogTextbox = adminPage.getByTestId('add-tab-input');
          await dialogTextbox.fill('Custom Tab');

          const addButton = adminPage
            .getByRole('dialog')
            .getByRole('button', { name: 'Add' });

          await expect(addButton).toBeEnabled();
          await addButton.click();

          await expect(adminPage.getByTestId('tab-Custom Tab')).toBeVisible();
          await expect(
            adminPage.getByText('Customize Custom Tab Widgets')
          ).toBeVisible();

          await openPlaceholderWidgetPicker(adminPage);

          await adminPage
            .getByTestId('add-widget-modal')
            .getByTestId('Description-widget')
            .click();
          await adminPage
            .getByTestId('add-widget-modal')
            .getByTestId('add-widget-button')
            .click();

          await expect(adminPage.getByTestId('widget-info-tabs')).toBeHidden();

          await adminPage.getByTestId('save-button').click();

          await toastNotification(
            adminPage,
            /^Page layout (created|updated) successfully\.$/
          );
        });

        await test.step('Validate customization', async () => {
          await redirectToHomePage(userPage);

          await entity?.visitEntityPage(userPage);
          await waitForAllLoadersToDisappear(userPage);
          await waitForAllLoadersToDisappear(userPage);

          await expect(
            userPage.getByRole('tab', { name: 'Custom Tab' })
          ).toBeVisible();

          const customTab = userPage
            .locator('main [role="tablist"]')
            .last()
            .getByRole('tab', { name: 'Custom Tab' });

          await customTab.focus();
          await userPage.keyboard.press('Enter');

          await expect
            .poll(async () =>
              userPage.getByTestId(/KnowledgePanel.Description-/).count()
            )
            .toBeGreaterThan(0);

          const visibleDescriptionWidget = userPage.locator(
            '[data-testid^="KnowledgePanel.Description-"]:visible'
          );
          await expect(
            visibleDescriptionWidget.filter({ visible: true })
          ).not.toHaveCount(0);
        });
      }
    );
  });

  test(
    'Validate Glossary Term details page after customization of tabs',
    migratedTo.split(
      'src/test/browser/customize-page/CustomizeDetailPage.browser.test.tsx',
      'DocStoreResourceIT#personaLayoutIsReadableThroughPersonaAssignment'
    ),
    async ({ adminPage, glossaryTermUserPage }) => {
      test.slow();

      let entity:
        | {
            create: (context: APIRequestContext) => Promise<unknown>;
            visitEntityPage: (page: Page) => Promise<unknown>;
          }
        | undefined = undefined;

      await test.step('pre-requisite', async () => {
        entity = getCustomizeDetailsEntity(ECustomizedGovernance.GLOSSARY_TERM);
        const { apiContext } = await getApiContext(adminPage);
        // Ensure entity is created
        await entity.create(apiContext);
      });

      await test.step('apply customization', async () => {
        const personaListResponse =
          adminPage.waitForResponse(`/api/v1/personas?*`);
        await settingClick(adminPage, GlobalSettingOptions.PERSONA);
        await personaListResponse;

        // Need to find persona card and click as the list might get paginated
        await navigateToPersonaWithPagination(
          adminPage,
          glossaryTermPersona.data.name,
          true
        );
        await adminPage.getByRole('tab', { name: 'Customize UI' }).click();
        await adminPage.getByText('Governance').click();
        await adminPage.getByText('Glossary Term', { exact: true }).click();

        await waitForAllLoadersToDisappear(adminPage);

        const dragElement = adminPage.getByTestId('tab-overview');
        const dropTarget = adminPage.getByTestId('tab-custom_properties');

        await dragElement.dragTo(dropTarget);

        await expect(adminPage.getByTestId('save-button')).toBeEnabled();

        await adminPage.getByTestId('save-button').click();

        await toastNotification(
          adminPage,
          /^Page layout (created|updated) successfully\.$/
        );
      });

      await test.step('Validate customization', async () => {
        await redirectToHomePage(glossaryTermUserPage);

        await entity?.visitEntityPage(glossaryTermUserPage);
        await waitForAllLoadersToDisappear(glossaryTermUserPage);

        await expect(
          glossaryTermUserPage.getByRole('tab', { name: 'Overview' })
        ).toBeVisible();
        await expect(
          glossaryTermUserPage.getByRole('tab', { name: 'Glossary Terms' })
        ).toBeVisible();
        await expect(
          glossaryTermUserPage.getByTestId(
            'create-error-placeholder-Glossary Term'
          )
        ).toBeVisible();

        await glossaryTermUserPage
          .getByRole('tab', { name: 'Overview' })
          .click();

        await expect(
          glossaryTermUserPage.getByTestId('asset-description-container')
        ).toBeVisible();

        await glossaryTermUserPage
          .getByRole('tab', { name: 'Glossary Terms' })
          .click();

        await expect(
          glossaryTermUserPage.getByTestId(
            'create-error-placeholder-Glossary Term'
          )
        ).toBeVisible();
      });
    }
  );

  test(
    "customize tab label should only render if it's customize by user",
    migratedTo.split(
      'src/test/browser/customize-page/CustomizeDetailPage.browser.test.tsx',
      'DocStoreResourceIT#personaLayoutIsReadableThroughPersonaAssignment'
    ),
    async ({ adminPage, userPage }) => {
      let entity:
        | {
            create: (context: APIRequestContext) => Promise<unknown>;
            visitEntityPage: (page: Page) => Promise<unknown>;
          }
        | undefined = undefined;

      await test.step('pre-requisite', async () => {
        const { apiContext } = await getApiContext(adminPage);
        // Ensure entity is created
        entity = getCustomizeDetailsEntity(ECustomizedDataAssets.TABLE);
        await entity.create(apiContext);
      });

      await test.step('apply tab label customization for Table', async () => {
        const personaListResponse =
          adminPage.waitForResponse(`/api/v1/personas?*`);
        await settingClick(adminPage, GlobalSettingOptions.PERSONA);
        await personaListResponse;

        // Need to find persona card and click as the list might get paginated
        await navigateToPersonaWithPagination(
          adminPage,
          persona.data.name,
          true
        );
        await adminPage.getByRole('tab', { name: 'Customize UI' }).click();
        await adminPage.getByText('Data Assets').click();
        await adminPage.getByTestId('Table').click();

        await waitForAllLoadersToDisappear(adminPage);

        await expect(
          adminPage
            .getByTestId('customize-tab-card')
            .getByTestId(`tab-sample_data`)
        ).toBeVisible();

        await adminPage
          .getByTestId('customize-tab-card')
          .getByTestId(`tab-sample_data`)
          .click();

        await adminPage.getByRole('menuitem', { name: 'Rename' }).click();

        await expect(
          adminPage
            .getByRole('dialog')
            .filter({ hasNot: adminPage.getByRole('menu') })
        ).toBeVisible();

        await adminPage
          .getByRole('dialog')
          .filter({ hasNot: adminPage.getByRole('menu') })
          .getByRole('textbox')
          .clear();
        await adminPage
          .getByRole('dialog')
          .filter({ hasNot: adminPage.getByRole('menu') })
          .getByRole('textbox')
          .fill('Sample Data Updated');

        await adminPage
          .getByRole('dialog')
          .filter({ hasNot: adminPage.getByRole('menu') })
          .getByRole('button', { name: 'Ok' })
          .click();

        await expect(
          adminPage
            .getByTestId('customize-tab-card')
            .getByTestId(`tab-sample_data`)
        ).toHaveText('Sample Data Updated');

        await adminPage.getByTestId('save-button').click();

        await toastNotification(
          adminPage,
          /^Page layout (created|updated) successfully\.$/
        );
      });

      await test.step('validate applied label change and language support for page', async () => {
        await redirectToHomePage(userPage);

        await entity?.visitEntityPage(userPage);
        await waitForAllLoadersToDisappear(userPage);

        // Change language to French
        await userPage.getByRole('button', { name: 'EN', exact: true }).click();
        await userPage.getByRole('menuitem', { name: 'Français - FR' }).click();
        await waitForAllLoadersToDisappear(userPage);

        await expect(
          userPage.getByRole('tab', { name: 'Sample Data Updated' })
        ).toBeVisible();
        // Overview tab in French, only customized tab should be non-localized rest should be localized
        await expect(
          userPage.getByRole('tab', { name: 'Colonnes' })
        ).toBeVisible();

        await expect(
          userPage.getByRole('tab', { name: "Flux d'Activité & Tâches" })
        ).toBeVisible();
      });
    }
  );

  test(
    "Domain - customize tab label should only render if it's customized by user",
    migratedTo.split(
      'src/test/browser/customize-page/CustomizeDetailPage.browser.test.tsx',
      'DocStoreResourceIT#personaLayoutIsReadableThroughPersonaAssignment'
    ),
    async ({ adminPage, userPage }) => {
      let entity:
        | {
            create: (context: APIRequestContext) => Promise<unknown>;
            visitEntityPage: (page: Page) => Promise<unknown>;
          }
        | undefined = undefined;

      await test.step('pre-requisite', async () => {
        const { apiContext } = await getApiContext(adminPage);
        // Ensure entity is created
        entity = getCustomizeDetailsEntity(ECustomizedGovernance.DOMAIN);
        await entity.create(apiContext);
      });

      await test.step('apply tab label customization for Domain', async () => {
        const personaListResponse =
          adminPage.waitForResponse(`/api/v1/personas?*`);
        await settingClick(adminPage, GlobalSettingOptions.PERSONA);
        await personaListResponse;

        // Need to find persona card and click as the list might get paginated
        await navigateToPersonaWithPagination(
          adminPage,
          persona.data.name,
          true
        );

        await adminPage.getByRole('tab', { name: 'Customize UI' }).click();

        await adminPage.getByText('Governance').click();
        await adminPage.getByTestId('Domain').click();

        await waitForAllLoadersToDisappear(adminPage);

        await expect(
          adminPage
            .getByTestId('customize-tab-card')
            .getByTestId(`tab-documentation`)
        ).toBeVisible();

        await adminPage
          .getByTestId('customize-tab-card')
          .getByTestId(`tab-documentation`)
          .click();

        await adminPage.getByRole('menuitem', { name: 'Rename' }).click();

        await expect(
          adminPage
            .getByRole('dialog')
            .filter({ hasNot: adminPage.getByRole('menu') })
        ).toBeVisible();

        await adminPage
          .getByRole('dialog')
          .filter({ hasNot: adminPage.getByRole('menu') })
          .getByRole('textbox')
          .clear();
        await adminPage
          .getByRole('dialog')
          .filter({ hasNot: adminPage.getByRole('menu') })
          .getByRole('textbox')
          .fill('Access Policy');

        await adminPage
          .getByRole('dialog')
          .filter({ hasNot: adminPage.getByRole('menu') })
          .getByRole('button', { name: 'Ok' })
          .click();

        await expect(
          adminPage
            .getByTestId('customize-tab-card')
            .getByTestId(`tab-documentation`)
        ).toHaveText('Access Policy');

        await adminPage.getByTestId('save-button').click();

        await toastNotification(
          adminPage,
          /^Page layout (created|updated) successfully\.$/
        );
      });

      await test.step('validate applied label change for Domain Documentation tab', async () => {
        await redirectToHomePage(userPage);

        const domainResponse = waitForResponseWithStatus(
          userPage,
          (response) =>
            response.request().method() === 'GET' &&
            response.url().includes('/api/v1/domains/name/'),
          200
        );
        await entity?.visitEntityPage(userPage);
        await domainResponse;

        await waitForAllLoadersToDisappear(userPage);
        await waitForAllLoadersToDisappear(userPage);

        // Verify the custom tab name is displayed
        await expect(
          userPage.getByRole('tab', { name: 'Access Policy' })
        ).toBeVisible();

        // Verify other tabs still show default names
        await expect(
          userPage.getByRole('tab', { name: 'Sub Domains' })
        ).toBeVisible();

        await expect(
          userPage.getByRole('tab', { name: 'Data Products' })
        ).toBeVisible();
      });
    }
  );
});
